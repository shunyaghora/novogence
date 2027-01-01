package com.novogence.novoring.ble

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Yucheng YCBT (`be940000`) BLE protocol support for SmartHealth-firmware rings (such as Colmi R99).
 *
 * Wire frame format:
 *   [GROUP:1] [CMD:1] [TOTAL_LEN:2 LE] [PAYLOAD:N] [CRC16:2 LE]
 * where TOTAL_LEN = N + 6 and CRC16 is CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF).
 */
object YcbtUUIDs {
    const val SERVICE = "be940000-7333-be46-b7ae-689e71722bd5"
    const val COMMAND_CHAR = "be940001-7333-be46-b7ae-689e71722bd5"
    const val STREAM_CHAR = "be940003-7333-be46-b7ae-689e71722bd5"
}

data class YcbtFrame(
    val group: Int,
    val cmd: Int,
    val payload: ByteArray,
) {
    val opcode: Int get() = ((group and 0xFF) shl 8) or (cmd and 0xFF)
}

object YcbtPacket {
    const val MIN_FRAME_SIZE = 6

    /**
     * CRC-16/CCITT-FALSE (polynomial 0x1021, init 0xFFFF, no reflection, no final XOR),
     * matching `ByteUtil.crc16_compute` in the Yucheng YCBT SDK.
     */
    fun crc16(data: ByteArray, length: Int = data.size): Int {
        var reg = 0xFFFF
        for (i in 0 until length) {
            reg = reg xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                reg = if ((reg and 0x8000) != 0) {
                    ((reg shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (reg shl 1) and 0xFFFF
                }
            }
        }
        return reg and 0xFFFF
    }

    fun frame(group: Int, cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val totalLen = payload.size + MIN_FRAME_SIZE
        val out = ByteArray(totalLen)
        out[0] = (group and 0xFF).toByte()
        out[1] = (cmd and 0xFF).toByte()
        out[2] = (totalLen and 0xFF).toByte()
        out[3] = ((totalLen ushr 8) and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            payload.copyInto(out, destinationOffset = 4)
        }
        val crc = crc16(out, totalLen - 2)
        out[totalLen - 2] = (crc and 0xFF).toByte()
        out[totalLen - 1] = ((crc ushr 8) and 0xFF).toByte()
        return out
    }

    fun parse(data: ByteArray): YcbtFrame? {
        if (data.size < MIN_FRAME_SIZE) return null
        val declaredLen = (data[2].toInt() and 0xFF) or ((data[3].toInt() and 0xFF) shl 8)
        if (declaredLen < MIN_FRAME_SIZE || declaredLen > data.size) return null
        val expectedCrc = crc16(data, declaredLen - 2)
        val actualCrc = (data[declaredLen - 2].toInt() and 0xFF) or
            ((data[declaredLen - 1].toInt() and 0xFF) shl 8)
        if (expectedCrc != actualCrc) return null
        val payload = data.copyOfRange(4, declaredLen - 2)
        return YcbtFrame(
            group = data[0].toInt() and 0xFF,
            cmd = data[1].toInt() and 0xFF,
            payload = payload,
        )
    }
}

/**
 * Reassembles YCBT frames that may be split across multiple BLE notifications/indications
 * or coalesced into a single packet.
 */
class YcbtFrameAssembler {
    private val buffer = ArrayList<Byte>(256)

    fun reset() {
        buffer.clear()
    }

    fun push(chunk: ByteArray): List<YcbtFrame> {
        if (chunk.isEmpty()) return emptyList()
        for (b in chunk) buffer.add(b)

        val frames = mutableListOf<YcbtFrame>()
        while (buffer.size >= YcbtPacket.MIN_FRAME_SIZE) {
            val totalLen = (buffer[2].toInt() and 0xFF) or ((buffer[3].toInt() and 0xFF) shl 8)
            if (totalLen < YcbtPacket.MIN_FRAME_SIZE || totalLen > MAX_FRAME_BYTES) {
                // Corrupt header alignment; discard leading byte and resync.
                buffer.removeAt(0)
                continue
            }
            if (buffer.size < totalLen) {
                // Wait for remaining chunks of this frame.
                break
            }
            val candidate = ByteArray(totalLen) { buffer[it] }
            val parsed = YcbtPacket.parse(candidate)
            if (parsed != null) {
                frames.add(parsed)
                repeat(totalLen) { buffer.removeAt(0) }
            } else {
                // CRC mismatch; advance by 1 byte to resync.
                buffer.removeAt(0)
            }
        }
        if (buffer.size > MAX_BUFFER_BYTES) {
            buffer.clear()
        }
        return frames
    }

