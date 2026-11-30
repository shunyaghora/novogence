package com.novogence.bttoggle.bluetooth

enum class DeviceCategory {
    AUDIO,
    BLE,
    CLASSIC,
    OTHER
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

data class SavedDevice(
    val name: String,
    val address: String
)

data class PairedDeviceInfo(
    val name: String,
    val address: String,
    val category: DeviceCategory,
    val isConnected: Boolean
)
