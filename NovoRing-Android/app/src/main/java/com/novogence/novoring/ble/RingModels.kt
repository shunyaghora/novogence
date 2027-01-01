package com.novogence.novoring.ble

import kotlin.math.sqrt

enum class RingConnectionState {
    IDLE,
    SCANNING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTED,
    FAILED,
}

enum class SignalSource(val label: String) {
    BLE_RING("Ring"),
    PHONE_IMU("Phone Sensor"),
}

/**
 * A single 3-axis accelerometer sample in Earth gravity units (g, where 1g ≈ 9.81 m/s²).
 */
data class AccelSample(
    val timestampMs: Long,
    val xG: Float,
    val yG: Float,
    val zG: Float,
    val source: SignalSource = SignalSource.BLE_RING,
) {
    val magnitudeG: Float get() = sqrt(xG * xG + yG * yG + zG * zG)
}

data class DiscoveredRing(
    val address: String,
    val name: String,
    val rssi: Int,
    val isLikelyRing: Boolean,
    val statusNote: String? = null,
)

enum class PacketDirection { INCOMING, OUTGOING }

data class RawPacketEntry(
    val id: Long,
    val timestampMs: Long,
    val direction: PacketDirection,
    val hex: String,
    val summary: String,
) {
    companion object {
        fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
    }
}
