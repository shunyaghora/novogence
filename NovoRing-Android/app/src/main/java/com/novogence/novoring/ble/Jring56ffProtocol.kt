package com.novogence.novoring.ble

/**
 * 56ff / Jring ("SMART_RING") protocol primitives strictly for connection maintenance,
 * camera/shutter gesture notification (`0x07`), and raw packet inspection/decoding.
 * UUIDs, framing, `0x3A` keepalive, `0x48` app ID, and `0x4B` bind handshake adapted from
 * PulseLoopAndroid's RingProtocol.kt / RingEncoder.kt / JringDriver.kt (CC BY 4.0).
 */
object JringUUIDs {
    const val SERVICE = "000056ff-0000-1000-8000-00805f9b34fb"
    const val WRITE = "000033f3-0000-1000-8000-00805f9b34fb"
    const val NOTIFY = "000033f4-0000-1000-8000-00805f9b34fb"
}

object JringCommands {
    const val PACKET_SIZE = 20
    const val CMD_CAMERA_MODE: Int = 0x07
    const val CMD_KEEPALIVE_PING: Int = 0x3A
    const val CMD_APP_IDENTIFIER: Int = 0x48
    const val CMD_BIND: Int = 0x4B

    fun keepalive(): ByteArray = ByteArray(PACKET_SIZE).apply { this[0] = CMD_KEEPALIVE_PING.toByte() }

    fun cameraMode(enable: Boolean): ByteArray = ByteArray(PACKET_SIZE).apply {
        this[0] = CMD_CAMERA_MODE.toByte()
        this[1] = if (enable) 0x01 else 0x00
    }

    fun appId(id: String = "NovoRing"): ByteArray = ByteArray(PACKET_SIZE).apply {
        this[0] = CMD_APP_IDENTIFIER.toByte()
        val bytes = id.toByteArray(Charsets.US_ASCII)
        for (i in 0 until minOf(bytes.size, 18)) this[i + 1] = bytes[i]
    }

    fun bindCommand(action: Int, state: Int = 0, type: Int = 1): ByteArray = ByteArray(PACKET_SIZE).apply {
        this[0] = CMD_BIND.toByte()
        this[1] = action.toByte()
        this[2] = state.toByte()
        this[3] = type.toByte()
    }
}

object Jring56ffCoordinator : RingCoordinator {
    override val family = RingFamily.JRING_56FF
    private const val ADVERTISED_NAME = "SMART_RING"
    private const val MANUFACTURER_HEX_NEEDLE = "41422ec75b6a"

    override fun matches(name: String?, advertisement: AdvertisementInfo): Boolean {
        val advertisesColmiService = advertisement.serviceUUIDs.any {
            it.equals(ColmiUUIDs.SERVICE_V1, ignoreCase = true) ||
                it.equals(ColmiUUIDs.SERVICE_V2, ignoreCase = true)
        }
        if (name == ADVERTISED_NAME && !advertisesColmiService) return true
        if (advertisement.serviceUUIDs.any { it.equals(JringUUIDs.SERVICE, ignoreCase = true) }) return true
        val mfgHex = advertisement.manufacturerData?.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return mfgHex?.contains(MANUFACTURER_HEX_NEEDLE) == true
    }

    override fun makeDriver(config: RingBleConfig): RingDriver = Jring56ffDriver()
}

class Jring56ffDriver : RingDriver {
    override val family = RingFamily.JRING_56FF
    override val serviceUUIDs = listOf(JringUUIDs.SERVICE)
    override val writeUUID = JringUUIDs.WRITE
    override val notifyUUIDs = listOf(JringUUIDs.NOTIFY)
    override val requiredSubscriptionsBeforeConnected = listOf(
        RequiredSubscription(JringUUIDs.NOTIFY, SubscriptionMode.NOTIFICATION)
    )

    override fun frame(command: ByteArray): ByteArray = command

    override fun postConnectCommands(config: RingBleConfig): List<ByteArray> = buildList {
        add(JringCommands.appId())
        if (config.enableJringCameraMode) add(JringCommands.cameraMode(true))
    }

    override fun startAccelStreamCommand(): ByteArray = JringCommands.cameraMode(true)

    override fun stopAccelStreamCommand(): ByteArray = JringCommands.cameraMode(false)

    override fun keepaliveCommand(): ByteArray = JringCommands.keepalive()

    /** Keepalive ping every 15s to prevent Jring's ~20s idle disconnect (from PulseLoopAndroid). */
    override val keepaliveIntervalMs: Long = 15_000L

    override fun handleHandshake(data: ByteArray, writer: RingCommandWriter) {
        if (data.size < 2 || (data[0].toInt() and 0xFF) != JringCommands.CMD_BIND) return
        val action = data[1].toInt() and 0xFF
        val state = if (data.size > 2) data[2].toInt() and 0xFF else 0
        when (action) {
            0 -> if (state == 0) writer.enqueue(JringCommands.bindCommand(action = 1)) // INIT -> APP_START
            2 -> writer.enqueue(JringCommands.bindCommand(action = 4))                 // ACK -> SUCCESS
        }
    }

    override fun ingest(
        data: ByteArray,
        fromUuid: String,
        config: RingBleConfig,
        timestampMs: Long,
    ): List<RingSignalEvent> {
        if (data.isEmpty()) return emptyList()
        val opcode = data[0].toInt() and 0xFF

        if (opcode == JringCommands.CMD_CAMERA_MODE) {
            val payloadByte = if (data.size > 1) data[1].toInt() and 0xFF else 0
            return listOf(RingSignalEvent.ShutterTrigger(timestampMs, payloadByte))
        }

        // If user explicitly switched format to generic raw XYZ while inspecting a 56ff ring,
        // try decoding payload bytes at the configured offset.
        if (config.packetFormat == AccelPacketFormat.GENERIC_LE16_XYZ ||
            config.packetFormat == AccelPacketFormat.GENERIC_INT8_XYZ
        ) {
            val sample = RawAccelCodec.decode(
                data = data,
                format = config.packetFormat,
                scaleRangeG = config.scaleRangeG,
                payloadOffset = config.payloadOffset,
                timestampMs = timestampMs,
            )
            if (sample != null) return listOf(RingSignalEvent.Accel(sample))
        }

        return listOf(
            RingSignalEvent.RawIgnored(
                opcode = opcode,
                note = "56ff packet 0x%02x (no native raw accel opcode in stock 56ff)".format(opcode),
            )
        )
    }
}
