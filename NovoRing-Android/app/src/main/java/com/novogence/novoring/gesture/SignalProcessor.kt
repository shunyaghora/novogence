package com.novogence.novoring.gesture

import com.novogence.novoring.ble.AccelSample
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Pure-Kotlin signal pre-processor for 3-axis accelerometer samples:
 * - Manual DC bias correction
 * - Handedness and axis remapping (X=horizontal, Y=vertical, Z=tap normal)
 * - Sample-rate-adaptive exponential low-pass gravity separation
 * - Linear acceleration magnitude, jerk, roll angle, and measured sample rate (Hz)
 */
class SignalProcessor(private var config: GestureConfig = GestureConfig()) {

    private var initialized = false
    private var lastTimestampMs = 0L
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 1f
    private var prevLinearMag = 0f
    private val recentTimestamps = ArrayDeque<Long>()

    fun updateConfig(newConfig: GestureConfig) {
        config = newConfig
    }

    fun reset() {
        initialized = false
        lastTimestampMs = 0L
        gravityX = 0f
        gravityY = 0f
        gravityZ = 1f
        prevLinearMag = 0f
        recentTimestamps.clear()
    }

    fun process(sample: AccelSample): ProcessedSample {
        val (mx, my, mz) = remapAxes(
            x = sample.xG - config.biasXG,
            y = sample.yG - config.biasYG,
            z = sample.zG - config.biasZG,
            orientation = config.orientation,
        )

        val dtSec = if (!initialized || sample.timestampMs - lastTimestampMs > GAP_RESET_MS) {
            initialized = true
            gravityX = mx
            gravityY = my
            gravityZ = mz
            prevLinearMag = 0f
            0.02f
        } else {
            ((sample.timestampMs - lastTimestampMs).coerceIn(4L, 1_000L)) / 1000f
        }
        lastTimestampMs = sample.timestampMs

        // Low-pass filter time constant τ = 0.18s tracks wrist twists smoothly while
        // preserving sharp tap/flick peaks across 10–200 Hz streams.
        val alpha = exp(-dtSec / GRAVITY_TAU_SEC)
        gravityX = alpha * gravityX + (1f - alpha) * mx
        gravityY = alpha * gravityY + (1f - alpha) * my
        gravityZ = alpha * gravityZ + (1f - alpha) * mz

        val lx = mx - gravityX
        val ly = my - gravityY
        val lz = mz - gravityZ
        val linearMag = sqrt(lx * lx + ly * ly + lz * lz)
        val jerk = (linearMag - prevLinearMag) / dtSec
        prevLinearMag = linearMag

        val rollDeg = (atan2(gravityX.toDouble(), gravityZ.toDouble()) * (180.0 / PI)).toFloat()
        val rateHz = updateSampleRate(sample.timestampMs)

        return ProcessedSample(
            timestampMs = sample.timestampMs,
            raw = sample,
            mappedXG = mx,
            mappedYG = my,
            mappedZG = mz,
            gravityXG = gravityX,
            gravityYG = gravityY,
            gravityZG = gravityZ,
            linearXG = lx,
            linearYG = ly,
            linearZG = lz,
            linearMagnitudeG = linearMag,
            jerkGPerSec = jerk,
            rollDeg = rollDeg,
            sampleRateHz = rateHz,
        )
    }

    private fun updateSampleRate(timestampMs: Long): Float {
        recentTimestamps.addLast(timestampMs)
        val cutoff = timestampMs - RATE_WINDOW_MS
        while (recentTimestamps.isNotEmpty() && recentTimestamps.first() < cutoff) {
            recentTimestamps.removeFirst()
        }
        if (recentTimestamps.size < 2) return 0f
        val spanMs = (recentTimestamps.last() - recentTimestamps.first()).coerceAtLeast(1L)
        return ((recentTimestamps.size - 1) * 1000f) / spanMs.toFloat()
    }

    companion object {
        private const val GRAVITY_TAU_SEC = 0.18f
        private const val GAP_RESET_MS = 1_500L
        private const val RATE_WINDOW_MS = 1_500L

        fun remapAxes(
            x: Float,
            y: Float,
            z: Float,
            orientation: AxisOrientationConfig,
        ): Triple<Float, Float, Float> {
            fun pick(slot: AxisSlot): Float = when (slot) {
                AxisSlot.X -> x
                AxisSlot.Y -> y
                AxisSlot.Z -> z
            }
            var ox = pick(orientation.horizontalAxis)
            var oy = pick(orientation.verticalAxis)
            var oz = pick(orientation.tapAxis)
            if (orientation.invertX) ox = -ox
            if (orientation.invertY) oy = -oy
            if (orientation.invertZ) oz = -oz
            if (orientation.leftHandMirror) ox = -ox
            return Triple(ox, oy, oz)
        }

        /**
         * Estimate resting accelerometer offset from a set of still samples (assumes flat +1g on Z,
         * or leaves gravity untouched by subtracting only small sensor bias relative to unit length).
         */
        fun estimateRestBias(samples: List<AccelSample>): Triple<Float, Float, Float> {
            if (samples.isEmpty()) return Triple(0f, 0f, 0f)
            val meanX = samples.map { it.xG }.average().toFloat()
            val meanY = samples.map { it.yG }.average().toFloat()
            val meanZ = samples.map { it.zG }.average().toFloat()
            val norm = sqrt(meanX * meanX + meanY * meanY + meanZ * meanZ)
            if (norm < 0.2f) return Triple(meanX, meanY, meanZ)
            // Keep unit gravity vector intact; remove only offset magnitude deviation from 1.0g.
            val scaleError = (norm - 1f) / norm
            return Triple(meanX * scaleError, meanY * scaleError, meanZ * scaleError)
        }
    }
}
