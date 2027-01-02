package com.personal.vibratuner.audio.generator

import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.random.Random

const val LIVE_GENERATOR_URI = "vibratuner:generator"
const val SAMPLE_RATE = 48_000

enum class Signal(val range: IntRange, val initialHz: Int) {
    LOW(20..250, 100),
    HIGH(250..16_000, 360),
    SUB(15..80, 40),
    NOISE(0..0, 0);

    val isBass get() = this == LOW || this == SUB
}

enum class Rhythm { GROOVE, BEATS, HITS, RANDOM, CONTINUOUS }

data class GeneratorSettings(
    val signal: Signal = Signal.LOW,
    val hz: Int = signal.initialHz,
    val rhythm: Rhythm = Rhythm.CONTINUOUS,
    val bpm: Int = 90,
    // Ноль — без ограничения. Положительные минуты сохранены для старых URI.
    val minutes: Int = 0,
    val volume: Int = 100,
    val motion: Int = 0,
    val variety: Int = 65,
    val percussion: Int = 50,
    val length: Int = 75,
    val minGapMs: Int = 100,
    val maxGapMs: Int = 2000,
    val seed: Int = 0
) {
    init {
        require(hz in signal.range && bpm in TEMPO && minutes in DURATION)
        require(volume in PERCENT && motion in MOTION && variety in PERCENT && percussion in PERCENT)
        require(length in LENGTH && minGapMs in GAP && maxGapMs in minGapMs..GAP.last)
        require(seed >= 0)
    }

    val durationMs get() = minutes * 60_000L
    val frames: Long get() = minutes.toLong() * 60L * SAMPLE_RATE

    fun newVariation() = copy(seed = Random.nextInt(Int.MAX_VALUE))

    /**
     * Генерирует новый случайный набор параметров для выбранного типа звука ([signal]),
     * сохраняя тип звука, громкость и длительность записи.
     */
    fun randomize(random: Random = Random.Default): GeneratorSettings {
        repeat(8) {
            val next = buildRandom(random)
            if (isAudiblyDifferentFrom(next)) {
                return next
            }
        }
        return buildRandom(random)
    }

    private fun isAudiblyDifferentFrom(other: GeneratorSettings): Boolean {
        if (other.rhythm != rhythm) return true
        if (signal != Signal.NOISE && other.hz != hz) return true
        if (signal.isBass && other.motion != motion) return true
        return when (rhythm) {
            Rhythm.CONTINUOUS -> false
            Rhythm.RANDOM -> other.minGapMs != minGapMs ||
                other.maxGapMs != maxGapMs ||
                other.length != length
            Rhythm.BEATS, Rhythm.HITS -> other.bpm != bpm || other.length != length
            Rhythm.GROOVE -> other.bpm != bpm ||
                other.length != length ||
                other.variety != variety ||
                other.percussion != percussion
        }
    }

    private fun buildRandom(random: Random): GeneratorSettings {
        val nextHz = when (signal) {
            Signal.NOISE -> 0
            Signal.HIGH -> {
                // В 85% случаев — тяжёлый низко-средний индустриальный гул (250–850 Гц), в 15% — весь диапазон
                val range = if (random.nextDouble() < 0.85) 250..850 else signal.range
                randomLogInt(range, step = 10, random = random)
            }
            Signal.LOW -> {
                val range = if (random.nextDouble() < 0.85) 38..105 else signal.range
                random.nextInt(range.first, range.last + 1)
            }
            Signal.SUB -> {
                val range = if (random.nextDouble() < 0.85) 20..58 else signal.range
                random.nextInt(range.first, range.last + 1)
            }
        }
        val nextRhythm = when (signal) {
            Signal.LOW -> pickWeightedRhythm(random, groove = 42, beats = 20, hits = 24, rand = 9, continuous = 5)
            Signal.SUB -> pickWeightedRhythm(random, groove = 28, beats = 18, hits = 24, rand = 18, continuous = 12)
            Signal.HIGH -> pickWeightedRhythm(random, groove = 14, beats = 24, hits = 10, rand = 20, continuous = 32)
            Signal.NOISE -> Rhythm.entries[random.nextInt(Rhythm.entries.size)]
        }
        val nextBpm = when (signal) {
            Signal.LOW -> if (random.nextDouble() < 0.85) {
                randomSteppedInt(118..160, step = 2, random = random)
            } else {
                randomSteppedInt(TEMPO, step = 2, random = random)
            }
            Signal.SUB -> if (random.nextDouble() < 0.80) {
                randomSteppedInt(66..140, step = 2, random = random)
            } else {
                randomSteppedInt(TEMPO, step = 2, random = random)
            }
            Signal.HIGH -> if (random.nextDouble() < 0.80) {
                randomSteppedInt(56..126, step = 2, random = random)
            } else {
                randomSteppedInt(TEMPO, step = 2, random = random)
            }
            Signal.NOISE -> if (random.nextDouble() < 0.78) {
                randomSteppedInt(72..148, step = 2, random = random)
            } else {
                randomSteppedInt(TEMPO, step = 2, random = random)
            }
        }
        val nextMotion = when (signal) {
            Signal.LOW -> if (random.nextDouble() < 0.85) random.nextInt(4, MOTION.last + 1)
            else random.nextInt(MOTION.first, MOTION.last + 1)
            Signal.SUB -> if (random.nextDouble() < 0.85) random.nextInt(5, MOTION.last + 1)
            else random.nextInt(MOTION.first, MOTION.last + 1)
            Signal.HIGH, Signal.NOISE -> 0
        }
        val nextVariety = when (signal) {
            Signal.LOW, Signal.SUB -> if (random.nextDouble() < 0.85) {
                randomSteppedInt(55..100, step = 5, random = random)
            } else {
                randomSteppedInt(PERCENT, step = 5, random = random)
            }
            else -> if (random.nextDouble() < 0.82) {
                randomSteppedInt(40..95, step = 5, random = random)
            } else {
                randomSteppedInt(PERCENT, step = 5, random = random)
            }
        }
        val nextPercussion = when (signal) {
            Signal.LOW -> if (random.nextDouble() < 0.85) {
                randomSteppedInt(55..100, step = 5, random = random)
            } else {
                randomSteppedInt(PERCENT, step = 5, random = random)
            }
            Signal.SUB -> if (random.nextDouble() < 0.80) {
                randomSteppedInt(40..95, step = 5, random = random)
            } else {
                randomSteppedInt(PERCENT, step = 5, random = random)
            }
            Signal.HIGH -> randomSteppedInt(25..85, step = 5, random = random)
            Signal.NOISE -> if (random.nextDouble() < 0.82) {
                randomSteppedInt(35..85, step = 5, random = random)
            } else {
                randomSteppedInt(PERCENT, step = 5, random = random)
            }
        }
        val nextLength = when (signal) {
            Signal.SUB -> {
                // Широкий контраст между жёсткими короткими ударами и долгими саб-взрывами
                if (random.nextDouble() < 0.45) randomSteppedInt(15..45, step = 5, random = random)
                else randomSteppedInt(65..100, step = 5, random = random)
            }
            Signal.LOW -> randomSteppedInt(25..85, step = 5, random = random)
            Signal.HIGH -> randomSteppedInt(45..95, step = 5, random = random)
            Signal.NOISE -> randomSteppedInt(25..95, step = 5, random = random)
        }
        val gapA = randomLogInt(70..1_600, step = 10, random = random)
        val gapB = randomLogInt(160..3_000, step = 10, random = random)
        val nextMinGap = minOf(gapA, gapB).coerceIn(GAP)
        val nextMaxGap = maxOf(gapA, gapB).coerceIn(nextMinGap..GAP.last)
        return GeneratorSettings(
            signal = signal,
            hz = nextHz,
            rhythm = nextRhythm,
            bpm = nextBpm,
            minutes = minutes,
            volume = volume,
            motion = nextMotion,
            variety = nextVariety,
            percussion = nextPercussion,
            length = nextLength,
            minGapMs = nextMinGap,
            maxGapMs = nextMaxGap,
            seed = random.nextInt(Int.MAX_VALUE)
        )
    }

    companion object {
        private val DURATION = 0..480
        val TEMPO = 30..240
        val GAP = 50..5000
        val PERCENT = 0..100
        val MOTION = 0..12
        val LENGTH = 10..100

        private fun pickWeightedRhythm(
            random: Random,
            groove: Int,
            beats: Int,
            hits: Int,
            rand: Int,
            continuous: Int
        ): Rhythm {
            val total = groove + beats + hits + rand + continuous
            var pick = random.nextInt(total)
            if (pick < groove) return Rhythm.GROOVE
            pick -= groove
            if (pick < beats) return Rhythm.BEATS
            pick -= beats
            if (pick < hits) return Rhythm.HITS
            pick -= hits
            if (pick < rand) return Rhythm.RANDOM
            return Rhythm.CONTINUOUS
        }

        private fun randomSteppedInt(range: IntRange, step: Int, random: Random): Int {
            val count = (range.last - range.first) / step + 1
            return (range.first + random.nextInt(count) * step).coerceIn(range)
        }

        private fun randomLogInt(range: IntRange, step: Int, random: Random): Int {
            val ratio = range.last.toDouble() / range.first.toDouble()
            val raw = range.first * ratio.pow(random.nextDouble())
            val snapped = ((raw / step).toInt()) * step
            return snapped.coerceIn(range)
        }
    }
}

