package com.novogence.novoring.gesture

import com.novogence.novoring.ble.SignalSource
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin finger/hand gesture recognizer driven by [ProcessedSample] streams.
 *
 * Classifies:
 * - SINGLE_TAP, DOUBLE_TAP, TRIPLE_TAP (crisp brief impulse + multi-tap windowing)
 * - FLICK_UP, FLICK_DOWN, FLICK_LEFT, FLICK_RIGHT (dominant directional linear impulse)
 * - TWIST_CW, TWIST_CCW (gravity-vector roll delta around the finger axis)
 * - SHAKE (3+ distinct high-energy peaks within 700ms with direction reversal)
 *
 * Call [tick] periodically (e.g., every 40ms) so delayed single/double taps flush promptly
 * once the multi-tap window closes even when the hand is still.
 */
class GestureDetectorEngine(private var config: GestureConfig = GestureConfig()) {

    private var sampleCount = 0
    private var cooldownUntilMs = 0L

    // Burst capture for distinguishing crisp taps vs directional flicks.
    private var burstActive = false
    private var burstStartMs = 0L
    private var burstPeakMs = 0L
    private var burstPeakX = 0f
    private var burstPeakY = 0f
    private var burstPeakZ = 0f
    private var burstPeakMag = 0f
    private var burstMaxJerk = 0f
    private var burstSource = SignalSource.BLE_RING

    // Multi-tap state machine.
    private var pendingTapCount = 0
    private var firstTapMs = 0L
    private var lastTapMs = 0L
    private var lastTapPeakG = 0f
    private var lastTapSource = SignalSource.BLE_RING

    // Deferred high-energy flick so a 3-peak shake isn't preempted by FLICK on peak #1.
    private var pendingFlick: GestureEvent? = null
    private var pendingFlickDeadlineMs = 0L

    // Shake detection window: stores (timestampMs, dominantSignedValue).
    private data class ShakePeak(val timestampMs: Long, val sign: Int, val magG: Float)
    private val shakePeaks = ArrayDeque<ShakePeak>()
    private var lastShakePeakMs = 0L

    // Twist detection: tracks recent gravity roll angles.
    private data class RollPoint(val timestampMs: Long, val rollDeg: Float)
    private val rollHistory = ArrayDeque<RollPoint>()

    fun updateConfig(newConfig: GestureConfig) {
        config = newConfig
    }

    fun reset() {
        sampleCount = 0
        cooldownUntilMs = 0L
        clearBurst()
        clearPendingTaps()
        pendingFlick = null
        pendingFlickDeadlineMs = 0L
        shakePeaks.clear()
        lastShakePeakMs = 0L
        rollHistory.clear()
    }

    /**
     * Feed a new processed sample and return any gesture triggered immediately.
     */
    fun process(sample: ProcessedSample): GestureEvent? {
        val now = sample.timestampMs
        sampleCount++
        if (sampleCount <= WARMUP_SAMPLES) {
            rollHistory.addLast(RollPoint(now, sample.rollDeg))
            return null
        }

        // First flush any pending multi-tap sequence whose window has elapsed.
        val flushedTap = tick(now)

        // Update shake detector whenever energy crosses shake threshold.
        if (config.enableShakeGesture) {
            val shakeEvent = detectShake(sample)
            if (shakeEvent != null) return shakeEvent
        }

        // While cooling down, keep tracking roll baseline calmly but suppress impulses.
        if (now < cooldownUntilMs) {
            if (sample.linearMagnitudeG < 0.7f) {
                rollHistory.clear()
                rollHistory.addLast(RollPoint(now, sample.rollDeg))
            }
            return flushedTap
        }

        val triggerThreshold = min(config.tapThresholdG, config.flickThresholdG) * 0.9f
        val mag = sample.linearMagnitudeG

        if (!burstActive) {
            if (mag >= triggerThreshold) {
                burstActive = true
                burstStartMs = now
                burstPeakMs = now
                burstPeakX = sample.linearXG
                burstPeakY = sample.linearYG
                burstPeakZ = sample.linearZG
                burstPeakMag = mag
                burstMaxJerk = abs(sample.jerkGPerSec)
                burstSource = sample.raw.source
                return flushedTap
            }
        } else {
            if (mag > burstPeakMag) {
                burstPeakMag = mag
                burstPeakMs = now
                burstPeakX = sample.linearXG
                burstPeakY = sample.linearYG
                burstPeakZ = sample.linearZG
            }
            if (abs(sample.jerkGPerSec) > burstMaxJerk) {
                burstMaxJerk = abs(sample.jerkGPerSec)
            }
            val elapsed = now - burstStartMs
            val settled = mag < triggerThreshold * 0.45f && elapsed >= MIN_BURST_MS
            val timedOut = elapsed >= MAX_BURST_MS
            if (settled || timedOut) {
                val event = classifyBurst(now)
                clearBurst()
                if (event != null) return event
            }
            return flushedTap
        }

        if (config.enableTwistGestures) {
            val twistEvent = detectTwist(sample)
            if (twistEvent != null) return twistEvent
        }

        return flushedTap
    }

