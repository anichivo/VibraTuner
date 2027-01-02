package com.personal.vibratuner.audio.eq

import android.media.AudioTrack
import android.media.audiofx.Equalizer
import android.util.Log
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Изолированная аудиосессия без запуска воспроизведения. */
class EqualizerBandsTest {
    @Test fun androidAppliesBothDirectionsToLowAndHighBands() {
        val track = AudioTrack.Builder().build()
        try {
            assumeTrue(track.audioSessionId > 0)
            val eq = try {
                Equalizer(0, track.audioSessionId)
            } catch (_: UnsupportedOperationException) {
                return
            }
            try {
                val centers = IntArray(eq.numberOfBands.toInt()) { eq.getCenterFreq(it.toShort()) }
                val range = eq.bandLevelRange
                assumeTrue(range[0] < 0 && range[1] > 0)
                assumeTrue(centers.any { it in 1..250_000 } && centers.any { it >= 4_000_000 })
                for (bass in listOf(100, -100)) {
                    val levels = EqualizerMath.bandLevelsMillibels(
                        bass, -bass, centers, range[0].toInt(), range[1].toInt()
                    )
                    levels.forEachIndexed { i, level -> eq.setBandLevel(i.toShort(), level.toShort()) }
                    eq.enabled = true
                    assertTrue(eq.enabled)
                    val actual = IntArray(centers.size) { eq.getBandLevel(it.toShort()).toInt() }
                    Log.i("EqualizerBandsTest", "mHz=${centers.toList()}, mB=${actual.toList()}")
                    for (i in centers.indices) {
                        if (centers[i] in 1..250_000) assertTrue(actual[i] * bass > 0)
                        if (centers[i] >= 4_000_000) assertTrue(actual[i] * bass < 0)
                    }
                }
            } finally {
                eq.release()
            }
        } finally {
            track.release()
        }
    }
}
