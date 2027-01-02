package com.personal.vibratuner.ui.music

import com.personal.vibratuner.audio.generator.GeneratorSettings
import com.personal.vibratuner.audio.generator.Signal
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratorControlTest {

    @Test
    fun baseStepScalesWithRangeSpan() {
        assertEquals(1, baseStepForRange(GeneratorSettings.MOTION))
        assertEquals(2, baseStepForRange(Signal.SUB.range))
        assertEquals(5, baseStepForRange(GeneratorSettings.PERCENT))
        assertEquals(5, baseStepForRange(GeneratorSettings.TEMPO))
        assertEquals(5, baseStepForRange(1..480))
        assertEquals(50, baseStepForRange(GeneratorSettings.GAP))
        assertEquals(100, baseStepForRange(Signal.HIGH.range))
    }

    @Test
    fun singleStepSnapsToCleanMultiplesAndClampsAtEdges() {
        assertEquals(75, stepGeneratorValue(70, GeneratorSettings.PERCENT, +1))
        assertEquals(65, stepGeneratorValue(70, GeneratorSettings.PERCENT, -1))
        assertEquals(100, stepGeneratorValue(99, GeneratorSettings.PERCENT, +1))
        assertEquals(0, stepGeneratorValue(3, GeneratorSettings.PERCENT, -1))

        assertEquals(1, stepGeneratorValue(3, 1..480, -1))
        assertEquals(5, stepGeneratorValue(3, 1..480, +1))
        assertEquals(480, stepGeneratorValue(479, 1..480, +1))

        assertEquals(15, stepGeneratorValue(16, Signal.SUB.range, -1))
        assertEquals(16, stepGeneratorValue(15, Signal.SUB.range, +1))

        assertEquals(100, stepGeneratorValue(65, GeneratorSettings.GAP, +1))
        assertEquals(50, stepGeneratorValue(65, GeneratorSettings.GAP, -1))
        assertEquals(5000, stepGeneratorValue(4980, GeneratorSettings.GAP, +1))

        assertEquals(6, stepGeneratorValue(5, GeneratorSettings.MOTION, +1))
        assertEquals(4, stepGeneratorValue(5, GeneratorSettings.MOTION, -1))
    }

    @Test
    fun canStepRemainsEnabledOneUnitFromEdge() {
        assertTrue(canStepGeneratorValue(2, 1..480, -1))
        assertFalse(canStepGeneratorValue(1, 1..480, -1))
        assertTrue(canStepGeneratorValue(479, 1..480, +1))
        assertFalse(canStepGeneratorValue(480, 1..480, +1))
    }

    @Test
    fun progressiveRepeatAcceleratesAndTraversesEveryRangeQuickly() {
        for (range in listOf(
            GeneratorSettings.PERCENT,
            GeneratorSettings.MOTION,
            1..480,
            GeneratorSettings.TEMPO,
            GeneratorSettings.GAP,
            Signal.SUB.range,
            Signal.LOW.range,
            Signal.HIGH.range
        )) {
            val base = baseStepForRange(range)
            assertEquals(base, repeatStepForCount(range, 0))
            assertTrue(repeatStepForCount(range, 6) > base)
            assertTrue(repeatStepForCount(range, 14) > repeatStepForCount(range, 6))
            assertTrue(repeatStepForCount(range, 20) >= repeatStepForCount(range, 14))

            // Симулируем удержание «+» от минимума до максимума: не дольше ~2 секунд.
            var value = range.first
            var count = 0
            var elapsedMs = 250L
            while (canStepGeneratorValue(value, range, +1) && count < 200) {
                value = stepGeneratorValue(value, range, +1, repeatStepForCount(range, count))
                count++
                elapsedMs += repeatDelayForCount(count)
            }
            assertEquals("Did not reach end of $range", range.last, value)
            assertTrue("Traversal of $range took ${elapsedMs}ms", elapsedMs <= 2_200L)
        }
    }

    @Test
    fun sliderKeepsEndpointsReachableForLinearAndLogarithmicRanges() {
        assertEquals(0, generatorValueFromFraction(0f, GeneratorSettings.PERCENT, logarithmic = false))
        assertEquals(100, generatorValueFromFraction(1f, GeneratorSettings.PERCENT, logarithmic = false))

        assertEquals(1, generatorValueFromFraction(0f, 1..480, logarithmic = true))
        assertEquals(480, generatorValueFromFraction(1f, 1..480, logarithmic = true))
        val midDuration = generatorValueFromFraction(0.5f, 1..480, logarithmic = true)
        assertTrue("midDuration=$midDuration", midDuration in 15..30)

        assertEquals(15, generatorValueFromFraction(0f, Signal.SUB.range, logarithmic = false))
        assertEquals(80, generatorValueFromFraction(1f, Signal.SUB.range, logarithmic = false))

        assertEquals(250, generatorValueFromFraction(0f, Signal.HIGH.range, logarithmic = true))
        assertEquals(16_000, generatorValueFromFraction(1f, Signal.HIGH.range, logarithmic = true))
        val midHigh = generatorValueFromFraction(0.5f, Signal.HIGH.range, logarithmic = true)
        assertTrue(midHigh in Signal.HIGH.range && midHigh % 10 == 0)

        assertEquals(0f, generatorValueFraction(0, GeneratorSettings.MOTION, logarithmic = false), 0.001f)
        assertEquals(0.5f, generatorValueFraction(6, GeneratorSettings.MOTION, logarithmic = false), 0.001f)
        assertEquals(1f, generatorValueFraction(12, GeneratorSettings.MOTION, logarithmic = false), 0.001f)
    }

    @Test
    fun generatedTracksNewestFirstFiltersAndSortsDescending() {
        val imported = TrackEntity(id = 10, uri = "content://imp/1", title = "Imp", dateAdded = 9_000L, source = TrackSource.IMPORTED.value)
        val oldest = TrackEntity(id = 1, uri = "vibratuner:generated/1", title = "Old", dateAdded = 1_000L, source = TrackSource.GENERATED.value)
        val sameTimeLowerId = TrackEntity(id = 2, uri = "vibratuner:generated/2", title = "MidA", dateAdded = 2_000L, source = TrackSource.GENERATED.value)
        val sameTimeHigherId = TrackEntity(id = 3, uri = "vibratuner:generated/3", title = "MidB", dateAdded = 2_000L, source = TrackSource.GENERATED.value)
        val newest = TrackEntity(id = 4, uri = "vibratuner:generated/4", title = "New", dateAdded = 5_000L, source = TrackSource.GENERATED.value)

        val sorted = generatedTracksNewestFirst(listOf(oldest, imported, sameTimeLowerId, newest, sameTimeHigherId))
        assertEquals(listOf(4L, 3L, 2L, 1L), sorted.map { it.id })
    }
}
