package com.novogence.novoring.ble

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * BLE connection lifecycle states for [RingBleClient].
 * Adapted from PulseLoopAndroid (CC BY 4.0).
 */
enum class RingConnectionState {
    IDLE,
    SCANNING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTED,
    FAILED,
}

/**
 * Ring protocol families supported by NovoRing for raw accelerometer / gesture streaming.
 */
@Serializable
enum class RingFamily(val displayName: String, val summary: String) {
    COLMI_QRING(
        displayName = "Colmi / Yawell (QRing)",
        summary = "Nordic UART 6e40fff0 · 16-byte checksummed 0xA1 accelerometer stream",
    ),
    JRING_56FF(
        displayName = "Jring (56ff / SMART_RING)",
        summary = "Service 000056ff · 20-byte frames · 0x07 camera/shutter event & raw stream",
    ),
    GENERIC_BLE(
        displayName = "Generic BLE Accelerometer",
        summary = "Custom service/notify UUID · raw 3-axis X/Y/Z payloads",
    ),
}

/**
 * Wire encoding used to extract 3-axis acceleration (in g) from incoming BLE notifications.
 */
@Serializable
enum class AccelPacketFormat(
    val displayName: String,
    val description: String,
) {
    /**
     * Standard Colmi R02/R06/R10 STK8321 format on `0xA1 0x03`:
     * 12-bit signed two's-complement values nibble-interleaved in Y, Z, X order:
     *   Y = ((b[2] << 4) | (b[3] & 0x0F))
     *   Z = ((b[4] << 4) | (b[5] & 0x0F))
     *   X = ((b[6] << 4) | (b[7] & 0x0F))
     */
    COLMI_12BIT_YZX(
        displayName = "Colmi 0xA1 (12-bit Y/Z/X)",
        description = "Stock STK8321 & FasterRawValuesMOD nibble-packed format (±4g default)",
    ),

    /**
     * Variant Colmi / custom firmware format on `0xA1 0x03`:
     * Signed 16-bit little-endian X, Y, Z at byte offsets 2..7.
     */
    COLMI_16BIT_LE_XYZ(
        displayName = "Colmi 0xA1 (16-bit LE X/Y/Z)",
        description = "16-bit little-endian signed axes at bytes 2..7",
    ),

    /**
     * Raw 6-byte signed 16-bit little-endian X, Y, Z starting at byte 0 (or configurable offset).
     */
    GENERIC_LE16_XYZ(
        displayName = "Raw LE16 (X/Y/Z)",
        description = "6+ bytes: signed int16 little-endian X, Y, Z",
    ),

    /**
     * Compact 3-byte signed 8-bit X, Y, Z starting at byte 0 (or configurable offset).
     */
    GENERIC_INT8_XYZ(
        displayName = "Raw INT8 (X/Y/Z)",
        description = "3+ bytes: signed int8 X, Y, Z",
    ),
}

/**
 * A single 3-axis accelerometer sample normalized to Earth gravity units (`g`, where 1g ≈ 9.81 m/s²).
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

enum class SignalSource(val label: String) {
    BLE_RING("BLE Ring"),
    PHONE_SIMULATOR("Phone IMU"),
    MANUAL_TEST("Manual"),
}

/**
 * Discrete non-accelerometer events emitted by a ring (for example, Jring 56ff camera/shutter press).
 */
sealed class RingSignalEvent {
    data class Accel(val sample: AccelSample) : RingSignalEvent()
    data class ShutterTrigger(val timestampMs: Long, val payloadByte: Int) : RingSignalEvent()
    data class RawIgnored(val opcode: Int, val note: String) : RingSignalEvent()
}

data class DiscoveredRing(
    val address: String,
    val name: String,
    val rssi: Int,
    val family: RingFamily?,
    val serviceUuids: List<String> = emptyList(),
) {
    val isLikelyRing: Boolean get() = family != null
}

enum class PacketDirection { INCOMING, OUTGOING }

data class RawPacketEntry(
    val id: Long,
    val timestampMs: Long,
    val direction: PacketDirection,
    val characteristicUuid: String,
    val hex: String,
    val summary: String,
) {
    companion object {
        fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
    }
}

@Serializable
data class RingBleConfig(
    val packetFormat: AccelPacketFormat = AccelPacketFormat.COLMI_12BIT_YZX,
    val scaleRangeG: Float = 4.0f,
    val payloadOffset: Int = 0,
    val enablePollFallback: Boolean = false,
    val pollIntervalMs: Long = 100L,
    val autoStartStream: Boolean = true,
    val enableJringCameraMode: Boolean = false,
    val customServiceUuid: String = "6e400001-b5a3-f393-e0a9-e50e24dcca9e",
    val customNotifyUuid: String = "6e400003-b5a3-f393-e0a9-e50e24dcca9e",
    val customWriteUuid: String = "6e400002-b5a3-f393-e0a9-e50e24dcca9e",
    val lastDeviceAddress: String? = null,
    val lastDeviceName: String? = null,
    val lastDeviceFamily: RingFamily? = null,
)
