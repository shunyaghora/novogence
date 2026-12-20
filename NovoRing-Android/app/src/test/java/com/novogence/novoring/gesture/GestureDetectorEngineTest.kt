package com.novogence.novoring.gesture

import com.novogence.novoring.ble.AccelSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class GestureDetectorEngineTest {

    private fun runStream(
        samples: List<AccelSample>,
        config: GestureConfig = GestureConfig(),
        flushEndMs: Long? = null,
    ): List<GestureEvent> {
        val processor = SignalProcessor(config)
        val detector = GestureDetectorEngine(config)
        val events = mutableListOf<GestureEvent>()
        for (sample in samples) {
            val processed = processor.process(sample)
            detector.process(processed)?.let { events.add(it) }
        }
        if (flushEndMs != null) {
            detector.tick(flushEndMs)?.let { events.add(it) }
        }
        return events
    }

    private fun baseline(startMs: Long, count: Int, stepMs: Long = 20L): MutableList<AccelSample> =
        MutableList(count) { i -> AccelSample(startMs + i * stepMs, 0f, 0f, 1f) }

    private fun addTap(list: MutableList<AccelSample>, peakG: Float = 1.9f, stepMs: Long = 20L) {
        var t = (list.lastOrNull()?.timestampMs ?: 0L) + stepMs
        list.add(AccelSample(t, 0f, 0f, 1f + peakG * 0.65f)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f + peakG)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f + peakG * 0.35f)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f))
    }

    private fun addFlick(list: MutableList<AccelSample>, dx: Float, dy: Float, stepMs: Long = 20L) {
        var t = (list.lastOrNull()?.timestampMs ?: 0L) + stepMs
        list.add(AccelSample(t, dx * 0.6f, dy * 0.6f, 1f)); t += stepMs
        list.add(AccelSample(t, dx, dy, 1f)); t += stepMs
        list.add(AccelSample(t, dx * 0.7f, dy * 0.7f, 1f)); t += stepMs
        list.add(AccelSample(t, dx * 0.2f, dy * 0.2f, 1f)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f)); t += stepMs
        list.add(AccelSample(t, 0f, 0f, 1f))
    }

    @Test
    fun `detects single tap after window flush`() {
        val stream = baseline(0L, 15)
        addTap(stream)
        val lastT = stream.last().timestampMs
        val events = runStream(stream, flushEndMs = lastT + 600L)
        assertEquals(listOf(RingGesture.SINGLE_TAP), events.map { it.gesture })
    }

    @Test
    fun `low latency single tap emits immediately without waiting`() {
        val stream = baseline(0L, 15)
        addTap(stream)
        val events = runStream(stream, config = GestureConfig(lowLatencySingleTap = true), flushEndMs = null)
        assertEquals(listOf(RingGesture.SINGLE_TAP), events.map { it.gesture })
    }

    @Test
    fun `detects double tap and triple tap`() {
        val dbl = baseline(0L, 15)
        addTap(dbl)
        dbl.addAll(baseline(dbl.last().timestampMs + 20L, 8))
        addTap(dbl)
        val dblEvents = runStream(dbl, flushEndMs = dbl.last().timestampMs + 600L)
        assertEquals(listOf(RingGesture.DOUBLE_TAP), dblEvents.map { it.gesture })

        val trpl = baseline(0L, 15)
        addTap(trpl)
        trpl.addAll(baseline(trpl.last().timestampMs + 20L, 8))
        addTap(trpl)
        trpl.addAll(baseline(trpl.last().timestampMs + 20L, 8))
        addTap(trpl)
        val trplEvents = runStream(trpl, flushEndMs = trpl.last().timestampMs + 600L)
        assertEquals(listOf(RingGesture.TRIPLE_TAP), trplEvents.map { it.gesture })
    }

    @Test
    fun `detects directional flicks in all four directions`() {
        val cases = listOf(
            Triple(0f, 2.0f, RingGesture.FLICK_UP),
            Triple(0f, -2.0f, RingGesture.FLICK_DOWN),
            Triple(2.0f, 0f, RingGesture.FLICK_RIGHT),
            Triple(-2.0f, 0f, RingGesture.FLICK_LEFT),
        )
        for ((dx, dy, expected) in cases) {
            val stream = baseline(0L, 15)
            addFlick(stream, dx, dy)
            val events = runStream(stream, flushEndMs = stream.last().timestampMs + 600L)
            assertEquals("Expected $expected for ($dx, $dy)", listOf(expected), events.map { it.gesture })
        }
    }

    @Test
    fun `left hand mirror flips horizontal flicks`() {
        val stream = baseline(0L, 15)
        addFlick(stream, dx = 2.0f, dy = 0f)
        val cfg = GestureConfig(orientation = AxisOrientationConfig(leftHandMirror = true))
        val events = runStream(stream, config = cfg, flushEndMs = stream.last().timestampMs + 600L)
        assertEquals(listOf(RingGesture.FLICK_LEFT), events.map { it.gesture })
    }

    @Test
    fun `detects shake on three alternating high-energy peaks`() {
        val stream = baseline(0L, 15)
        var t = stream.last().timestampMs + 20L
        val pattern = listOf(2.4f, 0f, -2.4f, 0f, 2.4f)
        for (px in pattern) {
            repeat(4) {
                stream.add(AccelSample(t, px * if (it == 0) 1f else 0f, 0f, 1f))
                t += 20L
            }
        }
        val events = runStream(stream, flushEndMs = t + 600L)
        assertEquals(listOf(RingGesture.SHAKE), events.map { it.gesture })
    }

    @Test
    fun `detects twist CW and CCW via roll angle delta`() {
        val stream = mutableListOf<AccelSample>()
        // Smooth 75° rotation over 400ms (20 samples @ 20ms).
        for (i in 0..10) {
            stream.add(AccelSample(i * 20L, 0f, 0f, 1f))
        }
        for (i in 1..25) {
            val angleRad = Math.toRadians((i / 25.0) * 75.0)
            stream.add(
                AccelSample(
                    timestampMs = 200L + i * 20L,
                    xG = sin(angleRad).toFloat(),
                    yG = 0f,
                    zG = cos(angleRad).toFloat(),
                )
            )
        }
        val cwEvents = runStream(stream, config = GestureConfig(twistAngleDeg = 45f))
        assertNotNull(cwEvents.firstOrNull { it.gesture == RingGesture.TWIST_CW })

        val ccwStream = stream.map { it.copy(xG = -it.xG) }
        val ccwEvents = runStream(ccwStream, config = GestureConfig(twistAngleDeg = 45f))
        assertNotNull(ccwEvents.firstOrNull { it.gesture == RingGesture.TWIST_CCW })
    }

    @Test
    fun `calm stationary stream emits no false gestures`() {
        val stream = baseline(0L, 100)
        val events = runStream(stream, flushEndMs = 3_000L)
        assertNull(events.firstOrNull())
    }

    @Test
    fun `estimateRestBias removes small offset while preserving 1g gravity`() {
        val samples = List(20) { AccelSample(it * 20L, 0f, 0f, 1.08f) }
        val (bx, by, bz) = SignalProcessor.estimateRestBias(samples)
        assertEquals(0f, bx, 0.001f)
        assertEquals(0f, by, 0.001f)
        assertEquals(0.08f, bz, 0.001f)
    }
}
