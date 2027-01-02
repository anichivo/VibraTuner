package com.personal.vibratuner.audio.eq

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** Один повтор без обратной связи. Экземпляр и история принадлежат одному плееру. */
@OptIn(UnstableApi::class)
internal class EchoAudioProcessor : BaseAudioProcessor() {
    // Эти два поля меняются с главного потока, остальное живёт в аудиопотоке.
    @Volatile var delayMs = 0
    @Volatile var isMicrosoundPreview = false
    var finishingTrack = false
    private var history: ShortArray? = null
    private var cursor = 0
    private var available = 0
    private var delaySamples = 0

    // Процессор остаётся в цепочке для переключения на ходу, даже при delayMs = 0.
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.sampleRate > 0 &&
            inputAudioFormat.channelCount > 0
        ) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val delay = delayMs.coerceIn(0, EqualizerSettings.ECHO_DELAY_MAX_MS)
        if (delay == 0 || isMicrosoundPreview) {
            clearHistory()
            output.put(inputBuffer).flip()
            return
        }

        // Задержка кратна целому кадру, поэтому каналы не перемешиваются.
        val rate = inputAudioFormat.sampleRate
        val channels = inputAudioFormat.channelCount
        val frames = ((rate.toLong() * delay + 500) / 1000).toInt().coerceAtLeast(1)
        delaySamples = frames * channels
        // Сохраняем исходный звук при перемещении ползунка, без перевыделения памяти.
        val ring = history ?: ShortArray(
            ((rate.toLong() * EqualizerSettings.ECHO_DELAY_MAX_MS + 999) / 1000).toInt() * channels
        ).also { history = it }

        while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
            val dry = inputBuffer.short
            val wet = delayedSample(ring)
            ring[cursor] = dry
            advance(ring)
            // Обе копии равноправны, сумма в Int не перегружает 16-битный выход.
            output.putShort(((dry + wet) / 2).toShort())
        }
        // Страховка на случай нечётного хвоста байтов.
        while (inputBuffer.hasRemaining()) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }

    private fun delayedSample(ring: ShortArray): Int {
        if (available < delaySamples) return 0
        val index = cursor - delaySamples
        return ring[if (index < 0) index + ring.size else index].toInt()
    }

    private fun advance(ring: ShortArray) {
        if (++cursor == ring.size) cursor = 0
        if (available < ring.size) available++
    }

    override fun onQueueEndOfStream() {
        // Media3 также завершает цепочку при смене скорости. Доигрываем копию
        // только в конце файла, включая случай, когда он короче задержки.
        val ring = history ?: return
        if (!finishingTrack || delayMs <= 0 || isMicrosoundPreview || delaySamples <= 0) return
        val output = replaceOutputBuffer(delaySamples * Short.SIZE_BYTES)
        repeat(delaySamples) {
            output.putShort((delayedSample(ring) / 2).toShort())
            advance(ring)
        }
        output.flip()
        clearHistory()
    }

    override fun onFlush() {
        finishingTrack = false
        clearHistory()
    }

    private fun clearHistory() {
        history = null
        cursor = 0
        available = 0
        delaySamples = 0
    }
}
