package com.personal.vibratuner.ui.music

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackProgressUiStateTest {
    private val progress = PlaybackProgressUiState(trackUri = "current", durationMs = 20_000L)

    @Test
    fun usesPlayerDurationOnlyForMatchingTrack() {
        assertEquals(20_000L, progress.durationFor("current", 15_000L))
        assertEquals(15_000L, progress.durationFor("next", 15_000L))
    }

    @Test
    fun fallsBackToMetadataOrZeroWhenDurationIsUnknown() {
        assertEquals(15_000L, progress.copy(durationMs = 0L).durationFor("current", 15_000L))
        assertEquals(0L, progress.durationFor("next", -1L))
    }
}