    /**
     * Flush a completed SINGLE_TAP / DOUBLE_TAP or deferred high-energy FLICK once its
     * disambiguation window passes.
     */
    fun tick(nowMs: Long): GestureEvent? {
        pendingFlick?.let { flick ->
            if (nowMs >= pendingFlickDeadlineMs) {
                pendingFlick = null
                pendingFlickDeadlineMs = 0L
                // If an oscillating reversal occurred, suppress the stale single-flick emission.
                val hasReversal = shakePeaks.any { it.sign > 0 } && shakePeaks.any { it.sign < 0 }
                if (!hasReversal) {
                    cooldownUntilMs = max(cooldownUntilMs, nowMs + (config.cooldownMs / 2L))
                    return flick
                }
            }
        }
        if (pendingTapCount == 0) return null
        val waitFrom = if (pendingTapCount == 1) firstTapMs else lastTapMs
        if (nowMs - waitFrom >= config.doubleTapWindowMs) {
            val gesture = when (pendingTapCount) {
                1 -> RingGesture.SINGLE_TAP
                2 -> RingGesture.DOUBLE_TAP
                else -> RingGesture.TRIPLE_TAP
            }
            val peak = lastTapPeakG
            val src = lastTapSource
            clearPendingTaps()
            cooldownUntilMs = max(cooldownUntilMs, nowMs + (config.cooldownMs / 2L))
            return GestureEvent(
                gesture = gesture,
                timestampMs = nowMs,
                peakG = peak,
                confidence = confidenceFromRatio(peak / config.tapThresholdG),
                source = src,
            )
        }
        return null
    }

    private fun classifyBurst(endMs: Long): GestureEvent? {
        val ax = abs(burstPeakX)
        val ay = abs(burstPeakY)
        val az = abs(burstPeakZ)
        val durationMs = (endMs - burstStartMs).coerceAtLeast(1L)

        val lateralMax = max(ax, ay)
        val isDirectionalFlick = lateralMax >= config.flickThresholdG &&
            lateralMax >= az * 0.85f &&
            (max(ax, ay) >= min(ax, ay) * 1.25f)

        if (isDirectionalFlick) {
            clearPendingTaps()
            val gesture = if (ax >= ay) {
                if (burstPeakX >= 0f) RingGesture.FLICK_RIGHT else RingGesture.FLICK_LEFT
            } else {
                if (burstPeakY >= 0f) RingGesture.FLICK_UP else RingGesture.FLICK_DOWN
            }
            val event = GestureEvent(
                gesture = gesture,
                timestampMs = endMs,
                peakG = lateralMax,
                confidence = confidenceFromRatio(lateralMax / config.flickThresholdG),
                source = burstSource,
            )
            // When a directional burst is strong enough to start a shake, hold it briefly so an
            // immediate back-and-forth reversal can promote to SHAKE instead of firing a flick.
            if (config.enableShakeGesture && burstPeakMag >= config.shakeThresholdG) {
                if (pendingFlick == null && shakePeaks.size < 2) {
                    pendingFlick = event
                    pendingFlickDeadlineMs = burstPeakMs + SHAKE_DEFER_MS
                }
                rollHistory.clear()
                return null
            }
            cooldownUntilMs = endMs + config.cooldownMs
            rollHistory.clear()
            return event
        }

        val isTapCandidate = burstPeakMag >= config.tapThresholdG &&
            (az >= config.tapThresholdG * 0.55f || durationMs <= 160L || burstMaxJerk >= config.tapThresholdG * 12f)

        if (isTapCandidate) {
            if (config.lowLatencySingleTap) {
                cooldownUntilMs = endMs + config.cooldownMs
                return GestureEvent(
                    gesture = RingGesture.SINGLE_TAP,
                    timestampMs = endMs,
                    peakG = burstPeakMag,
                    confidence = confidenceFromRatio(burstPeakMag / config.tapThresholdG),
                    source = burstSource,
                )
            }
            val now = burstPeakMs
            if (pendingTapCount == 0) {
                pendingTapCount = 1
                firstTapMs = now
                lastTapMs = now
                lastTapPeakG = burstPeakMag
                lastTapSource = burstSource
                return null
            }
            val gap = now - lastTapMs
            if (gap < MIN_INTER_TAP_MS) {
                // Rebound of the same tap — ignore.
                return null
            }
            if (gap <= config.doubleTapWindowMs) {
                pendingTapCount++
                lastTapMs = now
                lastTapPeakG = max(lastTapPeakG, burstPeakMag)
                lastTapSource = burstSource
                if (pendingTapCount >= 3) {
                    val peak = lastTapPeakG
                    val src = lastTapSource
                    clearPendingTaps()
                    cooldownUntilMs = endMs + config.cooldownMs
                    return GestureEvent(
                        gesture = RingGesture.TRIPLE_TAP,
                        timestampMs = endMs,
                        peakG = peak,
                        confidence = confidenceFromRatio(peak / config.tapThresholdG),
                        source = src,
                    )
                }
                return null
            }
        }
        return null
    }

