package com.novogence.novoring.ble

/**
 * Colmi / QRing BLE UUIDs, 16-byte checksummed framing, and 12-bit STK8321 accelerometer decoding.
 */
object ColmiUUIDs {
    const val SERVICE_V1 = "6e40fff0-b5a3-f393-e0a9-e50e24dcca9e"
    const val SERVICE_V2 = "de5bf728-d711-4e47-af26-65e3012a5dc7"
    const val SERVICE_NUS = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"

    const val WRITE_V1 = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    const val WRITE_V2 = "de5bf72a-d711-4e47-af26-65e3012a5dc7"

    const val NOTIFY_V1 = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
    const val NOTIFY_V2 = "de5bf729-d711-4e47-af26-65e3012a5dc7"

    val servicePriorityOrder = listOf(SERVICE_V1, SERVICE_NUS, SERVICE_V2)
    val supportedServices = setOf(SERVICE_V1, SERVICE_V2, SERVICE_NUS)
    val preferredWrites = setOf(WRITE_V1, WRITE_V2)
    val preferredNotifies = setOf(NOTIFY_V1, NOTIFY_V2)
}

object ColmiAccelCommands {
    const val RAW_SENSOR: Int = 0xA1
    const val SUB_DISABLE_RAW: Int = 0x02
    const val SUB_ACCEL_DATA: Int = 0x03
    const val SUB_ENABLE_RAW: Int = 0x04

    /** Colmi MIDI / colmi-ring-webapp enable raw data command (A1 04 04). */
    fun enableRawStreamFull(): ByteArray = ColmiPacket.frame(
        byteArrayOf(RAW_SENSOR.toByte(), SUB_ENABLE_RAW.toByte(), SUB_ENABLE_RAW.toByte())
    )

    /** Standard Colmi R02/R06 enable raw data command (A1 04 00). */
    fun enableRawStream(): ByteArray = ColmiPacket.frame(
        byteArrayOf(RAW_SENSOR.toByte(), SUB_ENABLE_RAW.toByte())
    )

    /** Disable raw data streaming (A1 02). */
    fun disableRawStream(): ByteArray = ColmiPacket.frame(
        byteArrayOf(RAW_SENSOR.toByte(), SUB_DISABLE_RAW.toByte())
    )

    /** Single-sample accelerometer poll (A1 03) for firmwares that do not push continuously. */
    fun pollAccelSample(): ByteArray = ColmiPacket.frame(
        byteArrayOf(RAW_SENSOR.toByte(), SUB_ACCEL_DATA.toByte())
    )
}

object ColmiPacket {
    const val FRAME_SIZE = 16

    fun frame(content: ByteArray): ByteArray {
        val buffer = ByteArray(FRAME_SIZE)
        val count = minOf(content.size, 15)
        content.copyInto(buffer, 0, 0, count)
        val checksum = (0 until 15).sumOf { buffer[it].toInt() and 0xFF } and 0xFF
        buffer[15] = checksum.toByte()
        return buffer
    }

    fun validate(data: ByteArray): ByteArray? {
        if (data.size < FRAME_SIZE) return null
        val slice = if (data.size == FRAME_SIZE) data else data.copyOf(FRAME_SIZE)
        val checksum = (0 until 15).sumOf { slice[it].toInt() and 0xFF } and 0xFF
        return if (checksum == (slice[15].toInt() and 0xFF)) slice else null
    }
}

object ColmiAccelDecoder {
    private val ringNamePatterns = listOf(
        Regex("^R\\d{2}[\\s_-].*", RegexOption.IGNORE_CASE),
        Regex("^R11C[\\s_-].*", RegexOption.IGNORE_CASE),
        Regex("^COLMI\\b.*", RegexOption.IGNORE_CASE),
        Regex("^QRING.*", RegexOption.IGNORE_CASE),
        Regex("^H59.*", RegexOption.IGNORE_CASE),
        Regex("^SMART_RING.*", RegexOption.IGNORE_CASE),
    )

    fun isLikelyRing(name: String?, advertisedServices: List<String>): Boolean {
        if (advertisedServices.any { svc ->
                svc.equals(YcbtUUIDs.SERVICE, ignoreCase = true) ||
                    ColmiUUIDs.supportedServices.any { it.equals(svc, ignoreCase = true) }
            }
        ) {
            return true
        }
        return !name.isNullOrBlank() && ringNamePatterns.any { it.matches(name) }
    }

    internal fun signExtend12(raw12: Int): Int {
        val masked = raw12 and 0x0FFF
        return if ((masked and 0x0800) != 0) masked - 0x1000 else masked
    }

    /**
     * Decodes a 16-byte Colmi `0xA1 0x03` 12-bit Y/Z/X accelerometer frame (±4g full scale).
     * Returns null for non-accelerometer packets (e.g. PPG, SpO2, battery, invalid frames).
     */
    fun decodeAccel(data: ByteArray, timestampMs: Long = System.currentTimeMillis()): AccelSample? {
        val frame = ColmiPacket.validate(data) ?: return null
        if ((frame[0].toInt() and 0xFF) != ColmiAccelCommands.RAW_SENSOR) return null
        if ((frame[1].toInt() and 0xFF) != ColmiAccelCommands.SUB_ACCEL_DATA) return null

        val yRaw = signExtend12(((frame[2].toInt() and 0xFF) shl 4) or (frame[3].toInt() and 0x0F))
        val zRaw = signExtend12(((frame[4].toInt() and 0xFF) shl 4) or (frame[5].toInt() and 0x0F))
        val xRaw = signExtend12(((frame[6].toInt() and 0xFF) shl 4) or (frame[7].toInt() and 0x0F))

        val gPerCount = 4.0f / 2048f // ±4g, 12-bit signed => 512 counts/g
        return AccelSample(
            timestampMs = timestampMs,
            xG = xRaw * gPerCount,
            yG = yRaw * gPerCount,
            zG = zRaw * gPerCount,
            source = SignalSource.BLE_RING,
        )
    }

    fun summarizePacket(data: ByteArray): String {
        if (data.isEmpty()) return "Empty"
        val frame = ColmiPacket.validate(data)
            ?: return "Raw frame (${data.size}B)"
        val op = frame[0].toInt() and 0xFF
        val sub = frame[1].toInt() and 0xFF
        return when {
            op == ColmiAccelCommands.RAW_SENSOR && sub == ColmiAccelCommands.SUB_ACCEL_DATA -> "Accel 0xA1 0x03"
            op == ColmiAccelCommands.RAW_SENSOR -> "0xA1 subtype 0x%02x".format(sub)
            else -> "Opcode 0x%02x".format(op)
        }
    }
}
