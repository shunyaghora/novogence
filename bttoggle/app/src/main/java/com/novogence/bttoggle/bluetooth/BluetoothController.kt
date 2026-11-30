package com.novogence.bttoggle.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

class BluetoothController(private val context: Context) {

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private val A2DP_SINK_UUID: UUID = UUID.fromString("0000110B-0000-1000-8000-00805F9B34FB")
        private val HFP_UUID: UUID = UUID.fromString("0000111E-0000-1000-8000-00805F9B34FB")
        private const val AUDIO_CONNECT_TIMEOUT_MS = 12_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var a2dpProxy: BluetoothA2dp? = null
    private var headsetProxy: BluetoothHeadset? = null
    private var activeSocket: BluetoothSocket? = null
    private var activeGatt: BluetoothGatt? = null
    private var activeConnectedAddress: String? = null
    private var targetAddress: String? = null
    private var connectTimeoutJob: Job? = null
    private var disconnectJob: Job? = null
    @Volatile
    private var isDisconnecting: Boolean = false

    private val _isBluetoothSupported = MutableStateFlow(bluetoothAdapter != null)
    val isBluetoothSupported: StateFlow<Boolean> = _isBluetoothSupported.asStateFlow()

    private val _isBluetoothEnabled = MutableStateFlow(bluetoothAdapter?.isEnabled == true)
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<PairedDeviceInfo>>(emptyList())
    val pairedDevices: StateFlow<List<PairedDeviceInfo>> = _pairedDevices.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _needsSystemBluetoothSettings = MutableStateFlow(false)
    val needsSystemBluetoothSettings: StateFlow<Boolean> =
        _needsSystemBluetoothSettings.asStateFlow()

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy as? BluetoothA2dp
                BluetoothProfile.HEADSET -> headsetProxy = proxy as? BluetoothHeadset
            }
            syncTargetConnectionState()
            refreshPairedDevices()
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = null
                BluetoothProfile.HEADSET -> headsetProxy = null
            }
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )
                    when (state) {
                        BluetoothAdapter.STATE_ON -> {
                            _isBluetoothEnabled.value = true
                            bindAudioProfileProxies()
                            refreshPairedDevices()
                            syncTargetConnectionState()
                        }

                        BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                            _isBluetoothEnabled.value = false
                            isDisconnecting = false
                            cancelTimeout()
                            disconnectJob?.cancel()
                            closeDirectConnections()
                            _connectionState.value = ConnectionState.DISCONNECTED
                            _pairedDevices.value = emptyList()
                        }
                    }
                }

                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = extractBluetoothDevice(intent)
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    if (device != null && device.address.equals(targetAddress, ignoreCase = true)) {
                        when (state) {
                            BluetoothProfile.STATE_CONNECTED -> {
                                if (!isDisconnecting) {
                                    cancelTimeout()
                                    _connectionState.value = ConnectionState.CONNECTED
                                    _statusMessage.value = null
                                    _needsSystemBluetoothSettings.value = false
                                }
                            }

                            BluetoothProfile.STATE_CONNECTING -> {
                                if (!isDisconnecting) {
                                    _connectionState.value = ConnectionState.CONNECTING
                                }
                            }

                            BluetoothProfile.STATE_DISCONNECTED -> {
                                cancelTimeout()
                                if (isDisconnecting) {
                                    _connectionState.value = ConnectionState.DISCONNECTED
                                } else {
                                    syncTargetConnectionState()
                                }
                            }
                        }
                    }
                    refreshPairedDevices()
                }

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = extractBluetoothDevice(intent)
                    if (device != null &&
                        device.address.equals(targetAddress, ignoreCase = true) &&
                        !isDisconnecting
                    ) {
                        cancelTimeout()
                        _connectionState.value = ConnectionState.CONNECTED
                        _statusMessage.value = null
                        _needsSystemBluetoothSettings.value = false
                    }
                    refreshPairedDevices()
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = extractBluetoothDevice(intent)
                    if (device != null && device.address.equals(targetAddress, ignoreCase = true)) {
                        isDisconnecting = false
                        disconnectJob?.cancel()
                        cancelTimeout()
                        closeDirectConnections()
                        _connectionState.value = ConnectionState.DISCONNECTED
                    }
                    refreshPairedDevices()
                }
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(
            context,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        bindAudioProfileProxies()
    }

    fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
        _needsSystemBluetoothSettings.value = false
    }

    fun setTargetDevice(address: String?) {
        val previous = targetAddress
        targetAddress = address
        if (previous != null && !previous.equals(address, ignoreCase = true)) {
            closeDirectConnections()
        }
        syncTargetConnectionState()
    }

    fun bindAudioProfileProxies() {
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled || !hasBluetoothConnectPermission()) return
        try {
            if (a2dpProxy == null) {
                adapter.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
            }
            if (headsetProxy == null) {
                adapter.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)
            }
        } catch (_: SecurityException) {
            // Permission will be requested from UI
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshPairedDevices() {
        val adapter = bluetoothAdapter
        if (adapter == null) {
            _pairedDevices.value = emptyList()
            return
        }
        _isBluetoothEnabled.value = adapter.isEnabled
        if (!adapter.isEnabled || !hasBluetoothConnectPermission()) {
            _pairedDevices.value = emptyList()
            return
        }

        val bonded = try {
            adapter.bondedDevices.orEmpty()
        } catch (_: SecurityException) {
            emptySet()
        }

        val devices = bonded.map { device ->
            val name = device.name?.takeIf { it.isNotBlank() } ?: device.address
            PairedDeviceInfo(
                name = name,
                address = device.address,
                category = classifyDevice(device),
                isConnected = isDeviceConnected(device)
            )
        }.sortedWith(
            compareByDescending<PairedDeviceInfo> { it.isConnected }
                .thenBy { it.name.lowercase() }
        )

        _pairedDevices.value = devices
    }

    @SuppressLint("MissingPermission")
    fun syncTargetConnectionState() {
        if (isDisconnecting) return
        val address = targetAddress
        val adapter = bluetoothAdapter
        if (address.isNullOrBlank() || adapter == null || !adapter.isEnabled || !hasBluetoothConnectPermission()) {
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            null
        }

        if (device != null && isDeviceConnected(device)) {
            _connectionState.value = ConnectionState.CONNECTED
        } else if (_connectionState.value != ConnectionState.CONNECTING) {
            _connectionState.value = ConnectionState.DISCONNECTED
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        isDisconnecting = false
        disconnectJob?.cancel()
        val adapter = bluetoothAdapter ?: run {
            _statusMessage.value = "Bluetooth is not supported on this device."
            return
        }
        if (!hasBluetoothConnectPermission()) {
            _statusMessage.value = "Bluetooth permission is required to connect."
            return
        }
        if (!adapter.isEnabled) {
            _statusMessage.value = "Please turn on Bluetooth to connect."
            return
        }

        targetAddress = address
        _statusMessage.value = null
        _needsSystemBluetoothSettings.value = false

        val device = try {
            adapter.bondedDevices?.firstOrNull {
                it.address.equals(address, ignoreCase = true)
            } ?: adapter.getRemoteDevice(address)
        } catch (_: Exception) {
            _statusMessage.value = "Invalid Bluetooth device address."
            _connectionState.value = ConnectionState.DISCONNECTED
            return
        }

        if (isDeviceConnected(device)) {
            _connectionState.value = ConnectionState.CONNECTED
            return
        }

        _connectionState.value = ConnectionState.CONNECTING
        val category = classifyDevice(device)
        val deviceName = device.name?.takeIf { it.isNotBlank() } ?: address

        when (category) {
            DeviceCategory.AUDIO -> connectAudioDevice(device, deviceName)
            DeviceCategory.BLE -> connectBleDevice(device, deviceName)
            DeviceCategory.CLASSIC, DeviceCategory.OTHER -> connectClassicRfcomm(device, deviceName)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(address: String) {
        cancelTimeout()
        disconnectJob?.cancel()
        isDisconnecting = true
        _statusMessage.value = null
        _needsSystemBluetoothSettings.value = false
        _connectionState.value = ConnectionState.DISCONNECTED

        val adapter = bluetoothAdapter
        if (adapter == null || !hasBluetoothConnectPermission()) {
            closeDirectConnections()
            isDisconnecting = false
            return
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        }

        closeDirectConnections()

        if (device == null) {
            isDisconnecting = false
            refreshPairedDevices()
            return
        }

        val shouldDisconnectAudio = classifyDevice(device) == DeviceCategory.AUDIO ||
            isProfileConnected(a2dpProxy, device) ||
            isProfileConnected(headsetProxy, device)

        if (!shouldDisconnectAudio) {
            isDisconnecting = false
            refreshPairedDevices()
            return
        }

        disconnectJob = scope.launch {
            val a2dpAttempted = invokeProfileMethod(a2dpProxy, "disconnect", device)
            val headsetAttempted = invokeProfileMethod(headsetProxy, "disconnect", device)

            if (!a2dpAttempted && !headsetAttempted) {
                isDisconnecting = false
                _needsSystemBluetoothSettings.value = true
                _statusMessage.value =
                    "This Android version restricts programmatic audio disconnection. Use Bluetooth Settings to disconnect."
                syncTargetConnectionState()
                return@launch
            }

            // Retry once if a secondary profile (A2DP vs Headset) remained connected during simultaneous teardown
            delay(450)
            if (isProfileConnected(a2dpProxy, device)) {
                invokeProfileMethod(a2dpProxy, "disconnect", device)
            }
            if (isProfileConnected(headsetProxy, device)) {
                invokeProfileMethod(headsetProxy, "disconnect", device)
            }

            // Allow ACL teardown to settle before re-enabling passive state sync
            delay(2_000)
            isDisconnecting = false
            syncTargetConnectionState()
            refreshPairedDevices()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectAudioDevice(device: BluetoothDevice, deviceName: String) {
        bindAudioProfileProxies()
        scope.launch {
            // Brief wait if proxies were just requested
            if (a2dpProxy == null && headsetProxy == null) {
                delay(500)
            }

            val a2dpRequested = invokeProfileMethod(a2dpProxy, "connect", device)
            val headsetRequested = invokeProfileMethod(headsetProxy, "connect", device)

            if (!a2dpRequested && !headsetRequested) {
                // Fallback: try RFCOMM if the speaker exposes a serial/service UUID
                val rfcommConnected = tryRfcommConnect(device)
                if (!rfcommConnected) {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _needsSystemBluetoothSettings.value = true
                    _statusMessage.value =
                        "Could not trigger audio connection to $deviceName directly on this Android version. You can connect via Bluetooth Settings."
                }
                return@launch
            }

            startAudioConnectTimeout(deviceName)
        }
    }

    private fun startAudioConnectTimeout(deviceName: String) {
        cancelTimeout()
        connectTimeoutJob = scope.launch {
            delay(AUDIO_CONNECT_TIMEOUT_MS)
            if (_connectionState.value == ConnectionState.CONNECTING) {
                _connectionState.value = ConnectionState.DISCONNECTED
                _statusMessage.value =
                    "Could not connect to $deviceName. Make sure it is powered on and in range."
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectBleDevice(device: BluetoothDevice, deviceName: String) {
        closeDirectConnections()
        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        activeConnectedAddress = device.address
                        _connectionState.value = ConnectionState.CONNECTED
                        _statusMessage.value = null
                        refreshPairedDevices()
                    }

                    BluetoothProfile.STATE_DISCONNECTED -> {
                        if (activeGatt == gatt) {
                            gatt.close()
                            activeGatt = null
                            activeConnectedAddress = null
                        }
                        if (_connectionState.value == ConnectionState.CONNECTING) {
                            _statusMessage.value =
                                "Failed to connect to $deviceName. Make sure it is powered on and nearby."
                        }
                        _connectionState.value = ConnectionState.DISCONNECTED
                        refreshPairedDevices()
                    }
                }
            }
        }

        try {
            activeGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, gattCallback)
            }
        } catch (e: Exception) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _statusMessage.value = "BLE connection failed: ${e.localizedMessage ?: "Unknown error"}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectClassicRfcomm(device: BluetoothDevice, deviceName: String) {
        scope.launch {
            val connected = tryRfcommConnect(device)
            if (!connected) {
                _connectionState.value = ConnectionState.DISCONNECTED
                _statusMessage.value =
                    "Could not connect to $deviceName. Ensure the device is powered on and in range."
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryRfcommConnect(device: BluetoothDevice): Boolean {
        closeDirectConnections()
        val candidateUuids = buildList {
            add(SPP_UUID)
            device.uuids?.forEach { parcelUuid ->
                if (parcelUuid.uuid != SPP_UUID) {
                    add(parcelUuid.uuid)
                }
            }
        }

        for (uuid in candidateUuids) {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createRfcommSocketToServiceRecord(uuid)
                bluetoothAdapter?.cancelDiscovery()
                socket.connect()
                activeSocket = socket
                activeConnectedAddress = device.address
                _connectionState.value = ConnectionState.CONNECTED
                _statusMessage.value = null
                refreshPairedDevices()
                return true
            } catch (_: IOException) {
                try {
                    socket?.close()
                } catch (_: IOException) {
                }
            } catch (_: SecurityException) {
                return false
            }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun isDeviceConnected(device: BluetoothDevice): Boolean {
        if (activeSocket?.isConnected == true &&
            activeConnectedAddress.equals(device.address, ignoreCase = true)
        ) {
            return true
        }
        if (activeGatt != null &&
            activeConnectedAddress.equals(device.address, ignoreCase = true) &&
            bluetoothManager?.getConnectionState(device, BluetoothProfile.GATT) ==
            BluetoothProfile.STATE_CONNECTED
        ) {
            return true
        }

        val a2dpConnected = isProfileConnected(a2dpProxy, device)
        if (a2dpConnected) return true

        val headsetConnected = isProfileConnected(headsetProxy, device)
        if (headsetConnected) return true

        // For audio devices, trust the bound audio profile states instead of lingering ACL links
        if (classifyDevice(device) == DeviceCategory.AUDIO &&
            (a2dpProxy != null || headsetProxy != null)
        ) {
            return false
        }

        return isAclConnectedViaReflection(device)
    }

    @SuppressLint("MissingPermission")
    private fun isProfileConnected(proxy: BluetoothProfile?, device: BluetoothDevice): Boolean {
        return try {
            proxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } catch (_: Exception) {
            false
        }
    }

    private fun isAclConnectedViaReflection(device: BluetoothDevice): Boolean {
        return try {
            val method = device.javaClass.getMethod("isConnected")
            (method.invoke(device) as? Boolean) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun invokeProfileMethod(
        proxy: BluetoothProfile?,
        methodName: String,
        device: BluetoothDevice
    ): Boolean {
        if (proxy == null) return false
        return try {
            val method = proxy.javaClass.getMethod(methodName, BluetoothDevice::class.java)
            val result = method.invoke(proxy, device)
            (result as? Boolean) ?: true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun classifyDevice(device: BluetoothDevice): DeviceCategory {
        val majorClass = device.bluetoothClass?.majorDeviceClass
        if (majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO) {
            return DeviceCategory.AUDIO
        }
        val uuids = device.uuids?.map { it.uuid }.orEmpty()
        if (A2DP_SINK_UUID in uuids || HFP_UUID in uuids) {
            return DeviceCategory.AUDIO
        }
        return when (device.type) {
            BluetoothDevice.DEVICE_TYPE_LE -> DeviceCategory.BLE
            BluetoothDevice.DEVICE_TYPE_CLASSIC, BluetoothDevice.DEVICE_TYPE_DUAL -> DeviceCategory.CLASSIC
            else -> DeviceCategory.OTHER
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeDirectConnections() {
        try {
            activeSocket?.close()
        } catch (_: IOException) {
        }
        activeSocket = null

        try {
            activeGatt?.disconnect()
            activeGatt?.close()
        } catch (_: Exception) {
        }
        activeGatt = null
        activeConnectedAddress = null
    }

    private fun cancelTimeout() {
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    fun release() {
        cancelTimeout()
        closeDirectConnections()
        try {
            context.unregisterReceiver(bluetoothReceiver)
        } catch (_: IllegalArgumentException) {
        }
        a2dpProxy?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        headsetProxy?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        a2dpProxy = null
        headsetProxy = null
        scope.cancel()
    }
}