internal enum class GeneratorPreset(val sound: GeneratorSettings) {
    PULSE(GeneratorSettings(Signal.LOW, 52, Rhythm.GROOVE, 128, motion = 7, variety = 70, percussion = 75, length = 60)),
    DEEP(GeneratorSettings(Signal.SUB, 36, Rhythm.GROOVE, 84, motion = 10, variety = 80, percussion = 65, length = 95)),
    RUSH(GeneratorSettings(Signal.LOW, 62, Rhythm.GROOVE, 148, motion = 12, variety = 95, percussion = 90, length = 50)),
    CHAOS(GeneratorSettings(Signal.SUB, 44, Rhythm.RANDOM, motion = 12, length = 80, minGapMs = 70, maxGapMs = 820)),
    DRONE(GeneratorSettings(Signal.SUB, 34, Rhythm.CONTINUOUS, motion = 8)),
    TONE(GeneratorSettings());

    fun applyTo(current: GeneratorSettings) =
        sound.copy(volume = current.volume, minutes = current.minutes, seed = current.seed)

    fun matches(current: GeneratorSettings) = current == applyTo(current)
}

/**
 * Многоголосный процедурный синтезатор на поток.
 *
 * Состояние осцилляторов, фильтров, огибающих и эха полностью детерминировано
 * и не зависит от размера выходного буфера.
 */
