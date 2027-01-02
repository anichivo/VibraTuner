package com.personal.vibratuner.data.youtube

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class IncompleteAudio(cause: Exception? = null) : Exception("Incomplete audio", cause)

internal fun Clip.minimumAudioSpanUs(videoSeconds: Int): Long {
    val expected = length * 1_000_000L
    // Конец видео округлён до секунд. Внутри записи нужен лишь допуск на границы пакетов.
    val tolerance = if (end == videoSeconds) 1_100_000L else 120_000L
    return expected - minOf(tolerance, expected / 10)
}

/** В заголовке оборванного M4A может остаться полная длительность. Читаем сами пакеты. */
internal suspend fun verifyDownloadedAudio(file: File, clip: Clip, videoSeconds: Int) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IncompleteAudio()
        extractor.selectTrack(track)
        val buffer = ByteBuffer.allocateDirect(64 * 1024)
        val first = extractor.sampleTime
        if (extractor.readSampleData(buffer, 0) <= 0) throw IncompleteAudio()
        val target = first + clip.minimumAudioSpanUs(videoSeconds)
        extractor.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // WebM без индекса может вернуться к началу кластера или всей дорожки.
        while (extractor.sampleTime < target) {
            currentCoroutineContext().ensureActive()
            if (!extractor.advance()) throw IncompleteAudio()
        }
        buffer.clear()
        if (extractor.readSampleData(buffer, 0) <= 0) throw IncompleteAudio()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IncompleteAudio) {
        throw e
    } catch (e: Exception) {
        throw IncompleteAudio(e)
    } finally {
        extractor.release()
    }
}
