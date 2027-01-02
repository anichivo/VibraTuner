package com.personal.vibratuner.audio.generator

import com.personal.vibratuner.audio.coordinator.TrackHistory
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.generated.GeneratedTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratorTest {
    private fun render(
        settings: GeneratorSettings,
        frames: Int = SAMPLE_RATE,
        generator: Generator = Generator(Random(17))
    ): ShortArray {
        val buffer = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        generator.render(settings, buffer, frames)
        assertEquals(frames * 2, buffer.position())
        buffer.flip()
        return ShortArray(frames) { buffer.short }
    }

    @Test
    fun durationBoundsAndFrameCounts() {
        val infinite = GeneratorSettings()
        assertEquals(0L, infinite.durationMs)
        assertEquals(infinite, GeneratedTrack.settings(GeneratedTrack.syntheticUri(infinite)))
        assertEquals(180_000L, GeneratorSettings(minutes = 3).durationMs)
        assertEquals(172_800_000L, GeneratorSettings(minutes = 60).frames)
        assertEquals(28_800_000L, GeneratorSettings(minutes = 480).durationMs)
        assertEquals(1_382_400_000L, GeneratorSettings(minutes = 480).frames)
        assertThrows(IllegalArgumentException::class.java) { GeneratorSettings(minutes = 481) }
        assertThrows(IllegalArgumentException::class.java) { GeneratorSettings(minutes = -1) }
    }

    @Test
    fun toneFrequencyAtRangeEdgesAndAfterLiveChanges() {
        val generator = Generator()
        for (signal in listOf(Signal.SUB, Signal.LOW, Signal.HIGH)) {
            val lowSamples = render(GeneratorSettings(signal, signal.range.first), generator = generator)
            val highSamples = render(GeneratorSettings(signal, signal.range.last), generator = generator)
            assertTrue("minHz=${signal.range.first} должен быть слышим", lowSamples.any { abs(it.toInt()) > 3000 })
            assertTrue("maxHz=${signal.range.last} должен быть слышим", highSamples.any { abs(it.toInt()) > 3000 })
            assertTrue(lowSamples.all { abs(it.toInt()) <= 28000 })
            assertTrue(highSamples.all { abs(it.toInt()) <= 28000 })
            assertFalse("Смена частоты на лету должна менять сигнал", lowSamples.contentEquals(highSamples))
        }
    }

    @Test
    fun arbitraryBufferBoundariesPreservePhaseEnvelopesAndNoise() {
        for (signal in Signal.entries) for (rhythm in Rhythm.entries) {
            val settings = GeneratorSettings(signal, rhythm = rhythm)
            val generator = Generator(Random(17))
            val chunks = render(settings, 479, generator) + render(settings, SAMPLE_RATE - 479, generator)
            assertArrayEquals(render(settings), chunks)
        }
    }

    @Test
    fun beatsFollowTempoAndHitsHaveDistinctPercussiveEnvelope() {
        val settings = GeneratorSettings(rhythm = Rhythm.BEATS, bpm = 120, seed = 17)
        val beats = render(settings, SAMPLE_RATE * 2)
        val hits = render(settings.copy(rhythm = Rhythm.HITS), SAMPLE_RATE * 2)

        fun rms(arr: ShortArray, from: Int, len: Int): Double {
            var sum = 0.0
            for (i in from until (from + len)) {
                val v = arr[i].toDouble()
                sum += v * v
            }
            return kotlin.math.sqrt(sum / len)
        }

        // Оба режима уверенно слышны и имеют чёткий ритмический акцент на долях при 120 BPM (каждые 24000 отсчётов).
        assertTrue(rms(beats, 0, SAMPLE_RATE * 2) > 2500.0)
        assertTrue(rms(hits, 0, SAMPLE_RATE * 2) > 2500.0)
        // Удары (HITS) имеют более острый пиковый импульс в начале доли (первые 40 мс) по сравнению со второй половиной доли,
        // тогда как Пульсация (BEATS) держит более плавную заполненную волну в середине доли.
        val hitAttackRms = rms(hits, 240, 1920)
        val hitLateRms = rms(hits, 14_000, 3_000)
        val beatsMidRms = rms(beats, 6_000, 6_000)
        assertTrue("HITS attack=$hitAttackRms late=$hitLateRms", hitAttackRms > hitLateRms * 1.2)
        assertTrue("BEATS mid=$beatsMidRms", beatsMidRms > 2500.0)
        assertFalse(beats.contentEquals(hits))
    }

    @Test
    fun randomRhythmHasNoFixedBeatGridOrSharedSequence() {
        val settings = GeneratorSettings(rhythm = Rhythm.RANDOM)
        val samples = render(settings, SAMPLE_RATE * 8)
        val other = render(settings, samples.size, Generator(Random(18)))
        assertFalse(samples.contentEquals(other))
        val starts = samples.asList().chunked(480).map { block -> block.any { abs(it.toInt()) > 2500 } }
            .let { audible -> audible.indices.filter { audible[it] && (it == 0 || !audible[it - 1]) } }
        assertTrue(starts.zipWithNext { a, b -> b - a }.distinct().size > 2)
    }

    @Test
    fun privateFilenameRoundTripsAndResavingCreatesAnotherTrack() {
        val settings = GeneratorSettings(Signal.SUB, 41, Rhythm.RANDOM, 88, 480)
        val uri = "content://${GeneratedTrack.AUTHORITY}/tracks/" + GeneratedTrack.fileName(settings)
        assertEquals(settings, GeneratedTrack.settings(uri))
        assertFalse(uri.endsWith(GeneratedTrack.fileName(settings)))
        assertNull(GeneratedTrack.settings(uri.replace("_480_", "_481_")))
        assertNull(GeneratedTrack.settings(uri.replace("SUB", "UNKNOWN")))
        assertNull(GeneratedTrack.settings(uri.replace("/tracks/", "/tracks/../")))
        assertNull(GeneratedTrack.settings(uri.replace(GeneratedTrack.AUTHORITY, "other")))
    }

    @Test
    fun presetsKeepOutputSettingsAndWorkAcrossRenderBlocks() {
        val source = GeneratorSettings(minutes = 17, volume = 39, seed = 891)
        for (preset in GeneratorPreset.entries) {
            val settings = preset.applyTo(source)
            assertTrue(preset.matches(settings))
            assertEquals(17, settings.minutes)
            assertEquals(39, settings.volume)
            assertEquals(891, settings.seed)
            val generator = Generator()
            val blocks = render(settings, 12345, generator) + render(settings, 83765, generator)
            assertArrayEquals(render(settings, blocks.size, Generator()), blocks)
            assertTrue(blocks.any { abs(it.toInt()) > 1000 })
            assertTrue(blocks.all { abs(it.toInt()) <= 28000 * 0.39 })
        }
    }

    @Test
    fun volumeScalesWholeMixAndLiveMuteRampsToSilence() {
        val settings = GeneratorPreset.RUSH.sound.copy(percussion = 100)
        val live = Generator()
        val full = render(settings, generator = Generator())
        val half = render(settings.copy(volume = 50), generator = Generator())
        assertTrue(full.indices.all { abs(full[it] - 2 * half[it]) <= 1 })
        val muted = settings.copy(volume = 0)
        assertTrue(render(muted).all { it == 0.toShort() })
        // Меняем громкость на атаке первой ноты, а не в паузе между ударами.
        render(settings, 480, live)
        val fade = render(muted, generator = live)
        assertTrue(fade.take(50).any { it != 0.toShort() })
        assertTrue(fade.drop(2000).all { it == 0.toShort() })
    }

    private fun attacks(settings: GeneratorSettings, frames: Int): List<Int> {
        val clock = BeatSequencer(Random(settings.seed))
        clock.configure(settings)
        return buildList {
            repeat(frames) { i ->
                clock.advance()
                if (clock.attack) add(i)
            }
        }
    }

    @Test
    fun randomSpacingHonoursBothBoundsIncludingFixedInterval() {
        val settings = GeneratorSettings(rhythm = Rhythm.RANDOM, minGapMs = 87, maxGapMs = 103)
        val gaps = attacks(settings, SAMPLE_RATE * 4).zipWithNext { a, b -> b - a }
        assertTrue(gaps.distinct().size > 5)
        assertTrue(gaps.all { it in 87 * 48..103 * 48 && it % 48 == 0 })
        val fixed = attacks(settings.copy(minGapMs = 103), SAMPLE_RATE)
        assertEquals(List(10) { it * 103 * 48 }, fixed)
        assertThrows(IllegalArgumentException::class.java) { settings.copy(maxGapMs = 86) }
    }

    @Test
    fun grooveHasDownbeatsFillsAndVariableBassWhileZeroVarietyIsRegular() {
        val settings = GeneratorPreset.RUSH.sound.copy(bpm = 120, variety = 100, seed = 71)
        val starts = attacks(settings, SAMPLE_RATE * 16)
        assertTrue((0..7).all { it * SAMPLE_RATE * 2 in starts })
        // 16-е ноты в сбивках (с учётом живого свинга ±15%)
        assertTrue(starts.zipWithNext().any { (a, b) -> (b - a) in (SAMPLE_RATE / 10)..(SAMPLE_RATE / 6) })
        val straight = settings.copy(variety = 0)
        assertEquals(List(16) { it * SAMPLE_RATE / 2 }, attacks(straight, SAMPLE_RATE * 8))
        val clock = BeatSequencer(Random(settings.seed))
        clock.configure(settings)
        val pitches = mutableSetOf<Double>()
        repeat(SAMPLE_RATE * 12) {
            clock.advance()
            if (clock.attack) pitches.add(clock.pitch)
        }
        assertTrue(pitches.size > 3)
        assertTrue(pitches.all { it in 0.5..2.0 })
    }

    @Test
    fun savedVariationReplaysAndLegacyNamesStillOpen() {
        val prefix = "content://${GeneratedTrack.AUTHORITY}/tracks/"
        val suffix = "a61ef8f0-98bb-4789-a82d-aa0450c612ef.m4a"
        val legacy = GeneratedTrack.settings(prefix + "v1_LOW_69_BEATS_133_2_" + suffix)
        assertEquals(GeneratorSettings(Signal.LOW, 69, Rhythm.BEATS, 133, 2), legacy)
        val settings = GeneratorPreset.DEEP.sound.copy(
            volume = 72, minGapMs = 150, maxGapMs = 499, seed = 93
        )
        val uri = prefix + GeneratedTrack.fileName(settings)
        val reopened = requireNotNull(GeneratedTrack.settings(uri))
        assertEquals(settings, reopened)
        // Старый v2 с ненулевым полем рисунка продолжает открываться, удалённый CUSTOM — нет.
        assertEquals(settings, GeneratedTrack.settings(uri.replace("_0_93_", "_39321_93_")))
        assertNull(GeneratedTrack.settings(uri.replace("_GROOVE_", "_CUSTOM_")))
        assertTrue(GeneratedTrack.isOwnFileUri(uri.replace("_GROOVE_", "_CUSTOM_")))
        assertArrayEquals(render(settings, generator = Generator()), render(reopened, generator = Generator()))
        assertNull(GeneratedTrack.settings(uri.replace("_72_", "_101_")))
        assertNull(GeneratedTrack.settings(uri.replace("_72_", "_")))
        assertNull(GeneratedTrack.settings(uri.replace("v2_", "v1_")))
    }

    @Test
    fun previousNeverResurrectsLiveSource() {
        val history = TrackHistory()
        val track = TrackEntity(uri = "content://library/1", title = "1")
        history.recordStart(track)
        history.recordStart(TrackEntity(uri = LIVE_GENERATOR_URI, title = "live"))
        history.recordStart(track.copy(uri = "content://library/2"))
        assertEquals(track, history.popPrevious())
        assertNull(history.popPrevious())
    }

    @Test
    fun renderPcm16MatchesDirectAndHeapByteBuffersAcrossChunkSizes() {
        for (preset in GeneratorPreset.entries) {
            val settings = preset.sound.copy(volume = 73, seed = 42)
            val totalFrames = SAMPLE_RATE * 2

            val heapOut = ByteBuffer.allocate(totalFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
            Generator().render(settings, heapOut, totalFrames)

            val directOut = ByteBuffer.allocateDirect(totalFrames * 2).order(ByteOrder.LITTLE_ENDIAN)
            Generator().render(settings, directOut, totalFrames)
            val directBytes = ByteArray(totalFrames * 2)
            directOut.flip()
            directOut.get(directBytes)

            val chunkedBytes = ByteArray(totalFrames * 2)
            val gen = Generator()
            var pos = 0
            val sizes = intArrayOf(137, 1024, 4096, 16_384)
            var stepIndex = 0
            while (pos < totalFrames) {
                val n = minOf(sizes[stepIndex++ % sizes.size], totalFrames - pos)
                gen.renderPcm16(settings, chunkedBytes, pos * 2, n)
                pos += n
            }

            assertArrayEquals(preset.name, heapOut.array(), directBytes)
            assertArrayEquals(preset.name, heapOut.array(), chunkedBytes)
        }
    }

    @Test
    fun syntheticUriRoundTripsAndStaysDistinctFromLegacyFileUris() {
        val settings = GeneratorPreset.DEEP.sound.copy(
            minutes = 45,
            volume = 78,
            minGapMs = 120,
            maxGapMs = 890,
            seed = 517
        )
        val uri1 = GeneratedTrack.syntheticUri(settings)
        val uri2 = GeneratedTrack.syntheticUri(settings)
        assertTrue(GeneratedTrack.isSyntheticUri(uri1))
        assertFalse(GeneratedTrack.isOwnFileUri(uri1))
        assertFalse(uri1 == uri2)
        assertEquals(settings, GeneratedTrack.settings(uri1))
        assertEquals(settings, GeneratedTrack.settings(uri2))
        assertNull(GeneratedTrack.settings(uri1 + ".m4a"))
        assertNull(GeneratedTrack.settings(uri1.replace("_45_", "_481_")))
        assertEquals(settings.copy(minutes = 480), GeneratedTrack.settings(uri1.replace("_45_", "_480_")))
        assertFalse(GeneratedTrack.isSyntheticUri("content://${GeneratedTrack.AUTHORITY}/tracks/" + GeneratedTrack.fileName(settings)))
    }

    @Test
    fun seekToZeroMatchesFreshRenderAndSeekToOffsetMatchesSignalEnvelope() {
        val settings = GeneratorPreset.PULSE.sound.copy(volume = 75, percussion = 0, seed = 42)
        val targetFrame = SAMPLE_RATE * 3L
        val full = render(settings, (targetFrame + SAMPLE_RATE).toInt(), Generator())
        val expectedTail = full.copyOfRange(targetFrame.toInt(), full.size)

        val sought = Generator()
        sought.seekTo(settings, targetFrame)
        val actualTail = render(settings, SAMPLE_RATE, sought)

        // Огибающие и перепады тона совпадают: сравниваем амплитуду по окнам 10 мс.
        val window = SAMPLE_RATE / 100
        for (block in 0 until (SAMPLE_RATE / window)) {
            var expPeak = 0
            var actPeak = 0
            val base = block * window
            for (i in 0 until window) {
                expPeak = maxOf(expPeak, abs(expectedTail[base + i].toInt()))
                actPeak = maxOf(actPeak, abs(actualTail[base + i].toInt()))
            }
            assertTrue(
                "block=$block exp=$expPeak act=$actPeak",
                abs(expPeak - actPeak) <= 250
            )
        }

        val zeroGenerator = Generator()
        zeroGenerator.seekTo(settings, 0L)
        assertArrayEquals(render(settings, SAMPLE_RATE, Generator()), render(settings, SAMPLE_RATE, zeroGenerator))
    }

    @Test
    fun seekNearEndOfEightHourTrackCompletesQuickly() {
        val settings = GeneratorPreset.CHAOS.sound.copy(minutes = 480, minGapMs = 50, maxGapMs = 80, seed = 9)
        val generator = Generator()
        val startNs = System.nanoTime()
        generator.seekTo(settings, 479L * 60L * SAMPLE_RATE)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Seek took too long: ${elapsedMs}ms", elapsedMs < 2_000L)
        val tail = render(settings, SAMPLE_RATE / 2, generator)
        assertTrue(tail.any { it != 0.toShort() })
    }

    @Test
    fun randomizeKeepsSelectedSignalAndPreservesVolumeAndDuration() {
        val rng = Random(1234)
        for (signal in Signal.entries) {
            var current = GeneratorSettings(
                signal = signal,
                hz = signal.initialHz,
                rhythm = Rhythm.CONTINUOUS,
                volume = 42,
                minutes = 180
            )
            val frequencies = mutableSetOf<Int>()
            val rhythms = mutableSetOf<Rhythm>()
            repeat(30) {
                val next = current.randomize(rng)
                assertEquals("Тип звука должен сохраняться", signal, next.signal)
                assertEquals(42, next.volume)
                assertEquals(180, next.minutes)
                assertTrue("Частота в диапазоне ${signal.range}: ${next.hz}", next.hz in signal.range)
                if (!signal.isBass) {
                    assertEquals("Для не-баса перепады тона сброшены", 0, next.motion)
                }
                if (signal == Signal.NOISE && current.rhythm == Rhythm.CONTINUOUS) {
                    assertFalse("Для шума непрерывный ритм не должен повторяться без изменений", next.rhythm == Rhythm.CONTINUOUS)
                }
                assertFalse(
                    next.hz == current.hz &&
                        next.rhythm == current.rhythm &&
                        next.bpm == current.bpm &&
                        next.motion == current.motion &&
                        next.variety == current.variety &&
                        next.percussion == current.percussion &&
                        next.length == current.length &&
                        next.minGapMs == current.minGapMs &&
                        next.maxGapMs == current.maxGapMs
                )
                frequencies += next.hz
                rhythms += next.rhythm
                current = next
            }
            if (signal != Signal.NOISE) {
                assertTrue("Expected multiple frequencies for $signal, got $frequencies", frequencies.size >= 5)
            }
            assertTrue("Expected multiple rhythms for $signal, got $rhythms", rhythms.size >= 3)
        }
    }

    @Test
    fun allStylesPlayMultipleInstrumentsSimultaneously() {
        for (rhythm in Rhythm.entries) {
            val settings = GeneratorSettings(
                signal = Signal.LOW,
                hz = 55,
                rhythm = rhythm,
                bpm = 112,
                motion = 7,
                variety = 75,
                percussion = 70,
                length = 70,
                minGapMs = 120,
                maxGapMs = 450,
                seed = 31
            )
            val generator = Generator()
            val block = ByteArray(480 * 2)
            var maxConcurrent = 0
            var polyphonicBlocks = 0
            // Проверяем 8 секунд звучания по блокам 10 мс
            repeat(800) {
                generator.renderPcm16(settings, block, 0, 480)
                val count = Integer.bitCount(generator.activeInstrumentMask)
                if (count > maxConcurrent) maxConcurrent = count
                if (count >= 2) polyphonicBlocks++
            }
            if (rhythm == Rhythm.CONTINUOUS) {
                // В CONTINUOUS дрон многослойный + периодические низкочастотные волны/погружения
                assertTrue("CONTINUOUS должен быть активен", maxConcurrent >= 1)
                assertTrue("CONTINUOUS должен периодически добавлять второй низкочастотный слой", polyphonicBlocks > 10)
            } else {
                assertTrue(
                    "$rhythm должен воспроизводить минимум 2 инструмента одновременно (max=$maxConcurrent)",
                    maxConcurrent >= 2
                )
                assertTrue(
                    "$rhythm должен часто играть полифонически (polyphonicBlocks=$polyphonicBlocks)",
                    polyphonicBlocks >= 40
                )
            }
        }
    }

    @Test
    fun noClickDiscontinuitiesAtKickAndNoteBoundaries() {
        // Проверяем отсутствие резких цифровых щелчков на низких частотах (где щелчки наиболее заметны)
        val cases = listOf(
            GeneratorPreset.PULSE.sound.copy(percussion = 0, seed = 11),
            GeneratorPreset.DEEP.sound.copy(percussion = 0, seed = 22),
            GeneratorSettings(Signal.SUB, 42, Rhythm.BEATS, bpm = 100, motion = 5, length = 50, seed = 33),
            GeneratorSettings(Signal.LOW, 55, Rhythm.HITS, bpm = 120, motion = 5, length = 40, seed = 44),
            GeneratorSettings(Signal.SUB, 45, Rhythm.CONTINUOUS, motion = 5, seed = 55),
            GeneratorSettings(Signal.LOW, 60, Rhythm.RANDOM, motion = 7, minGapMs = 70, maxGapMs = 180, seed = 66)
        )
        for (settings in cases) {
            val samples = render(settings, SAMPLE_RATE * 4, Generator())
            var maxDelta = 0
            for (i in 1 until samples.size) {
                val d = abs(samples[i].toInt() - samples[i - 1].toInt())
                if (d > maxDelta) maxDelta = d
            }
            // При гладких огибающих и фильтрованных гармониках скачок между соседними отсчётами
            // никогда не должен достигать резкого цифрового щелчка (> 4500 при амплитуде 28000).
            assertTrue("Слишком резкий скачок $maxDelta для $settings", maxDelta < 4500)
        }

        // Проверяем плавное переключение стилей на лету без щелчков
        val live = Generator()
        val buf = ByteBuffer.allocate(SAMPLE_RATE * 2).order(ByteOrder.LITTLE_ENDIAN)
        var prevSample = 0
        var maxBoundaryJump = 0
        for (rhythm in listOf(Rhythm.GROOVE, Rhythm.BEATS, Rhythm.HITS, Rhythm.RANDOM, Rhythm.CONTINUOUS, Rhythm.GROOVE)) {
            val s = GeneratorSettings(Signal.LOW, 60, rhythm = rhythm, bpm = 110, motion = 5, seed = 7)
            buf.clear()
            live.render(s, buf, SAMPLE_RATE / 2)
            buf.flip()
            val first = buf.short.toInt()
            val jump = abs(first - prevSample)
            if (jump > maxBoundaryJump) maxBoundaryJump = jump
            var last = first
            while (buf.hasRemaining()) last = buf.short.toInt()
            prevSample = last
        }
        assertTrue("Щелчок на границе смены ритма: $maxBoundaryJump", maxBoundaryJump < 4500)
    }

    @Test
    fun tracksEvolveAcrossBarsAndHaveDynamicVariation() {
        val styles = listOf(Rhythm.GROOVE, Rhythm.BEATS, Rhythm.HITS, Rhythm.RANDOM, Rhythm.CONTINUOUS)
        for (rhythm in styles) {
            val settings = GeneratorSettings(
                signal = Signal.LOW,
                hz = 55,
                rhythm = rhythm,
                bpm = 120,
                motion = 7,
                variety = 80,
                percussion = 65,
                length = 65,
                minGapMs = 110,
                maxGapMs = 520,
                seed = 101
            )
            // 16 секунд = 8 тактов при 120 BPM
            val samples = render(settings, SAMPLE_RATE * 16, Generator())
            val barSamples = SAMPLE_RATE * 2
            val barEnergies = DoubleArray(8) { barIdx ->
                var sum = 0.0
                val base = barIdx * barSamples
                for (i in 0 until barSamples) {
                    val v = samples[base + i].toDouble()
                    sum += v * v
                }
                kotlin.math.sqrt(sum / barSamples)
            }
            // Трек не должен быть зацикленной копией первого такта
            val firstBar = samples.copyOfRange(0, barSamples)
            val fifthBar = samples.copyOfRange(barSamples * 4, barSamples * 5)
            assertFalse("$rhythm: 5-й такт не должен быть копией 1-го", firstBar.contentEquals(fifthBar))
            // Все такты звучат полноценно (не проваливаются в тишину)
            assertTrue(
                "$rhythm: слишком тихий сигнал minRms=${barEnergies.min()}",
                barEnergies.min() > 1500.0
            )
            // Проверяем динамический контраст по четвертным окнам (громкость не плоская)
            val beatWindow = SAMPLE_RATE / 2
            val beatRms = DoubleArray(16) { b ->
                var sum = 0.0
                val base = b * beatWindow
                for (i in 0 until beatWindow) {
                    val v = samples[base + i].toDouble()
                    sum += v * v
                }
                kotlin.math.sqrt(sum / beatWindow)
            }
            val ratio = beatRms.max() / beatRms.min().coerceAtLeast(1.0)
            if (rhythm != Rhythm.CONTINUOUS) {
                assertTrue("$rhythm: слишком плоская динамика ratio=$ratio", ratio > 1.15)
            }
        }
    }

    @Test
    fun eachRhythmStyleProducesDistinctMusicalProfile() {
        val base = GeneratorSettings(
            signal = Signal.LOW,
            hz = 58,
            bpm = 110,
            motion = 6,
            variety = 70,
            percussion = 60,
            length = 65,
            minGapMs = 120,
            maxGapMs = 550,
            seed = 42
        )
        val rendered = Rhythm.entries.associateWith { r ->
            render(base.copy(rhythm = r), SAMPLE_RATE * 4, Generator())
        }
        val list = Rhythm.entries.toList()
        for (i in list.indices) {
            for (j in i + 1 until list.size) {
                val a = rendered[list[i]]!!
                val b = rendered[list[j]]!!
                var diffSum = 0.0
                for (k in a.indices) diffSum += abs(a[k].toInt() - b[k].toInt())
                val meanDiff = diffSum / a.size
                assertTrue(
                    "Стили ${list[i]} и ${list[j]} слишком похожи (meanDiff=$meanDiff)",
                    meanDiff > 2000.0
                )
            }
        }
    }

    @Test
    fun allPresetsHaveHealthyAudibleFullnessAndNoClipping() {
        for (preset in GeneratorPreset.entries) {
            val settings = preset.sound.copy(volume = 70, seed = 42)
            val samples = render(settings, SAMPLE_RATE * 6, Generator())
            var sumSq = 0.0
            var peak = 0
            for (s in samples) {
                val v = s.toInt()
                sumSq += v.toDouble() * v
                val av = abs(v)
                if (av > peak) peak = av
            }
            val rms = kotlin.math.sqrt(sumSq / samples.size)
            assertTrue("${preset.name}: слишком тихий RMS=$rms", rms > 2200.0)
            assertTrue("${preset.name}: пик слишком низкий peak=$peak", peak > 7000)
            assertTrue("${preset.name}: превышен лимит амплитуды peak=$peak", peak <= (28000 * 0.70 + 1).toInt())
        }
    }

    /** Простой in-place radix-2 FFT для спектрального анализа тестов (размер N = степень двойки). */
    private fun fftPowerSpectrum(samples: ShortArray, offset: Int, n: Int): DoubleArray {
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        val twoPiOverN = 2.0 * kotlin.math.PI / n
        for (i in 0 until n) {
            val hann = 0.5 * (1.0 - kotlin.math.cos(twoPiOverN * i))
            re[i] = samples[offset + i].toDouble() * hann
        }
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
            }
        }
        var len = 2
        while (len <= n) {
            val half = len ushr 1
            val ang = -2.0 * kotlin.math.PI / len
            val wLenRe = kotlin.math.cos(ang)
            val wLenIm = kotlin.math.sin(ang)
            var start = 0
            while (start < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[start + k]
                    val uIm = im[start + k]
                    val vRe = re[start + k + half] * wRe - im[start + k + half] * wIm
                    val vIm = re[start + k + half] * wIm + im[start + k + half] * wRe
                    re[start + k] = uRe + vRe
                    im[start + k] = uIm + vIm
                    re[start + k + half] = uRe - vRe
                    im[start + k + half] = uIm - vIm
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                }
                start += len
            }
            len = len shl 1
        }
        return DoubleArray(n / 2) { k -> re[k] * re[k] + im[k] * im[k] }
    }

    private fun averagedSpectrum(samples: ShortArray, fftSize: Int = 4096): DoubleArray {
        val bins = DoubleArray(fftSize / 2)
        val hop = fftSize / 2
        var count = 0
        var pos = 0
        while (pos + fftSize <= samples.size) {
            val spec = fftPowerSpectrum(samples, pos, fftSize)
            for (k in bins.indices) bins[k] += spec[k]
            count++
            pos += hop
        }
        if (count > 0) {
            for (k in bins.indices) bins[k] /= count
        }
        return bins
    }

    private fun bandEnergy(spectrum: DoubleArray, fftSize: Int, loHz: Double, hiHz: Double): Double {
        val binHz = SAMPLE_RATE.toDouble() / fftSize
        val lo = (loHz / binHz).toInt().coerceIn(1, spectrum.lastIndex)
        val hi = (hiHz / binHz).toInt().coerceIn(lo, spectrum.lastIndex)
        var sum = 0.0
        for (k in lo..hi) sum += spectrum[k]
        return sum
    }

    private fun spectralCentroidHz(spectrum: DoubleArray, fftSize: Int): Double {
        val binHz = SAMPLE_RATE.toDouble() / fftSize
        var num = 0.0
        var den = 0.0
        for (k in 1 until spectrum.size) {
            val mag = kotlin.math.sqrt(spectrum[k])
            num += (k * binHz) * mag
            den += mag
        }
        return if (den > 1e-9) num / den else 0.0
    }

    @Test
    fun subAndLowSuppressHighFrequencyLeakageAcrossAllRhythms() {
        val fftSize = 4096
        for (rhythm in Rhythm.entries) {
            val subSettings = GeneratorSettings(
                signal = Signal.SUB,
                hz = 38,
                rhythm = rhythm,
                bpm = 110,
                motion = 10,
                variety = 85,
                percussion = 85,
                length = 80,
                minGapMs = 110,
                maxGapMs = 520,
                seed = 77
            )
            val subSamples = render(subSettings, SAMPLE_RATE * 4, Generator())
            val subSpec = averagedSpectrum(subSamples, fftSize)
            val subTotal = bandEnergy(subSpec, fftSize, 12.0, 20_000.0)
            val subCore = bandEnergy(subSpec, fftSize, 12.0, 250.0)
            val subHigh = bandEnergy(subSpec, fftSize, 600.0, 20_000.0)
            assertTrue("SUB $rhythm: слишком слабый сигнал", subTotal > 1e6)
            assertTrue(
                "SUB $rhythm: энергия <=250 Гц должна доминировать (${subCore / subTotal})",
                subCore / subTotal > 0.90
            )
            assertTrue(
                "SUB $rhythm: утечка ВЧ >=600 Гц (${subHigh / subTotal})",
                subHigh / subTotal < 0.015
            )

            val lowSettings = GeneratorSettings(
                signal = Signal.LOW,
                hz = 58,
                rhythm = rhythm,
                bpm = 132,
                motion = 10,
                variety = 85,
                percussion = 85,
                length = 65,
                minGapMs = 110,
                maxGapMs = 520,
                seed = 77
            )
            val lowSamples = render(lowSettings, SAMPLE_RATE * 4, Generator())
            val lowSpec = averagedSpectrum(lowSamples, fftSize)
            val lowTotal = bandEnergy(lowSpec, fftSize, 15.0, 20_000.0)
            val lowCore = bandEnergy(lowSpec, fftSize, 15.0, 750.0)
            val lowHigh = bandEnergy(lowSpec, fftSize, 1_500.0, 20_000.0)
            assertTrue("LOW $rhythm: слишком слабый сигнал", lowTotal > 1e6)
            assertTrue(
                "LOW $rhythm: энергия <=750 Гц должна доминировать (${lowCore / lowTotal})",
                lowCore / lowTotal > 0.90
            )
            assertTrue(
                "LOW $rhythm: утечка ВЧ >=1500 Гц (${lowHigh / lowTotal})",
                lowHigh / lowTotal < 0.015
            )
        }
    }

    @Test
    fun subExhibitsCurvedPitchDivesAndShortHitVsLongBoomContrast() {
        // 1. Проверяем наличие выраженного погружения частоты вниз во время саб-фразы
        val diveSettings = GeneratorSettings(
            signal = Signal.SUB,
            hz = 34,
            rhythm = Rhythm.GROOVE,
            bpm = 90,
            motion = 12,
            variety = 90,
            percussion = 70,
            length = 90,
            seed = 23
        )
        val samples = render(diveSettings, SAMPLE_RATE * 6, Generator())
        val win = 4096
        val hop = 2048
        val dominantHz = mutableListOf<Double>()
        var pos = 0
        while (pos + win <= samples.size) {
            val spec = fftPowerSpectrum(samples, pos, win)
            var peakBin = 1
            var peakVal = 0.0
            // Ищем пик фундаментала в 15..160 Гц
            val maxBin = (160.0 * win / SAMPLE_RATE).toInt()
            for (k in 1..maxBin) {
                if (spec[k] > peakVal) {
                    peakVal = spec[k]
                    peakBin = k
                }
            }
            if (peakVal > 1e8) {
                dominantHz.add(peakBin * SAMPLE_RATE.toDouble() / win)
            }
            pos += hop
        }
        var foundPlunge = false
        for (i in 0 until dominantHz.size - 3) {
            val startF = dominantHz[i]
            val minAfter = minOf(dominantHz[i + 1], dominantHz[i + 2], dominantHz[i + 3])
            if (startF >= 52.0 && minAfter <= 42.0 && (startF - minAfter) >= 18.0) {
                foundPlunge = true
                break
            }
        }
        assertTrue("SUB должен демонстрировать кривое погружение частоты вниз (dominantHz=$dominantHz)", foundPlunge)

        // 2. Проверяем динамический контраст между короткими саб-ударами (length=20) и долгими бумами (length=95)
        val shortHits = render(diveSettings.copy(length = 20, percussion = 40), SAMPLE_RATE * 4, Generator())
        val longBooms = render(diveSettings.copy(length = 95, percussion = 40), SAMPLE_RATE * 4, Generator())
        fun rmsAll(arr: ShortArray): Double {
            var s = 0.0
            for (v in arr) s += v.toDouble() * v
            return kotlin.math.sqrt(s / arr.size)
        }
        val shortRms = rmsAll(shortHits)
        val longRms = rmsAll(longBooms)
        assertTrue("Короткие саб-удары должны быть громкими (shortRms=$shortRms)", shortRms > 3500.0)
        assertTrue(
            "Долгие саб-бумы должны держать заметно более высокую энергию (longRms=$longRms vs shortRms=$shortRms)",
            longRms > shortRms * 1.20
        )
    }

    @Test
    fun lowDeliversDrivingClubBassEnergyWithBarEvolution() {
        val settings = GeneratorSettings(
            signal = Signal.LOW,
            hz = 55,
            rhythm = Rhythm.GROOVE,
            bpm = 136,
            motion = 9,
            variety = 90,
            percussion = 85,
            length = 60,
            seed = 51
        )
        // 8 тактов при 136 BPM (~14.1 сек)
        val barSamples = (SAMPLE_RATE * 60.0 * 4.0 / 136.0).toInt()
        val samples = render(settings, barSamples * 8, Generator())

        var totalSq = 0.0
        for (s in samples) totalSq += s.toDouble() * s
        val totalRms = kotlin.math.sqrt(totalSq / samples.size)
        assertTrue("Клубный LOW должен звучать плотно и энергично (rms=$totalRms)", totalRms > 5_000.0)

        val spec = averagedSpectrum(samples, 4096)
        val centroid = spectralCentroidHz(spec, 4096)
        assertTrue("Клубный LOW должен оставаться в низком басовом регистре (centroid=$centroid)", centroid < 320.0)

        val bar1 = samples.copyOfRange(0, barSamples)
        val bar4 = samples.copyOfRange(barSamples * 3, barSamples * 4)
        val bar5 = samples.copyOfRange(barSamples * 4, barSamples * 5)
        assertFalse("4-й такт (разгон/сбивка) не должен повторять 1-й", bar1.contentEquals(bar4))
        assertFalse("5-й такт (дроп/новая фраза) не должен повторять 1-й", bar1.contentEquals(bar5))
    }

    @Test
    fun highProducesLowPitchedTransformerHumRespondingMonotonicallyToHz() {
        assertTrue("Signal.HIGH.initialHz должен быть снижен в тяжёлый индустриальный диапазон", Signal.HIGH.initialHz in 250..450)

        // 1. Проверяем низкий индустриальный центроид и амплитудные биения на стартовой частоте во всех ритмах
        for (rhythm in Rhythm.entries) {
            val s = GeneratorSettings(
                signal = Signal.HIGH,
                hz = Signal.HIGH.initialHz,
                rhythm = rhythm,
                bpm = 96,
                variety = 70,
                percussion = 60,
                length = 70,
                minGapMs = 150,
                maxGapMs = 600,
                seed = 37
            )
            val samples = render(s, SAMPLE_RATE * 4, Generator())
            val spec = averagedSpectrum(samples, 4096)
            val centroid = spectralCentroidHz(spec, 4096)
            assertTrue(
                "HIGH $rhythm при ${s.hz} Гц должен звучать как низкий гул трансформатора (centroid=$centroid)",
                centroid < 600.0
            )
            // Амплитудная модуляция (биения/пульсация)
            val block = SAMPLE_RATE / 20 // 50 мс
            val blockRms = DoubleArray(samples.size / block) { idx ->
                var sum = 0.0
                val base = idx * block
                for (i in 0 until block) {
                    val v = samples[base + i].toDouble()
                    sum += v * v
                }
                kotlin.math.sqrt(sum / block)
            }
            val amRatio = blockRms.max() / blockRms.min().coerceAtLeast(1.0)
            assertTrue("HIGH $rhythm должен иметь выраженные биения/модуляцию (amRatio=$amRatio)", amRatio > 1.15)
        }

        // 2. Монотонный отклик спектрального центроида на изменение hz по всему диапазону 250..16000
        val testFreqs = listOf(250, 850, 4_000, 16_000)
        val centroids = testFreqs.map { hz ->
            val samples = render(
                GeneratorSettings(signal = Signal.HIGH, hz = hz, rhythm = Rhythm.CONTINUOUS, seed = 19),
                SAMPLE_RATE * 3,
                Generator()
            )
            spectralCentroidHz(averagedSpectrum(samples, 4096), 4096)
        }
        for (i in 0 until centroids.lastIndex) {
            assertTrue(
                "Центроид HIGH должен монотонно расти с частотой: ${testFreqs[i]}->${centroids[i]} vs ${testFreqs[i + 1]}->${centroids[i + 1]}",
                centroids[i] < centroids[i + 1]
            )
        }
        assertTrue("Даже на 16000 Гц HIGH остаётся гулом оборудования, а не писком (centroid=${centroids.last()})", centroids.last() < 1_800.0)
    }

    @Test
    fun signalAwareRandomizerMatchesProfileDistributions() {
        val rng = Random(2026)

        // LOW: клубные ритмы, 118..160 BPM, 38..105 Гц
        var low = GeneratorSettings(signal = Signal.LOW)
        val lowPicks = List(200) { low = low.randomize(rng); low }
        assertEquals(Rhythm.entries.toSet(), lowPicks.map { it.rhythm }.toSet())
        assertTrue(lowPicks.count { it.rhythm in setOf(Rhythm.GROOVE, Rhythm.HITS, Rhythm.BEATS) } >= 140)
        assertTrue(lowPicks.count { it.bpm in 118..160 } >= 140)
        assertTrue(lowPicks.count { it.hz in 38..105 } >= 140)

        // SUB: фокус 20..58 Гц, сильный motion, широкий контраст length
        var sub = GeneratorSettings(signal = Signal.SUB)
        val subPicks = List(200) { sub = sub.randomize(rng); sub }
        assertEquals(Rhythm.entries.toSet(), subPicks.map { it.rhythm }.toSet())
        assertTrue(subPicks.count { it.hz in 20..58 } >= 140)
        assertTrue(subPicks.count { it.motion >= 5 } >= 140)
        assertTrue(subPicks.count { it.length <= 45 } >= 50)
        assertTrue(subPicks.count { it.length >= 65 } >= 65)

        // HIGH: смещён в 250..850 Гц и ритмы CONTINUOUS/BEATS/RANDOM
        var high = GeneratorSettings(signal = Signal.HIGH)
        val highPicks = List(200) { high = high.randomize(rng); high }
        assertEquals(Rhythm.entries.toSet(), highPicks.map { it.rhythm }.toSet())
        assertTrue(highPicks.count { it.hz in 250..850 } >= 140)
        assertTrue(highPicks.count { it.rhythm in setOf(Rhythm.CONTINUOUS, Rhythm.BEATS, Rhythm.RANDOM) } >= 120)
    }
}
