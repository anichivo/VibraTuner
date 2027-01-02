package com.personal.vibratuner.youtube

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioRequestTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun recentInfoOnlyMatchesSameVideoForFiveMinutes() {
        val info = VideoInfo("AbCd0123_-z", "json", "compact", null, 0L)
        assertEquals("json", info.forVideo("AbCd0123_-z", 299_000_000_000L)?.json)
        assertEquals("compact", info.forVideo("AbCd0123_-z", 299_000_000_000L)?.compactJson)
        assertNull(info.forVideo("AbCd0123_-z", 300_000_000_000L))
        assertNull(info.forVideo("AbCd0123_-x", 1L))
    }

    @Test fun fallbackUsesOneStandardExtraction() {
        val fallback = videoRequest("AbCd0123_-z", folder.newFolder())
        assertTrue(fallback.hasOption("--no-warnings"))
        assertEquals(FALLBACK_EXTRACTOR_ARGS, fallback.getOption("--extractor-args"))
    }

    @Test fun fullUsesCachedInfoParallelFragmentsChunkSizeAndThrottleGuardWhileClipKeepsFfmpeg() {
        val job = AudioRequest("AbCd0123_-z", 3600, 0, 3600, Estimate(100, 1))
        val dir = folder.newFolder()
        val cache = folder.newFolder()
        val full = job.downloadRequest(dir, cache, "{}")
        assertEquals("{}", File(full.getOption("--load-info-json")!!).readText())
        assertFalse(full.buildCommand().any { it.startsWith("https://") })
        assertEquals(cache.absolutePath, full.getOption("--cache-dir"))
        assertEquals("6", full.getOption("--concurrent-fragments"))
        assertEquals("2M", full.getOption("--http-chunk-size"))
        assertEquals("200K", full.getOption("--throttled-rate"))
        assertTrue(full.hasOption("--abort-on-unavailable-fragments"))
        assertFalse(full.hasOption("--download-sections"))
        val clip = job.copy(start = 60).downloadRequest(dir, cache, null)
        assertEquals("*60-3600", clip.getOption("--download-sections"))
        assertTrue(clip.hasOption("--abort-on-unavailable-fragments"))
        assertEquals("ffmpeg_o:-stats -stats_period 0.1 -xerror", clip.getOption("--downloader-args"))
        assertTrue(clip.getArguments("--downloader-args").orEmpty().any { it?.startsWith("ffmpeg_i:-reconnect 1") == true })
        assertFalse(clip.hasOption("--concurrent-fragments"))
        assertFalse(clip.hasOption("--load-info-json"))
        assertTrue("https://www.youtube.com/watch?v=AbCd0123_-z" in clip.buildCommand())
        val cachedClip = job.copy(end = 120).downloadRequest(dir, cache, "{}")
        assertTrue(cachedClip.hasOption("--load-info-json"))
        assertEquals("*0-120", cachedClip.getOption("--download-sections"))
    }

    @Test fun onlyAcceptsSingleVideoIdsAndValidRanges() {
        val full = AudioRequest("AbCd0123_-z", 300, 0, 300, Estimate(100, 1))
        assertNull(full.section)
        assertEquals("*10-60", full.copy(start = 10, end = 60).section)
        listOf("", "https://youtu.be/AbCd0123_-z", "../12345678", "--version").forEach {
            assertThrows(IllegalArgumentException::class.java) { full.copy(id = it) }
        }
        assertThrows(IllegalArgumentException::class.java) { full.copy(start = -1) }
        assertThrows(IllegalArgumentException::class.java) { full.copy(start = 300) }
        assertThrows(IllegalArgumentException::class.java) { full.copy(end = 301) }
    }

    @Test fun mapsAudioExtensionsToFfmpegOutputFormats() {
        assertEquals("ipod", ffmpegOutputFormat("m4a"))
        assertEquals("webm", ffmpegOutputFormat("webm"))
        assertEquals("opus", ffmpegOutputFormat("opus"))
        assertNull(ffmpegOutputFormat("unknown"))
    }
}
