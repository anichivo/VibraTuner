package com.personal.vibratuner.ui.music

import com.personal.vibratuner.audio.coordinator.PlaybackOrigin
import com.personal.vibratuner.audio.generator.LIVE_GENERATOR_URI
import com.personal.vibratuner.data.local.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackOriginFocusTest {

    @Test
    fun returnsNullWhenNoTrackIsActive() {
        assertNull(resolveFocusOrigin(null, PlaybackOrigin.Library))
        assertNull(resolveFocusOrigin(null, PlaybackOrigin.LocalPlaylist(7L)))
    }

    @Test
    fun liveGeneratorTrackAlwaysResolvesToGeneratorOrigin() {
        val liveTrack = TrackEntity(uri = LIVE_GENERATOR_URI, title = "Генератор")
        assertEquals(
            PlaybackOrigin.Generator,
            resolveFocusOrigin(liveTrack, PlaybackOrigin.Library)
        )
        assertEquals(
            PlaybackOrigin.Generator,
            resolveFocusOrigin(liveTrack, PlaybackOrigin.LocalPlaylist(3L))
        )
    }

    @Test
    fun regularTrackPreservesExactPlaybackOrigin() {
        val track = TrackEntity(id = 42L, uri = "content://tracks/42", title = "Track")
        assertEquals(
            PlaybackOrigin.Library,
            resolveFocusOrigin(track, PlaybackOrigin.Library)
        )
        assertEquals(
            PlaybackOrigin.LocalPlaylist(11L),
            resolveFocusOrigin(track, PlaybackOrigin.LocalPlaylist(11L))
        )
        assertEquals(
            PlaybackOrigin.AuthorPlaylist("deep-sleep"),
            resolveFocusOrigin(track, PlaybackOrigin.AuthorPlaylist("deep-sleep"))
        )
    }
}
