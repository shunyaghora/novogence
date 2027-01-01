package com.novogence.novoring.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class YcbtAccelProtocolTest {

    private fun hexBytes(hex: String): ByteArray =
        hex.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `crc16 and frame match verified R99 hardware captures`() {
        // Verified R99 frames from SmartHealth HCI captures:
        // start HR:      03 2F 08 00 01 00 4F 1B
        // ack OK:        03 2F 07 00 00 EE 99
        // refused 0xFC:  01 1C 07 00 FC CB 44
        // measure done:  04 0E 08 00 00 01 FB 52
        assertEquals(
            hexBytes("03 2F 08 00 01 00 4F 1B").toList(),
            YcbtPacket.frame(0x03, 0x2F, byteArrayOf(0x01, 0x00)).toList(),
        )
        assertEquals(
            hexBytes("03 2F 07 00 00 EE 99").toList(),
            YcbtPacket.frame(0x03, 0x2F, byteArrayOf(0x00)).toList(),
        )
        assertEquals(
            hexBytes("01 1C 07 00 FC CB 44").toList(),
            YcbtPacket.frame(0x01, 0x1C, byteArrayOf(0xFC.toByte())).toList(),
        )
        assertEquals(
            hexBytes("04 0E 08 00 00 01 FB 52").toList(),
            YcbtPacket.frame(0x04, 0x0E, byteArrayOf(0x00, 0x01)).toList(),
        )

        val parsed = YcbtPacket.parse(hexBytes("01 1C 07 00 FC CB 44"))
        assertNotNull(parsed)
        assertEquals(0x01, parsed!!.group)
        assertEquals(0x1C, parsed.cmd)
        assertTrue(YcbtAccelDecoder.isRefusal(parsed))
        assertTrue(YcbtAccelDecoder.summarizeFrame(parsed).contains("0xFC"))
    }

    @Test
    fun `parse rejects bad CRC and truncated frames`() {
        val good = YcbtPacket.frame(0x02, 0x00, byteArrayOf(0x47, 0x43))
        val bad = good.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertNull(YcbtPacket.parse(bad))
        assertNull(YcbtPacket.parse(good.copyOf(good.size - 1)))
    }

    @Test
    fun `frame assembler reassembles split notifications and decodes 0x0608 accel`() {
        // Real_UploadSensor (06 08): type=0, 2 triplets at 1024 counts/g -> (0g, 0g, +1g) and (+0.5g, -0.5g, +0.75g)
        val payload = byteArrayOf(
            0x00, // type 0 = 3-axis accelerometer
            0x00, 0x00, 0x00, 0x00, 0x00, 0x04, // x=0, y=0, z=1024 (+1.0g)
            0x00, 0x02, 0x00, 0xFE.toByte(), 0x00, 0x03, // x=512 (+0.5g), y=-512 (-0.5g), z=768 (+0.75g)
        )
        val wire = YcbtPacket.frame(0x06, 0x08, payload)
        val chunk1 = wire.copyOfRange(0, 7)
        val chunk2 = wire.copyOfRange(7, wire.size)

        val assembler = YcbtFrameAssembler()
        assertTrue(assembler.push(chunk1).isEmpty())
        val frames = assembler.push(chunk2)
        assertEquals(1, frames.size)

        val decoder = YcbtAccelDecoder()
        val samples = decoder.decodeAccel(frames.first(), 1000L)
        assertEquals(2, samples.size)
        assertTrue(abs(samples[0].zG - 1.0f) < 0.01f)
        assertTrue(abs(samples[1].xG - 0.5f) < 0.01f)
        assertTrue(abs(samples[1].yG + 0.5f) < 0.01f)
        assertTrue(abs(samples[1].zG - 0.75f) < 0.01f)
    }

    @Test
    fun `decodes 0x0E04 Gsensor batch and auto-calibrates 2048 counts per g`() {
        // Gsensor (0E 04): [op=1, posture=0, len=6, count=1][x=0, y=2048, z=0]
        val payload = byteArrayOf(
            0x01, 0x00, 0x06, 0x01,
            0x00, 0x00, 0x00, 0x08, 0x00, 0x00,
        )
        val frame = YcbtPacket.parse(YcbtPacket.frame(0x0E, 0x04, payload))!!
        val decoder = YcbtAccelDecoder()
        val samples = decoder.decodeAccel(frame, 2000L)
        assertEquals(1, samples.size)
        assertTrue(abs(samples[0].xG) < 0.01f)
        assertTrue(abs(samples[0].yG - 1.0f) < 0.01f)
        assertTrue(abs(samples[0].zG) < 0.01f)
    }

    @Test
    fun `decodes real R99 0x0608 type 0x02 29-sample accelerometer burst`() {
        val realCapture = hexBytes(
            "06 08 b5 00 02 cf 00 ac ff ab 03 d2 00 a8 ff b5 03 d6 00 ab ff ae 03 " +
                "c7 00 bc ff 96 03 01 01 b4 ff bf 03 ed 00 c0 ff b1 03 e6 00 ce ff aa 03 " +
                "d2 00 dd ff 9e 03 f4 00 ca ff ba 03 e0 00 e1 ff b9 03 e4 00 db ff ba 03 " +
                "1d 01 ee ff 9a 03 fb 00 dc ff a6 03 f8 00 cd ff ac 03 ed 00 c7 ff 9c 03 " +
                "ef 00 c4 ff a8 03 de 00 b4 ff 1c 04 1f 01 d2 ff 88 03 01 01 2e 00 80 03 " +
                "2c 01 4a 00 9c 03 18 01 1b 00 ae 03 e6 00 f8 ff c4 03 ff 00 f4 ff 9f 03 " +
                "e4 00 00 00 b1 03 f1 00 fc ff aa 03 01 01 fe ff ac 03 ee 00 fe ff b0 03 " +
                "f5 00 fd ff ab 03 e9 00 f2 ff b3 03 53 4b"
        )
        val frame = YcbtPacket.parse(realCapture)
        assertNotNull("Real R99 frame must pass CRC-16", frame)

        val decoder = YcbtAccelDecoder()
        val samples = decoder.decodeAccel(frame!!, 5_000L)
        assertEquals(29, samples.size)
        // First triplet: x=207, y=-84, z=939 at 1024 counts/g -> (~+0.20g, -0.08g, +0.92g)
        assertTrue(abs(samples[0].xG - (207f / 1024f)) < 0.01f)
        assertTrue(abs(samples[0].yG - (-84f / 1024f)) < 0.01f)
        assertTrue(abs(samples[0].zG - (939f / 1024f)) < 0.01f)
        // Timestamps should be monotonically increasing and end at 5_000L.
        assertEquals(5_000L, samples.last().timestampMs)
        assertTrue(samples.first().timestampMs < samples.last().timestampMs)
    }
}
