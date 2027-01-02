package com.personal.vibratuner.youtube

import org.junit.Assert.*
import org.junit.Test

class ProgressReaderTest {
    @Test fun progressUsesDownloaderBytesOrFfmpegElapsedMediaTime() {
        val reader = ProgressReader(120, Estimate(5000000, 4))
        assertEquals(DownloadProgress(100, 400, 25, 12), reader.read("VT|100|NA|400|12"))
        val ffmpeg = reader.read("size=   256KiB time=00:01:00.00 bitrate=128kbits/s speed=2x")!!
        assertEquals(50, ffmpeg.percent)
        assertEquals(262144L, ffmpeg.bytes)
        assertEquals(75, reader.read("size=  384kB time=00:01:30.00")?.percent)
        assertNull(reader.read("[info] downloading"))
    }
}
