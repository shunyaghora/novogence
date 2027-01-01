package com.novogence.novoring.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColmiAccelProtocolTest {

    @Test
    fun `frame computes checksum modulo 256 for A1 04 and A1 04 04`() {
        val enable = ColmiAccelCommands.enableRawStream()
        assertEquals(16, enable.size)
        assertEquals(0xA1, enable[0].toInt() and 0xFF)
        assertEquals(0x04, enable[1].toInt() and 0xFF)
        assertEquals((0xA1 + 0x04) and 0xFF, enable[15].toInt() and 0xFF)
        assertNotNull(ColmiPacket.validate(enable))

        val full = ColmiAccelCommands.enableRawStreamFull()
        assertEquals(16, full.size)
        assertEquals(0x04, full[2].toInt() and 0xFF)
        assertEquals((0xA1 + 0x04 + 0x04) and 0xFF, full[15].toInt() and 0xFF)
        assertNotNull(ColmiPacket.validate(full))
    }

    @Test
    fun `validate rejects bad checksum and short frames`() {
        val valid = ColmiAccelCommands.enableRawStream()
        val corrupted = valid.copyOf().apply { this[15] = (this[15].toInt() xor 0x01).toByte() }
        assertNull(ColmiPacket.validate(corrupted))
        assertNull(ColmiPacket.validate(ByteArray(12)))
    }

    @Test
    fun `signExtend12 handles full two's complement range`() {
        assertEquals(0, ColmiAccelDecoder.signExtend12(0x000))
        assertEquals(512, ColmiAccelDecoder.signExtend12(0x200))
        assertEquals(2047, ColmiAccelDecoder.signExtend12(0x7FF))
        assertEquals(-2048, ColmiAccelDecoder.signExtend12(0x800))
        assertEquals(-512, ColmiAccelDecoder.signExtend12(0xE00))
        assertEquals(-1, ColmiAccelDecoder.signExtend12(0xFFF))
    }

    @Test
    fun `decodes Colmi 0xA1 0x03 12-bit YZX packet accurately`() {
        // Y = +512 (+1.0g), Z = -512 (-1.0g), X = +256 (+0.5g) at ±4g (512 counts/g).
        val content = byteArrayOf(
            0xA1.toByte(),
            0x03,
            0x20, 0x00, // Y = +512
            0xE0.toByte(), 0x00, // Z = -512
            0x10, 0x00, // X = +256
        )
        val packet = ColmiPacket.frame(content)
        val sample = ColmiAccelDecoder.decodeAccel(packet, timestampMs = 1_000L)
        assertNotNull(sample)
        assertEquals(0.5f, sample!!.xG, 0.005f)
        assertEquals(1.0f, sample.yG, 0.005f)
        assertEquals(-1.0f, sample.zG, 0.005f)
        assertEquals(1_000L, sample.timestampMs)
    }

    @Test
    fun `non-accel packets return null`() {
        val ppgFrame = ColmiPacket.frame(byteArrayOf(0xA1.toByte(), 0x01, 0x00, 0x00))
        assertNull(ColmiAccelDecoder.decodeAccel(ppgFrame))

        val batteryFrame = ColmiPacket.frame(byteArrayOf(0x03, 0x55))
        assertNull(ColmiAccelDecoder.decodeAccel(batteryFrame))
    }

    @Test
    fun `isLikelyRing recognizes R99 C650, R02_xxxx, and Colmi service UUIDs`() {
        assertTrue(ColmiAccelDecoder.isLikelyRing("R99 C650", emptyList()))
        assertTrue(ColmiAccelDecoder.isLikelyRing("R02_4101", emptyList()))
        assertTrue(ColmiAccelDecoder.isLikelyRing("Unknown", listOf(ColmiUUIDs.SERVICE_V1)))
        assertFalse(ColmiAccelDecoder.isLikelyRing("RandomSpeaker", emptyList()))
    }
}