    private fun detectShake(sample: ProcessedSample): GestureEvent? {
        val now = sample.timestampMs
        val cutoff = now - SHAKE_WINDOW_MS
        while (shakePeaks.isNotEmpty() && shakePeaks.first().timestampMs < cutoff) {
            shakePeaks.removeFirst()
        }
        if (now < cooldownUntilMs) return null
        if (sample.linearMagnitudeG < config.shakeThresholdG) return null
        if (now - lastShakePeakMs < MIN_SHAKE_PEAK_GAP_MS) return null

        val dominant = listOf(sample.linearXG, sample.linearYG, sample.linearZG)
            .maxByOrNull { abs(it) } ?: 0f
        val sign = if (dominant >= 0f) 1 else -1
        shakePeaks.addLast(ShakePeak(now, sign, sample.linearMagnitudeG))
        lastShakePeakMs = now

        val hasReversal = shakePeaks.any { it.sign > 0 } && shakePeaks.any { it.sign < 0 }
        if (shakePeaks.size >= SHAKE_REQUIRED_PEAKS && hasReversal) {
            val peakG = shakePeaks.maxOf { it.magG }
            shakePeaks.clear()
            pendingFlick = null
            pendingFlickDeadlineMs = 0L
            clearBurst()
            clearPendingTaps()
            cooldownUntilMs = now + config.cooldownMs + 280L
            rollHistory.clear()
            return GestureEvent(
                gesture = RingGesture.SHAKE,
                timestampMs = now,
                peakG = peakG,
                confidence = confidenceFromRatio(peakG / config.shakeThresholdG),
                source = sample.raw.source,
            )
        }
        return null
    }

    private fun detectTwist(sample: ProcessedSample): GestureEvent? {
        val now = sample.timestampMs
        // Ignore rapid linear motion so flicks don't masquerade as twists.
        if (sample.linearMagnitudeG > 0.9f) return null

        rollHistory.addLast(RollPoint(now, sample.rollDeg))
        val cutoff = now - TWIST_MAX_WINDOW_MS
        while (rollHistory.isNotEmpty() && rollHistory.first().timestampMs < cutoff) {
            rollHistory.removeFirst()
        }

        val candidate = rollHistory.firstOrNull { now - it.timestampMs >= TWIST_MIN_WINDOW_MS }
            ?: return null
        val delta = wrapAngleDeg(sample.rollDeg - candidate.rollDeg)
        if (abs(delta) >= config.twistAngleDeg) {
            val gesture = if (delta > 0f) RingGesture.TWIST_CW else RingGesture.TWIST_CCW
            val confidence = (abs(delta) / (config.twistAngleDeg * 1.4f)).coerceIn(0.6f, 1.0f)
            rollHistory.clear()
            rollHistory.addLast(RollPoint(now, sample.rollDeg))
            clearPendingTaps()
            cooldownUntilMs = now + config.cooldownMs + 120L
            return GestureEvent(
                gesture = gesture,
                timestampMs = now,
                peakG = abs(delta),
                confidence = confidence,
                source = sample.raw.source,
            )
        }
        return null
    }

    private fun clearBurst() {
        burstActive = false
        burstPeakMag = 0f
        burstMaxJerk = 0f
    }

    private fun clearPendingTaps() {
        pendingTapCount = 0
        firstTapMs = 0L
        lastTapMs = 0L
        lastTapPeakG = 0f
    }

    companion object {
        private const val WARMUP_SAMPLES = 3
        private const val MIN_BURST_MS = 35L
        private const val MAX_BURST_MS = 210L
        private const val MIN_INTER_TAP_MS = 95L
        private const val SHAKE_WINDOW_MS = 700L
        private const val MIN_SHAKE_PEAK_GAP_MS = 65L
        private const val SHAKE_REQUIRED_PEAKS = 3
        private const val SHAKE_DEFER_MS = 230L
        private const val TWIST_MIN_WINDOW_MS = 140L
        private const val TWIST_MAX_WINDOW_MS = 560L

        internal fun wrapAngleDeg(angle: Float): Float {
            var a = angle % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }

        private fun confidenceFromRatio(ratio: Float): Float =
            (0.55f + (ratio - 1f) * 0.35f).coerceIn(0.55f, 1.0f)
    }
}
