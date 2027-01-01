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
import android.util.Log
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Focused BLE client for smart ring discovery, reliable GATT transport, and real-time
 * accelerometer / shutter streaming.
 *
 * Transport hardening adapted from PulseLoopAndroid's RingBLEClient.kt (CC BY 4.0):
 * - Serialized FIFO GATT operation queue (one outstanding op at a time) with retries & ACK timeout
 * - MTU exchange -> onMtuChanged -> discoverServices serialization with settle & fallback
 * - Characteristic write type derived from properties (supports write-without-response rings)
 * - BluetoothAdapter.ACTION_STATE_CHANGED receiver for immediate disconnect state
 * - Clean disconnect -> 500ms -> refresh -> close teardown
 * - Optional Jring-only 15s keepalive (never sent to Colmi)
 */
@SuppressLint("MissingPermission")
class RingBleClient(
    private val context: Context,
    initialConfig: RingBleConfig = RingBleConfig(),
) {
    private val coordinators: List<RingCoordinator> = listOf(
        ColmiAccelCoordinator,
        Jring56ffCoordinator,
    )

    data class BleUiState(
        val connectionState: RingConnectionState = RingConnectionState.IDLE,
        val bluetoothAvailable: Boolean = true,
        val bluetoothOff: Boolean = false,
        val discovered: List<DiscoveredRing> = emptyList(),
        val connectedAddress: String? = null,
        val connectedName: String? = null,
        val activeFamily: RingFamily? = null,
        val isStreaming: Boolean = false,
        val lastError: String? = null,
        val packetsReceived: Long = 0L,
        val accelSamplesReceived: Long = 0L,
        val packetLog: List<RawPacketEntry> = emptyList(),
    )

    private val _state = MutableStateFlow(BleUiState())
    val state: StateFlow<BleUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RingSignalEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<RingSignalEvent> = _events.asSharedFlow()

    @Volatile
    private var config: RingBleConfig = initialConfig

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val scanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner

    @Volatile
    private var bluetoothGatt: BluetoothGatt? = null
    private val discoveredPeripherals = mutableMapOf<String, BluetoothDevice>()

    private var activeDriver: RingDriver? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val notifyChars = mutableMapOf<UUID, BluetoothGattCharacteristic>()
    private var subscriptionGate: SubscriptionSetupGate? = null

    private var keepaliveJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private var userDisconnected = false
    private var reconnectAttempts = 0
    private var lastTargetAddress: String? = initialConfig.lastDeviceAddress
    private var lastTargetName: String? = initialConfig.lastDeviceName
    private var lastTargetFamily: RingFamily? = initialConfig.lastDeviceFamily

    private val serviceDiscoveryStarted = AtomicBoolean(false)
    private val packetCounter = AtomicLong(0L)
    @Volatile
    private var lastActivityAt = 0L
    private var adapterReceiverRegistered = false

    private sealed class GattOp {
        var attempts = 0

        class CommandWrite(val data: ByteArray) : GattOp()
        class DescriptorWrite(val descriptor: BluetoothGattDescriptor, val value: ByteArray) : GattOp()
    }

    private val opLock = Any()
    private val opQueue = ArrayDeque<GattOp>()
    private var inFlightOp: GattOp? = null
    private var consecutiveOpFailures = 0

    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    scope.launch {
                        _state.update { it.copy(bluetoothOff = true, isStreaming = false) }
                        bluetoothGatt?.let { handleDisconnect(it, -1, scheduleReconnect = false) }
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
        } catch (e: Exception) {
            Log.w(TAG, "Bluetooth state receiver unavailable", e)
            false
        }
    }

    fun updateConfig(newConfig: RingBleConfig) {
        config = newConfig
        if (_state.value.connectionState == RingConnectionState.CONNECTED) {
            if (newConfig.enablePollFallback) startPolling() else stopPolling()
        }
    }

    fun hasPermissions(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun startScanning() {
        val adapter = bluetoothAdapter ?: run {
            _state.update { it.copy(lastError = "Bluetooth hardware unavailable on this device") }
            return
        }
        if (!hasPermissions()) {
            _state.update { it.copy(lastError = "Grant Bluetooth permissions to scan for rings") }
            return
        }
        if (!adapter.isEnabled) {
            _state.update { it.copy(bluetoothOff = true, lastError = "Turn on Bluetooth to scan") }
            return
        }
        reconnectJob?.cancel()
        discoveredPeripherals.clear()
        _state.update {
            it.copy(
                connectionState = RingConnectionState.SCANNING,
                discovered = emptyList(),
                lastError = null,
            )
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner?.startScan(null, settings, scanCallback)
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.FAILED,
                    lastError = "Scan failed: ${e.message}",
                )
            }
        }
    }

    fun stopScanning() {
        try {
            scanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        if (_state.value.connectionState == RingConnectionState.SCANNING) {
            _state.update { it.copy(connectionState = RingConnectionState.IDLE) }
        }
    }

    fun connect(address: String, familyOverride: RingFamily? = null, displayName: String? = null) {
        val adapter = bluetoothAdapter ?: return
        if (!hasPermissions()) {
            _state.update { it.copy(lastError = "Bluetooth permissions required") }
            return
        }
        if (!adapter.isEnabled) {
            _state.update { it.copy(bluetoothOff = true, lastError = "Bluetooth is turned off") }
            return
        }
        val device = discoveredPeripherals[address] ?: try {
            adapter.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        } ?: run {
            _state.update { it.copy(lastError = "Ring not found; scan again") }
            return
        }
        val discoveredRing = _state.value.discovered.firstOrNull { it.address == address }
        val resolvedFamily = familyOverride ?: discoveredRing?.family ?: RingFamily.COLMI_QRING
        val resolvedName = displayName ?: discoveredRing?.name ?: device.name ?: address

        userDisconnected = false
        reconnectAttempts = 0
        reconnectJob?.cancel()
        lastTargetAddress = address
        lastTargetName = resolvedName
        lastTargetFamily = resolvedFamily

        beginConnect(device, resolvedFamily, resolvedName)
    }

    fun reconnectLast() {
        val address = lastTargetAddress ?: return
        connect(address, lastTargetFamily, lastTargetName)
    }

    fun startAccelStream() {
        val driver = activeDriver ?: return
        driver.startAccelStreamCommand()?.let { enqueueWrite(it) }
        _state.update { it.copy(isStreaming = true) }
        if (config.enablePollFallback) startPolling()
    }

    fun stopAccelStream() {
        stopPolling()
        val driver = activeDriver ?: return
        driver.stopAccelStreamCommand()?.let { enqueueWrite(it) }
        _state.update { it.copy(isStreaming = false) }
    }

    fun toggleJringCameraMode(enable: Boolean) {
        if (activeDriver?.family != RingFamily.JRING_56FF) return
        enqueueWrite(JringCommands.cameraMode(enable))
        _state.update { it.copy(isStreaming = enable) }
    }

    fun clearPacketLog() {
        _state.update { it.copy(packetLog = emptyList()) }
    }

    fun disconnect() {
        userDisconnected = true
        reconnectJob?.cancel()
        stopKeepalive()
        stopPolling()
        stopScanning()

        val gatt = bluetoothGatt ?: run {
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.DISCONNECTED,
                    isStreaming = false,
                )
            }
            return
        }
        scope.launch {
            if (_state.value.isStreaming) {
                activeDriver?.stopAccelStreamCommand()?.let { cmd ->
                    enqueueWrite(cmd)
                    awaitOpsFlushed(timeoutMs = 800L)
                }
            }
            teardownGatt(gatt)
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.DISCONNECTED,
                    isStreaming = false,
                    connectedAddress = null,
                    connectedName = null,
                    activeFamily = null,
                )
            }
        }
    }

    fun destroy() {
        reconnectJob?.cancel()
        stopKeepalive()
        stopPolling()
        stopScanning()
        if (adapterReceiverRegistered) {
            try {
                context.applicationContext.unregisterReceiver(adapterStateReceiver)
            } catch (_: Exception) {
            }
            adapterReceiverRegistered = false
        }
        bluetoothGatt?.let { gatt ->
            try {
                gatt.disconnect()
                gatt.close()
            } catch (_: Exception) {
            }
        }
        bluetoothGatt = null
        scope.coroutineContext[Job]?.cancel()
    }

    private fun beginConnect(device: BluetoothDevice, family: RingFamily, displayName: String) {
        stopScanning()
        stopKeepalive()
        stopPolling()
        bluetoothGatt?.let { old ->
            try {
                old.disconnect()
                refreshDeviceCache(old)
                old.close()
            } catch (_: Exception) {
            }
        }
        bluetoothGatt = null
        writeChar = null
        notifyChars.clear()
        resetOpQueue()
        serviceDiscoveryStarted.set(false)

        val driver = when (family) {
            RingFamily.COLMI_QRING -> ColmiAccelCoordinator.makeDriver(config)
            RingFamily.JRING_56FF -> Jring56ffCoordinator.makeDriver(config)
            RingFamily.GENERIC_BLE -> GenericBleAccelDriver(
                serviceUuid = config.customServiceUuid.trim(),
                notifyUuid = config.customNotifyUuid.trim(),
                writeUuid = config.customWriteUuid.trim(),
            )
        }
        activeDriver = driver
        subscriptionGate = SubscriptionSetupGate(
            notifyUUIDs = driver.notifyUUIDs,
            requiredSubscriptions = driver.requiredSubscriptionsBeforeConnected,
        )

        _state.update {
            it.copy(
                connectionState = RingConnectionState.CONNECTING,
                connectedAddress = device.address,
                connectedName = displayName,
                activeFamily = family,
                isStreaming = false,
                lastError = null,
            )
        }

        val gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        bluetoothGatt = gatt
        if (gatt == null) {
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.FAILED,
                    lastError = "connectGatt returned null",
                )
            }
            return
        }

        // Guard against hung connect handshakes.
        scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (bluetoothGatt === gatt && _state.value.connectionState == RingConnectionState.CONNECTING) {
                failConnectAttempt("Connection timed out after ${CONNECT_TIMEOUT_MS / 1000}s")
            }
        }
    }

    private fun startServiceDiscovery(gatt: BluetoothGatt, settleMs: Long = 0L) {
        if (!serviceDiscoveryStarted.compareAndSet(false, true)) return
        scope.launch {
            if (settleMs > 0L) delay(settleMs)
            if (bluetoothGatt !== gatt) return@launch
            val ok = try {
                gatt.discoverServices()
            } catch (_: Exception) {
                false
            }
            if (!ok) {
                delay(SERVICE_DISCOVERY_RETRY_MS)
                if (bluetoothGatt !== gatt) return@launch
                val retryOk = try {
                    gatt.discoverServices()
                } catch (_: Exception) {
                    false
                }
                if (!retryOk) {
                    failConnectAttempt("Service discovery rejected by Bluetooth stack")
                }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        bluetoothGatt = gatt
                        serviceDiscoveryStarted.set(false)
                        try {
                            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                        } catch (_: Exception) {
                        }
                        val mtuRequested = try {
                            gatt.requestMtu(512)
                        } catch (_: Exception) {
                            false
                        }
                        if (!mtuRequested) {
                            startServiceDiscovery(gatt)
                        } else {
                            scope.launch {
                                delay(MTU_DISCOVERY_FALLBACK_MS)
                                if (gatt === bluetoothGatt) startServiceDiscovery(gatt)
                            }
                        }
                    } else {
                        _state.update { it.copy(lastError = "Connection failed (GATT $status)") }
                        handleDisconnect(gatt, status, scheduleReconnect = true)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    handleDisconnect(gatt, status, scheduleReconnect = true)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== bluetoothGatt) return
            startServiceDiscovery(gatt, settleMs = SERVICE_DISCOVERY_SETTLE_MS)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== bluetoothGatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failConnectAttempt("Service discovery failed (GATT $status)")
                return
            }

            // Re-route generic "SMART_RING" units that actually expose Colmi Nordic-UART service.
            val hasColmiService = gatt.services.any {
                it.uuid.toString().equals(ColmiUUIDs.SERVICE_V1, ignoreCase = true) ||
                    it.uuid.toString().equals(ColmiUUIDs.SERVICE_V2, ignoreCase = true)
            }
            if (hasColmiService && activeDriver?.family == RingFamily.JRING_56FF) {
                val rerouted = ColmiAccelCoordinator.makeDriver(config)
                activeDriver = rerouted
                subscriptionGate = SubscriptionSetupGate(
                    notifyUUIDs = rerouted.notifyUUIDs,
                    requiredSubscriptions = rerouted.requiredSubscriptionsBeforeConnected,
                )
                lastTargetFamily = RingFamily.COLMI_QRING
                _state.update { it.copy(activeFamily = RingFamily.COLMI_QRING) }
            }

            val driver = activeDriver ?: return
            val gate = subscriptionGate ?: return
            val descriptorOps = mutableListOf<Pair<BluetoothGattDescriptor, ByteArray>>()

            for (service in gatt.services) {
                val svcUuid = service.uuid.toString()
                if (driver.serviceUUIDs.none { it.equals(svcUuid, ignoreCase = true) }) continue
                for (ch in service.characteristics) {
                    val chUuid = ch.uuid.toString()
                    if (driver.writeUUID != null && chUuid.equals(driver.writeUUID, ignoreCase = true)) {
                        writeChar = ch
                    }
                    if (driver.notifyUUIDs.any { it.equals(chUuid, ignoreCase = true) }) {
                        notifyChars[ch.uuid] = ch
                        val localEnabled = gatt.setCharacteristicNotification(ch, true)
                        val cccd = ch.getDescriptor(CCCD_UUID)
                        gate.observeCharacteristic(chUuid, localEnabled, cccd != null)
                        if (localEnabled && cccd != null) {
                            val value = when (gate.modeFor(chUuid)) {
                                SubscriptionMode.NOTIFICATION -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                SubscriptionMode.INDICATION -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                            }
                            descriptorOps.add(cccd to value)
                        }
                    }
                }
            }

            gate.topologyFailure()?.let { failure ->
                failConnectAttempt(failure)
                return
            }
            if (descriptorOps.isEmpty()) {
                failConnectAttempt("No matching accelerometer notify characteristic found")
                return
            }
            for ((cccd, value) in descriptorOps) {
                enqueueOp(GattOp.DescriptorWrite(cccd, value))
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (gatt !== bluetoothGatt) return
            lastActivityAt = System.currentTimeMillis()
            resetOpFailures()
            if (!retireOp { it is GattOp.DescriptorWrite && it.descriptor === descriptor }) return

            val driver = activeDriver ?: run { pumpOps(); return }
            val gate = subscriptionGate ?: run { pumpOps(); return }
            val chUuid = descriptor.characteristic.uuid.toString()
            val isRingChannel = driver.notifyUUIDs.any { it.equals(chUuid, ignoreCase = true) }

            if (status != BluetoothGatt.GATT_SUCCESS) {
                val msg = "Could not enable notifications (GATT $status)"
                if (isRingChannel && gate.isRequired(chUuid)) {
                    failConnectAttempt(msg)
                } else {
                    _state.update { it.copy(lastError = msg) }
                    pumpOps()
                }
                return
            }

            if (isRingChannel) {
                gate.descriptorWritten(chUuid, successful = true)
            }
            if (!gate.isReady || _state.value.connectionState == RingConnectionState.CONNECTED) {
                pumpOps()
                return
            }

            val postCommands = driver.postConnectCommands(config)
            if (postCommands.isNotEmpty()) {
                prependCommandWrites(postCommands)
            }
            val autoStarted = driver.family == RingFamily.COLMI_QRING && config.autoStartStream
            val jringCameraOn = driver.family == RingFamily.JRING_56FF && config.enableJringCameraMode

            reconnectAttempts = 0
            lastActivityAt = System.currentTimeMillis()
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.CONNECTED,
                    isStreaming = autoStarted || jringCameraOn,
                    lastError = null,
                )
            }
            startKeepalive(driver)
            if (config.enablePollFallback && driver.pollAccelSampleCommand() != null) {
                startPolling()
            }
            pumpOps()
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (gatt !== bluetoothGatt) return
            lastActivityAt = System.currentTimeMillis()
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.update { it.copy(lastError = "BLE write failed (GATT $status)") }
                recoverWedgedLink()
                return
            }
            resetOpFailures()
            completeOp { it is GattOp.CommandWrite }
        }

        @Deprecated("Deprecated in Android 13; kept for API 26-32")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleCharacteristicChanged(gatt, characteristic.uuid.toString(), value.copyOf())
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleCharacteristicChanged(gatt, characteristic.uuid.toString(), value.copyOf())
        }
    }

    private fun handleCharacteristicChanged(gatt: BluetoothGatt, uuid: String, data: ByteArray) {
        if (gatt !== bluetoothGatt) return
        val now = System.currentTimeMillis()
        lastActivityAt = now
        val driver = activeDriver ?: return
        if (driver.notifyUUIDs.none { it.equals(uuid, ignoreCase = true) }) return

        driver.handleHandshake(data) { reply -> enqueueWrite(reply) }

        val decoded = driver.ingest(data, uuid, config, timestampMs = now)
        var accelCount = 0L
        val summaryParts = mutableListOf<String>()
        for (event in decoded) {
            when (event) {
                is RingSignalEvent.Accel -> {
                    accelCount++
                    val s = event.sample
                    summaryParts += "x=%.2fg y=%.2fg z=%.2fg".format(s.xG, s.yG, s.zG)
                }
                is RingSignalEvent.ShutterTrigger -> {
                    summaryParts += "Shutter/camera event (0x%02x)".format(event.payloadByte)
                }
                is RingSignalEvent.RawIgnored -> {
                    summaryParts += event.note
                }
            }
            _events.tryEmit(event)
        }
        val summary = summaryParts.joinToString("; ").ifEmpty { "Empty" }
        appendPacketLog(PacketDirection.INCOMING, uuid, data, summary, now, accelDelta = accelCount)
    }

    private fun appendPacketLog(
        direction: PacketDirection,
        uuid: String,
        bytes: ByteArray,
        summary: String,
        timestampMs: Long = System.currentTimeMillis(),
        accelDelta: Long = 0L,
    ) {
        val entry = RawPacketEntry(
            id = packetCounter.incrementAndGet(),
            timestampMs = timestampMs,
            direction = direction,
            characteristicUuid = uuid.substringBefore('-'),
            hex = RawPacketEntry.bytesToHex(bytes),
            summary = summary,
        )
        _state.update { current ->
            current.copy(
                packetsReceived = if (direction == PacketDirection.INCOMING) current.packetsReceived + 1 else current.packetsReceived,
                accelSamplesReceived = current.accelSamplesReceived + accelDelta,
                packetLog = (listOf(entry) + current.packetLog).take(MAX_PACKET_LOG),
            )
        }
    }

    private fun enqueueWrite(command: ByteArray) {
        val driver = activeDriver ?: return
        if (writeChar == null) return
        val framed = driver.frame(command)
        enqueueOp(GattOp.CommandWrite(framed))
    }

    private fun prependCommandWrites(commands: List<ByteArray>) {
        val driver = activeDriver ?: return
        val ops = commands.map { GattOp.CommandWrite(driver.frame(it)) }
        synchronized(opLock) {
            for (op in ops.asReversed()) opQueue.addFirst(op)
        }
    }

    private fun enqueueOp(op: GattOp) {
        synchronized(opLock) { opQueue.addLast(op) }
        pumpOps()
    }

    private fun retireOp(matches: (GattOp) -> Boolean = { true }): Boolean =
        synchronized(opLock) {
            val current = inFlightOp ?: return@synchronized false
            if (!matches(current)) return@synchronized false
            inFlightOp = null
            true
        }

    private fun completeOp(matches: (GattOp) -> Boolean = { true }) {
        if (retireOp(matches)) pumpOps()
    }

    private fun resetOpQueue() {
        synchronized(opLock) {
            inFlightOp = null
            opQueue.clear()
        }
    }

    private fun resetOpFailures() = synchronized(opLock) { consecutiveOpFailures = 0 }

    private fun noteOpFailureAndMaybeRecover(): Boolean {
        val wedged = synchronized(opLock) {
            consecutiveOpFailures++
            if (consecutiveOpFailures >= OP_FAILURE_RECONNECT_THRESHOLD) {
                consecutiveOpFailures = 0
                true
            } else {
                false
            }
        }
        if (wedged) recoverWedgedLink()
        return wedged
    }

    private fun recoverWedgedLink() {
        resetOpQueue()
        scope.launch {
            if (!userDisconnected) reconnectLast()
        }
    }

    private fun pumpOps() {
        while (true) {
            val gatt = bluetoothGatt ?: return
            val op: GattOp
            synchronized(opLock) {
                if (inFlightOp != null || opQueue.isEmpty()) return
                if (opQueue.first() is GattOp.CommandWrite && writeChar == null) return
                op = opQueue.removeFirst()
                inFlightOp = op
            }

            val issued: Boolean = when (op) {
                is GattOp.CommandWrite -> {
                    val target = writeChar
                    if (target == null) {
                        false
                    } else {
                        val writeType = if (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        } else {
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        }
                        if (op.attempts == 0) {
                            appendPacketLog(
                                PacketDirection.OUTGOING,
                                target.uuid.toString(),
                                op.data,
                                "TX cmd 0x%02x".format(op.data.firstOrNull()?.toInt()?.and(0xFF) ?: 0),
                            )
                        }
                        writeCharacteristicCompat(gatt, target, op.data, writeType)
                    }
                }
                is GattOp.DescriptorWrite -> writeDescriptorCompat(gatt, op.descriptor, op.value)
            }

            if (issued) {
                scope.launch {
                    delay(OP_TIMEOUT_MS)
                    val stillInFlight = synchronized(opLock) { inFlightOp === op }
                    if (stillInFlight) {
                        if (op is GattOp.CommandWrite) {
                            recoverWedgedLink()
                            return@launch
                        }
                        if (noteOpFailureAndMaybeRecover()) return@launch
                        completeOp { it === op }
                    }
                }
                return
            }

            var retrying = false
            val stillCurrent = synchronized(opLock) {
                if (inFlightOp !== op || bluetoothGatt !== gatt) {
                    false
                } else {
                    inFlightOp = null
                    if (op.attempts < MAX_OP_ATTEMPTS - 1) {
                        op.attempts++
                        opQueue.addFirst(op)
                        retrying = true
                    }
                    true
                }
            }
            if (!stillCurrent) return
            if (retrying) {
                scope.launch {
                    delay(OP_RETRY_DELAY_MS)
                    pumpOps()
                }
                return
            }
            if (op is GattOp.DescriptorWrite &&
                subscriptionGate?.isRequired(op.descriptor.characteristic.uuid.toString()) == true
            ) {
                failConnectAttempt("Could not enable required ring notification")
                return
            }
            if (noteOpFailureAndMaybeRecover()) return
        }
    }

    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        data: ByteArray,
        writeType: Int,
    ): Boolean = try {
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
    } catch (_: Exception) {
        false
    }

    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    } catch (_: Exception) {
        false
    }

    private suspend fun awaitOpsFlushed(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            while (synchronized(opLock) { inFlightOp != null || opQueue.isNotEmpty() }) {
                delay(40L)
            }
        }
    }

    private fun startKeepalive(driver: RingDriver) {
        keepaliveJob?.cancel()
        val interval = driver.keepaliveIntervalMs ?: return
        val cmd = driver.keepaliveCommand() ?: return
        keepaliveJob = scope.launch {
            while (isActive) {
                delay(interval)
                if (_state.value.connectionState == RingConnectionState.CONNECTED) {
                    enqueueWrite(cmd)
                }
            }
        }
    }

    private fun stopKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = null
    }

    private fun startPolling() {
        pollJob?.cancel()
        val cmd = activeDriver?.pollAccelSampleCommand() ?: return
        val interval = config.pollIntervalMs.coerceIn(20L, 2000L)
        pollJob = scope.launch {
            while (isActive) {
                delay(interval)
                if (_state.value.connectionState == RingConnectionState.CONNECTED &&
                    synchronized(opLock) { opQueue.size < 2 }
                ) {
                    enqueueWrite(cmd)
                }
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun failConnectAttempt(reason: String) {
        val gatt = bluetoothGatt
        bluetoothGatt = null
        writeChar = null
        notifyChars.clear()
        resetOpQueue()
        stopKeepalive()
        stopPolling()
        gatt?.let { scope.launch { teardownGatt(it) } }
        _state.update {
            it.copy(
                connectionState = RingConnectionState.FAILED,
                isStreaming = false,
                lastError = reason,
            )
        }
    }

    private fun handleDisconnect(gatt: BluetoothGatt, status: Int, scheduleReconnect: Boolean) {
        if (gatt !== bluetoothGatt) return
        bluetoothGatt = null
        writeChar = null
        notifyChars.clear()
        resetOpQueue()
        stopKeepalive()
        stopPolling()
        try {
            refreshDeviceCache(gatt)
            gatt.close()
        } catch (_: Exception) {
        }
        val shouldRetry = scheduleReconnect && !userDisconnected && lastTargetAddress != null &&
            reconnectAttempts < MAX_RECONNECT_ATTEMPTS && bluetoothAdapter?.isEnabled == true
        _state.update {
            it.copy(
                connectionState = if (shouldRetry) RingConnectionState.RECONNECTING else RingConnectionState.DISCONNECTED,
                isStreaming = false,
                lastError = if (status > 0 && !userDisconnected) "Disconnected (GATT $status)" else it.lastError,
            )
        }
        if (shouldRetry) {
            reconnectAttempts++
            val backoffMs = (1_500L * reconnectAttempts).coerceAtMost(10_000L)
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(backoffMs)
                if (!userDisconnected) reconnectLast()
            }
        }
    }

    private suspend fun teardownGatt(gatt: BluetoothGatt) {
        try {
            gatt.disconnect()
        } catch (_: Exception) {
        }
        delay(GATT_CLOSE_DELAY_MS)
        refreshDeviceCache(gatt)
        try {
            gatt.close()
        } catch (_: Exception) {
        }
    }

    private fun refreshDeviceCache(gatt: BluetoothGatt) {
        try {
            val method = gatt.javaClass.getMethod("refresh")
            method.invoke(gatt)
        } catch (_: Exception) {
        }
    }

    private fun matchFamily(name: String?, result: ScanResult): RingFamily? {
        val scanRecord = result.scanRecord
        val serviceUuids = scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        val mfgEntries = mutableListOf<Pair<Int, ByteArray>>()
        scanRecord?.manufacturerSpecificData?.let { data ->
            for (i in 0 until data.size()) {
                val value = data.valueAt(i) ?: continue
                mfgEntries.add(data.keyAt(i) to value)
            }
        }
        return AdvertisementMatcher.match(coordinators, name, serviceUuids, mfgEntries)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = result.scanRecord?.deviceName ?: device.name ?: return
            if (name.isBlank()) return
            discoveredPeripherals[device.address] = device
            val family = matchFamily(name, result)
            val serviceUuids = result.scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
            val entry = DiscoveredRing(
                address = device.address,
                name = name,
                rssi = result.rssi,
                family = family,
                serviceUuids = serviceUuids,
            )
            _state.update { current ->
                val list = current.discovered.toMutableList()
                val idx = list.indexOfFirst { it.address == entry.address }
                if (idx >= 0) list[idx] = entry else list.add(entry)
                list.sortWith(compareByDescending<DiscoveredRing> { it.isLikelyRing }.thenByDescending { it.rssi })
                current.copy(discovered = list)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _state.update {
                it.copy(
                    connectionState = RingConnectionState.FAILED,
                    lastError = "BLE scan failed (code $errorCode)",
                )
            }
        }
    }

    companion object {
        private const val TAG = "RingBleClient"
        private const val MAX_PACKET_LOG = 100
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val SERVICE_DISCOVERY_SETTLE_MS = 500L
        private const val SERVICE_DISCOVERY_RETRY_MS = 1_000L
        private const val MTU_DISCOVERY_FALLBACK_MS = 3_000L
        private const val GATT_CLOSE_DELAY_MS = 500L
        private const val OP_TIMEOUT_MS = 4_000L
        private const val MAX_OP_ATTEMPTS = 6
        private const val OP_RETRY_DELAY_MS = 200L
        private const val OP_FAILURE_RECONNECT_THRESHOLD = 3
        private const val MAX_RECONNECT_ATTEMPTS = 8
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
