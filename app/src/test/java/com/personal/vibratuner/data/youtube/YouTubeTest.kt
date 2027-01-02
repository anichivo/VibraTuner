package com.personal.vibratuner.data.youtube

import com.personal.vibratuner.R
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class YouTubeTest {
    @get:Rule val cache = TemporaryFolder()
    private val id = "AbCd0123_-z"
    private val video = YouTubeVideo(id, "Title", "Channel", 2400, listOf(AudioFormat("m4a", 128.0, 0, 0)))

    @Test fun acceptsOnlySingleVideosAndDropsPlaylistContext() {
        listOf(
            " https://www.youtube.com/watch?v=$id&list=PLdemo ",
            "youtu.be/$id?t=90", "youtube.com/shorts/$id", "music.youtube.com/watch?x=3&v=$id"
        ).forEach { assertEquals(id, YouTubeUrlValidator.videoId(it)) }
        listOf(
            "", "https://youtube.com/playlist?list=PLdemo", "https://youtube.com/watch?v=abc",
            "https://youtu.be.evil.com/$id", "https://evil.com@youtube.com/watch?v=$id",
            "file://youtu.be/$id", "https://youtu.be/$id/other", "youtu.be/$id%20"
        ).forEach { assertNull(it, YouTubeUrlValidator.videoId(it)) }
    }

    @Test fun progressUsesPreciseBytesUnlessMediaTimeIsMoreAccurate() {
        assertEquals(0.1275f, DownloadProgress(1275, 10000, 12, 1).fraction, 0.00001f)
        assertEquals(0.5f, DownloadProgress(1275, 10000, 50, 1).fraction, 0.00001f)
        assertEquals(0.99f, DownloadProgress(10000, 10000, 99, 0).fraction, 0.00001f)
    }

    @Test fun thresholdAndSections() {
        assertFalse(video.suggestTrim)
        assertFalse(video.copy(seconds = 2699).suggestTrim)
        assertTrue(video.copy(seconds = 2700).suggestTrim)
        assertTrue(video.copy(seconds = 10800).suggestTrim)
        assertNull(Clip(0, 2400).section(2400))
        assertEquals("*0-30", Clip(0, 30).section(2400))
        assertEquals("*3600-10800", Clip(3600, 10800).section(10800))
        assertEquals("180:00", youtubeTime(10800))
        assertEquals("60:01", youtubeTime(3601))
        assertEquals("00:05", youtubeTime(5))
        assertThrows(IllegalArgumentException::class.java) { Clip(5, 5) }
        assertThrows(IllegalArgumentException::class.java) { Clip(0, 2401).section(2400) }
    }

    @Test fun fileNamePreservesUnicodeAndRemovesPathCharacters() {
        val title = "Звуки леса — Ёлки 🌲"
        assertEquals("$title.m4a", video.copy(title = title).fileName("m4a"))
        assertEquals("_Лес_ Дождь_.webm", video.copy(title = "../Лес: Дождь?").fileName("webm"))
        assertEquals("$id.m4a", video.copy(title = " ... ").fileName("m4a"))
        val long = video.copy(title = "Я".repeat(109) + "🌲").fileName("m4a")
        assertEquals("Я".repeat(109) + ".m4a", long)
        assertThrows(IllegalArgumentException::class.java) { video.fileName("../bad") }
    }

    @Test fun sliderSnapsNearMinutesPreservingOtherThumbAndExactEnd() {
        val full = Clip(0, 2703)
        assertEquals(Clip(60, 2703), full.moveThumb(56f..2703f, 2703))
        assertEquals(Clip(85, 2703), full.moveThumb(85.2f..2703f, 2703))
        assertEquals(Clip(0, 600), full.moveThumb(0f..605f, 2703))
        assertEquals(full, Clip(0, 600).moveThumb(0f..2703f, 2703))
        assertEquals(full, Clip(120, 2703).moveThumb(2f..2703f, 2703))
        assertEquals(Clip(60, 61), Clip(60, 120).moveThumb(60f..60f, 2703))
        assertEquals(Clip(119, 120), Clip(60, 120).moveThumb(120f..120f, 2703))
    }

    @Test fun progressDistinguishesPreparationFromFirstBytesAndFfmpegTime() {
        val initial = DownloadProgress(0, 5000000, 0, 4)
        assertTrue(initial.preparing)
        assertFalse(initial.copy(bytes = 1024).preparing)
        assertFalse(initial.copy(percent = 1).preparing)
    }

    @Test fun estimatedBytesFollowSectionAndPreferredFormat() {
        val info = YouTubeVideo.parse(id, """
            {"title":"Test","uploader":"A","duration":2400,"formats":[
             {"ext":"m4a","vcodec":"none","abr":129.5,"filesize":50000000,"filesize_approx":70000000},
             {"ext":"webm","vcodec":"none","filesize_approx":60000000},
             {"ext":"m4a","vcodec":"avc1","filesize":80000000}]}
        """.trimIndent())
        assertEquals("A", info.artist)
        assertEquals(2, info.formats.size)
        assertEquals(129.5, info.formats.first().abr, 0.01)
        assertEquals(50_000_000L, info.estimatedBytes(Clip(0, 2400)))
        assertEquals(12_500_000L, info.estimatedBytes(Clip(100, 700)))
        assertEquals(15_000_000L, info.copy(formats = info.formats.drop(1)).estimatedBytes(Clip(100, 700)))
        assertEquals(1_600_000L, video.estimatedBytes(Clip(10, 110)))
    }

    @Test fun onlyRemoteNonNetworkFailuresOfferUpdate() {
        assertEquals(setOf(YouTubeError.EXTRACTOR, YouTubeError.OTHER),
            YouTubeError.entries.filter { it.offerUpdate }.toSet())
        assertTrue(YouTubeError.classify("Unable to download webpage: HTTP Error 429").offerUpdate)
        assertFalse(YouTubeError.classify("[youtube] No space left on device").offerUpdate)
        assertFalse(YouTubeError.classify("[youtube] Failed to resolve host").offerUpdate)
        listOf(
            "timeout", "Connection reset by peer", "SSL: EOF", "TLS", "DNS", "Network is unreachable",
            "Unable to download webpage", "Temporary failure in name resolution", "Failed to resolve host"
        ).forEach { assertEquals(it, R.string.youtube_connection, YouTubeError.classify(it).messageRes) }
        assertEquals(YouTubeError.EXTRACTOR, YouTubeError.classify("Unable to download webpage: HTTP Error 403"))
        assertEquals(YouTubeError.EXTRACTOR, YouTubeError.classify("Unable to parse video information"))
        assertEquals(YouTubeError.URL, YouTubeError.classify("Unsupported URL"))
        assertEquals(YouTubeError.OTHER, YouTubeError.classify("unexpected error"))
    }

    private inner class FakeEngine : YouTubeEngine {
        var infoError: String? = null
        var updates = 0
        var updateStatus = EngineStatus.CURRENT
        var truncated = false
        var initCount = 0
        var inspections = 0
        var downloads = 0
        var block = false
        var fail = false
        val started = CompletableDeferred<String>()
        val cancelled = CompletableDeferred<String>()
        var disconnected = false
        override suspend fun version(): String { initCount++; return "1.0" }
        override suspend fun update(): EngineState {
            updates++
            return EngineState(updateStatus, "1.0")
        }
        override suspend fun getInfo(id: String): YouTubeVideo {
            inspections++
            infoError?.let { error(it) }
            return video
        }
        override suspend fun download(
            video: YouTubeVideo, clip: Clip, dir: File, report: (DownloadProgress) -> Unit
        ): File {
            downloads++
            val file = File(dir, "audio.m4a").apply { writeText("test") }
            started.complete(dir.name)
            if (disconnected) throw EngineUnavailable()
            if (truncated) throw IncompleteAudio()
            if (fail) error("Connection reset")
            if (block) try { kotlinx.coroutines.awaitCancellation() } finally { cancelled.complete(dir.name) }
            return file
        }
    }

    private class FakeLibrary : YouTubeLibrary {
        val keys = mutableSetOf<String>()
        override suspend fun reuse(video: YouTubeVideo, clip: Clip) = clip.fileKey(video) in keys
        override suspend fun save(video: YouTubeVideo, clip: Clip, file: File) {
            keys.add(clip.fileKey(video))
        }
    }

    @Test fun settingsBlockRepeatChecksAcrossRestartsUntilExactly24Hours() = runBlocking {
        val store = PreferenceDataStoreFactory.create { File(cache.root, "settings.preferences_pb") }
        var now = 100L
        val engine = FakeEngine()
        fun manager() = YouTubeManager(this, { true }, engine, FakeLibrary(), cache.root,
            YouTubeUpdateHistory(store, now = { now })) { throw it }
        val first = manager()
        first.initialize().join()
        assertTrue(first.updateAllowed.first())
        engine.updateStatus = EngineStatus.UPDATE_ERROR
        first.update().join()
        assertTrue(first.updateAllowed.first())
        for (status in listOf(EngineStatus.UPDATED, EngineStatus.CURRENT)) {
            engine.updateStatus = status
            val attempts = engine.updates
            val checking = manager()
            checking.update().join()
            assertFalse(checking.updateAllowed.first())
            val reopened = manager()
            reopened.initialize().join()
            assertFalse(reopened.updateAllowed.first())
            now += 86_399_999L
            reopened.update().join()
            assertEquals(attempts + 1, engine.updates)
            now++
            assertTrue(reopened.updateAllowed.first())
        }
    }

    @Test fun successfulChecksSurviveReopeningAndExpireAfterOneDay() = runBlocking {
        val store = PreferenceDataStoreFactory.create { File(cache.root, "test.preferences_pb") }
        var now = 200_000_000L
        var installed = 1L
        val engine = FakeEngine().apply { infoError = "HTTP Error 403" }
        fun manager() = YouTubeManager(this, { true }, engine, FakeLibrary(), cache.root,
            YouTubeUpdateHistory(store, { installed }, { now })) {}
        suspend fun shouldOffer() = withTimeout(5000) {
            val reopened = manager()
            reopened.inspect("youtu.be/$id")
            reopened.task.first { !it.busy }.offerUpdate
        }
        engine.updateStatus = EngineStatus.UPDATE_ERROR
        manager().update().join()
        assertTrue(shouldOffer())
        for (status in listOf(EngineStatus.UPDATED, EngineStatus.CURRENT)) {
            engine.updateStatus = status
            manager().update().join()
            now--
            assertTrue(shouldOffer())
            now += 86_400_000L
            assertFalse(shouldOffer())
            engine.updateStatus = EngineStatus.UPDATE_ERROR
            manager().update().join()
            assertFalse(shouldOffer())
            now++
            assertTrue(shouldOffer())
        }
        engine.updateStatus = EngineStatus.UPDATED
        manager().update().join()
        installed = ++now
        assertTrue(shouldOffer())
    }

    @Test fun incompleteAudioCannotBeSavedAndRetryKeepsTheClip() = runBlocking {
        val engine = FakeEngine().apply { truncated = true }
        val library = FakeLibrary()
        val manager = YouTubeManager(this, { true }, engine, library, cache.root) {}
        val clip = Clip(120, 240)
        withTimeout(5000) {
            manager.download(video, clip)
            val task = manager.task.first { !it.busy }
            assertEquals(YouTubeError.INCOMPLETE, task.error)
            assertFalse(task.saved || task.duplicate || task.offerUpdate)
            assertEquals(clip, task.clip)
            assertTrue(library.keys.isEmpty())
            assertTrue(File(cache.root, "youtube_tmp").listFiles()!!.isEmpty())
            engine.truncated = false
            manager.download(video, clip)
            manager.task.first { it.saved }
            assertEquals(setOf(clip.fileKey(video)), library.keys)
        }
    }

    @Test fun disabledDoesNotInitializeAndConcurrentRequestsInitializeOnce() = runBlocking {
        var enabled = false
        val engine = FakeEngine()
        val manager = YouTubeManager(this, { enabled }, engine, FakeLibrary(), cache.root) { throw it }
        manager.initialize().join()
        manager.update().join()
        assertEquals(0, engine.initCount)
        enabled = true
        List(8) { manager.initialize() }.joinAll()
        assertEquals(1, engine.initCount)
        assertEquals(EngineState(EngineStatus.READY, "1.0"), manager.engineState.value)
        manager.update().join()
        assertEquals(EngineStatus.CURRENT, manager.engineState.value.status)
    }

    @Test fun inspectAndDownloadCheckPermissionWithoutLaunchingVersionCommand() = runBlocking {
        var enabled = false
        val engine = FakeEngine()
        val manager = YouTubeManager(this, { enabled }, engine, FakeLibrary(), cache.root) { throw it }
        withTimeout(5000) {
            manager.inspect("youtu.be/$id")
            assertEquals(YouTubeError.ENGINE, manager.task.first { !it.busy }.error)
            assertEquals(0, engine.inspections)
            enabled = true
            manager.inspect("youtu.be/$id")
            assertEquals(video, manager.task.first { !it.busy }.video)
            enabled = false
            manager.download(video, Clip(0, video.seconds))
            assertEquals(YouTubeError.ENGINE, manager.task.first { !it.busy }.error)
            assertEquals(0, engine.downloads)
            enabled = true
            manager.download(video, Clip(0, video.seconds))
            manager.task.first { it.saved }
            assertEquals(1, engine.inspections)
            assertEquals(1, engine.downloads)
            assertEquals(0, engine.initCount)
        }
    }

    @Test fun serviceDeathDiscardsPartialFileAndAllowsRetry() = runBlocking {
        val engine = FakeEngine().apply { disconnected = true }
        val library = FakeLibrary()
        val manager = YouTubeManager(this, { true }, engine, library, cache.root) {}
        val clip = Clip(0, 60)
        withTimeout(5000) {
            manager.download(video, clip)
            assertEquals(YouTubeError.ENGINE, manager.task.first { !it.busy }.error)
            assertTrue(library.keys.isEmpty())
            assertTrue(File(cache.root, "youtube_tmp").listFiles()!!.isEmpty())
            manager.invalidate()
            assertEquals(EngineState(), manager.engineState.value)
            engine.disconnected = false
            manager.download(video, clip)
            manager.task.first { it.saved }
            assertEquals(2, engine.downloads)
        }
    }

    @Test fun rejectsPathsAndUnfinishedFilesFromPlugin() {
        requireAudioExtension("m4a")
        listOf("", "part", "../foo", "a/b", "mp3.exe", "123456789").forEach {
            assertThrows(IllegalArgumentException::class.java) { requireAudioExtension(it) }
        }
    }

    @Test fun repeatedClipDoesNotDownloadTwice() = runBlocking {
        val engine = FakeEngine()
        val manager = YouTubeManager(this, { true }, engine, FakeLibrary(), cache.root) { throw it }
        withTimeout(5000) {
            manager.download(video, Clip(0, 120))
            manager.task.first { it.saved }
            manager.download(video.copy(title = "Other"), Clip(0, 120))
            manager.task.first { it.duplicate }
            manager.download(video, Clip(1, 121))
            manager.task.first { it.saved }
        }
        assertEquals(2, engine.downloads)
        assertTrue(File(cache.root, "youtube_tmp").listFiles()!!.isEmpty())
    }

    @Test fun failedDownloadCleansPartialFileAndKeepsSelectionForRetry() = runBlocking {
        val engine = FakeEngine().apply { fail = true }
        val library = FakeLibrary()
        val manager = YouTubeManager(this, { true }, engine, library, cache.root) {}
        val clip = Clip(15, 30)
        manager.download(video, clip)
        val task = withTimeout(5000) { manager.task.first { !it.busy } }
        assertEquals(YouTubeError.CONNECTION, task.error)
        assertEquals(clip, task.clip)
        assertTrue(library.keys.isEmpty())
        assertTrue(File(cache.root, "youtube_tmp").listFiles()!!.isEmpty())
    }

    @Test fun cancellationDestroysCorrectProcessAndCleansPartialFile() = runBlocking {
        val engine = FakeEngine().apply { block = true }
        val library = FakeLibrary()
        val manager = YouTubeManager(this, { true }, engine, library, cache.root) { throw it }
        withTimeout(5000) {
            manager.download(video, Clip(0, 10))
            val process = engine.started.await()
            manager.cancel()
            assertEquals(process, engine.cancelled.await())
            manager.initialize().join()
        }
        assertTrue(library.keys.isEmpty())
        assertTrue(File(cache.root, "youtube_tmp").listFiles()!!.isEmpty())
    }
}
