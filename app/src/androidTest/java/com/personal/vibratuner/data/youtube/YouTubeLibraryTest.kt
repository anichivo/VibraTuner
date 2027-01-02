package com.personal.vibratuner.data.youtube

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.provider.MediaStore
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.personal.vibratuner.R
import com.personal.vibratuner.VibraTunerApplication
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.data.local.datastore.dataStore
import com.personal.vibratuner.data.local.db.AlarmEntity
import com.personal.vibratuner.data.local.db.PlaylistTrackInput
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource
import com.personal.vibratuner.service.SoundPlaybackService
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Проверка на тестовом эмуляторе без обращения к YouTube. */
class YouTubeLibraryTest {
    private val app = ApplicationProvider.getApplicationContext<VibraTunerApplication>()

    @Test fun russianFileNamesAndDuplicateKeysAreIndependent() = runBlocking {
        val token = UUID.randomUUID().toString().take(11)
        val video = YouTubeVideo(token, "Ёлки в лесу — $token", "Test", 600, emptyList())
        val clips = listOf(Clip(0, 600), Clip(10, 300))
        val dao = app.database.trackDao()
        val library = AndroidYouTubeLibrary(app, dao)
        val file = File.createTempFile("sample", ".m4a", app.cacheDir)
        try {
            file.writeText("test")
            clips.forEach { clip ->
                assertFalse(library.reuse(video, clip))
                library.save(video, clip, file)
            }
            val tracks = dao.getAllTracks().filter { it.title.startsWith(video.title) }
            assertEquals(2, tracks.size)
            val original = tracks.single { it.title == video.title }
            val uri = Uri.parse(original.uri)
            if (PlatformCompat.downloadsCollection() == null) {
                assertEquals(video.title + ".m4a", uri.lastPathSegment)
            } else {
                val columns = arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.RELATIVE_PATH)
                app.contentResolver.query(uri, columns, null, null, null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertEquals(video.title + ".m4a", it.getString(0))
                    assertEquals("Download/VibraTuner/YouTube/", it.getString(1).trimEnd('/') + "/")
                }
            }
            dao.deleteTrack(original)
            val reopened = AndroidYouTubeLibrary(app, dao)
            assertTrue(reopened.reuse(video.copy(title = video.title + " новая версия"), clips.first()))
            assertTrue(original.uri in dao.getAllTrackUris())
        } finally {
            file.delete()
            dao.getAllTracks().filter { it.title.startsWith(video.title) }.forEach {
                dao.deleteTrack(it)
                val uri = Uri.parse(it.uri)
                if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
                else app.contentResolver.delete(uri, null, null)
            }
            app.dataStore.edit { prefs -> clips.forEach { prefs.remove(stringPreferencesKey(it.fileKey(video))) } }
        }
        Unit
    }

    @Test fun localTrackWorksWithoutPlugin() = runBlocking {
        val token = UUID.randomUUID().toString().take(11)
        val video = YouTubeVideo(token, token, "Test", 600, emptyList())
        val clip = Clip(10, 300)
        val dao = app.database.trackDao()
        val library = AndroidYouTubeLibrary(app, dao)
        val file = File.createTempFile("sample", ".mp3", app.cacheDir)
        try {
            app.resources.openRawResource(R.raw.microsound_perforator_1).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            library.save(video, clip, file)
            assertTrue(library.reuse(video, clip))
            val track = dao.getAllTracks().single { it.title.startsWith(token) }
            assertEquals("$token (00:10–05:00)", track.title)
            assertEquals(TrackSource.YOUTUBE.value, track.source)
            assertEquals(video.artist, track.artist)
            assertTrue(track.durationMs in 1 until clip.length * 1000L)
            assertEquals(if (PlatformCompat.downloadsCollection() == null) "file" else "content", Uri.parse(track.uri).scheme)
            checkReferences(track)
            if (androidx.test.platform.app.InstrumentationRegistry.getArguments()
                    .getString("youtubeReplace") == "true") {
                val replaced = CompletableDeferred<Unit>()
                val monitor = YouTubePlugin(app) { replaced.complete(Unit) }
                assertEquals(PluginStatus.AVAILABLE, monitor.state.value)
                android.util.Log.i("YouTubeTiming", "Ready for replacement")
                withTimeout(45_000) { replaced.await() }
                assertEquals(PluginStatus.AVAILABLE, monitor.state.value)
                android.util.Log.i("YouTubeTiming", "Ready for removal")
                withTimeout(45_000) { monitor.state.first { it == PluginStatus.MISSING } }
            }
            checkPlayback(track)
        } finally {
            file.delete()
            app.dataStore.edit { it.remove(stringPreferencesKey(clip.fileKey(video))) }
            dao.getAllTracks().filter { it.title.startsWith(token) && it.source == TrackSource.YOUTUBE.value }.forEach {
                dao.deleteTrack(it)
                val uri = Uri.parse(it.uri)
                if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
                else app.contentResolver.delete(uri, null, null)
            }
        }
    }

    private suspend fun checkReferences(track: TrackEntity) {
        val playlists = app.playlistRepository
        val alarms = app.database.alarmDao()
        val input = PlaylistTrackInput(track.uri, track.title, track.artist)
        val playlistId = playlists.createPlaylist(track.title)
        val alarm = AlarmEntity(hour = 12, minute = 0, isEnabled = false, trackId = track.id)
        val alarmId = alarms.insertAlarm(alarm)
        try {
            assertTrue(playlists.addTrackToPlaylist(playlistId, input))
            assertEquals(track.uri, playlists.getTracksOnce(playlistId).single().trackUri)
            playlists.toggleFavorite(input)
            assertTrue(track.uri in playlists.favoriteUris().first())
            assertEquals(track.id, alarms.getAlarmById(alarmId)?.trackId)
        } finally {
            alarms.deleteAlarm(alarm.copy(id = alarmId))
            if (track.uri in playlists.favoriteUris().first()) playlists.toggleFavorite(input)
            playlists.deletePlaylist(playlistId)
        }
    }

    private suspend fun checkPlayback(track: TrackEntity) {
        val connected = CompletableDeferred<SoundPlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete((binder as SoundPlaybackService.LocalBinder).getService())
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val eq = app.equalizerRepository
        val previous = eq.settings.first().enabled
        assertTrue(app.bindService(Intent(app, SoundPlaybackService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            eq.setEnabled(true)
            val player = withTimeout(5000) { connected.await() }
            withContext(Dispatchers.Main) {
                try {
                    player.startPreview(track)
                    withTimeout(5000) { player.previewTrackUri.first { it == track.uri } }
                    player.stopPreview()
                    player.playTrack(track)
                    withTimeout(8000) {
                        while (player.getPlaybackPosition().positionMs < 100) delay(50)
                    }
                    assertEquals(track.uri, player.serviceState.value.currentTrack?.uri)
                } finally {
                    player.stop()
                }
            }
        } finally {
            app.unbindService(connection)
            eq.setEnabled(previous)
        }
    }
}
