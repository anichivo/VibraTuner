package com.personal.vibratuner.audio.eq

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoAudioProcessorTest {
    private fun processor(rate: Int = 1000, channels: Int = 1, delay: Int = 10) =
        EchoAudioProcessor().apply {
            delayMs = delay
            configure(AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
            flush()
        }

    private fun EchoAudioProcessor.process(samples: ShortArray): ShortArray {
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        input.asShortBuffer().put(samples)
        queueInput(input)
        assertEquals(0, input.remaining())
        return output.samples()
    }

    private fun ByteBuffer.samples() = ShortArray(remaining() / 2).also { asShortBuffer().get(it) }

    private fun EchoAudioProcessor.finish(): ShortArray {
        finishingTrack = true
        queueEndOfStream()
        return output.samples()
    }

    @Test
    fun media3ChainRepeatsAfter200RealMillisecondsAtDifferentSpeeds() {
        for (speed in listOf(0.5f, 1f, 2f, 4f)) {
            val echo = EchoAudioProcessor().apply { delayMs = 200 }
            val chain = TrackAudioProcessorChain(echo)
            chain.applyPlaybackParameters(PlaybackParameters(speed, speed))
            val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
            pipeline.configure(AudioFormat(48000, 1, C.ENCODING_PCM_16BIT))
            pipeline.flush()
            val input = ByteBuffer.allocateDirect(4800 * 2).order(ByteOrder.nativeOrder())
            input.putShort(0, 20000)
            val result = ByteBuffer.allocate(48000 * 2).order(ByteOrder.nativeOrder())
            pipeline.queueInput(input)
            result.put(pipeline.output)
            echo.finishingTrack = true
            pipeline.queueEndOfStream()
            repeat(10) { if (!pipeline.isEnded) result.put(pipeline.output) }
            assertTrue(pipeline.isEnded)
            result.flip()
            assertEquals(10000, result.getShort(0).toInt())
            assertEquals(10000, result.getShort(9600 * 2).toInt())
            pipeline.reset()
        }
    }

    @Test
    fun stereoImpulseProducesExactlyOneCopyAcrossBufferBoundaries() {
        val echo = processor(rate = 44100, channels = 2, delay = 200)
        val impulse = shortArrayOf(20000, -12000)
        val audio = echo.process(impulse) + echo.process(ShortArray(40000)) + echo.finish()
        val expected = ShortArray(40002 + 8820 * 2)
        for (frame in listOf(0, 8820)) {
            expected[frame * 2] = 10000
            expected[frame * 2 + 1] = -6000
        }
        assertArrayEquals(expected, audio)
        assertTrue(echo.isEnded)
    }

    @Test
    fun microsoundPreviewBypassesEchoEvenWhileSettingsChange() {
        val echo = processor()
        echo.isMicrosoundPreview = true
        val samples = shortArrayOf(-31000, 301, 970)
        assertArrayEquals(samples, echo.process(samples))
        echo.delayMs = 200
        assertArrayEquals(samples, echo.process(samples))
        assertTrue(echo.finish().isEmpty())
        echo.flush()
        echo.isMicrosoundPreview = false
        assertArrayEquals(shortArrayOf(500), echo.process(shortArrayOf(1000)))
        assertEquals(200, echo.finish().size)
    }

    @Test
    fun shortSoundFinishesItsCopyEvenIfDelayIsLongerThanSound() {
        val echo = processor()
        assertArrayEquals(shortArrayOf(10, -5), echo.process(shortArrayOf(20, -10)))
        assertArrayEquals(ShortArray(8) + shortArrayOf(10, -5), echo.finish())
    }

    @Test
    fun fullScaleMixDoesNotOverflowAndHistoryWraps() {
        val echo = processor()
        val input = ShortArray(3012) { if (it % 2 == 0) Short.MIN_VALUE else 32766 }
        val output = echo.process(input)
        assertArrayEquals(input.drop(10).toShortArray(), output.drop(10).toShortArray())
        assertArrayEquals(input.takeLast(10).map { (it / 2).toShort() }.toShortArray(), echo.finish())
    }

    @Test
    fun liveDelayUsesOriginalHistoryAndDisableAndSeekClearIt() {
        val echo = processor()
        echo.process(ShortArray(12) { 600 })
        echo.delayMs = 12
        assertArrayEquals(shortArrayOf(300), echo.process(shortArrayOf(0)))
        echo.delayMs = 0
        val dry = shortArrayOf(Short.MAX_VALUE, -9, 0)
        assertArrayEquals(dry, echo.process(dry))
        echo.delayMs = 10
        assertArrayEquals(ShortArray(10), echo.process(ShortArray(10)))
        echo.process(shortArrayOf(400))
        echo.flush()
        assertArrayEquals(ShortArray(20), echo.process(ShortArray(20)))
        echo.queueEndOfStream() // промежуточный сброс при смене скорости
        assertEquals(0, echo.output.remaining())
    }

    @Test
    fun invalidFormatIsRejectedAndOutOfRangeDelayIsClamped() {
        val echo = EchoAudioProcessor()
        assertEquals(
            AudioFormat.NOT_SET,
            echo.configure(AudioFormat(0, 2, C.ENCODING_PCM_16BIT))
        )
        assertEquals(
            AudioFormat.NOT_SET,
            echo.configure(AudioFormat(48000, 0, C.ENCODING_PCM_16BIT))
        )

        val configured = processor(rate = 1000, channels = 1, delay = 10)
        configured.delayMs = EqualizerSettings.ECHO_DELAY_MAX_MS + 500
        val out = configured.process(shortArrayOf(1000, 2000))
        assertEquals(2, out.size)
        assertTrue(configured.finish().isNotEmpty())
    }
}
