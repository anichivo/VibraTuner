package com.personal.vibratuner.youtube

import kotlin.math.roundToLong

internal data class Estimate(val bytes: Long, val seconds: Long)
internal data class DownloadProgress(val bytes: Long, val total: Long, val percent: Int, val eta: Long)

// При --download-sections прогресс пишет ffmpeg, а библиотека возвращает
// фиксированные 99% для любой строки size=. Используем время самого фрагмента.
internal class ProgressReader(private val duration: Int, private val estimate: Estimate) {
    private var start: Long? = null
    private val ffmpeg = Regex("""size=\s*(\d+)\s*[Kk]i?B.*?time=(\d+):(\d+):([\d.]+)""")

    fun read(line: String): DownloadProgress? {
        val bytes: Long
        val total: Long
        val fraction: Double
        var eta: Long? = null
        if (line.startsWith("VT|")) {
            val values = line.split('|')
            if (values.size != 5) return null
            bytes = values[1].toLongOrNull() ?: return null
            total = values[2].toLongOrNull() ?: values[3].toLongOrNull() ?: estimate.bytes
            fraction = bytes.toDouble() / total.coerceAtLeast(1)
            eta = values[4].toDoubleOrNull()?.toLong()?.takeIf { it >= 0 }
        } else {
            val match = ffmpeg.find(line)?.groupValues ?: return null
            bytes = (match[1].toLongOrNull() ?: return null) * 1024
            total = estimate.bytes
            val seconds = (match[2].toDoubleOrNull() ?: return null) * 3600 +
                (match[3].toDoubleOrNull() ?: return null) * 60 + (match[4].toDoubleOrNull() ?: return null)
            fraction = seconds / duration
        }
        val now = System.nanoTime()
        val elapsed = (now - (start ?: now.also { start = it })) / 1e9
        val remaining = eta ?: if (fraction > 0 && elapsed > 0) {
            (elapsed * (1 / fraction - 1)).roundToLong()
        } else estimate.seconds
        return DownloadProgress(bytes, maxOf(bytes, total), (fraction * 100).toInt().coerceIn(0, 99), remaining.coerceAtLeast(0))
    }
}
