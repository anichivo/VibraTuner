package com.personal.vibratuner.ui.equalizer

import com.personal.vibratuner.audio.eq.EqualizerBandRange
import com.personal.vibratuner.audio.eq.EqualizerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Чистое сопоставление пресетов и применение пресета (без Android). */
class EqualizerPresetTest {

    @Test
    fun everyPresetMatchesItsExactValues() {
        assertEquals(
            EqualizerPreset.NEUTRAL,
            EqualizerPreset.of(
                EqualizerSettings(bassPercent = 0, treblePercent = 0, overboostPercent = 0, echoDelayMs = 0)
            )
        )
        assertEquals(
            EqualizerPreset.BASS,
            EqualizerPreset.of(
                EqualizerSettings(bassPercent = 70, treblePercent = -80, overboostPercent = 0, echoDelayMs = 0)
            )
        )
        assertEquals(
            EqualizerPreset.TREBLE,
            EqualizerPreset.of(
                EqualizerSettings(bassPercent = -60, treblePercent = 70, overboostPercent = 0, echoDelayMs = 0)
            )
        )
        assertEquals(
            EqualizerPreset.ECHO,
            EqualizerPreset.of(
                EqualizerSettings(bassPercent = 60, treblePercent = -40, overboostPercent = 0, echoDelayMs = 100)
            )
        )
    }

    @Test
    fun presetToneDecibelsMatchRequestedDefaults() {
        val range = EqualizerBandRange.DEFAULT
        assertEquals(-12, EqualizerFormat.toneDecibels(EqualizerPreset.BASS.treblePercent, range))
        assertEquals(-9, EqualizerFormat.toneDecibels(EqualizerPreset.TREBLE.bassPercent, range))
        assertEquals(9, EqualizerFormat.toneDecibels(EqualizerPreset.ECHO.bassPercent, range))
        assertEquals(-6, EqualizerFormat.toneDecibels(EqualizerPreset.ECHO.treblePercent, range))
        assertEquals(100, EqualizerPreset.ECHO.echoDelayMs)
    }

    @Test
    fun oneValueOff_isNotSelected() {
        assertNull(
            EqualizerPreset.of(EqualizerSettings(bassPercent = 70, treblePercent = 0, overboostPercent = 0))
        )
        assertNull(
            EqualizerPreset.of(EqualizerSettings(bassPercent = 70, treblePercent = -80, overboostPercent = 10))
        )
        assertNull(
            EqualizerPreset.of(EqualizerSettings(bassPercent = 70, treblePercent = -80, echoDelayMs = 100))
        )
        assertNull(
            EqualizerPreset.of(EqualizerSettings(bassPercent = 60, treblePercent = -40, echoDelayMs = 0))
        )
    }

    @Test
    fun speedAndSwitchesDoNotAffectMatching() {
        val settings = EqualizerSettings(
            enabled = false,
            bassPercent = 70,
            treblePercent = -80,
            overboostPercent = 0,
            echoDelayMs = 0,
            speed = 2.5f
        )
        assertEquals(EqualizerPreset.BASS, EqualizerPreset.of(settings))
    }

    @Test
    fun applyPresetChangesToneAndEchoAndLeavesSpeedAndSwitches() {
        val original = EqualizerSettings(
            enabled = true,
            bassPercent = 10,
            treblePercent = 20,
            overboostPercent = 30,
            echoDelayMs = 500,
            speed = 3.0f,
            scheduledFromMax = false
        )
        val echo = EqualizerPreset.ECHO.applyTo(original)
        assertEquals(60, echo.bassPercent)
        assertEquals(-40, echo.treblePercent)
        assertEquals(0, echo.overboostPercent)
        assertEquals(100, echo.echoDelayMs)
        assertEquals(true, echo.enabled)
        assertEquals(3.0f, echo.speed, 0.0001f)
        assertEquals(false, echo.scheduledFromMax)

        val neutral = EqualizerPreset.NEUTRAL.applyTo(echo)
        assertEquals(0, neutral.bassPercent)
        assertEquals(0, neutral.treblePercent)
        assertEquals(0, neutral.overboostPercent)
        assertEquals(0, neutral.echoDelayMs)
    }
}
