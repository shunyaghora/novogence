package com.novogence.novoring.ble

/**
 * Shared binary decoding helpers for 3-axis accelerometer BLE notifications.
 */
object RawAccelCodec {

    internal fun signExtend12(raw12: Int): Int {
        val masked = raw12 and 0x0FFF
        return if ((masked and 0x0800) != 0) masked - 0x1000 else masked
    }

    internal fun readI16Le(bytes: ByteArray, offset: Int): Int {
        val lo = bytes[offset].toInt() and 0xFF
        val hi = bytes[offset + 1].toInt() and 0xFF
        return ((hi shl 8) or lo).toShort().toInt()
    }

    /**
     * Decode an [AccelSample] according to [format], [scaleRangeG], and [payloadOffset].
     * For Colmi `0xA1` packets, pass the full 16-byte frame (offset 0).
     */
    fun decode(
        data: ByteArray,
        format: AccelPacketFormat,
        scaleRangeG: Float,
        payloadOffset: Int,
        timestampMs: Long,
    ): AccelSample? {
        val safeRange = scaleRangeG.coerceIn(2f, 16f)
        return when (format) {
            AccelPacketFormat.COLMI_12BIT_YZX -> {
                val base = payloadOffset
                if (data.size < base + 8) return null
                // Nibble-interleaved 12-bit signed values in Y, Z, X order (STK8321 convention).
                val yRaw = signExtend12(((data[base + 2].toInt() and 0xFF) shl 4) or (data[base + 3].toInt() and 0x0F))
                val zRaw = signExtend12(((data[base + 4].toInt() and 0xFF) shl 4) or (data[base + 5].toInt() and 0x0F))
                val xRaw = signExtend12(((data[base + 6].toInt() and 0xFF) shl 4) or (data[base + 7].toInt() and 0x0F))
                val gPerCount = safeRange / 2048f
                AccelSample(
                    timestampMs = timestampMs,
                    xG = xRaw * gPerCount,
                    yG = yRaw * gPerCount,
                    zG = zRaw * gPerCount,
                )
            }

            AccelPacketFormat.COLMI_16BIT_LE_XYZ -> {
                val base = payloadOffset + 2
                if (data.size < base + 6) return null
                val gPerCount = safeRange / 32768f
                AccelSample(
                    timestampMs = timestampMs,
                    xG = readI16Le(data, base) * gPerCount,
                    yG = readI16Le(data, base + 2) * gPerCount,
                    zG = readI16Le(data, base + 4) * gPerCount,
                )
            }

            AccelPacketFormat.GENERIC_LE16_XYZ -> {
                if (data.size < payloadOffset + 6) return null
                val gPerCount = safeRange / 32768f
                AccelSample(
                    timestampMs = timestampMs,
                    xG = readI16Le(data, payloadOffset) * gPerCount,
                    yG = readI16Le(data, payloadOffset + 2) * gPerCount,
                    zG = readI16Le(data, payloadOffset + 4) * gPerCount,
                )
            }

            AccelPacketFormat.GENERIC_INT8_XYZ -> {
                if (data.size < payloadOffset + 3) return null
                val gPerCount = safeRange / 128f
                AccelSample(
                    timestampMs = timestampMs,
                    xG = data[payloadOffset].toInt() * gPerCount,
                    yG = data[payloadOffset + 1].toInt() * gPerCount,
                    zG = data[payloadOffset + 2].toInt() * gPerCount,
                )
            }
        }
    }
}

/**
 * Colmi / Yawell (QRing) Nordic-UART BLE UUIDs and 16-byte checksummed framing.
 * UUIDs and framing adapted from PulseLoopAndroid's ColmiProtocol.kt (CC BY 4.0).
 * Raw accelerometer streaming (`0xA1`) added for NovoRing.
 */
object ColmiUUIDs {
    const val SERVICE_V1 = "6e40fff0-b5a3-f393-e0a9-e50e24dcca9e"
    const val SERVICE_V2 = "de5bf728-d711-4e47-af26-65e3012a5dc7"
    const val WRITE = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    const val NOTIFY_V1 = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
    const val NOTIFY_V2 = "de5bf729-d711-4e47-af26-65e3012a5dc7"
}

object ColmiAccelCommands {
    const val RAW_SENSOR: UByte = 0xA1u
    const val SUB_DISABLE_RAW: UByte = 0x02u
    const val SUB_ACCEL_DATA: UByte = 0x03u
    const val SUB_ENABLE_RAW: UByte = 0x04u

    fun enableRawStream(): ByteArray = ColmiPacket.frame(byteArrayOf(RAW_SENSOR.toByte(), SUB_ENABLE_RAW.toByte()))
    fun disableRawStream(): ByteArray = ColmiPacket.frame(byteArrayOf(RAW_SENSOR.toByte(), SUB_DISABLE_RAW.toByte()))
    fun pollAccelSample(): ByteArray = ColmiPacket.frame(byteArrayOf(RAW_SENSOR.toByte(), SUB_ACCEL_DATA.toByte()))
}

/**
 * A 16-byte Colmi frame: 15 content bytes + trailing sum-modulo-256 checksum.
 * Adapted from PulseLoopAndroid's ColmiPacket (CC BY 4.0).
 */
