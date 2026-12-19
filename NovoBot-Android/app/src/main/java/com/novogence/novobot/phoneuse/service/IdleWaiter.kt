package com.novogence.novobot.phoneuse.service

import com.novogence.novobot.phoneuse.screen.TreeCompressor
import kotlinx.coroutines.delay

enum class Settled { NO_CHANGE, QUIET, STABLE, ANIMATED, CAP }

data class SettlePolicy(
    val firstEventMs: Long = 600,
    val quietMs: Long = 150,
    val capMs: Long = 1500,
    val stableGapMs: Long = 120,
    val animatedCapMs: Long = 700,
    val sampleFromMs: Long = 0,
) {
    fun decide(start: Long, now: Long, lastEvent: Long?, waitForChange: Boolean): Settled? {
        val elapsed = now - start
        if (elapsed >= capMs) return Settled.CAP
        if (lastEvent == null) {
            return when {
                waitForChange -> if (elapsed >= firstEventMs) Settled.NO_CHANGE else null
                else -> if (elapsed >= quietMs) Settled.QUIET else null
            }
        }
        return if (now - lastEvent >= quietMs) Settled.QUIET else null
    }

    fun scaled(scale: Double): SettlePolicy {
        if (scale == 1.0) return this
        fun ms(v: Long, s: Double) = Math.round(v * s)
        val gaps = maxOf(scale, 1.0)
        return SettlePolicy(
            ms(firstEventMs, scale), ms(quietMs, gaps), ms(capMs, scale), ms(stableGapMs, gaps),
            ms(animatedCapMs, scale), ms(sampleFromMs, scale),
        )
    }
}

object SettleSpeed {
    @Volatile
    var scale: Double = 1.0
}

/**
 * Configurable scroll gesture distance as a fraction of the screen/container dimension (0.2f to 0.9f).
 * Updated from AppConfig.scrollDistanceFraction on startup and whenever changed in Settings.
 */
object ScrollConfig {
    const val DEFAULT_FRACTION = 0.6f
    const val MIN_FRACTION = 0.2f
    const val MAX_FRACTION = 0.9f

    @Volatile
    var distanceFraction: Float = DEFAULT_FRACTION

    fun setFraction(value: Float) {
        distanceFraction = value.coerceIn(MIN_FRACTION, MAX_FRACTION)
    }
}

/**
 * Controls whether NovoBot pauses automation to show the bottom-anchored Manual Focus dialog
 * when taps fail after automatic retries. Disabled by default so taps fall back non-interactively.
 */
object ManualFocusConfig {
    @Volatile
    var enabled: Boolean = false
}

data class ScreenSample(val hash: Int, val busy: Boolean, val truncated: Boolean = false)

/**
 * Tracks accessibility UI events and waits for the screen to settle after an automated action.
 */
class IdleWaiter(private val clock: () -> Long) {
    @Volatile
    private var lastEvent = Long.MIN_VALUE

    val lastEventAt: Long get() = lastEvent

    @Volatile
    var ignoredWindows: Set<Int> = emptySet()

    @Volatile
    private var ownChangeAt = Long.MIN_VALUE

    fun ownWindowsChanged() {
        ownChangeAt = clock()
    }

    private class Streak(val start: Long, var last: Long)

    private val streaks = HashMap<Triple<Int, String?, Int>, Streak>()

    @Volatile
    private var lastAnimated = Long.MIN_VALUE

    fun onEvent(
        packageName: CharSequence? = null,
        eventType: Int = TYPE_WINDOW_CONTENT_CHANGED,
        windowId: Int = -1,
        className: CharSequence? = null,
    ) {
        if (eventType and CHANGE_TYPES == 0) return
        if (packageName?.toString() == OWN_PACKAGE) return
        if (windowId != -1 && windowId in ignoredWindows) return
        val now = clock()
        val own = ownChangeAt
        if (eventType == TYPE_WINDOWS_CHANGED && packageName == null &&
            own != Long.MIN_VALUE && now - own in 0..OWN_CHANGE_MS
        ) return
        if (eventType != TYPE_WINDOW_CONTENT_CHANGED) {
            lastEvent = now
            return
        }
        val cls = className?.toString()
        if (TreeCompressor.isSurface(cls) || animating(windowId, cls, eventType, now)) {
            lastAnimated = now
            return
        }
        lastEvent = now
    }