    companion object {
        private const val MAX_FRAME_BYTES = 1024
        private const val MAX_BUFFER_BYTES = 2048
    }
}

object YcbtAccelCommands {
    const val GROUP_GET = 0x02
    const val GROUP_APP_CONTROL = 0x03
    const val GROUP_REAL = 0x06
    const val GROUP_TEST_TOOL = 0x0E

    const val CMD_GET_DEVICE_INFO = 0x00        // 0x0200 ("GC")
    const val CMD_APP_CONTROL_WAVE = 0x0B       // 0x030B
    const val CMD_APP_SENSOR_SWITCH = 0x22      // 0x0322
    const val CMD_REAL_UPLOAD_SENSOR = 0x08     // 0x0608
    const val CMD_GSENSOR = 0x04                // 0x0E04

    /** Safe read-only GetDeviceInfo (02 00 "GC") to verify live YCBT command channel. */
    fun getDeviceInfo(): ByteArray = YcbtPacket.frame(GROUP_GET, CMD_GET_DEVICE_INFO, byteArrayOf(0x47, 0x43))

    /** AppSensorSwitchControl (03 22): enable/disable real-time sensor stream (`0x0608`). */
    fun sensorSwitch(byte0: Int, byte1: Int): ByteArray =
        YcbtPacket.frame(GROUP_APP_CONTROL, CMD_APP_SENSOR_SWITCH, byteArrayOf(byte0.toByte(), byte1.toByte()))

    /** AppControlWave (03 0B): enable/disable waveform stream. */
    fun controlWave(enable: Int, waveType: Int): ByteArray =
        YcbtPacket.frame(GROUP_APP_CONTROL, CMD_APP_CONTROL_WAVE, byteArrayOf(enable.toByte(), waveType.toByte()))

    /** TestTool Gsensor (0E 04): request/stream raw 3-axis G-sensor batches. */
    fun gsensor(op: Int, param: Int): ByteArray =
        YcbtPacket.frame(GROUP_TEST_TOOL, CMD_GSENSOR, byteArrayOf(op.toByte(), param.toByte()))

    /** Ordered list of safe live-accelerometer probe commands (name + frame bytes). */
    fun accelProbeSequence(): List<Pair<String, ByteArray>> = listOf(
        "ControlWave(1,2)" to controlWave(1, 2),
        "SensorSwitch(0,1)" to sensorSwitch(0, 1),
        "SensorSwitch(2,1)" to sensorSwitch(2, 1),
        "Gsensor(1,1)" to gsensor(1, 1),
    )

    fun disableAccelStreams(): List<ByteArray> = listOf(
        controlWave(0, 2),
        sensorSwitch(0, 0),
        gsensor(0, 0),
    )
}

/**
 * Decodes Yucheng YCBT live 3-axis accelerometer frames (`0x0608` Real_UploadSensor and `0x0E04` Gsensor)
 * and summarizes other YCBT replies for BLE Diagnostics.
 */
class YcbtAccelDecoder {
    private var countsPerG: Float = DEFAULT_COUNTS_PER_G
    private var calibrated = false
    private var lastBatchMs: Long = 0L

    fun reset() {
        countsPerG = DEFAULT_COUNTS_PER_G
        calibrated = false
        lastBatchMs = 0L
    }

    fun decodeAccel(frame: YcbtFrame, timestampMs: Long = System.currentTimeMillis()): List<AccelSample> {
        val p = frame.payload
        return when {
            frame.group == YcbtAccelCommands.GROUP_REAL && frame.cmd == YcbtAccelCommands.CMD_REAL_UPLOAD_SENSOR -> {
                // Real_UploadSensor (06 08): [type][x:i16LE, y:i16LE, z:i16LE]...
                // type == 0 (generic accel) or type == 2 (CollectHistoryType.threeAxisAccelerate, verified on R99).
                val sensorType = if (p.isNotEmpty()) p[0].toInt() and 0xFF else -1
                if (p.size < 7 || (sensorType != 0 && sensorType != 2)) return emptyList()
                decodeTriplets(p, startOffset = 1, maxCount = (p.size - 1) / 6, timestampMs = timestampMs)
            }
            frame.group == YcbtAccelCommands.GROUP_TEST_TOOL && frame.cmd == YcbtAccelCommands.CMD_GSENSOR -> {
                // Gsensor (0E 04): [op][posture][dataLen][count][x:i16LE, y:i16LE, z:i16LE]...
                if (p.size < 10) return emptyList()
                val declaredCount = p[3].toInt() and 0xFF
                val availCount = (p.size - 4) / 6
                val count = minOf(declaredCount, availCount)
                if (count <= 0) return emptyList()
                decodeTriplets(p, startOffset = 4, maxCount = count, timestampMs = timestampMs)
            }
            else -> emptyList()
        }
    }