data class ColmiPacket(val bytes: ByteArray) {
    companion object {
        const val FRAME_SIZE = 16

        fun frame(content: ByteArray): ByteArray {
            val buffer = ByteArray(FRAME_SIZE)
            val count = minOf(content.size, 15)
            content.copyInto(buffer, 0, 0, count)
            val checksum = (0 until 15).sumOf { buffer[it].toInt() and 0xFF } and 0xFF
            buffer[15] = checksum.toByte()
            return buffer
        }

        fun validating(data: ByteArray): ColmiPacket? {
            if (data.size != FRAME_SIZE) return null
            val checksum = (0 until 15).sumOf { data[it].toInt() and 0xFF } and 0xFF
            if (checksum != (data[15].toInt() and 0xFF)) return null
            return ColmiPacket(data)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColmiPacket) return false
        return bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = bytes.contentHashCode()
}

object ColmiAccelDecoder {
    fun decode(
        data: ByteArray,
        format: AccelPacketFormat,
        scaleRangeG: Float,
        payloadOffset: Int,
        timestampMs: Long,
    ): List<RingSignalEvent> {
        val packet = ColmiPacket.validating(data)
            ?: return listOf(
                RingSignalEvent.RawIgnored(
                    opcode = data.firstOrNull()?.toInt()?.and(0xFF) ?: 0,
                    note = "Invalid Colmi frame (len=${data.size})",
                )
            )
        val bytes = packet.bytes
        val opcode = bytes[0].toUByte()
        if (opcode != ColmiAccelCommands.RAW_SENSOR) {
            return listOf(RingSignalEvent.RawIgnored(opcode.toInt(), "Non-accel opcode 0x%02x".format(opcode.toInt())))
        }
        val subType = bytes[1].toUByte()
        if (subType != ColmiAccelCommands.SUB_ACCEL_DATA) {
            return listOf(
                RingSignalEvent.RawIgnored(
                    opcode.toInt(),
                    "0xA1 subtype 0x%02x (non-accel)".format(subType.toInt()),
                )
            )
        }
        val effectiveFormat = when (format) {
            AccelPacketFormat.COLMI_12BIT_YZX, AccelPacketFormat.COLMI_16BIT_LE_XYZ -> format
            // Allow generic format overrides to inspect raw offsets on experimental firmware.
            AccelPacketFormat.GENERIC_LE16_XYZ, AccelPacketFormat.GENERIC_INT8_XYZ -> format
        }
        val sample = RawAccelCodec.decode(
            data = bytes,
            format = effectiveFormat,
            scaleRangeG = scaleRangeG,
            payloadOffset = if (effectiveFormat == AccelPacketFormat.COLMI_12BIT_YZX ||
                effectiveFormat == AccelPacketFormat.COLMI_16BIT_LE_XYZ
            ) 0 else payloadOffset,
            timestampMs = timestampMs,
        ) ?: return listOf(RingSignalEvent.RawIgnored(opcode.toInt(), "Payload too short for ${effectiveFormat.displayName}"))

        return listOf(RingSignalEvent.Accel(sample))
    }
}

object ColmiAccelCoordinator : RingCoordinator {
    override val family = RingFamily.COLMI_QRING

    private val namePatterns = listOf(
        Regex("^R0[1-9]_.*", RegexOption.IGNORE_CASE),
        Regex("^R1[0-2]_.*", RegexOption.IGNORE_CASE),
        Regex("^R11C_.*", RegexOption.IGNORE_CASE),
        Regex("^COLMI\\b.*", RegexOption.IGNORE_CASE),
        Regex("^QRING.*", RegexOption.IGNORE_CASE),
        Regex("^H59.*", RegexOption.IGNORE_CASE),
    )

    override fun matches(name: String?, advertisement: AdvertisementInfo): Boolean {
        if (advertisement.serviceUUIDs.any {
                it.equals(ColmiUUIDs.SERVICE_V1, ignoreCase = true) ||
                    it.equals(ColmiUUIDs.SERVICE_V2, ignoreCase = true)
            }
        ) {
            return true
        }
        return !name.isNullOrBlank() && namePatterns.any { it.matches(name) }
    }

    override fun makeDriver(config: RingBleConfig): RingDriver = ColmiAccelDriver()
}

class ColmiAccelDriver : RingDriver {
    override val family = RingFamily.COLMI_QRING
    override val serviceUUIDs = listOf(ColmiUUIDs.SERVICE_V1, ColmiUUIDs.SERVICE_V2)
    override val writeUUID = ColmiUUIDs.WRITE
    override val notifyUUIDs = listOf(ColmiUUIDs.NOTIFY_V1)
    override val requiredSubscriptionsBeforeConnected = listOf(
        RequiredSubscription(ColmiUUIDs.NOTIFY_V1, SubscriptionMode.NOTIFICATION)
    )

    override fun frame(command: ByteArray): ByteArray =
        if (command.size == ColmiPacket.FRAME_SIZE && ColmiPacket.validating(command) != null) command
        else ColmiPacket.frame(command)

    override fun postConnectCommands(config: RingBleConfig): List<ByteArray> =
        if (config.autoStartStream) listOf(ColmiAccelCommands.enableRawStream()) else emptyList()

    override fun startAccelStreamCommand(): ByteArray = ColmiAccelCommands.enableRawStream()

    override fun pollAccelSampleCommand(): ByteArray = ColmiAccelCommands.pollAccelSample()

    override fun stopAccelStreamCommand(): ByteArray = ColmiAccelCommands.disableRawStream()

    override fun ingest(
        data: ByteArray,
        fromUuid: String,
        config: RingBleConfig,
        timestampMs: Long,
    ): List<RingSignalEvent> = ColmiAccelDecoder.decode(
        data = data,
        format = config.packetFormat,
        scaleRangeG = config.scaleRangeG,
        payloadOffset = config.payloadOffset,
        timestampMs = timestampMs,
    )
}
