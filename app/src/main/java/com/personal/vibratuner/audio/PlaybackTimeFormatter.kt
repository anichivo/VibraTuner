package com.personal.vibratuner.audio

import java.util.Locale

/**
 * Форматирование позиции/длительности воспроизведения в mm:ss.
 * Минуты не ограничены 59 (например, 65:03 для длинного файла).
 */
object PlaybackTimeFormatter {

    /** Округляем остаток вверх, чтобы не показывать ноль до остановки музыки. */
    fun formatCountdown(remainingMs: Long): String {
        val seconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val minutesAndSeconds = format(seconds % 3600L * 1000L)
        val hours = seconds / 3600L
        return if (hours > 0) "$hours:$minutesAndSeconds" else minutesAndSeconds
    }

    fun format(positionMs: Long): String {
        val totalSeconds = positionMs.coerceAtLeast(0L) / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