    private fun decodeTriplets(
        payload: ByteArray,
        startOffset: Int,
        maxCount: Int,
        timestampMs: Long,
    ): List<AccelSample> {
        val samples = ArrayList<AccelSample>(maxCount)
        val batchSpanMs = if (lastBatchMs > 0L && timestampMs > lastBatchMs) {
            (timestampMs - lastBatchMs).coerceIn(100L, 1_500L)
        } else {
            (maxCount * DEFAULT_SAMPLE_PERIOD_MS).coerceAtLeast(DEFAULT_SAMPLE_PERIOD_MS)
        }
        lastBatchMs = timestampMs
        val stepMs = (batchSpanMs.toFloat() / maxCount.coerceAtLeast(1)).coerceAtLeast(5f)

        var offset = startOffset
        for (i in 0 until maxCount) {
            if (offset + 6 > payload.size) break
            val rx = readInt16LE(payload, offset)
            val ry = readInt16LE(payload, offset + 2)
            val rz = readInt16LE(payload, offset + 4)
            offset += 6

            if (!calibrated) {
                calibrateScale(rx, ry, rz)
            }
            val sampleTs = timestampMs - ((maxCount - 1 - i) * stepMs).toLong()
            samples.add(
                AccelSample(
                    timestampMs = sampleTs,
                    xG = rx / countsPerG,
                    yG = ry / countsPerG,
                    zG = rz / countsPerG,
                    source = SignalSource.BLE_RING,
                )
            )
        }
        return samples
    }

    private fun calibrateScale(rx: Int, ry: Int, rz: Int) {
        val mag = sqrt((rx.toFloat() * rx + ry.toFloat() * ry + rz.toFloat() * rz))
        if (mag < 120f) return
        // Snap gravity magnitude to the nearest standard MEMS sensitivity (counts per 1g).
        var bestScale = DEFAULT_COUNTS_PER_G
        var bestErr = Float.MAX_VALUE
        for (candidate in STANDARD_SCALES) {
            val err = abs(mag - candidate) / candidate
            if (err < bestErr) {
                bestErr = err
                bestScale = candidate
            }
        }
        countsPerG = bestScale
        calibrated = true
    }

    companion object {
        private const val DEFAULT_COUNTS_PER_G = 1024f
        private const val DEFAULT_SAMPLE_PERIOD_MS = 20L
        private val STANDARD_SCALES = floatArrayOf(256f, 512f, 1024f, 2048f, 4096f, 8192f, 16384f)

        internal fun readInt16LE(bytes: ByteArray, offset: Int): Int {
            val lo = bytes[offset].toInt() and 0xFF
            val hi = bytes[offset + 1].toInt() and 0xFF
            val raw = (hi shl 8) or lo
            return if ((raw and 0x8000) != 0) raw - 0x10000 else raw
        }

        fun isRefusal(frame: YcbtFrame): Boolean {
            if (frame.payload.size != 1) return false
            val code = frame.payload[0].toInt() and 0xFF
            return code in 0xFB..0xFF
        }

        fun summarizeFrame(frame: YcbtFrame): String {
            val tag = "%02X %02X".format(frame.group, frame.cmd)
            if (frame.payload.size == 1) {
                val code = frame.payload[0].toInt() and 0xFF
                return when (code) {
                    0x00 -> "YCBT $tag: OK"
                    0xFB -> "YCBT $tag: Unsupported cmd (0xFB)"
                    0xFC -> "YCBT $tag: Unsupported key (0xFC)"
                    0xFD -> "YCBT $tag: Length error (0xFD)"
                    0xFE -> "YCBT $tag: Bad payload (0xFE)"
                    0xFF -> "YCBT $tag: CRC error (0xFF)"
                    else -> "YCBT $tag: status 0x%02X".format(code)
                }
            }
            if (frame.group == YcbtAccelCommands.GROUP_GET &&
                frame.cmd == YcbtAccelCommands.CMD_GET_DEVICE_INFO &&
                frame.payload.size >= 6
            ) {
                val fwMinor = frame.payload[2].toInt() and 0xFF
                val fwMajor = frame.payload[3].toInt() and 0xFF
                val battery = frame.payload[5].toInt() and 0xFF
                return "YCBT DeviceInfo: FW $fwMajor.$fwMinor · Batt $battery%"
            }
            return "YCBT $tag (${frame.payload.size}B)"
        }
    }
}
