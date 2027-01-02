package com.personal.vibratuner.audio.generator

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Источник PCM для штатного ExoPlayer.
 *
 * Живой и сохранённый звук без ограничения используют одну бесконечную шкалу.
 * Старые треки с длительностью сохраняют перемотку и окончание.
 */
@OptIn(UnstableApi::class)
internal class GeneratorMediaSource private constructor(
    private val item: MediaItem,
    private val settingsProvider: () -> GeneratorSettings,
    private val finiteSettings: GeneratorSettings?
) : BaseMediaSource() {

    constructor(
        item: MediaItem,
        settings: () -> GeneratorSettings
    ) : this(item = item, settingsProvider = settings, finiteSettings = null)

    constructor(
        item: MediaItem,
        finiteSettings: GeneratorSettings
    ) : this(item = item, settingsProvider = { finiteSettings }, finiteSettings = finiteSettings.takeIf { it.minutes > 0 })

    override fun getMediaItem() = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        val timeline = if (finiteSettings != null) {
            SinglePeriodTimeline(
                finiteSettings.durationMs * 1_000L,
                /* isSeekable = */ true,
                /* isDynamic = */ false,
                /* useLiveConfiguration = */ false,
                /* manifest = */ null,
                item
            )
        } else {
            SinglePeriodTimeline(C.TIME_UNSET, false, false, false, null, item)
        }
        refreshSourceInfo(timeline)
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod = GeneratorPeriod(settingsProvider, finiteSettings)

    override fun maybeThrowSourceInfoRefreshError() = Unit
    override fun releasePeriod(mediaPeriod: MediaPeriod) = Unit
    override fun releaseSourceInternal() = Unit

    private class GeneratorPeriod(
        private val settingsProvider: () -> GeneratorSettings,
        private val finiteSettings: GeneratorSettings?
    ) : MediaPeriod {
        private val totalFrames: Long? = finiteSettings?.frames
        private val durationUs: Long = finiteSettings?.let { it.durationMs * 1_000L } ?: C.TIME_UNSET
        private val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(SAMPLE_RATE)
            .setChannelCount(1)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        private val groups = TrackGroupArray(TrackGroup(format))
        private var stream: Stream? = null

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) = callback.onPrepared(this)
        override fun getTrackGroups() = groups
        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>,
            mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>,
            streamResetFlags: BooleanArray,
            positionUs: Long
        ): Long {
            for (i in selections.indices) {
                if (streams[i] != null && (!mayRetainStreamFlags[i] || selections[i] == null)) {
                    streams[i] = null
                    stream = null
                }
                if (streams[i] == null && selections[i] != null) {
                    val created = Stream(positionUs)
                    streams[i] = created
                    stream = created
                    streamResetFlags[i] = true
                }
            }
            return stream?.timeUs ?: positionUs
        }

        override fun seekToUs(positionUs: Long): Long {
            if (finiteSettings == null) {
                stream?.timeUs = positionUs
                return positionUs
            }
            val clampedUs = positionUs.coerceIn(0L, durationUs)
            return stream?.seekTo(clampedUs) ?: clampedUs
        }

        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
            if (finiteSettings != null) positionUs.coerceIn(0L, durationUs) else positionUs

        override fun readDiscontinuity() = C.TIME_UNSET
        override fun getBufferedPositionUs() = C.TIME_END_OF_SOURCE
        override fun getNextLoadPositionUs() = C.TIME_END_OF_SOURCE
        override fun isLoading() = false
        override fun continueLoading(loadingInfo: LoadingInfo) = false
        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = Unit
        override fun reevaluateBuffer(positionUs: Long) = Unit
        override fun maybeThrowPrepareError() = Unit

        private inner class Stream(initialPositionUs: Long) : SampleStream {
            private val generator = Generator()
            private val blockBytes = ByteArray(BLOCK_FRAMES * 2)
            private var pending = false
            private var pendingFrames = 0
            private var sentFormat = false
            private var frameIndex = 0L
            var timeUs: Long = initialPositionUs

            init {
                if (finiteSettings != null) {
                    seekTo(initialPositionUs.coerceIn(0L, durationUs))
                }
            }

            fun seekTo(targetUs: Long): Long {
                val settings = finiteSettings ?: return targetUs
                val limit = totalFrames ?: 0L
                val targetFrame = ((targetUs * SAMPLE_RATE) / 1_000_000L).coerceIn(0L, limit)
                pending = false
                pendingFrames = 0
                frameIndex = targetFrame
                timeUs = targetFrame * 1_000_000L / SAMPLE_RATE
                generator.seekTo(settings, targetFrame)
                return timeUs
            }

            override fun isReady() = true
            override fun maybeThrowError() = Unit
            override fun skipData(positionUs: Long) = 0

            override fun readData(holder: FormatHolder, buffer: DecoderInputBuffer, flags: Int): Int {
                if (!sentFormat || flags and SampleStream.FLAG_REQUIRE_FORMAT != 0) {
                    holder.format = format
                    sentFormat = true
                    return C.RESULT_FORMAT_READ
                }
                val limit = totalFrames
                if (limit != null && frameIndex >= limit) {
                    buffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                    return C.RESULT_BUFFER_READ
                }
                val framesToRender = if (limit != null) {
                    minOf(BLOCK_FRAMES.toLong(), limit - frameIndex).toInt()
                } else {
                    BLOCK_FRAMES
                }
                val currentSettings = settingsProvider()
                buffer.timeUs = timeUs
                buffer.addFlag(C.BUFFER_FLAG_KEY_FRAME)
                val omitData = flags and SampleStream.FLAG_OMIT_SAMPLE_DATA != 0
                if (!omitData) {
                    if (!pending) {
                        generator.renderPcm16(currentSettings, blockBytes, 0, framesToRender)
                        pendingFrames = framesToRender
                        pending = true
                    }
                    val byteCount = pendingFrames * 2
                    buffer.ensureSpaceForWrite(byteCount)
                    buffer.data!!.put(blockBytes, 0, byteCount)
                }
                if (flags and SampleStream.FLAG_PEEK == 0) {
                    if (!pending && omitData) {
                        generator.renderPcm16(currentSettings, blockBytes, 0, framesToRender)
                    }
                    pending = false
                    pendingFrames = 0
                    frameIndex += framesToRender
                    timeUs = if (limit != null) {
                        frameIndex * 1_000_000L / SAMPLE_RATE
                    } else {
                        timeUs + framesToRender * 1_000_000L / SAMPLE_RATE
                    }
                }
                return C.RESULT_BUFFER_READ
            }
        }
    }

    private companion object {
        private const val BLOCK_FRAMES = SAMPLE_RATE / 100
    }
}
