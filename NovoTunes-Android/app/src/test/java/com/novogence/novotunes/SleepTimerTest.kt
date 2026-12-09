package com.novogence.novotunes

import com.novogence.novotunes.data.models.SleepTimerCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {

    @Test
    fun clampsDurationAndCalculatesEndTime() {
        val now = 10_000L
        assertEquals(now + 60_000L, SleepTimerCalculator.endTimeMillis(now, 0))
        assertEquals(now + 60_000L, SleepTimerCalculator.endTimeMillis(now, -5))
        assertEquals(now + 30 * 60_000L, SleepTimerCalculator.endTimeMillis(now, 30))
        assertEquals(
            now + SleepTimerCalculator.MAX_MINUTES * 60_000L,
            SleepTimerCalculator.endTimeMillis(now, 9999)
        )
    }

    @Test
    fun tracksRemainingSecondsAndExpirationAccurately() {
        val start = 100_000L
        val end = SleepTimerCalculator.endTimeMillis(start, 15)

        assertFalse(SleepTimerCalculator.isExpired(end, start))
        assertEquals(900L, SleepTimerCalculator.remainingSeconds(end, start))
        assertEquals(1L, SleepTimerCalculator.remainingSeconds(end, end - 500L))
        assertEquals(0L, SleepTimerCalculator.remainingSeconds(end, end))
        assertEquals(0L, SleepTimerCalculator.remainingSeconds(end, end + 5_000L))
        assertTrue(SleepTimerCalculator.isExpired(end, end))
        assertTrue(SleepTimerCalculator.isExpired(end, end + 1_000L))
    }

    @Test
    fun formatsCountdownForMinutesAndHours() {
        assertEquals("0:00", SleepTimerCalculator.formatCountdown(0))
        assertEquals("0:00", SleepTimerCalculator.formatCountdown(-10))
        assertEquals("14:32", SleepTimerCalculator.formatCountdown(14 * 60 + 32))
        assertEquals("1:30:00", SleepTimerCalculator.formatCountdown(90 * 60))
    }
}
