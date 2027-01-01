package com.novogence.novoring.gesture

import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TrainedGestureRecognizerTest {

    private fun poseRep(x: Float, y: Float, z: Float, count: Int = 24, noise: Float = 0.015f): List<AccelPoint3D> =
        List(count) { i ->
            val d = ((i % 3) - 1) * noise
            AccelPoint3D(x + d, y - d, z + d * 0.5f)
        }

    private fun twistRep(clockwise: Boolean, count: Int = 26, maxDeg: Double = 85.0): List<AccelPoint3D> {
        val dir = if (clockwise) 1.0 else -1.0
        return List(count) { i ->
            val frac = i.toDouble() / (count - 1).coerceAtLeast(1)
            val rad = Math.toRadians(dir * frac * maxDeg)
            AccelPoint3D(x = sin(rad).toFloat(), y = 0f, z = cos(rad).toFloat())
        }
    }

    private fun fiveReps(builder: (Int) -> List<AccelPoint3D>): List<List<AccelPoint3D>> =
        List(5) { idx -> TrainedGestureRecognizer.trimAndCompactRepetition(builder(idx)) }

    private fun makeGesture(
        id: String,
        name: String,
        reps: List<List<AccelPoint3D>>,
        action: ActionBinding = ActionBinding(ActionType.SCROLL_DOWN),
        enabled: Boolean = true,
    ): TrainedGesture = TrainedGesture(
        id = id,
        name = name,
        repetitions = reps,
        action = action,
        enabled = enabled,
        createdAtMs = 1_000L,
    )

    @Test
    fun `5-rep pose gestures recognize Point Up and Tilt Left above 80 percent`() {
        val upReps = fiveReps { idx -> poseRep(0f, 0.98f + idx * 0.005f, 0.08f, count = 25) }
        val leftReps = fiveReps { idx -> poseRep(-0.92f + idx * 0.01f, 0f, 0.38f, count = 25) }
        assertTrue(TrainedGestureRecognizer.computeConsistency(upReps) >= 0.90f)

        val pointUp = makeGesture("up", "Point Up", upReps)
        val tiltLeft = makeGesture("left", "Tilt Left", leftReps)
        val recognizer = TrainedGestureRecognizer(listOf(pointUp, tiltLeft), triggerCooldownMs = 500L)

        // Flat resting hand should not match either gesture.
        var t = 0L
        var lastEval: TrainedGestureRecognizer.EvaluationResult? = null
        repeat(30) {
            recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t)?.let { lastEval = it }
            t += 20L
        }
        assertNotNull(lastEval)
        assertNull(lastEval?.triggered)
        assertTrue((lastEval?.scores?.get("up") ?: 1f) < 0.3f)
        assertTrue((lastEval?.scores?.get("left") ?: 1f) < 0.3f)

        // Perform Point Up -> should trigger above 80%.
        var triggeredUp: TrainedGestureDetection? = null
        repeat(30) {
            val res = recognizer.processPoint(AccelPoint3D(0.04f, 0.97f, 0.18f), t)
            if (res?.triggered != null) triggeredUp = res.triggered
            t += 20L
        }
        assertNotNull(triggeredUp)
        assertEquals("Point Up", triggeredUp!!.gesture.name)
        assertTrue(triggeredUp!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)

        // Perform Tilt Left -> should trigger above 80%.
        t += 600L
        var triggeredLeft: TrainedGestureDetection? = null
        repeat(30) {
            val res = recognizer.processPoint(AccelPoint3D(-0.90f, 0.04f, 0.43f), t)
            if (res?.triggered != null) triggeredLeft = res.triggered
            t += 20L
        }
        assertNotNull(triggeredLeft)
        assertEquals("Tilt Left", triggeredLeft!!.gesture.name)
        assertTrue(triggeredLeft!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)
    }

    @Test
    fun `5-rep dynamic twist trims leading pause, matches varying speeds, and rejects CCW or still`() {
        val cwReps = fiveReps { idx ->
            // Simulate realistic pause padding before and after the gesture burst.
            val padBefore = List(8) { AccelPoint3D(0f, 0f, 1f) }
            val burst = twistRep(clockwise = true, count = 22 + idx * 2, maxDeg = 80.0 + idx * 3.0)
            val padAfter = List(8) { burst.last() }
            padBefore + burst + padAfter
        }
        assertTrue(TrainedGestureRecognizer.computeConsistency(cwReps) >= 0.85f)

        val twistCw = makeGesture("cw", "Twist Clockwise", cwReps)
        val recognizer = TrainedGestureRecognizer(listOf(twistCw), triggerCooldownMs = 500L)

        // Still hand must not trigger.
        var t = 0L
        repeat(35) {
            val res = recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t)
            assertNull(res?.triggered)
            t += 20L
        }

        // Counter-clockwise twist must not trigger clockwise gesture.
        for (p in twistRep(clockwise = false, count = 26)) {
            val res = recognizer.processPoint(p, t)
            assertNull("CCW must not trigger CW", res?.triggered)
            t += 20L
        }

        // Live clockwise twist at a slightly different speed should match >= 80%.
        t += 600L
        var triggeredCw: TrainedGestureDetection? = null
        for (p in twistRep(clockwise = true, count = 24, maxDeg = 85.0)) {
            val res = recognizer.processPoint(p, t)
            if (res?.triggered != null) triggeredCw = res.triggered
            t += 20L
        }
        assertNotNull("Expected Twist Clockwise to trigger", triggeredCw)
        assertEquals("Twist Clockwise", triggeredCw!!.gesture.name)
        assertTrue(triggeredCw!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)
    }

    @Test
    fun `hysteresis prevents spam while holding pose and rearms after release`() {
        val upReps = fiveReps { poseRep(0f, 1f, 0f, count = 20) }
        val pointUp = makeGesture("up", "Point Up", upReps)
        val recognizer = TrainedGestureRecognizer(listOf(pointUp), triggerCooldownMs = 300L)

        var t = 0L
        val triggers = mutableListOf<TrainedGestureDetection>()

        repeat(140) {
            recognizer.processPoint(AccelPoint3D(0f, 1f, 0f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(1, triggers.size)

        repeat(30) {
            recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(1, triggers.size)

        repeat(30) {
            recognizer.processPoint(AccelPoint3D(0f, 1f, 0f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(2, triggers.size)
    }

    @Test
    fun `TrainedGesture JSON serialization round-trips 5 repetitions and assigned action`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val gesture = makeGesture(
            id = "g-1",
            name = "Open Music",
            reps = fiveReps { poseRep(0f, 1f, 0f, count = 18) },
            action = ActionBinding(ActionType.OPEN_APP, targetPackage = "com.example.music", targetAppLabel = "Music"),
        )
        val encoded = json.encodeToString(listOf(gesture))
        val decoded = json.decodeFromString<List<TrainedGesture>>(encoded)
        assertEquals(1, decoded.size)
        assertEquals(gesture, decoded.first())
    }

    @Test
    fun `low-rate 1 Hz ring captures 2-sample repetitions and recognizes reliably`() {
        val lowRateReps = fiveReps { idx ->
            listOf(
                AccelPoint3D(0.02f * idx, 0.96f, 0.15f),
                AccelPoint3D(-0.02f * idx, 0.98f, 0.12f),
            )
        }
        assertTrue(TrainedGestureRecognizer.computeConsistency(lowRateReps) >= 0.90f)

        val gesture = makeGesture("low-up", "Raise Hand", lowRateReps)
        val recognizer = TrainedGestureRecognizer(listOf(gesture), triggerCooldownMs = 500L)

        var t = 0L
        // Resting hand at 1 Hz must not trigger.
        repeat(4) {
            val res = recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t, sampleRateHz = 1.0f)
            assertNull(res?.triggered)
            t += 1_000L
        }

        // Raised hand at 1 Hz should trigger within 2 samples.
        var detected: TrainedGestureDetection? = null
        repeat(3) {
            val res = recognizer.processPoint(AccelPoint3D(0.01f, 0.97f, 0.14f), t, sampleRateHz = 1.0f)
            if (res?.triggered != null) detected = res.triggered
            t += 1_000L
        }
        assertNotNull("Expected 1 Hz gesture to trigger", detected)
        assertEquals("Raise Hand", detected!!.gesture.name)
        assertTrue(detected!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)
    }

    @Test
    fun `configurable match threshold and custom repetition counts work cleanly`() {
        // Record with only 3 repetitions (custom sample size)
        val threeReps = List(3) { idx ->
            TrainedGestureRecognizer.trimAndCompactRepetition(poseRep(0f, 1.0f, 0.0f + idx * 0.01f, count = 20))
        }
        val gesture = makeGesture("tilt", "Custom Tilt", threeReps)

        // With strict 90% threshold, an off-axis pose (~75% match) must NOT trigger.
        val strict = TrainedGestureRecognizer(
            initialGestures = listOf(gesture),
            triggerCooldownMs = 200L,
            initialTriggerThreshold = 0.90f,
        )
        var t = 0L
        var offAxisScore = 0f
        repeat(24) {
            val res = strict.processPoint(AccelPoint3D(0.26f, 0.88f, 0.25f), t)
            if (res != null) {
                offAxisScore = res.scores["tilt"] ?: 0f
                assertNull("Should not trigger at 90% threshold", res.triggered)
            }
            t += 20L
        }
        assertTrue("Expected intermediate score in 0.60..0.89, got $offAxisScore", offAxisScore in 0.60f..0.89f)

        // Lowering match threshold to 60% live allows that same pose to trigger immediately.
        strict.setTriggerThreshold(0.60f)
        var triggeredAfterLowering: TrainedGestureDetection? = null
        repeat(24) {
            val res = strict.processPoint(AccelPoint3D(0.26f, 0.88f, 0.25f), t)
            if (res?.triggered != null) triggeredAfterLowering = res.triggered
            t += 20L
        }
        assertNotNull("Expected gesture to trigger after lowering threshold to 60%", triggeredAfterLowering)
        assertTrue(triggeredAfterLowering!!.confidence >= 0.60f)
    }
}
