package com.novogence.novoring.gesture

import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TrainedGestureRecognizerTest {

    private fun poseSamples(x: Float, y: Float, z: Float, count: Int = 25): List<AccelPoint3D> =
        List(count) { i ->
            val jitter = ((i % 3) - 1) * 0.015f
            AccelPoint3D(x + jitter, y - jitter, z + jitter * 0.5f)
        }

    private fun twistSamples(clockwise: Boolean, count: Int = 30, maxDeg: Double = 85.0): List<AccelPoint3D> {
        val dir = if (clockwise) 1.0 else -1.0
        return List(count) { i ->
            val frac = i.toDouble() / (count - 1).coerceAtLeast(1)
            val rad = Math.toRadians(dir * frac * maxDeg)
            AccelPoint3D(
                x = sin(rad).toFloat(),
                y = 0f,
                z = cos(rad).toFloat(),
            )
        }
    }

    private fun makeGesture(
        id: String,
        name: String,
        samples: List<AccelPoint3D>,
        actions: List<ActionBinding> = emptyList(),
        enabled: Boolean = true,
    ): TrainedGesture = TrainedGesture(
        id = id,
        name = name,
        samples = samples,
        sampleRateHz = 50f,
        durationMs = samples.size * 20L,
        createdAtMs = 1_000L,
        actions = actions,
        enabled = enabled,
    )

    @Test
    fun `recognizes trained pose gestures point up and tilt left above 80 percent`() {
        val pointUp = makeGesture("up", "Point Up", poseSamples(0f, 1f, 0f, count = 26))
        val tiltLeft = makeGesture("left", "Tilt Left", poseSamples(-0.92f, 0f, 0.39f, count = 26))
        val recognizer = TrainedGestureRecognizer(listOf(pointUp, tiltLeft), triggerCooldownMs = 500L)

        // Feed resting flat stream (0, 0, 1) — should not match either gesture.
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

        // Perform "Point Up" with slight realistic tilt error (~10 deg).
        var triggeredUp: TrainedGestureDetection? = null
        repeat(30) {
            val res = recognizer.processPoint(AccelPoint3D(0.05f, 0.98f, 0.17f), t)
            if (res?.triggered != null) triggeredUp = res.triggered
            t += 20L
        }
        assertNotNull("Expected Point Up to trigger at 80%+", triggeredUp)
        assertEquals("Point Up", triggeredUp!!.gesture.name)
        assertTrue(triggeredUp!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)

        // Perform "Tilt Left" after cooldown.
        t += 600L
        var triggeredLeft: TrainedGestureDetection? = null
        repeat(30) {
            val res = recognizer.processPoint(AccelPoint3D(-0.90f, 0.04f, 0.43f), t)
            if (res?.triggered != null) triggeredLeft = res.triggered
            t += 20L
        }
        assertNotNull("Expected Tilt Left to trigger at 80%+", triggeredLeft)
        assertEquals("Tilt Left", triggeredLeft!!.gesture.name)
        assertTrue(triggeredLeft!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)
    }

    @Test
    fun `recognizes dynamic twist clockwise and rejects counterclockwise or still hand`() {
        val twistCw = makeGesture("cw", "Twist Clockwise", twistSamples(clockwise = true, count = 28))
        assertTrue(TrainedGestureRecognizer.isDynamicGesture(twistCw.samples))

        val recognizer = TrainedGestureRecognizer(listOf(twistCw), triggerCooldownMs = 500L)

        // Resting flat still hand should stay well below 80%.
        var t = 0L
        var maxStillScore = 0f
        repeat(35) {
            val res = recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t)
            res?.scores?.get("cw")?.let { if (it > maxStillScore) maxStillScore = it }
            assertNull(res?.triggered)
            t += 20L
        }
        assertTrue("Still hand score was $maxStillScore", maxStillScore < 0.65f)

        // Counter-clockwise twist should NOT trigger clockwise template.
        var maxCcwScore = 0f
        for (p in twistSamples(clockwise = false, count = 28)) {
            val res = recognizer.processPoint(p, t)
            res?.scores?.get("cw")?.let { if (it > maxCcwScore) maxCcwScore = it }
            assertNull("CCW must not trigger CW", res?.triggered)
            t += 20L
        }
        assertTrue("CCW score was $maxCcwScore", maxCcwScore < 0.65f)

        // Slightly faster clockwise twist (23 samples instead of 28) should align via DTW & trigger 80%+.
        t += 600L
        var triggeredCw: TrainedGestureDetection? = null
        for (p in twistSamples(clockwise = true, count = 23)) {
            val res = recognizer.processPoint(p, t)
            if (res?.triggered != null) triggeredCw = res.triggered
            t += 20L
        }
        assertNotNull("Expected Twist Clockwise to trigger at 80%+", triggeredCw)
        assertEquals("Twist Clockwise", triggeredCw!!.gesture.name)
        assertTrue(triggeredCw!!.confidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD)
    }

    @Test
    fun `hysteresis prevents continuous trigger spam while holding a pose and rearms after release`() {
        val pointUp = makeGesture("up", "Point Up", poseSamples(0f, 1f, 0f, count = 20))
        val recognizer = TrainedGestureRecognizer(listOf(pointUp), triggerCooldownMs = 300L)

        var t = 0L
        val triggers = mutableListOf<TrainedGestureDetection>()

        // Hold Point Up for 3 seconds (150 samples @ 20ms) — should trigger ONLY once!
        repeat(150) {
            recognizer.processPoint(AccelPoint3D(0f, 1f, 0f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(1, triggers.size)

        // Return to neutral flat pose (confidence drops below 65% re-arm threshold).
        repeat(30) {
            recognizer.processPoint(AccelPoint3D(0f, 0f, 1f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(1, triggers.size)

        // Perform Point Up again — should trigger a second time!
        repeat(30) {
            recognizer.processPoint(AccelPoint3D(0f, 1f, 0f), t)?.triggered?.let { triggers.add(it) }
            t += 20L
        }
        assertEquals(2, triggers.size)
    }

    @Test
    fun `disabled trained gestures are ignored during evaluation`() {
        val disabled = makeGesture("up", "Point Up", poseSamples(0f, 1f, 0f, count = 20), enabled = false)
        val recognizer = TrainedGestureRecognizer(listOf(disabled))
        var t = 0L
        repeat(30) {
            val res = recognizer.processPoint(AccelPoint3D(0f, 1f, 0f), t)
            assertNull(res)
            t += 20L
        }
    }

    @Test
    fun `TrainedGesture JSON serialization round-trips actions and samples`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val gesture = makeGesture(
            id = "g-1",
            name = "Point Up",
            samples = poseSamples(0f, 1f, 0f, count = 25),
            actions = listOf(
                ActionBinding(ActionType.SCROLL_UP),
                ActionBinding(ActionType.OPEN_APP, targetPackage = "com.example.app", targetAppLabel = "Example"),
                ActionBinding(ActionType.TAP_CUSTOM_POINT, customXPercent = 0.25f, customYPercent = 0.75f),
            ),
        )
        val encoded = json.encodeToString(listOf(gesture))
        val decoded = json.decodeFromString<List<TrainedGesture>>(encoded)
        assertEquals(1, decoded.size)
        assertEquals(gesture, decoded.first())
        assertFalse(TrainedGestureRecognizer.isDynamicGesture(decoded.first().samples))
    }
}
