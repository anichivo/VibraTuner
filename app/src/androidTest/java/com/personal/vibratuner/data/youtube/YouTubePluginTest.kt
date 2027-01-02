package com.personal.vibratuner.data.youtube

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.core.app.ApplicationProvider
import com.personal.vibratuner.ipc.IEngineCallback
import com.personal.vibratuner.ipc.IYouTubeEngine
import kotlinx.coroutines.CompletableDeferred
import androidx.test.platform.app.InstrumentationRegistry
import com.personal.vibratuner.VibraTunerApplication
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class YouTubePluginTest {
    private val app = ApplicationProvider.getApplicationContext<VibraTunerApplication>()
    private val engine = AndroidYouTubeEngine(app)

    @Test fun engineIsOptional() = runBlocking {
        when (pluginStatus(app)) {
            PluginStatus.AVAILABLE -> assertTrue(withTimeout(30_000) { engine.version() }.isNotBlank())
            else -> assertTrue(runCatching { engine.version() }.exceptionOrNull() is EngineUnavailable)
        }
    }

    @Test fun pluginRejectsDifferentProtocolBeforeRunningCommand() = runBlocking {
        assumeTrue(pluginStatus(app) == PluginStatus.AVAILABLE)
        val bound = CompletableDeferred<IYouTubeEngine>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete(IYouTubeEngine.Stub.asInterface(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val callback = object : IEngineCallback.Stub() {
            override fun progress(bytes: Long, total: Long, percent: Int, eta: Long) = Unit
            override fun complete(value: String, updated: Boolean) = Unit
            override fun failed(reason: String) = Unit
        }
        assertTrue(app.bindService(Intent().setComponent(pluginService), connection, Context.BIND_AUTO_CREATE))
        try {
            val service = withTimeout(10_000) { bound.await() }
            val error = runCatching {
                service.submit(IYouTubeEngine.PROTOCOL + 1, IYouTubeEngine.VERSION, "", 0, 0, 0, 0, 0, null, callback)
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        } finally {
            app.unbindService(connection)
        }
    }

    // Opt-in only. Spoken video "Me at the zoo". Nothing is published to the library.
    @Test fun spokenVideoTiming() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("youtubeTiming") == "true")
        val dir = java.io.File(app.cacheDir, "timing-" + java.util.UUID.randomUUID())
        check(dir.mkdirs())
        try {
            val start = android.os.SystemClock.elapsedRealtime()
            val video = withTimeout(60_000) { engine.getInfo("jNQXAC9IVRw") }
            val ready = android.os.SystemClock.elapsedRealtime()
            android.util.Log.i("YouTubeTiming", "info ${ready - start} ms")
            assertTrue(video.seconds > 0)
            val file = withTimeout(90_000) {
                engine.download(video, Clip(0, video.seconds), dir) {}
            }
            android.util.Log.i("YouTubeTiming",
                "audio ${file.length()} bytes in ${android.os.SystemClock.elapsedRealtime() - ready} ms")
            assertTrue(file.length() > 0)
            assertTrue(file.delete())
            val clip = withTimeout(90_000) {
                engine.download(video, Clip(3, 12), dir) {}
            }
            assertTrue(clip.length() in 1 until video.estimatedBytes(Clip(0, video.seconds)))
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    // Explicit opt-in because this changes the installed yt-dlp and uses the network.
    @Test fun stableUpdate() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("youtubeNetwork") == "true")
        val state = withTimeout(120_000) { engine.update() }
        assertTrue(state.status in setOf(EngineStatus.CURRENT, EngineStatus.UPDATED))
        assertEquals(state.version, engine.version())
    }
}
