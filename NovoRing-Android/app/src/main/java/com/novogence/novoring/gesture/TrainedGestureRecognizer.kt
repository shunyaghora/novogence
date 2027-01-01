package com.novogence.novoring.gesture

import com.novogence.novoring.ble.AccelSample
import com.novogence.novoring.ble.SignalSource
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multi-template (5-repetition) pure-Kotlin gesture recognizer.
 *
 * Each saved gesture stores 5 recorded repetitions. We trim stillness, resample each rep
 * to a fixed length ([TEMPLATE_LENGTH]), build a consensus centroid template, and match
 * incoming accelerometer windows against all 5 prototypes + centroid using Sakoe-Chiba
 * banded DTW + warped trajectory shape similarity.
 *
 * Triggers when confidence reaches [CONFIDENCE_TRIGGER_THRESHOLD] (80%+) with re-arm
 * hysteresis ([REARM_CONFIDENCE_THRESHOLD]) and cooldown to avoid repeat firing.
 */
class TrainedGestureRecognizer(
    initialGestures: List<TrainedGesture> = emptyList(),
    private var triggerCooldownMs: Long = DEFAULT_COOLDOWN_MS,
    initialTriggerThreshold: Float = CONFIDENCE_TRIGGER_THRESHOLD,
) {
    data class EvaluationResult(
        val scores: Map<String, Float> = emptyMap(),
        val topMatch: TrainedGestureScore? = null,
        val triggered: TrainedGestureDetection? = null,
    )

    private data class CompiledGesture(
        val gesture: TrainedGesture,
        val prototypes: List<List<AccelPoint3D>>,
        val centroid: List<AccelPoint3D>,
        val windowSizes: List<Int>,
        val isDynamic: Boolean,
    )

    private var compiled: List<CompiledGesture> = emptyList()
    private val liveBuffer = ArrayDeque<AccelPoint3D>()
    private val latchedIds = mutableSetOf<String>()
    private var samplesSinceEval = 0
    private var lastTriggerMs = 0L

    var triggerThreshold: Float = initialTriggerThreshold.coerceIn(MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD)
        private set

    private val rearmThreshold: Float
        get() = (triggerThreshold - HYSTERESIS_GAP).coerceIn(0.35f, triggerThreshold - 0.05f)

    init {
        setGestures(initialGestures)
    }

    fun setTriggerThreshold(threshold: Float) {
        triggerThreshold = threshold.coerceIn(MIN_TRIGGER_THRESHOLD, MAX_TRIGGER_THRESHOLD)
    }

    fun setGestures(gestures: List<TrainedGesture>) {
        compiled = gestures
            .filter { it.enabled && it.repetitions.any { rep -> rep.size >= MIN_REP_SAMPLES } }
            .mapNotNull { compileGesture(it) }
        val activeIds = compiled.map { it.gesture.id }.toSet()
        latchedIds.retainAll(activeIds)
    }

    fun reset() {
        liveBuffer.clear()
        latchedIds.clear()
        samplesSinceEval = 0
        lastTriggerMs = 0L
    }

    fun process(sample: AccelSample, sampleRateHz: Float = 50f): EvaluationResult? {
        return processPoint(
            point = AccelPoint3D(sample.xG, sample.yG, sample.zG),
            timestampMs = sample.timestampMs,
            sampleRateHz = sampleRateHz,
            source = sample.source,
        )
    }

    fun processPoint(
        point: AccelPoint3D,
        timestampMs: Long,
        sampleRateHz: Float = 50f,
        source: SignalSource = SignalSource.BLE_RING,
    ): EvaluationResult? {
        liveBuffer.addLast(point)
        while (liveBuffer.size > MAX_LIVE_BUFFER) {
            liveBuffer.removeFirst()
        }

        if (compiled.isEmpty()) return null

        samplesSinceEval++
        val stride = if (sampleRateHz < 15f) 1 else EVAL_STRIDE_SAMPLES
        if (samplesSinceEval < stride) return null
        samplesSinceEval = 0

        val liveList = liveBuffer.toList()
        val scores = LinkedHashMap<String, Float>(compiled.size)
        var bestGesture: CompiledGesture? = null
        var bestConfidence = -1f

        val currentRearm = rearmThreshold
        for (cg in compiled) {
            val confidence = scoreGesture(liveList, cg)
            scores[cg.gesture.id] = confidence
            if (confidence < currentRearm) {
                latchedIds.remove(cg.gesture.id)
            }
            if (confidence > bestConfidence) {
                bestConfidence = confidence
                bestGesture = cg
            }
        }

        val topMatch = bestGesture?.let {
            TrainedGestureScore(
                gestureId = it.gesture.id,
                gestureName = it.gesture.name,
                confidence = bestConfidence.coerceIn(0f, 1f),
            )
        }

        var triggered: TrainedGestureDetection? = null
        if (bestGesture != null &&
            bestConfidence >= triggerThreshold &&
            bestGesture.gesture.id !in latchedIds &&
            timestampMs - lastTriggerMs >= triggerCooldownMs
        ) {
            latchedIds.add(bestGesture.gesture.id)
            lastTriggerMs = timestampMs
            triggered = TrainedGestureDetection(
                gesture = bestGesture.gesture,
                confidence = bestConfidence.coerceIn(0f, 1f),
                timestampMs = timestampMs,
                source = source,
            )
        }

        return EvaluationResult(
            scores = scores,
            topMatch = topMatch,
            triggered = triggered,
        )
    }

    private fun scoreGesture(live: List<AccelPoint3D>, cg: CompiledGesture): Float {
        if (live.size < MIN_REP_SAMPLES) return 0f
        var bestWindowScore = 0f

        for (winSize in cg.windowSizes) {
            if (live.size < winSize) continue
            val slice = live.subList(live.size - winSize, live.size)
            val candidate = resample(slice, TEMPLATE_LENGTH)
            val score = matchAgainstPrototypes(candidate, cg)
            if (score > bestWindowScore) bestWindowScore = score
        }

        if (bestWindowScore == 0f && live.size >= MIN_REP_SAMPLES) {
            val smallest = cg.windowSizes.min()
            if (live.size >= (smallest * 0.65f).toInt().coerceAtLeast(MIN_REP_SAMPLES)) {
                val candidate = resample(live, TEMPLATE_LENGTH)
                bestWindowScore = matchAgainstPrototypes(candidate, cg)
            }
        }
        return bestWindowScore
    }

    private fun matchAgainstPrototypes(candidate: List<AccelPoint3D>, cg: CompiledGesture): Float {
        var bestProto = 0f
        for (proto in cg.prototypes) {
            val s = pairSimilarity(candidate, proto, cg.isDynamic)
            if (s > bestProto) bestProto = s
        }
        val centroidSim = pairSimilarity(candidate, cg.centroid, cg.isDynamic)
        return (0.55f * bestProto + 0.45f * centroidSim).coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_TRIGGER_THRESHOLD = 0.50f
        const val MAX_TRIGGER_THRESHOLD = 0.95f
        const val CONFIDENCE_TRIGGER_THRESHOLD = 0.80f
        const val REARM_CONFIDENCE_THRESHOLD = 0.62f
        private const val HYSTERESIS_GAP = 0.18f
        const val MIN_REP_SAMPLES = 2
        const val MAX_STORED_REP_SAMPLES = 80

        private const val TEMPLATE_LENGTH = 24
        private const val DTW_BAND_WIDTH = 4
        private const val MAX_LIVE_BUFFER = 160
        private const val EVAL_STRIDE_SAMPLES = 2
        private const val DEFAULT_COOLDOWN_MS = 1_000L

        private const val POS_SIGMA_G = 0.48f
        private const val DYNAMIC_MOTION_THRESHOLD_G = 0.18f
        private const val POSE_STABILITY_LIMIT_G = 0.45f

        /**
         * Cleans a single recorded repetition:
         * - For dynamic motions, trims leading/trailing quiet padding around the gesture burst.
         * - For static poses, takes the steady middle portion to discard hand entry/exit transitions.
         * - Caps stored length to [MAX_STORED_REP_SAMPLES] for compact persistence.
         */
        fun trimAndCompactRepetition(samples: List<AccelPoint3D>): List<AccelPoint3D> {
            if (samples.size < MIN_REP_SAMPLES) return samples
            val trimmed = if (isDynamic(samples)) {
                trimDynamicBurst(samples)
            } else {
                // Static pose: keep steady middle 70% if enough samples exist.
                if (samples.size >= 10) {
                    val start = (samples.size * 0.15f).toInt()
                    val end = (samples.size * 0.85f).toInt().coerceAtLeast(start + MIN_REP_SAMPLES)
                    samples.subList(start, end.coerceAtMost(samples.size))
                } else {
                    samples
                }
            }
            return if (trimmed.size <= MAX_STORED_REP_SAMPLES) trimmed
            else resample(trimmed, MAX_STORED_REP_SAMPLES)
        }

        /**
         * Computes a 0..1 consistency score across a list of recorded repetitions
         * (average similarity of each rep against the consensus centroid).
         */
        fun computeConsistency(repetitions: List<List<AccelPoint3D>>): Float {
            val valid = repetitions.filter { it.size >= MIN_REP_SAMPLES }
            if (valid.size < 2) return if (valid.size == 1) 1f else 0f
            val resampled = valid.map { resample(it, TEMPLATE_LENGTH) }
            val centroid = computeCentroid(resampled)
            val dynamic = motionRms(centroid) >= DYNAMIC_MOTION_THRESHOLD_G
            val avg = resampled.map { pairSimilarity(it, centroid, dynamic) }.average().toFloat()
            return avg.coerceIn(0f, 1f)
        }

        /**
         * Returns the consensus (averaged) 3-axis trajectory across all repetitions for clean UI preview.
         */
        fun consensusPreview(repetitions: List<List<AccelPoint3D>>): List<AccelPoint3D> {
            val valid = repetitions.filter { it.size >= MIN_REP_SAMPLES }
            if (valid.isEmpty()) return emptyList()
            val resampled = valid.map { resample(it, TEMPLATE_LENGTH) }
            return computeCentroid(resampled)
        }

        fun isDynamic(samples: List<AccelPoint3D>): Boolean =
            motionRms(samples) >= DYNAMIC_MOTION_THRESHOLD_G

        private fun trimDynamicBurst(samples: List<AccelPoint3D>): List<AccelPoint3D> {
            if (samples.size < 10) return samples
            // Compute step-to-step change magnitude to locate active motion segment.
            val diffs = FloatArray(samples.size)
            var maxDiff = 0f
            for (i in 1 until samples.size) {
                val dx = samples[i].x - samples[i - 1].x
                val dy = samples[i].y - samples[i - 1].y
                val dz = samples[i].z - samples[i - 1].z
                val d = sqrt(dx * dx + dy * dy + dz * dz)
                diffs[i] = d
                if (d > maxDiff) maxDiff = d
            }
            if (maxDiff < 0.025f) return samples
            val activeThresh = maxOf(maxDiff * 0.25f, 0.02f)
            var firstActive = 0
            while (firstActive < samples.size && diffs[firstActive] < activeThresh) firstActive++
            var lastActive = samples.size - 1
            while (lastActive > firstActive && diffs[lastActive] < activeThresh) lastActive--

            val start = (firstActive - 1).coerceAtLeast(0)
            val end = (lastActive + 2).coerceAtMost(samples.size)
            return if (end - start >= MIN_REP_SAMPLES) samples.subList(start, end) else samples
        }

        private fun compileGesture(gesture: TrainedGesture): CompiledGesture? {
            val validReps = gesture.repetitions.filter { it.size >= MIN_REP_SAMPLES }
            if (validReps.isEmpty()) return null
            val prototypes = validReps.map { resample(it, TEMPLATE_LENGTH) }
            val centroid = computeCentroid(prototypes)
            val isDynamic = prototypes.count { motionRms(it) >= DYNAMIC_MOTION_THRESHOLD_G } >= (prototypes.size + 1) / 2

            val lengths = validReps.map { it.size.coerceIn(MIN_REP_SAMPLES, MAX_LIVE_BUFFER) }.sorted()
            val median = lengths[lengths.size / 2]
            val minLen = lengths.first()
            val maxLen = lengths.last()
            val windows = linkedSetOf(median)
            if (minLen != median) windows.add(minLen)
            if (maxLen != median) windows.add(maxLen)
            if (median >= 14) {
                windows.add((median * 0.80f).toInt().coerceAtLeast(MIN_REP_SAMPLES))
                windows.add((median * 1.20f).toInt().coerceAtMost(MAX_LIVE_BUFFER))
            }

            return CompiledGesture(
                gesture = gesture,
                prototypes = prototypes,
                centroid = centroid,
                windowSizes = windows.toList(),
                isDynamic = isDynamic,
            )
        }

        private fun computeCentroid(templates: List<List<AccelPoint3D>>): List<AccelPoint3D> {
            val count = templates.size.toFloat().coerceAtLeast(1f)
            val len = templates.first().size
            return List(len) { idx ->
                var sx = 0f; var sy = 0f; var sz = 0f
                for (t in templates) {
                    sx += t[idx].x
                    sy += t[idx].y
                    sz += t[idx].z
                }
                AccelPoint3D(sx / count, sy / count, sz / count)
            }
        }

        private fun pairSimilarity(
            candidate: List<AccelPoint3D>,
            reference: List<AccelPoint3D>,
            isDynamic: Boolean,
        ): Float {
            val (dtwRms, path) = bandedDtwWithPath(candidate, reference, DTW_BAND_WIDTH)
            val posSim = exp(-((dtwRms * dtwRms) / (2f * POS_SIGMA_G * POS_SIGMA_G)))
            return if (isDynamic) {
                val shapeSim = warpedShapeSimilarity(candidate, reference, path)
                (0.55f * posSim + 0.45f * shapeSim).coerceIn(0f, 1f)
            } else {
                val candidateMotion = motionRms(candidate)
                val stabilityPenalty = if (candidateMotion > POSE_STABILITY_LIMIT_G) {
                    val excess = candidateMotion - POSE_STABILITY_LIMIT_G
                    exp(-((excess * excess) / (2f * 0.35f * 0.35f)))
                } else {
                    1f
                }
                (posSim * stabilityPenalty).coerceIn(0f, 1f)
            }
        }

        internal fun resample(points: List<AccelPoint3D>, targetCount: Int): List<AccelPoint3D> {
            if (points.isEmpty() || targetCount <= 0) return emptyList()
            if (points.size == 1) return List(targetCount) { points[0] }
            if (points.size == targetCount) return points

            val lastIdx = points.size - 1
            return List(targetCount) { i ->
                val pos = (i.toFloat() / (targetCount - 1).coerceAtLeast(1)) * lastIdx
                val lo = pos.toInt().coerceIn(0, lastIdx)
                val hi = (lo + 1).coerceAtMost(lastIdx)
                val t = pos - lo
                val a = points[lo]
                val b = points[hi]
                AccelPoint3D(
                    x = a.x + (b.x - a.x) * t,
                    y = a.y + (b.y - a.y) * t,
                    z = a.z + (b.z - a.z) * t,
                )
            }
        }

        internal fun motionRms(points: List<AccelPoint3D>): Float {
            if (points.size < 2) return 0f
            var mx = 0f; var my = 0f; var mz = 0f
            for (p in points) {
                mx += p.x; my += p.y; mz += p.z
            }
            val n = points.size.toFloat()
            mx /= n; my /= n; mz /= n

            var sumSq = 0f
            for (p in points) {
                val dx = p.x - mx
                val dy = p.y - my
                val dz = p.z - mz
                sumSq += dx * dx + dy * dy + dz * dz
            }
            return sqrt(sumSq / n)
        }

        private fun distSq(a: AccelPoint3D, b: AccelPoint3D): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dz = a.z - b.z
            return dx * dx + dy * dy + dz * dz
        }

        private fun bandedDtwWithPath(
            a: List<AccelPoint3D>,
            b: List<AccelPoint3D>,
            bandWidth: Int,
        ): Pair<Float, List<Pair<Int, Int>>> {
            val n = a.size
            val m = b.size
            val inf = Float.POSITIVE_INFINITY
            val dp = Array(n) { FloatArray(m) { inf } }
            val parent = Array(n) { IntArray(m) { -1 } }

            for (i in 0 until n) {
                val jStart = max(0, i - bandWidth)
                val jEnd = min(m - 1, i + bandWidth)
                for (j in jStart..jEnd) {
                    val cost = distSq(a[i], b[j])
                    if (i == 0 && j == 0) {
                        dp[0][0] = cost
                        parent[0][0] = 0
                    } else {
                        var bestPrev = inf
                        var dir = 0
                        if (i > 0 && j > 0 && dp[i - 1][j - 1] < bestPrev) {
                            bestPrev = dp[i - 1][j - 1]; dir = 0
                        }
                        if (i > 0 && dp[i - 1][j] < bestPrev) {
                            bestPrev = dp[i - 1][j]; dir = 1
                        }
                        if (j > 0 && dp[i][j - 1] < bestPrev) {
                            bestPrev = dp[i][j - 1]; dir = 2
                        }
                        dp[i][j] = cost + bestPrev
                        parent[i][j] = dir
                    }
                }
            }

            val path = ArrayList<Pair<Int, Int>>(n + m)
            var i = n - 1
            var j = m - 1
            while (i >= 0 && j >= 0) {
                path.add(i to j)
                if (i == 0 && j == 0) break
                when (parent[i][j]) {
                    0 -> { i--; j-- }
                    1 -> i--
                    2 -> j--
                    else -> break
                }
            }

            val totalSq = dp[n - 1][m - 1]
            val rms = if (totalSq.isFinite() && path.isNotEmpty()) {
                sqrt(totalSq / path.size.toFloat())
            } else {
                10f
            }
            return rms to path
        }

        private fun warpedShapeSimilarity(
            a: List<AccelPoint3D>,
            b: List<AccelPoint3D>,
            path: List<Pair<Int, Int>>,
        ): Float {
            if (path.isEmpty()) return 0f
            var meanAx = 0f; var meanAy = 0f; var meanAz = 0f
            var meanBx = 0f; var meanBy = 0f; var meanBz = 0f
            for ((i, j) in path) {
                val pa = a[i]; val pb = b[j]
                meanAx += pa.x; meanAy += pa.y; meanAz += pa.z
                meanBx += pb.x; meanBy += pb.y; meanBz += pb.z
            }
            val invN = 1f / path.size.toFloat()
            meanAx *= invN; meanAy *= invN; meanAz *= invN
            meanBx *= invN; meanBy *= invN; meanBz *= invN

            var dot = 0f
            var normASq = 0f
            var normBSq = 0f
            for ((i, j) in path) {
                val dax = a[i].x - meanAx
                val day = a[i].y - meanAy
                val daz = a[i].z - meanAz
                val dbx = b[j].x - meanBx
                val dby = b[j].y - meanBy
                val dbz = b[j].z - meanBz
                dot += dax * dbx + day * dby + daz * dbz
                normASq += dax * dax + day * day + daz * daz
                normBSq += dbx * dbx + dby * dby + dbz * dbz
            }

            val normA = sqrt(normASq)
            val normB = sqrt(normBSq)
            if (normA < 1e-4f || normB < 1e-4f) return 0f

            val cosSim = (dot / (normA * normB)).coerceIn(0f, 1f)
            val energyRatio = (min(normA, normB) / max(normA, normB)).coerceIn(0f, 1f)
            return (cosSim * sqrt(energyRatio)).coerceIn(0f, 1f)
        }
    }
}
