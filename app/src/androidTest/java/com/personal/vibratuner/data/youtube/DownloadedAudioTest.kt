package com.personal.vibratuner.data.youtube

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadedAudioTest {
    @Test fun checksPacketsEvenWhenMuxerClosedNormallyAfterInterruption() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val part = File.createTempFile("youtube", ".part", context.cacheDir)
        try {
            // Две секунды моно AAC-LC, 48 кГц. Имя и расширение как у временного файла IPC.
            val muxer = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val format = MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x11, 0x88.toByte())))
                val track = muxer.addTrack(format)
                muxer.start()
                val frame = ByteBuffer.wrap(byteArrayOf(1, 24, 32, 7))
                val info = MediaCodec.BufferInfo()
                repeat(94) {
                    info.set(0, frame.capacity(), it * 1024_000_000L / 48000, 0)
                    muxer.writeSampleData(track, frame, info)
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            fun verify(clip: Clip, duration: Int) = runBlocking { verifyDownloadedAudio(part, clip, duration) }
            verify(Clip(0, 2), 2)
            verify(Clip(60, 62), 3600)
            assertThrows(IncompleteAudio::class.java) { verify(Clip(0, 3600), 3600) }
            assertThrows(IncompleteAudio::class.java) { verify(Clip(60, 65), 3600) }
            RandomAccessFile(part, "rw").use { it.setLength(part.length() / 2) }
            assertThrows(IncompleteAudio::class.java) { verify(Clip(0, 2), 2) }
        } finally {
            part.delete()
        }
    }
}
