package com.personal.vibratuner.data.youtube

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.personal.vibratuner.ipc.IEngineCallback
import com.personal.vibratuner.ipc.IYouTubeEngine
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal interface YouTubeEngine {
    suspend fun version(): String
    suspend fun update(): EngineState
    suspend fun getInfo(id: String): YouTubeVideo
    suspend fun download(video: YouTubeVideo, clip: Clip, dir: File, report: (DownloadProgress) -> Unit): File
}

internal class EngineUnavailable : Exception("YouTube service unavailable")

internal class AndroidYouTubeEngine(private val context: Context) : YouTubeEngine {
    private data class Reply(val value: String, val updated: Boolean)

    override suspend fun version() = call(IYouTubeEngine.VERSION).value

    override suspend fun update(): EngineState {
        val reply = call(IYouTubeEngine.UPDATE)
        return EngineState(if (reply.updated) EngineStatus.UPDATED else EngineStatus.CURRENT, reply.value)
    }

    override suspend fun getInfo(id: String): YouTubeVideo {
        val json = File.createTempFile("youtube_info", ".json", context.cacheDir)
        try {
            call(IYouTubeEngine.INFO, id, output = json)
            return try {
                YouTubeVideo.parse(id, json.readText())
            } catch (e: Exception) {
                throw IllegalArgumentException("Unable to parse video information", e)
            }
        } finally {
            json.delete()
        }
    }

    override suspend fun download(
        video: YouTubeVideo, clip: Clip, dir: File, report: (DownloadProgress) -> Unit
    ): File {
        val part = File(dir, "audio.part")
        val reply = call(IYouTubeEngine.DOWNLOAD, video.id, video.seconds, clip, video.estimatedBytes(clip), part, report)
        requireAudioExtension(reply.value)
        val audio = File(dir, "audio.${reply.value}")
        verifyDownloadedAudio(part, clip, video.seconds)
        check(part.renameTo(audio))
        return audio
    }

    // One binding per operation. Cancellation, binder death and normal completion
    // all release it. Only a write-only descriptor crosses the process boundary.
    private suspend fun call(
        operation: Int, id: String = "", duration: Int = 0, clip: Clip? = null,
        estimatedBytes: Long = 0, output: File? = null, report: (DownloadProgress) -> Unit = {}
    ): Reply {
        if (pluginStatus(context) != PluginStatus.AVAILABLE) throw EngineUnavailable()
        val connected = CompletableDeferred<IYouTubeEngine>()
        val result = CompletableDeferred<Reply>()
        val callback = object : IEngineCallback.Stub() {
            override fun progress(bytes: Long, total: Long, percent: Int, eta: Long) {
                if (result.isActive) report(DownloadProgress(bytes, total, percent, eta))
            }
            override fun complete(value: String, updated: Boolean) {
                result.complete(Reply(value, updated))
            }
            override fun failed(reason: String) {
                result.completeExceptionally(IllegalStateException(reason))
            }
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(IYouTubeEngine.Stub.asInterface(binder))
            }
            override fun onBindingDied(name: ComponentName) = disconnected()
            override fun onNullBinding(name: ComponentName) = disconnected()
            override fun onServiceDisconnected(name: ComponentName) = disconnected()
            private fun disconnected() {
                connected.completeExceptionally(EngineUnavailable())
                result.completeExceptionally(EngineUnavailable())
            }
        }
        try {
            if (!context.bindService(Intent().setComponent(pluginService), connection, Context.BIND_AUTO_CREATE)) {
                throw EngineUnavailable()
            }
            val remote = withTimeoutOrNull(10_000) { connected.await() } ?: throw EngineUnavailable()
            if (pluginStatus(context) != PluginStatus.AVAILABLE) throw EngineUnavailable()
            try {
                output?.let {
                    ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_WRITE_ONLY or
                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                }.use { fd ->
                    remote.submit(IYouTubeEngine.PROTOCOL, operation, id, duration, clip?.start ?: 0,
                        clip?.end ?: 0, estimatedBytes, 0L, fd, callback)
                }
                return result.await()
            } finally {
                if (result.isActive) {
                    result.cancel()
                    runCatching { remote.cancel(callback) }
                }
            }
        } catch (_: android.os.RemoteException) {
            throw EngineUnavailable()
        } finally {
            runCatching { context.unbindService(connection) }
        }
    }
}

internal fun requireAudioExtension(ext: String) {
    require(ext.matches(Regex("[a-zA-Z0-9]{1,8}")) && ext != "part")
}