internal class Generator(private val random: Random? = null) {
    private var seed = -1
    private lateinit var sequencer: BeatSequencer
    private val synth = SynthEngine()
    private var scratch: ByteArray = ByteArray(0)

    internal val activeInstrumentMask: Int get() = synth.activeInstrumentMask

    private fun resetForSeed(settings: GeneratorSettings) {
        seed = settings.seed
        sequencer = BeatSequencer(random ?: Random(seed))
        synth.reset(seed)
        sequencer.configure(settings, synth)
    }

    fun seekTo(settings: GeneratorSettings, targetFrame: Long) {
        resetForSeed(settings)

        val clamped = targetFrame.coerceAtLeast(0L)
        if (clamped == 0L) return

        val fastForward = (clamped - SEEK_WARMUP_FRAMES).coerceAtLeast(0L)
        if (fastForward > 0L) {
            val beat = sequencer
            var remaining = fastForward
            while (remaining > 0L) {
                val untilEvent = beat.samplesUntilNextEvent()
                if (untilEvent <= 0) {
                    beat.advance(null)
                    remaining--
                } else {
                    val run = minOf(remaining, untilEvent.toLong()).toInt()
                    beat.skipInsideStep(run)
                    remaining -= run
                }
            }
            synth.fastForward(
                frames = fastForward,
                isContinuous = settings.rhythm == Rhythm.CONTINUOUS,
                targetVolume = settings.volume / 100.0
            )
            beat.syncDrone(synth)
        }

        val warmup = (clamped - fastForward).toInt()
        if (warmup > 0) {
            val byteCount = warmup * 2
            if (scratch.size < byteCount) {
                scratch = ByteArray(byteCount)
            }
            renderPcm16(settings, scratch, 0, warmup)
        }
    }

    fun render(settings: GeneratorSettings, output: ByteBuffer, frames: Int) {
        val byteCount = frames * 2
        if (output.hasArray()) {
            val pos = output.position()
            renderPcm16(settings, output.array(), output.arrayOffset() + pos, frames)
            output.position(pos + byteCount)
            return
        }
        if (scratch.size < byteCount) {
            scratch = ByteArray(byteCount)
        }
        renderPcm16(settings, scratch, 0, frames)
        output.put(scratch, 0, byteCount)
    }

    fun renderPcm16(settings: GeneratorSettings, out: ByteArray, offset: Int, frames: Int) {
        if (frames <= 0) return
        if (seed != settings.seed) {
            resetForSeed(settings)
        } else {
            sequencer.configure(settings, synth)
        }

        val targetVolume = settings.volume / 100.0
        val beat = sequencer
        val engine = synth
        var remainingFrames = frames
        var outPos = offset

        while (remainingFrames > 0) {
            val untilEvent = beat.samplesUntilNextEvent()
            if (untilEvent <= 0) {
                beat.advance(engine)
                val sample = engine.renderSample(settings, targetVolume)
                out[outPos] = sample.toByte()
                out[outPos + 1] = (sample ushr 8).toByte()
                outPos += 2
                remainingFrames--
            } else {
                val run = minOf(remainingFrames, untilEvent)
                beat.skipInsideStep(run)
                var i = 0
                while (i < run) {
                    val sample = engine.renderSample(settings, targetVolume)
                    out[outPos] = sample.toByte()
                    out[outPos + 1] = (sample ushr 8).toByte()
                    outPos += 2
                    i++
                }
                remainingFrames -= run
            }
        }
    }

    private companion object {
        // 2 секунды прогрева при перемотке: успевают выровняться все огибающие, пэды и эхо
        private const val SEEK_WARMUP_FRAMES = 96_000L
    }
}
