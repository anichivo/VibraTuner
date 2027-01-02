package com.personal.vibratuner.audio

/** Монотонное время сервиса, независимо от скорости, позиции и смены трека. */
data class SleepTimer(val minutes: Int, val deadlineMs: Long) {
    fun remainingMs(nowMs: Long): Long = (deadlineMs - nowMs).coerceAtLeast(0L)

    companion object {
        val presets = listOf(10, 30, 60, 120, 240, 360)

        fun start(minutes: Int, nowMs: Long): SleepTimer? =
            if (minutes in 1..(24 * 60)) SleepTimer(minutes, nowMs + minutes * 60_000L) else null
    }
}
