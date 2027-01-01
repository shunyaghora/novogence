package com.novogence.novoring.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Simple, single-thread-serialized BLE client for smart ring accelerometer streaming.
 *
 * All GATT state transitions run on [Dispatchers.Main] to eliminate Binder/UI race conditions.
 * On connect, automatically enables notifications and probes Colmi raw accelerometer streaming:
 *   1) `A1 04 04` (push mode)
 *   2) `A1 04 00` (alternate push mode)
 *   3) `A1 03` polling every 100 ms (for rings that only reply when polled)
 */
@SuppressLint("MissingPermission")
class RingBleClient(
    private val context: Context,
    lastAddress: String? = null,
    lastName: String? = null,
) {
    data class BleUiState(
        val connectionState: RingConnectionState = RingConnectionState.IDLE,
        val bluetoothAvailable: Boolean = true,
        val bluetoothOff: Boolean = false,
        val discovered: List<DiscoveredRing> = emptyList(),
        val connectedAddress: String? = null,
        val connectedName: String? = null,
        val isStreaming: Boolean = false,
        val autoPollActive: Boolean = false,
        val lastError: String? = null,
        val packetsReceived: Long = 0L,
        val accelSamplesReceived: Long = 0L,
        val discoveredServices: List<String> = emptyList(),
        val packetLog: List<RawPacketEntry> = emptyList(),
    )

    private val _state = MutableStateFlow(BleUiState())
    val state: StateFlow<BleUiState> = _state.asStateFlow()

    private val _samples = MutableSharedFlow<AccelSample>(extraBufferCapacity = 256)
    val samples: SharedFlow<AccelSample> = _samples.asSharedFlow()

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val scanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner

    private enum class ActiveProtocol { COLMI, YCBT }

    private var bluetoothGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var activeProtocol: ActiveProtocol = ActiveProtocol.COLMI
    private var pendingCccdWrites = 0
    private var serviceDiscoveryStarted = false

    private val ycbtAssemblers = mutableMapOf<String, YcbtFrameAssembler>()
    private val ycbtDecoder = YcbtAccelDecoder()

    private val discoveredDevices = mutableMapOf<String, BluetoothDevice>()
    private val packetIdGen = AtomicLong(0L)

    private var lastTargetAddress: String? = lastAddress
    private var lastTargetName: String? = lastName
    private var userDisconnected = false
    private var reconnectAttempts = 0

    private var connectTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var scanTimeoutJob: Job? = null
    private var streamProbeJob: Job? = null
    private var pollJob: Job? = null
    private var writeTimeoutJob: Job? = null

    private sealed class GattOp {
        class Descriptor(val descriptor: BluetoothGattDescriptor, val value: ByteArray) : GattOp()
        class Write(val data: ByteArray, val label: String? = null) : GattOp()
    }

    private val opQueue = ArrayDeque<GattOp>()
    private var inFlightOp: GattOp? = null
    private var adapterReceiverRegistered = false

    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    scope.launch {
                        _state.update { it.copy(bluetoothOff = true, isStreaming = false, autoPollActive = false) }
                        bluetoothGatt?.let { handleDisconnect(it, -1, allowReconnect = false) }
                            ?: _state.update { it.copy(connectionState = RingConnectionState.DISCONNECTED) }
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    scope.launch {
                        _state.update { it.copy(bluetoothOff = false, lastError = null) }
                    }
                }
            }
        }
    }

    init {
        val available = bluetoothAdapter != null
        val off = bluetoothAdapter != null && !bluetoothAdapter.isEnabled
        _state.update { it.copy(bluetoothAvailable = available, bluetoothOff = off) }
        adapterReceiverRegistered = try {
            ContextCompat.registerReceiver(
                context.applicationContext,
                adapterStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            true
        } catch (_: Exception) {
            false
        }
        bluetoothAdapter?.let { adapter ->
            if (hasPermissions() && adapter.isEnabled) {
                val seeded = collectKnownRings(adapter)
                if (seeded.isNotEmpty()) {
                    _state.update { it.copy(discovered = seeded) }
                }
            }
        }
    }

    fun hasPermissions(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun startScanning() {
        scope.launch {
            val adapter = bluetoothAdapter ?: run {
                _state.update { it.copy(lastError = "Bluetooth unavailable on this device") }
                return@launch
            }
            if (!hasPermissions()) {
                _state.update { it.copy(lastError = "Grant Bluetooth permissions to scan") }
                return@launch
            }
            if (!adapter.isEnabled) {
                _state.update { it.copy(bluetoothOff = true, lastError = "Turn on Bluetooth to scan") }
                return@launch
            }
            reconnectJob?.cancel()
            scanTimeoutJob?.cancel()
            runCatching { scanner?.stopScan(scanCallback) }
            discoveredDevices.clear()

            // Seed already-connected, paired, and last-connected rings because rings such as R99
            // stop advertising while bonded or held by another BLE connection.
            val known = collectKnownRings(adapter)
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.SCANNING,
                    discovered = known,
                    lastError = null,
                )
            }
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            try {
                scanner?.startScan(null, settings, scanCallback)
                scanTimeoutJob = scope.launch {
                    delay(SCAN_TIMEOUT_MS)
                    stopScanningInternal()
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        connectionState = RingConnectionState.FAILED,
                        lastError = "Scan failed: ${e.message}",
                    )
                }
            }
        }
    }

    fun stopScanning() {
        scope.launch {
            stopScanningInternal()
        }
    }

    private fun stopScanningInternal() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        if (_state.value.connectionState == RingConnectionState.SCANNING) {
            _state.update { it.copy(connectionState = RingConnectionState.IDLE) }
        }
    }

    private fun collectKnownRings(adapter: BluetoothAdapter): List<DiscoveredRing> {
        val byAddr = LinkedHashMap<String, DiscoveredRing>()

        // 1) Devices currently connected to the phone over BLE GATT (do not advertise).
        val osConnected = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList())
        for (dev in osConnected) {
            val isLast = dev.address.equals(lastTargetAddress, ignoreCase = true)
            val fallbackName = if (isLast) lastTargetName else null
            val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: fallbackName?.takeIf { it.isNotBlank() }
                ?: continue
            val likely = isLast || ColmiAccelDecoder.isLikelyRing(name, emptyList())
            discoveredDevices[dev.address] = dev
            byAddr[dev.address] = DiscoveredRing(
                address = dev.address,
                name = name,
                rssi = 0,
                isLikelyRing = likely,
                statusNote = "Connected to phone",
            )
        }

        // 2) Bonded/paired smart rings (many rings stop advertising once bonded).
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptyList())
        for (dev in bonded) {
            if (dev.address in byAddr) continue
            val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
            val isLast = dev.address.equals(lastTargetAddress, ignoreCase = true)
            val likely = isLast || ColmiAccelDecoder.isLikelyRing(name, emptyList())
            if (!likely) continue
            discoveredDevices[dev.address] = dev
            byAddr[dev.address] = DiscoveredRing(
                address = dev.address,
                name = name,
                rssi = 0,
                isLikelyRing = true,
                statusNote = "Paired",
            )
        }

        // 3) Remembered last-connected ring so user can always connect directly by MAC address.
        val lastAddr = lastTargetAddress?.takeIf { it.isNotBlank() }
        if (lastAddr != null && lastAddr !in byAddr) {
            runCatching { adapter.getRemoteDevice(lastAddr) }.getOrNull()?.let { dev ->
                discoveredDevices[lastAddr] = dev
                byAddr[lastAddr] = DiscoveredRing(
                    address = lastAddr,
                    name = lastTargetName ?: runCatching { dev.name }.getOrNull() ?: lastAddr,
                    rssi = 0,
                    isLikelyRing = true,
                    statusNote = "Last connected",
                )
            }
        }

        return byAddr.values.sortedWith(
            compareByDescending<DiscoveredRing> { it.isLikelyRing }
                .thenByDescending { it.statusNote != null }
                .thenByDescending { it.rssi }
        )
    }

    fun connect(address: String, displayName: String? = null) {
        scope.launch {
            val adapter = bluetoothAdapter ?: return@launch
            if (!hasPermissions()) {
                _state.update { it.copy(lastError = "Bluetooth permissions required") }
                return@launch
            }
            if (!adapter.isEnabled) {
                _state.update { it.copy(bluetoothOff = true, lastError = "Bluetooth is turned off") }
                return@launch
            }
            val device = discoveredDevices[address] ?: runCatching { adapter.getRemoteDevice(address) }.getOrNull()
                ?: run {
                    _state.update { it.copy(lastError = "Device not found; scan again") }
                    return@launch
                }
            val resolvedName = displayName
                ?: _state.value.discovered.firstOrNull { it.address == address }?.name
                ?: device.name
                ?: address

            userDisconnected = false
            reconnectAttempts = 0
            lastTargetAddress = address
            lastTargetName = resolvedName
            beginConnect(device, resolvedName)
        }
    }

    fun reconnectLast() {
        val address = lastTargetAddress ?: return
        connect(address, lastTargetName)
    }

    fun disconnect() {
        scope.launch {
            userDisconnected = true
            cancelJobs()
            stopScanningInternal()
            val gatt = bluetoothGatt
            if (gatt == null) {
                _state.update {
                    it.copy(
                        connectionState = RingConnectionState.DISCONNECTED,
                        isStreaming = false,
                        autoPollActive = false,
                    )
                }
                return@launch
            }
            if (_state.value.isStreaming && writeChar != null) {
                when (activeProtocol) {
                    ActiveProtocol.COLMI -> enqueueOp(GattOp.Write(ColmiAccelCommands.disableRawStream(), "TX Colmi disable"))
                    ActiveProtocol.YCBT -> YcbtAccelCommands.disableAccelStreams().forEach {
                        enqueueOp(GattOp.Write(it), logWrite = false)
                    }
                }
                delay(250L)
            }
            cleanupGatt(gatt)
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.DISCONNECTED,
                    isStreaming = false,
                    autoPollActive = false,
                    connectedAddress = null,
                    connectedName = null,
                    discoveredServices = emptyList(),
                )
            }
        }
    }

    fun clearPacketLog() {
        _state.update { it.copy(packetLog = emptyList()) }
    }

    private fun beginConnect(device: BluetoothDevice, displayName: String) {
        stopScanningInternal()
        cancelJobs()
        bluetoothGatt?.let { cleanupGatt(it) }
        serviceDiscoveryStarted = false
        pendingCccdWrites = 0
        ycbtAssemblers.clear()
        ycbtDecoder.reset()
        clearOps()

        _state.update {
            it.copy(
                connectionState = RingConnectionState.CONNECTING,
                connectedAddress = device.address,
                connectedName = displayName,
                isStreaming = false,
                autoPollActive = false,
                packetsReceived = 0L,
                accelSamplesReceived = 0L,
                discoveredServices = emptyList(),
                lastError = null,
            )
        }

        val gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        bluetoothGatt = gatt
        if (gatt == null) {
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.FAILED,
                    lastError = "Unable to open BLE connection",
                )
            }
            return
        }

        connectTimeoutJob = scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (bluetoothGatt === gatt && _state.value.connectionState == RingConnectionState.CONNECTING) {
                failConnect(gatt, "Connection timed out")
            }
        }
    }

    private fun startServiceDiscovery(gatt: BluetoothGatt, delayMs: Long = 0L) {
        if (serviceDiscoveryStarted) return
        serviceDiscoveryStarted = true
        scope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (bluetoothGatt !== gatt) return@launch
            val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
            if (!started) {
                delay(600L)
                if (bluetoothGatt !== gatt) return@launch
                if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) {
                    failConnect(gatt, "BLE service discovery failed")
                }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                if (gatt !== bluetoothGatt) return@launch
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (status == BluetoothGatt.GATT_SUCCESS) {
                            runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                            val mtuOk = runCatching { gatt.requestMtu(247) }.getOrDefault(false)
                            if (!mtuOk) {
                                startServiceDiscovery(gatt, delayMs = 250L)
                            } else {
                                scope.launch {
                                    delay(2_000L)
                                    if (gatt === bluetoothGatt) startServiceDiscovery(gatt)
                                }
                            }
                        } else {
                            _state.update { it.copy(lastError = "Connection failed (GATT $status)") }
                            handleDisconnect(gatt, status, allowReconnect = true)
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        handleDisconnect(gatt, status, allowReconnect = true)
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            scope.launch {
                if (gatt !== bluetoothGatt) return@launch
                startServiceDiscovery(gatt, delayMs = 300L)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            scope.launch {
                if (gatt !== bluetoothGatt) return@launch
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failConnect(gatt, "Service discovery failed (GATT $status)")
                    return@launch
                }

                val serviceUuids = gatt.services.map { it.uuid.toString() }
                val shortServices = serviceUuids.joinToString(", ") { it.substringBefore('-') }
                _state.update { it.copy(discoveredServices = serviceUuids) }
                logPacket(PacketDirection.INCOMING, ByteArray(0), "Services: $shortServices")

                // Auto-detect protocol:
                // 1) Colmi V1 (6e40fff0) -> QRing / Colmi protocol
                // 2) Yucheng YCBT (be940000) -> SmartHealth R99 / TK5 / R10M protocol
                //    (MUST be checked before 6e400001 because R99 exposes 6e400001 as an ASCII debug console!)
                // 3) Colmi NUS (6e400001) or V2 (de5bf728) -> Colmi fallback
                val colmiV1Service = gatt.services.firstOrNull {
                    it.uuid.toString().equals(ColmiUUIDs.SERVICE_V1, ignoreCase = true)
                }
                val ycbtService = gatt.services.firstOrNull {
                    it.uuid.toString().equals(YcbtUUIDs.SERVICE, ignoreCase = true)
                }
                val colmiFallbackService = listOf(ColmiUUIDs.SERVICE_NUS, ColmiUUIDs.SERVICE_V2).firstNotNullOfOrNull { uuid ->
                    gatt.services.firstOrNull { it.uuid.toString().equals(uuid, ignoreCase = true) }
                }

                val subscribeChars = mutableListOf<BluetoothGattCharacteristic>()
                var foundWrite: BluetoothGattCharacteristic? = null

                when {
                    colmiV1Service != null -> {
                        activeProtocol = ActiveProtocol.COLMI
                        val chars = colmiV1Service.characteristics
                        val notify = chars.firstOrNull { ch ->
                            ColmiUUIDs.preferredNotifies.any { it.equals(ch.uuid.toString(), ignoreCase = true) }
                        } ?: chars.firstOrNull { hasNotifyOrIndicate(it) }
                        if (notify != null) subscribeChars.add(notify)
                        foundWrite = chars.firstOrNull { ch ->
                            ColmiUUIDs.preferredWrites.any { it.equals(ch.uuid.toString(), ignoreCase = true) }
                        } ?: chars.firstOrNull { hasWrite(it) }
                        logPacket(PacketDirection.INCOMING, ByteArray(0), "Protocol: Colmi (6e40fff0)")
                    }
                    ycbtService != null -> {
                        activeProtocol = ActiveProtocol.YCBT
                        val chars = ycbtService.characteristics
                        val cmdChar = chars.firstOrNull { it.uuid.toString().equals(YcbtUUIDs.COMMAND_CHAR, ignoreCase = true) }
                            ?: chars.firstOrNull { hasWrite(it) }
                        val streamChar = chars.firstOrNull { it.uuid.toString().equals(YcbtUUIDs.STREAM_CHAR, ignoreCase = true) }
                        foundWrite = cmdChar
                        if (cmdChar != null && hasNotifyOrIndicate(cmdChar)) subscribeChars.add(cmdChar)
                        if (streamChar != null && streamChar !== cmdChar && hasNotifyOrIndicate(streamChar)) {
                            subscribeChars.add(streamChar)
                        }
                        if (subscribeChars.isEmpty()) {
                            chars.filter { hasNotifyOrIndicate(it) }.forEach { subscribeChars.add(it) }
                        }
                        logPacket(
                            PacketDirection.INCOMING,
                            ByteArray(0),
                            "Protocol: Yucheng YCBT (be940000, ${subscribeChars.size} ch)",
                        )
                    }
                    colmiFallbackService != null -> {
                        activeProtocol = ActiveProtocol.COLMI
                        val chars = colmiFallbackService.characteristics
                        val notify = chars.firstOrNull { ch ->
                            ColmiUUIDs.preferredNotifies.any { it.equals(ch.uuid.toString(), ignoreCase = true) }
                        } ?: chars.firstOrNull { hasNotifyOrIndicate(it) }
                        if (notify != null) subscribeChars.add(notify)
                        foundWrite = chars.firstOrNull { ch ->
                            ColmiUUIDs.preferredWrites.any { it.equals(ch.uuid.toString(), ignoreCase = true) }
                        } ?: chars.firstOrNull { hasWrite(it) }
                        logPacket(PacketDirection.INCOMING, ByteArray(0), "Protocol: Colmi (${colmiFallbackService.uuid.toString().substringBefore('-')})")
                    }
                    else -> {
                        activeProtocol = ActiveProtocol.COLMI
                        for (svc in gatt.services) {
                            val s = svc.uuid.toString().lowercase()
                            if (s.startsWith("00001800") || s.startsWith("00001801") || s.startsWith("0000180a")) continue
                            val n = svc.characteristics.firstOrNull { hasNotifyOrIndicate(it) }
                            val w = svc.characteristics.firstOrNull { hasWrite(it) }
                            if (n != null && w != null) {
                                subscribeChars.add(n)
                                foundWrite = w
                                break
                            }
                        }
                    }
                }

                if (subscribeChars.isEmpty()) {
                    failConnect(gatt, "No ring sensor channel found (services: $shortServices)")
                    return@launch
                }

                writeChar = foundWrite
                pendingCccdWrites = 0

                for (ch in subscribeChars) {
                    val localOk = runCatching { gatt.setCharacteristicNotification(ch, true) }.getOrDefault(false)
                    val cccd = ch.getDescriptor(CCCD_UUID)
                    if (!localOk || cccd == null) continue
                    val hasNotify = (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    val hasIndicate = (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    val enableValue = when {
                        activeProtocol == ActiveProtocol.YCBT && hasIndicate -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        hasNotify -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        else -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    }
                    pendingCccdWrites++
                    enqueueOp(GattOp.Descriptor(cccd, enableValue))
                }

                if (pendingCccdWrites == 0) {
                    failConnect(gatt, "Could not subscribe to ring notifications")
                    return@launch
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            scope.launch {
                if (gatt !== bluetoothGatt) return@launch
                completeInFlightOp()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failConnect(gatt, "Notification subscription rejected (GATT $status)")
                    return@launch
                }
                pendingCccdWrites = (pendingCccdWrites - 1).coerceAtLeast(0)
                if (pendingCccdWrites > 0) return@launch

                connectTimeoutJob?.cancel()
                reconnectAttempts = 0
                _state.update {
                    it.copy(
                        connectionState = RingConnectionState.CONNECTED,
                        isStreaming = true,
                        lastError = null,
                    )
                }
                when (activeProtocol) {
                    ActiveProtocol.COLMI -> startColmiStreaming()
                    ActiveProtocol.YCBT -> startYcbtStreaming()
                }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            scope.launch {
                if (gatt !== bluetoothGatt) return@launch
                completeInFlightOp()
            }
        }

        @Deprecated("Deprecated in API 33; kept for API 26-32")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val bytes = characteristic.value?.copyOf() ?: return
            val charUuid = characteristic.uuid.toString()
            scope.launch { handleIncomingBytes(gatt, charUuid, bytes) }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            val bytes = value.copyOf()
            val charUuid = characteristic.uuid.toString()
            scope.launch { handleIncomingBytes(gatt, charUuid, bytes) }
        }
    }

    private fun handleIncomingBytes(gatt: BluetoothGatt, charUuid: String, data: ByteArray) {
        if (gatt !== bluetoothGatt) return
        val now = System.currentTimeMillis()
        when (activeProtocol) {
            ActiveProtocol.COLMI -> {
                val sample = ColmiAccelDecoder.decodeAccel(data, now)
                if (sample != null) {
                    _samples.tryEmit(sample)
                    val summary = "x=%.2fg y=%.2fg z=%.2fg".format(sample.xG, sample.yG, sample.zG)
                    logPacket(PacketDirection.INCOMING, data, summary, accelDelta = 1L)
                } else {
                    logPacket(PacketDirection.INCOMING, data, ColmiAccelDecoder.summarizePacket(data))
                }
            }
            ActiveProtocol.YCBT -> {
                val assembler = ycbtAssemblers.getOrPut(charUuid) { YcbtFrameAssembler() }
                val frames = assembler.push(data)
                if (frames.isEmpty()) {
                    // Partial frame waiting for continuation packet, or raw non-YCBT bytes.
                    if (data.size >= YcbtPacket.MIN_FRAME_SIZE) {
                        val declared = (data[2].toInt() and 0xFF) or ((data[3].toInt() and 0xFF) shl 8)
                        if (declared <= data.size) {
                            logPacket(PacketDirection.INCOMING, data, "YCBT raw (${data.size}B)")
                        }
                    }
                    return
                }
                for (frame in frames) {
                    val accelList = ycbtDecoder.decodeAccel(frame, now)
                    if (accelList.isNotEmpty()) {
                        for (sample in accelList) {
                            _samples.tryEmit(sample)
                        }
                        val last = accelList.last()
                        val summary = "YCBT Accel x${accelList.size}: x=%.2fg y=%.2fg z=%.2fg".format(last.xG, last.yG, last.zG)
                        logPacket(PacketDirection.INCOMING, data, summary, accelDelta = accelList.size.toLong())
                    } else {
                        logPacket(PacketDirection.INCOMING, data, YcbtAccelDecoder.summarizeFrame(frame))
                    }
                }
            }
        }
    }

    private fun startColmiStreaming() {
        streamProbeJob?.cancel()
        pollJob?.cancel()
        if (writeChar == null) return

        val baseline = _state.value.accelSamplesReceived
        enqueueOp(GattOp.Write(ColmiAccelCommands.enableRawStreamFull(), "TX Colmi A1 04 04"))

        streamProbeJob = scope.launch {
            delay(PROBE_WAIT_MS)
            if (!isActive || _state.value.connectionState != RingConnectionState.CONNECTED) return@launch
            if (_state.value.accelSamplesReceived >= baseline + 2) return@launch

            // Try alternate A1 04 00 enable packet.
            val beforeAlt = _state.value.accelSamplesReceived
            enqueueOp(GattOp.Write(ColmiAccelCommands.enableRawStream(), "TX Colmi A1 04 00"))
            delay(PROBE_WAIT_MS)
            if (!isActive || _state.value.connectionState != RingConnectionState.CONNECTED) return@launch
            if (_state.value.accelSamplesReceived >= beforeAlt + 2) return@launch

            // Ring does not push continuously — switch to A1 03 polling.
            _state.update { it.copy(autoPollActive = true) }
            startPolling()
        }
    }

    private fun startYcbtStreaming() {
        streamProbeJob?.cancel()
        pollJob?.cancel()
        if (writeChar == null) return

        streamProbeJob = scope.launch {
            // 1) Safe read-only handshake to verify the YCBT command channel & log FW/battery.
            enqueueOp(GattOp.Write(YcbtAccelCommands.getDeviceInfo(), "TX YCBT GetDeviceInfo"))
            delay(600L)
            if (!isActive || _state.value.connectionState != RingConnectionState.CONNECTED) return@launch

            val baseline = _state.value.accelSamplesReceived
            for ((probeName, packet) in YcbtAccelCommands.accelProbeSequence()) {
                if (!isActive || _state.value.connectionState != RingConnectionState.CONNECTED) return@launch
                if (_state.value.accelSamplesReceived > baseline) return@launch
                enqueueOp(GattOp.Write(packet, "TX YCBT $probeName"))
                delay(YCBT_PROBE_WAIT_MS)
                if (_state.value.accelSamplesReceived > baseline) return@launch
            }

            if (isActive &&
                _state.value.connectionState == RingConnectionState.CONNECTED &&
                _state.value.accelSamplesReceived == 0L
            ) {
                _state.update {
                    it.copy(
                        lastError = "Connected to R99 (YCBT), but its firmware did not stream live accelerometer data. Use Phone Accelerometer below, or copy BLE Diagnostics to inspect replies.",
                    )
                }
            }
        }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && _state.value.connectionState == RingConnectionState.CONNECTED) {
                if (opQueue.size < 2) {
                    enqueueOp(GattOp.Write(ColmiAccelCommands.pollAccelSample()), logWrite = false)
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun enqueueOp(op: GattOp, logWrite: Boolean = true) {
        opQueue.addLast(op)
        if (logWrite && op is GattOp.Write) {
            val summary = op.label ?: run {
                val opByte = op.data.firstOrNull()?.toInt()?.and(0xFF) ?: 0
                "TX 0x%02x".format(opByte)
            }
            logPacket(PacketDirection.OUTGOING, op.data, summary)
        }
        pumpOps()
    }

    private fun completeInFlightOp() {
        writeTimeoutJob?.cancel()
        inFlightOp = null
        pumpOps()
    }

    private fun clearOps() {
        writeTimeoutJob?.cancel()
        inFlightOp = null
        opQueue.clear()
    }

    private fun pumpOps() {
        val gatt = bluetoothGatt ?: return
        if (inFlightOp != null || opQueue.isEmpty()) return
        val op = opQueue.removeFirst()
        inFlightOp = op

        val issued = when (op) {
            is GattOp.Descriptor -> writeDescriptorCompat(gatt, op.descriptor, op.value)
            is GattOp.Write -> {
                val target = writeChar
                if (target == null) false
                else {
                    val hasDefault = (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    val hasNoResp = (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    val writeType = when {
                        activeProtocol == ActiveProtocol.YCBT && hasDefault -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        hasNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        else -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    }
                    writeCharacteristicCompat(gatt, target, op.data, writeType)
                }
            }
        }

        if (!issued) {
            inFlightOp = null
            if (opQueue.isNotEmpty()) {
                scope.launch {
                    delay(120L)
                    pumpOps()
                }
            }
            return
        }

        // Never tear down the link on a write timeout — just advance the queue cleanly.
        writeTimeoutJob?.cancel()
        writeTimeoutJob = scope.launch {
            delay(OP_TIMEOUT_MS)
            if (inFlightOp === op) {
                inFlightOp = null
                pumpOps()
            }
        }
    }

    private fun failConnect(gatt: BluetoothGatt, reason: String) {
        cancelJobs()
        cleanupGatt(gatt)
        _state.update {
            it.copy(
                connectionState = RingConnectionState.FAILED,
                isStreaming = false,
                autoPollActive = false,
                lastError = reason,
            )
        }
    }

    private fun handleDisconnect(gatt: BluetoothGatt, status: Int, allowReconnect: Boolean) {
        cancelJobs()
        cleanupGatt(gatt)
        val shouldRetry = allowReconnect &&
            !userDisconnected &&
            lastTargetAddress != null &&
            reconnectAttempts < MAX_RECONNECT_ATTEMPTS &&
            bluetoothAdapter?.isEnabled == true

        _state.update {
            it.copy(
                connectionState = if (shouldRetry) RingConnectionState.RECONNECTING else RingConnectionState.DISCONNECTED,
                isStreaming = false,
                autoPollActive = false,
                lastError = if (status > 0 && !userDisconnected) "Disconnected (GATT $status)" else it.lastError,
            )
        }

        if (shouldRetry) {
            reconnectAttempts++
            val backoff = (1_500L * reconnectAttempts).coerceAtMost(8_000L)
            reconnectJob = scope.launch {
                delay(backoff)
                if (!userDisconnected) reconnectLast()
            }
        }
    }

    private fun cleanupGatt(gatt: BluetoothGatt) {
        if (bluetoothGatt === gatt) {
            bluetoothGatt = null
        }
        writeChar = null
        pendingCccdWrites = 0
        ycbtAssemblers.clear()
        clearOps()
        runCatching { gatt.disconnect() }
        runCatching {
            gatt.javaClass.getMethod("refresh").invoke(gatt)
        }
        runCatching { gatt.close() }
    }

    private fun cancelJobs() {
        connectTimeoutJob?.cancel()
        reconnectJob?.cancel()
        scanTimeoutJob?.cancel()
        streamProbeJob?.cancel()
        pollJob?.cancel()
        writeTimeoutJob?.cancel()
    }

    private fun logPacket(
        direction: PacketDirection,
        bytes: ByteArray,
        summary: String,
        accelDelta: Long = 0L,
    ) {
        val entry = RawPacketEntry(
            id = packetIdGen.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            hex = RawPacketEntry.bytesToHex(bytes),
            summary = summary,
        )
        _state.update { cur ->
            cur.copy(
                packetsReceived = if (direction == PacketDirection.INCOMING && bytes.isNotEmpty()) cur.packetsReceived + 1 else cur.packetsReceived,
                accelSamplesReceived = cur.accelSamplesReceived + accelDelta,
                packetLog = (listOf(entry) + cur.packetLog).take(MAX_PACKET_LOG),
            )
        }
    }

    private fun hasNotifyOrIndicate(ch: BluetoothGattCharacteristic): Boolean {
        val p = ch.properties
        return (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
            (p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
    }

    private fun hasWrite(ch: BluetoothGattCharacteristic): Boolean {
        val p = ch.properties
        return (p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
            (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
    }

    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        data: ByteArray,
        writeType: Int,
    ): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(characteristic, data, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = writeType
            @Suppress("DEPRECATION")
            characteristic.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
    }.getOrDefault(false)

    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    }.getOrDefault(false)

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val scanRecord = result.scanRecord
            val serviceUuids = scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
            val hasYuchengMfg = scanRecord?.getManufacturerSpecificData(YUCHENG_MFG_ID) != null
            val isLastTarget = device.address.equals(lastTargetAddress, ignoreCase = true)

            val rawName = scanRecord?.deviceName
                ?: runCatching { device.name }.getOrNull()
                ?: if (isLastTarget) lastTargetName else null
            val likely = isLastTarget || hasYuchengMfg || ColmiAccelDecoder.isLikelyRing(rawName, serviceUuids)
            val resolvedName = rawName?.takeIf { it.isNotBlank() }
                ?: if (likely) "Smart Ring (${device.address.takeLast(5)})" else return

            val entry = DiscoveredRing(
                address = device.address,
                name = resolvedName,
                rssi = result.rssi,
                isLikelyRing = likely,
            )
            scope.launch {
                discoveredDevices[device.address] = device
                _state.update { current ->
                    val list = current.discovered.toMutableList()
                    val idx = list.indexOfFirst { it.address == entry.address }
                    if (idx >= 0) {
                        val existing = list[idx]
                        list[idx] = entry.copy(
                            name = if (rawName.isNullOrBlank() && existing.name.isNotBlank()) existing.name else entry.name,
                            statusNote = existing.statusNote,
                        )
                    } else {
                        list.add(entry)
                    }
                    list.sortWith(
                        compareByDescending<DiscoveredRing> { it.isLikelyRing }
                            .thenByDescending { it.statusNote != null }
                            .thenByDescending { it.rssi }
                    )
                    current.copy(discovered = list)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scope.launch {
                _state.update {
                    it.copy(
                        connectionState = RingConnectionState.FAILED,
                        lastError = "BLE scan failed (code $errorCode)",
                    )
                }
            }
        }
    }

    companion object {
        private const val MAX_PACKET_LOG = 60
        private const val SCAN_TIMEOUT_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val PROBE_WAIT_MS = 2_200L
        private const val YCBT_PROBE_WAIT_MS = 1_400L
        private const val POLL_INTERVAL_MS = 100L
        private const val OP_TIMEOUT_MS = 1_500L
        private const val MAX_RECONNECT_ATTEMPTS = 5
        private const val YUCHENG_MFG_ID = 0x7830
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
