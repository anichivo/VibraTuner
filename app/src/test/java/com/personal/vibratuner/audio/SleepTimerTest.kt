package com.personal.vibratuner.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepTimerTest {
    @Test
    fun presetsUseElapsedMillisecondsAndExpireOnceDeadlineIsReached() {
        val now = 5_000_000_000L
        assertEquals(listOf(10, 30, 60, 120, 240, 360), SleepTimer.presets)
        for (minutes in SleepTimer.presets) {
            val timer = requireNotNull(SleepTimer.start(minutes, now))
            val duration = minutes * 60_000L
            assertEquals(duration, timer.remainingMs(now))
            assertEquals(1L, timer.remainingMs(now + duration - 1))
            assertEquals(0L, timer.remainingMs(now + duration))
            assertEquals(0L, timer.remainingMs(now + duration + 5_000L))
        }
    }

    @Test
    fun changingPresetStartsNewCountdownFromNow() {
        val initial = requireNotNull(SleepTimer.start(10, 0L))
        val replacement = requireNotNull(SleepTimer.start(30, 300_000L))
        assertEquals(1_500_000L, replacement.remainingMs(initial.deadlineMs))
    }

    @Test
    fun acceptsEveryMinuteFromOneMinuteThroughOneDay() {
        val now = 5_000_000_000L
        for (minutes in 1..1440) {
            val timer = requireNotNull(SleepTimer.start(minutes, now))
            assertEquals(minutes, timer.minutes)
            assertEquals(minutes * 60_000L, timer.remainingMs(now))
        }
        assertNull(SleepTimer.start(0, 0L))
        assertNull(SleepTimer.start(1441, 0L))
    }

    @Test
    fun countdownShowsHoursAndRoundsUpPartialSeconds() {
        assertEquals("24:00:00", PlaybackTimeFormatter.formatCountdown(86_400_000L))
        assertEquals("1:37:00", PlaybackTimeFormatter.formatCountdown(97 * 60_000L))
        assertEquals("1:00:00", PlaybackTimeFormatter.formatCountdown(3_599_999L))
        assertEquals("59:59", PlaybackTimeFormatter.formatCountdown(3_599_000L))
        assertEquals("00:01", PlaybackTimeFormatter.formatCountdown(1L))
        assertEquals("00:00", PlaybackTimeFormatter.formatCountdown(0L))
    }
}