    private fun animating(windowId: Int, cls: String?, type: Int, now: Long): Boolean = synchronized(streaks) {
        val key = Triple(windowId, cls, type)
        val s = streaks[key]
        if (s == null || now - s.last > STREAK_GAP_MS) {
            if (streaks.size >= MAX_STREAKS) streaks.entries.removeAll { now - it.value.last > STREAK_GAP_MS }
            streaks[key] = Streak(now, now)
            return false
        }
        s.last = now
        now - s.start >= ANIMATION_STREAK_MS
    }

    suspend fun settle(
        policy: SettlePolicy,
        waitForChange: Boolean,
        baseline: Int? = null,
        sample: (suspend (deadline: Long) -> ScreenSample)? = null,
    ): Settled {
        val start = clock()
        val deadline = start + policy.capMs
        var last: ScreenSample? = null
        var previous: ScreenSample? = null
        var lastAt = Long.MIN_VALUE
        var cost = 0L
        while (true) {
            val now = clock()
            val event = lastEvent.takeIf { it != Long.MIN_VALUE && it >= start }
            val decision = policy.decide(start, now, event, waitForChange)
            if (decision == Settled.CAP || decision == Settled.NO_CHANGE) return decision
            if (sample == null || event == null || now - start < policy.sampleFromMs) {
                if (decision != null) return decision
                delay(pause(now, deadline))
                continue
            }
            val due = lastAt == Long.MIN_VALUE || now - lastAt >= policy.stableGapMs ||
                (decision == Settled.QUIET && lastAt < event)
            if (due && now + cost < deadline) {
                previous = last
                val t0 = clock()
                last = sample(deadline)
                lastAt = clock()
                cost = lastAt - t0
                continue
            }
            val s = last
            if (s != null && !s.busy && !s.truncated) {
                val tooEarly = baseline != null && s.hash == baseline && lastAt - start < policy.firstEventMs
                if (!tooEarly) {
                    if (decision == Settled.QUIET && lastAt >= event) return Settled.QUIET
                    val p = previous
                    if (p != null && !p.truncated && p.hash == s.hash) return Settled.STABLE
                    if (now - start >= policy.animatedCapMs && animatingSince(now - ANIMATED_RECENT_MS)) {
                        return Settled.ANIMATED
                    }
                }
            }
            delay(pause(now, deadline))
        }
    }

    private fun pause(now: Long, deadline: Long): Long = minOf(POLL_MS, deadline - now).coerceAtLeast(1)

    private fun animatingSince(t: Long): Boolean = lastAnimated.let { it != Long.MIN_VALUE && it >= t }

    companion object {
        private const val POLL_MS = 30L
        private const val OWN_PACKAGE = "com.novogence.novobot"
        const val OWN_CHANGE_MS = 150L
        const val ANIMATION_STREAK_MS = 800L
        const val STREAK_GAP_MS = 250L
        private const val ANIMATED_RECENT_MS = 300L
        private const val MAX_STREAKS = 64

        const val TYPE_WINDOW_STATE_CHANGED = 0x20
        const val TYPE_WINDOW_CONTENT_CHANGED = 0x800
        const val TYPE_VIEW_SCROLLED = 0x1000
        const val TYPE_WINDOWS_CHANGED = 0x400000
        private const val CHANGE_TYPES =
            TYPE_WINDOW_STATE_CHANGED or TYPE_WINDOW_CONTENT_CHANGED or TYPE_VIEW_SCROLLED or TYPE_WINDOWS_CHANGED
    }
}
