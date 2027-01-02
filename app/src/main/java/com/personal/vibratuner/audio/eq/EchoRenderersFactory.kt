package com.personal.vibratuner.audio.eq

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

@OptIn(UnstableApi::class)
internal class EchoRenderersFactory(
    context: Context,
    private val echo: EchoAudioProcessor
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setAudioProcessorChain(TrackAudioProcessorChain(echo))
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(false)
            .build()

        return object : ForwardingAudioSink(sink) {
            // Прямая передача сжатого потока на устройство обошла бы обработку PCM.
            override fun supportsFormat(format: Format): Boolean =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED

            override fun playToEndOfStream() {
                echo.finishingTrack = true
                super.playToEndOfStream()
            }
        }
    }
}

/** После Sonic задержка измеряется в реальном времени при любой скорости. */
@OptIn(UnstableApi::class)
internal class TrackAudioProcessorChain(private val echo: EchoAudioProcessor) :
    DefaultAudioSink.DefaultAudioProcessorChain() {
    override fun getAudioProcessors(): Array<AudioProcessor> = super.getAudioProcessors() + echo
}
