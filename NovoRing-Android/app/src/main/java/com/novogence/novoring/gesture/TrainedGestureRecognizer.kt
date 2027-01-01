package com.novogence.novoring.gesture

import com.novogence.novoring.ble.SignalSource
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Real-time pure-Kotlin recognizer for user-trained 3-axis accelerometer gestures.
 *
 * Uses bias-corrected, axis-remapped 3-axis vectors (preserving gravity + linear motion)
 * so both orientation poses (e.g. "point up", "tilt left") and dynamic motion trajectories
 * (e.g. "twist clockwise", flicks, waves) are accurately matched.
 *
 * Matching combines:
 * - Sakoe-Chiba banded Dynamic Time Warping (DTW) RMS distance on fixed-length resampled paths
 * - Zero-mean warped trajectory cosine similarity + energy ratio for dynamic gestures
 * - Stability penalty for static pose gestures so violent shakes don't spuriously match a pose
 *
 * Triggers emit when a gesture reaches [CONFIDENCE_TRIGGER_THRESHOLD] (80%+) and use
 * re-arm hysteresis ([REARM_CONFIDENCE_THRESHOLD]) plus cooldown to avoid repeat spam.
 */
class TrainedGestureRecognizer(
    initialGestures: List<TrainedGesture> = emptyList(),
    private var triggerCooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    data class EvaluationResult(
        val scores: Map<String, Float> = emptyMap(),
        val topMatch: TrainedGestureScore? = null,
        val triggered: TrainedGestureDetection? = null,
    )

    private data class CompiledTemplate(
        val gesture: TrainedGesture,
        val resampled: List<AccelPoint3D>,
        val windowSizes: List<Int>,
        val motionRms: Float,
        val isDynamic: Boolean,
    )

    private var templates: List<CompiledTemplate> = emptyList()
    private val liveBuffer = ArrayDeque<AccelPoint3D>()
    private val latchedIds = mutableSetOf<String>()
    private var samplesSinceEval = 0
    private var lastTriggerMs = 0L

    init {
        setGestures(initialGestures)
    }

    fun setGestures(gestures: List<TrainedGesture>) {
        templates = gestures
            .filter { it.enabled && it.samples.size >= MIN_SAVE_SAMPLES }
            .map { compileTemplate(it) }
        val activeIds = templates.map { it.gesture.id }.toSet()
        latchedIds.retainAll(activeIds)
    }

    fun setCooldownMs(cooldownMs: Long) {
        triggerCooldownMs = cooldownMs.coerceAtLeast(300L)
    }

    fun reset() {
        liveBuffer.clear()
        latchedIds.clear()
        samplesSinceEval = 0
        lastTriggerMs = 0L
    }

    fun process(sample: ProcessedSample): EvaluationResult? {
        val point = AccelPoint3D(sample.mappedXG, sample.mappedYG, sample.mappedZG)
        return processPoint(
            point = point,
            timestampMs = sample.timestampMs,
            sampleRateHz = sample.sampleRateHz,
            source = sample.raw.source,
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

        if (templates.isEmpty()) return null

        samplesSinceEval++
        val evalStride = if (sampleRateHz in 0.1f..15f) 1 else EVAL_STRIDE_SAMPLES
        if (samplesSinceEval < evalStride) return null
        samplesSinceEval = 0

        val bufferList = liveBuffer.toList()
        val scores = LinkedHashMap<String, Float>(templates.size)
        var bestTemplate: CompiledTemplate? = null
        var bestConfidence = -1f

        for (template in templates) {
            val confidence = scoreTemplate(bufferList, template)
            scores[template.gesture.id] = confidence
            if (confidence < REARM_CONFIDENCE_THRESHOLD) {
                latchedIds.remove(template.gesture.id)
            }
            if (confidence > bestConfidence) {
                bestConfidence = confidence
                bestTemplate = template
            }
        }

        val topMatch = bestTemplate?.let {
            TrainedGestureScore(
                gestureId = it.gesture.id,
                gestureName = it.gesture.name,
                confidence = bestConfidence.coerceIn(0f, 1f),
            )
        }

        var triggered: TrainedGestureDetection? = null
        if (bestTemplate != null &&
            bestConfidence >= CONFIDENCE_TRIGGER_THRESHOLD &&
            bestTemplate.gesture.id !in latchedIds &&
            timestampMs - lastTriggerMs >= triggerCooldownMs
        ) {
            latchedIds.add(bestTemplate.gesture.id)
            lastTriggerMs = timestampMs
            triggered = TrainedGestureDetection(
                gesture = bestTemplate.gesture,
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

    private fun scoreTemplate(live: List<AccelPoint3D>, template: CompiledTemplate): Float {
        if (live.size < MIN_LIVE_WINDOW_SAMPLES) return 0f

        var best = 0f
        for (winSize in template.windowSizes) {
            if (live.size < winSize) continue
            val slice = live.subList(live.size - winSize, live.size)
            val candidate = resample(slice, TEMPLATE_LENGTH)
            val score = computeSimilarity(candidate, template)
            if (score > best) best = score
        }

        // Allow early partial match if buffer has grown past MIN_LIVE_WINDOW_SAMPLES
        // but hasn't reached the smallest nominal window yet.
        if (best == 0f && live.size >= MIN_LIVE_WINDOW_SAMPLES && live.size < template.windowSizes.min()) {
            val minNeeded = (template.windowSizes.min() * 0.65f).toInt().coerceAtLeast(MIN_LIVE_WINDOW_SAMPLES)
            if (live.size >= minNeeded) {
                val candidate = resample(live, TEMPLATE_LENGTH)
                best = computeSimilarity(candidate, template)
            }
        }
        return best
    }

    private fun computeSimilarity(candidate: List<AccelPoint3D>, template: CompiledTemplate): Float {
        val ref = template.resampled
        val (dtwRms, path) = bandedDtwWithPath(candidate, ref, DTW_BAND_WIDTH)
        val posSim = exp(-((dtwRms * dtwRms) / (2f * POS_SIGMA_G * POS_SIGMA_G)))

        return if (template.isDynamic) {
            val shapeSim = warpedShapeSimilarity(candidate, ref, path)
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

    companion object {
        const val CONFIDENCE_TRIGGER_THRESHOLD = 0.80f
        const val REARM_CONFIDENCE_THRESHOLD = 0.65f
        const val MIN_SAVE_SAMPLES = 5
        const val RECOMMENDED_MIN_SAMPLES = 20
        const val RECOMMENDED_TARGET_SAMPLES = 30
        const val MAX_STORED_SAMPLES = 180

        private const val TEMPLATE_LENGTH = 24
        private const val DTW_BAND_WIDTH = 4
        private const val MAX_LIVE_BUFFER = 180
        private const val MIN_LIVE_WINDOW_SAMPLES = 5
        private const val EVAL_STRIDE_SAMPLES = 2
        private const val DEFAULT_COOLDOWN_MS = 1_000L

        private const val POS_SIGMA_G = 0.48f
        private const val DYNAMIC_MOTION_THRESHOLD_G = 0.18f
        private const val POSE_STABILITY_LIMIT_G = 0.45f

        /**
         * Returns true if the recorded gesture has significant motion variance
         * (e.g., twist, wave, flick) vs. a predominantly static orientation pose
         * (e.g., point up, tilt left).
         */
        fun isDynamicGesture(samples: List<AccelPoint3D>): Boolean =
            motionRms(samples) >= DYNAMIC_MOTION_THRESHOLD_G

        /**
         * Downsamples a very long recording cleanly to at most [MAX_STORED_SAMPLES] points
         * so SharedPreferences storage stays compact.
         */
        fun compactSamplesForStorage(samples: List<AccelPoint3D>): List<AccelPoint3D> =
            if (samples.size <= MAX_STORED_SAMPLES) samples else resample(samples, MAX_STORED_SAMPLES)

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
            var mx = 0f
            var my = 0f
            var mz = 0f
            for (p in points) {
                mx += p.x
                my += p.y
                mz += p.z
            }
            val n = points.size.toFloat()
            mx /= n
            my /= n
            mz /= n

            var sumSq = 0f
            for (p in points) {
                val dx = p.x - mx
                val dy = p.y - my
                val dz = p.z - mz
                sumSq += dx * dx + dy * dy + dz * dz
            }
            return sqrt(sumSq / n)
        }

        private fun compileTemplate(gesture: TrainedGesture): CompiledTemplate {
            val resampled = resample(gesture.samples, TEMPLATE_LENGTH)
            val motion = motionRms(resampled)
            val nominal = gesture.samples.size.coerceIn(MIN_LIVE_WINDOW_SAMPLES, MAX_LIVE_BUFFER)
            val candidates = linkedSetOf(nominal)
            if (nominal >= 16) {
                candidates.add((nominal * 0.78f).toInt().coerceAtLeast(MIN_LIVE_WINDOW_SAMPLES))
                candidates.add((nominal * 1.22f).toInt().coerceAtMost(MAX_LIVE_BUFFER))
            }
            return CompiledTemplate(
                gesture = gesture,
                resampled = resampled,
                windowSizes = candidates.toList(),
                motionRms = motion,
                isDynamic = motion >= DYNAMIC_MOTION_THRESHOLD_G,
            )
        }

        private fun distSq(a: AccelPoint3D, b: AccelPoint3D): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dz = a.z - b.z
            return dx * dx + dy * dy + dz * dz
        }

        /**
         * Sakoe-Chiba banded DTW returning (RMS distance along optimal path, path index pairs).
         */
        private fun bandedDtwWithPath(
            a: List<AccelPoint3D>,
            b: List<AccelPoint3D>,
            bandWidth: Int,
        ): Pair<Float, List<Pair<Int, Int>>> {
            val n = a.size
            val m = b.size
            val inf = Float.POSITIVE_INFINITY
            val dp = Array(n) { FloatArray(m) { inf } }
            val parent = Array(n) { IntArray(m) { -1 } } // 0=diag, 1=up(i-1,j), 2=left(i,j-1)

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
                            bestPrev = dp[i - 1][j - 1]
                            dir = 0
                        }
                        if (i > 0 && dp[i - 1][j] < bestPrev) {
                            bestPrev = dp[i - 1][j]
                            dir = 1
                        }
                        if (j > 0 && dp[i][j - 1] < bestPrev) {
                            bestPrev = dp[i][j - 1]
                            dir = 2
                        }
                        dp[i][j] = cost + bestPrev
                        parent[i][j] = dir
                    }
                }
            }

            // Backtrack optimal path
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

        /**
         * Computes zero-mean cosine similarity * sqrt(energy ratio) along the DTW alignment path
         * so a still hand or opposite-direction movement cannot falsely match a dynamic gesture.
         */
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
