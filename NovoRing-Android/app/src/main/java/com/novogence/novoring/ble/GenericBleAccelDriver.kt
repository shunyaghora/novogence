package com.novogence.novoring.ble

/**
 * Configurable driver for custom/DIY BLE peripherals (e.g., ESP32, nRF52, Nordic UART Service,
 * or modified smart ring firmwares) that emit raw 3-axis accelerometer notifications.
 */
class GenericBleAccelDriver(
    private val serviceUuid: String,
    private val notifyUuid: String,
    private val writeUuid: String?,
) : RingDriver {
    override val family = RingFamily.GENERIC_BLE
    override val serviceUUIDs = listOf(serviceUuid)
    override val writeUUID = writeUuid?.takeIf { it.isNotBlank() }
    override val notifyUUIDs = listOf(notifyUuid)
    override val requiredSubscriptionsBeforeConnected = listOf(
        RequiredSubscription(notifyUuid, SubscriptionMode.NOTIFICATION)
    )

    override fun frame(command: ByteArray): ByteArray = command

    override fun ingest(
        data: ByteArray,
        fromUuid: String,
        config: RingBleConfig,
        timestampMs: Long,
    ): List<RingSignalEvent> {
        val sample = RawAccelCodec.decode(
            data = data,
            format = config.packetFormat,
            scaleRangeG = config.scaleRangeG,
            payloadOffset = config.payloadOffset,
            timestampMs = timestampMs,
        ) ?: return listOf(
            RingSignalEvent.RawIgnored(
                opcode = data.firstOrNull()?.toInt()?.and(0xFF) ?: 0,
                note = "Too short (${data.size}B) for ${config.packetFormat.displayName} @ +${config.payloadOffset}",
            )
        )
        return listOf(RingSignalEvent.Accel(sample))
    }
}
