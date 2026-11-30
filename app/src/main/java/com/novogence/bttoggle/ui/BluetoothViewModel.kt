package com.novogence.bttoggle.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novogence.bttoggle.bluetooth.BluetoothController
import com.novogence.bttoggle.bluetooth.ConnectionState
import com.novogence.bttoggle.bluetooth.PairedDeviceInfo
import com.novogence.bttoggle.bluetooth.SavedDevice
import com.novogence.bttoggle.data.DevicePreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BtToggleUiState(
    val isBluetoothSupported: Boolean = true,
    val isBluetoothEnabled: Boolean = false,
    val hasPermission: Boolean = false,
    val savedDevice: SavedDevice? = null,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val pairedDevices: List<PairedDeviceInfo> = emptyList(),
    val statusMessage: String? = null,
    val needsSystemBluetoothSettings: Boolean = false
)

sealed interface BtToggleEvent {
    data object RequestBluetoothPermission : BtToggleEvent
    data object RequestEnableBluetooth : BtToggleEvent
}

private enum class PendingAction {
    NONE,
    CONNECT_SAVED_DEVICE,
    LOAD_PAIRED_DEVICES
}

class BluetoothViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = DevicePreferences(application)
    private val controller = BluetoothController(application)

    private val _hasPermission = MutableStateFlow(controller.hasBluetoothConnectPermission())
    private val _events = MutableSharedFlow<BtToggleEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<BtToggleEvent> = _events.asSharedFlow()

    private var pendingAction: PendingAction = PendingAction.NONE
    private var currentSavedDevice: SavedDevice? = null

    val uiState: StateFlow<BtToggleUiState> = combine(
        controller.isBluetoothSupported,
        controller.isBluetoothEnabled,
        _hasPermission,
        preferences.savedDeviceFlow,
        controller.connectionState,
        controller.pairedDevices,
        controller.statusMessage,
        controller.needsSystemBluetoothSettings
    ) { values ->
        val isSupported = values[0] as Boolean
        val isEnabled = values[1] as Boolean
        val hasPerm = values[2] as Boolean
        val saved = values[3] as SavedDevice?
        val connState = values[4] as ConnectionState
        @Suppress("UNCHECKED_CAST")
        val paired = values[5] as List<PairedDeviceInfo>
        val message = values[6] as String?
        val needsSettings = values[7] as Boolean

        BtToggleUiState(
            isBluetoothSupported = isSupported,
            isBluetoothEnabled = isEnabled,
            hasPermission = hasPerm,
            savedDevice = saved,
            connectionState = connState,
            pairedDevices = paired,
            statusMessage = message,
            needsSystemBluetoothSettings = needsSettings
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BtToggleUiState(
            isBluetoothSupported = controller.isBluetoothSupported.value,
            isBluetoothEnabled = controller.isBluetoothEnabled.value,
            hasPermission = _hasPermission.value
        )
    )

    init {
        viewModelScope.launch {
            preferences.savedDeviceFlow.collect { saved ->
                currentSavedDevice = saved
                controller.setTargetDevice(saved?.address)
            }
        }
        if (_hasPermission.value) {
            controller.bindAudioProfileProxies()
            controller.refreshPairedDevices()
        }
    }

    fun onToggleClicked() {
        controller.clearStatusMessage()
        val device = currentSavedDevice ?: return

        if (!_hasPermission.value) {
            pendingAction = PendingAction.CONNECT_SAVED_DEVICE
            _events.tryEmit(BtToggleEvent.RequestBluetoothPermission)
            return
        }

        when (controller.connectionState.value) {
            ConnectionState.CONNECTED -> {
                controller.disconnect(device.address)
            }

            ConnectionState.CONNECTING -> {
                controller.disconnect(device.address)
            }

            ConnectionState.DISCONNECTED -> {
                if (!controller.isBluetoothEnabled.value) {
                    pendingAction = PendingAction.CONNECT_SAVED_DEVICE
                    _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
                } else {
                    controller.connect(device.address)
                }
            }
        }
    }

    fun onOpenDeviceSelection() {
        controller.clearStatusMessage()
        if (!_hasPermission.value) {
            pendingAction = PendingAction.LOAD_PAIRED_DEVICES
            _events.tryEmit(BtToggleEvent.RequestBluetoothPermission)
            return
        }
        if (!controller.isBluetoothEnabled.value) {
            pendingAction = PendingAction.LOAD_PAIRED_DEVICES
            _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
            return
        }
        controller.bindAudioProfileProxies()
        controller.refreshPairedDevices()
    }

    fun refreshPairedDevices() {
        if (!_hasPermission.value) {
            pendingAction = PendingAction.LOAD_PAIRED_DEVICES
            _events.tryEmit(BtToggleEvent.RequestBluetoothPermission)
            return
        }
        if (!controller.isBluetoothEnabled.value) {
            pendingAction = PendingAction.LOAD_PAIRED_DEVICES
            _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
            return
        }
        controller.refreshPairedDevices()
    }

    fun requestEnableBluetooth() {
        _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
    }

    fun requestBluetoothPermission() {
        _events.tryEmit(BtToggleEvent.RequestBluetoothPermission)
    }

    fun selectDevice(device: PairedDeviceInfo) {
        viewModelScope.launch {
            val previous = currentSavedDevice
            if (previous != null &&
                !previous.address.equals(device.address, ignoreCase = true) &&
                controller.connectionState.value != ConnectionState.DISCONNECTED
            ) {
                controller.disconnect(previous.address)
            }
            preferences.saveDevice(device.name, device.address)
            controller.setTargetDevice(device.address)
        }
    }

    fun onPermissionResult(granted: Boolean) {
        _hasPermission.value = granted
        if (!granted) {
            pendingAction = PendingAction.NONE
            return
        }
        controller.bindAudioProfileProxies()
        controller.refreshPairedDevices()
        controller.syncTargetConnectionState()

        val action = pendingAction
        pendingAction = PendingAction.NONE
        when (action) {
            PendingAction.CONNECT_SAVED_DEVICE -> {
                val device = currentSavedDevice ?: return
                if (!controller.isBluetoothEnabled.value) {
                    pendingAction = PendingAction.CONNECT_SAVED_DEVICE
                    _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
                } else {
                    controller.connect(device.address)
                }
            }

            PendingAction.LOAD_PAIRED_DEVICES -> {
                if (!controller.isBluetoothEnabled.value) {
                    pendingAction = PendingAction.LOAD_PAIRED_DEVICES
                    _events.tryEmit(BtToggleEvent.RequestEnableBluetooth)
                } else {
                    controller.refreshPairedDevices()
                }
            }

            PendingAction.NONE -> Unit
        }
    }

    fun onBluetoothEnableResult(enabled: Boolean) {
        if (!enabled) {
            pendingAction = PendingAction.NONE
            return
        }
        val action = pendingAction
        pendingAction = PendingAction.NONE

        viewModelScope.launch {
            // Give the Bluetooth adapter & audio profile proxies a moment to initialize after turning on
            delay(600)
            controller.bindAudioProfileProxies()
            controller.refreshPairedDevices()
            controller.syncTargetConnectionState()

            if (action == PendingAction.CONNECT_SAVED_DEVICE) {
                currentSavedDevice?.let { device ->
                    controller.connect(device.address)
                }
            }
        }
    }

    fun onResume() {
        val granted = controller.hasBluetoothConnectPermission()
        _hasPermission.value = granted
        if (granted) {
            controller.bindAudioProfileProxies()
            controller.refreshPairedDevices()
            controller.syncTargetConnectionState()
        }
    }

    override fun onCleared() {
        super.onCleared()
        controller.release()
    }
}
