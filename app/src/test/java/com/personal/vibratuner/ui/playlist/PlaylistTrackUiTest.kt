package com.personal.vibratuner.ui.playlist

import com.personal.vibratuner.data.download.DownloadableTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistTrackUiTest {
    private val track = PlaylistTrackUi("https://example.org/a", "A", "B", durationMs = 42_000L)

    @Test
    fun downloadPreservesTrackMetadata() {
        assertEquals(DownloadableTrack(track.trackUri, "A", "B", 42_000L), track.toDownloadableTrack())
    }

    @Test
    fun downloadOmitsMissingOrBlankArtist() {
        for (artist in listOf(null, "", "   ")) {
            assertNull(track.copy(artist = artist).toDownloadableTrack().artist)
        }
    }
}
