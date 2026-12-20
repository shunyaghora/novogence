package com.novogence.novoring.ble

/**
 * Driver/coordinator abstractions for BLE ring accelerometer streaming.
 * Adapted from PulseLoopAndroid's WearableDriver.kt (CC BY 4.0) with all health/sync
 * methods removed so only raw motion/gesture transport remains.
 */
fun interface RingCommandWriter {
    fun enqueue(command: ByteArray)
}

enum class SubscriptionMode { NOTIFICATION, INDICATION }

data class RequiredSubscription(
    val uuid: String,
    val mode: SubscriptionMode,
)

interface RingDriver {
    val family: RingFamily
    val serviceUUIDs: List<String>
    val writeUUID: String?
    val notifyUUIDs: List<String>
    val requiredSubscriptionsBeforeConnected: List<RequiredSubscription> get() = emptyList()

    /** Frame a logical command payload into the wire packet format. */
    fun frame(command: ByteArray): ByteArray

    /** Commands queued immediately after notification CCCDs finish enabling. */
    fun postConnectCommands(config: RingBleConfig): List<ByteArray> = emptyList()

    /** Start live raw accelerometer streaming. Returns null if the family does not define one. */
    fun startAccelStreamCommand(): ByteArray? = null

    /** Request a single raw accelerometer sample (for polling fallback). */
    fun pollAccelSampleCommand(): ByteArray? = null

    /** Stop live raw accelerometer streaming. */
    fun stopAccelStreamCommand(): ByteArray? = null

    /** Keepalive ping payload (only required for Jring 56ff — never sent to Colmi!). */
    fun keepaliveCommand(): ByteArray? = null

    /** Keepalive interval in ms, or null if no keepalive should be sent. */
    val keepaliveIntervalMs: Long? get() = null

    /** Decode an incoming notification frame into typed accel/gesture events. */
    fun ingest(
        data: ByteArray,
        fromUuid: String,
        config: RingBleConfig,
        timestampMs: Long = System.currentTimeMillis(),
    ): List<RingSignalEvent>

    /** Optional automatic reply for handshake frames (e.g., Jring 56ff 0x4B bind flow). */
    fun handleHandshake(data: ByteArray, writer: RingCommandWriter) {}
}

/**
 * On-air advertisement metadata with little-endian company ID prepended back to manufacturer data.
 * Adapted from PulseLoopAndroid (issue #56 fix for Android ScanRecord stripping company ID).
 */
data class AdvertisementInfo(
    val serviceUUIDs: List<String>,
    val manufacturerData: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdvertisementInfo) return false
        return serviceUUIDs == other.serviceUUIDs &&
            manufacturerData.contentEquals(other.manufacturerData)
    }

    override fun hashCode(): Int =
        31 * serviceUUIDs.hashCode() + manufacturerData.contentHashCode()
}

interface RingCoordinator {
    val family: RingFamily
    fun matches(name: String?, advertisement: AdvertisementInfo): Boolean
    fun makeDriver(config: RingBleConfig): RingDriver
}

object AdvertisementMatcher {
    fun manufacturerBlocks(entries: List<Pair<Int, ByteArray>>): List<ByteArray?> {
        if (entries.isEmpty()) return listOf(null)
        return entries.map { (companyId, value) ->
            byteArrayOf(
                (companyId and 0xFF).toByte(),
                ((companyId shr 8) and 0xFF).toByte(),
            ) + value
        }
    }

    fun match(
        coordinators: List<RingCoordinator>,
        name: String?,
        serviceUUIDs: List<String>,
        manufacturerEntries: List<Pair<Int, ByteArray>>,
    ): RingFamily? {
        val blocks = manufacturerBlocks(manufacturerEntries)
        for (coordinator in coordinators) {
            for (block in blocks) {
                if (coordinator.matches(name, AdvertisementInfo(serviceUUIDs, block))) {
                    return coordinator.family
                }
            }
        }
        return null
    }
}
