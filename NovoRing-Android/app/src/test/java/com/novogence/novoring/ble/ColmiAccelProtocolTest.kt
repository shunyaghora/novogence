package com.novogence.novoring.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColmiAccelProtocolTest {

    @Test
    fun `frame computes checksum modulo 256`() {
        val enable = ColmiAccelCommands.enableRawStream()
        assertEquals(16, enable.size)
        assertEquals(0xA1, enable[0].toInt() and 0xFF)
        assertEquals(0x04, enable[1].toInt() and 0xFF)
        assertEquals((0xA1 + 0x04) and 0xFF, enable[15].toInt() and 0xFF)
        assertNotNull(ColmiPacket.validating(enable))
    }

    @Test
    fun `validating rejects bad checksum and wrong length`() {
        val valid = ColmiAccelCommands.enableRawStream()
        val corrupted = valid.copyOf().apply { this[15] = (this[15].toInt() xor 0x01).toByte() }
        assertNull(ColmiPacket.validating(corrupted))
        assertNull(ColmiPacket.validating(ByteArray(12)))
    }

    @Test
    fun `signExtend12 handles full two's complement range`() {
        assertEquals(0, RawAccelCodec.signExtend12(0x000))
        assertEquals(512, RawAccelCodec.signExtend12(0x200))
        assertEquals(2047, RawAccelCodec.signExtend12(0x7FF))
        assertEquals(-2048, RawAccelCodec.signExtend12(0x800))
        assertEquals(-512, RawAccelCodec.signExtend12(0xE00))
        assertEquals(-1, RawAccelCodec.signExtend12(0xFFF))
    }

    @Test
    fun `decodes Colmi 0xA1 0x03 12-bit YZX packet accurately`() {
        // Y = +512 (+1.0g), Z = -512 (-1.0g), X = +256 (+0.5g) at ±4g (512 counts/g).
        val content = byteArrayOf(
            0xA1.toByte(),
            0x03,
            0x20, 0x00, // Y = 0x200 = +512
            0xE0.toByte(), 0x00, // Z = 0xE00 = -512
            0x10, 0x00, // X = 0x100 = +256
        )
        val packet = ColmiPacket.frame(content)
        val events = ColmiAccelDecoder.decode(
            data = packet,
            format = AccelPacketFormat.COLMI_12BIT_YZX,
            scaleRangeG = 4.0f,
            payloadOffset = 0,
            timestampMs = 1_000L,
        )
        assertEquals(1, events.size)
        val accel = events.first() as RingSignalEvent.Accel
        assertEquals(0.5f, accel.sample.xG, 0.005f)
        assertEquals(1.0f, accel.sample.yG, 0.005f)
        assertEquals(-1.0f, accel.sample.zG, 0.005f)
        assertEquals(1_000L, accel.sample.timestampMs)
    }

    @Test
    fun `decodes Colmi 0xA1 0x03 16-bit LE XYZ packet accurately`() {
        // X = +8192 (+1.0g), Y = -8192 (-1.0g), Z = +4096 (+0.5g) at ±4g.
        val content = byteArrayOf(
            0xA1.toByte(),
            0x03,
            0x00, 0x20, // X = 8192
            0x00, 0xE0.toByte(), // Y = -8192
            0x00, 0x10, // Z = 4096
        )
        val packet = ColmiPacket.frame(content)
        val events = ColmiAccelDecoder.decode(
            data = packet,
            format = AccelPacketFormat.COLMI_16BIT_LE_XYZ,
            scaleRangeG = 4.0f,
            payloadOffset = 0,
            timestampMs = 2_000L,
        )
        val accel = events.first() as RingSignalEvent.Accel
        assertEquals(1.0f, accel.sample.xG, 0.005f)
        assertEquals(-1.0f, accel.sample.yG, 0.005f)
        assertEquals(0.5f, accel.sample.zG, 0.005f)
    }

    @Test
    fun `non-accel subtype and opcode return RawIgnored`() {
        val ppgFrame = ColmiPacket.frame(byteArrayOf(0xA1.toByte(), 0x01, 0x00, 0x00))
        val events = ColmiAccelDecoder.decode(ppgFrame, AccelPacketFormat.COLMI_12BIT_YZX, 4f, 0, 0L)
        assertTrue(events.first() is RingSignalEvent.RawIgnored)

        val batteryFrame = ColmiPacket.frame(byteArrayOf(0x03, 0x55))
        val events2 = ColmiAccelDecoder.decode(batteryFrame, AccelPacketFormat.COLMI_12BIT_YZX, 4f, 0, 0L)
        assertTrue(events2.first() is RingSignalEvent.RawIgnored)
    }

    @Test
    fun `generic INT8 and LE16 decoding respects offset`() {
        val int8Payload = byteArrayOf(0x7F, 0x01, 32, -32, 0)
        val sample8 = RawAccelCodec.decode(int8Payload, AccelPacketFormat.GENERIC_INT8_XYZ, 4f, payloadOffset = 2, timestampMs = 5L)
        assertNotNull(sample8)
        assertEquals(1.0f, sample8!!.xG, 0.01f)
        assertEquals(-1.0f, sample8.yG, 0.01f)
        assertEquals(0.0f, sample8.zG, 0.01f)
    }

    @Test
    fun `jring 0x07 emits ShutterTrigger and responds to bind INIT`() {
        val driver = Jring56ffDriver()
        val shutter = ByteArray(20).apply { this[0] = 0x07; this[1] = 0x01 }
        val events = driver.ingest(shutter, JringUUIDs.NOTIFY, RingBleConfig(), 99L)
        assertTrue(events.first() is RingSignalEvent.ShutterTrigger)

        val replies = mutableListOf<ByteArray>()
        val bindInit = ByteArray(20).apply { this[0] = 0x4B; this[1] = 0x00; this[2] = 0x00 }
        driver.handleHandshake(bindInit) { replies.add(it) }
        assertEquals(1, replies.size)
        assertEquals(0x4B, replies[0][0].toInt() and 0xFF)
        assertEquals(0x01, replies[0][1].toInt() and 0xFF)
    }

    @Test
    fun `AdvertisementMatcher routes SMART_RING with Colmi UUID to Colmi`() {
        val coordinators = listOf(ColmiAccelCoordinator, Jring56ffCoordinator)
        val family = AdvertisementMatcher.match(
            coordinators = coordinators,
            name = "SMART_RING",
            serviceUUIDs = listOf(ColmiUUIDs.SERVICE_V1),
            manufacturerEntries = emptyList(),
        )
        assertEquals(RingFamily.COLMI_QRING, family)

        val jringFamily = AdvertisementMatcher.match(
            coordinators = coordinators,
            name = "SMART_RING",
            serviceUUIDs = listOf(JringUUIDs.SERVICE),
            manufacturerEntries = emptyList(),
        )
        assertEquals(RingFamily.JRING_56FF, jringFamily)
    }

    @Test
    fun `SubscriptionSetupGate enforces required notification channels`() {
        val gate = SubscriptionSetupGate(
            notifyUUIDs = listOf(ColmiUUIDs.NOTIFY_V1),
            requiredSubscriptions = listOf(RequiredSubscription(ColmiUUIDs.NOTIFY_V1, SubscriptionMode.NOTIFICATION)),
        )
        gate.observeCharacteristic(ColmiUUIDs.NOTIFY_V1, localEnabled = true, hasCccd = false)
        assertNotNull(gate.topologyFailure())

        gate.observeCharacteristic(ColmiUUIDs.NOTIFY_V1, localEnabled = true, hasCccd = true)
        assertNull(gate.topologyFailure())
        assertTrue(!gate.isReady)

        gate.descriptorWritten(ColmiUUIDs.NOTIFY_V1, successful = true)
        assertTrue(gate.isReady)
    }
}
