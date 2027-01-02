package com.personal.vibratuner.youtube

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.personal.vibratuner.ipc.IEngineCallback
import com.personal.vibratuner.ipc.IYouTubeEngine
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class YouTubeService : Service() {
    // The library is process-wide. Rebinding may create another Service while an
    // earlier command is still unwinding, so initialization and updates share one queue.
    private companion object {
        const val HOST = "com.personal.vibratuner"
        // Binder threads can have a null context loader. The yt-dlp updater
        // needs it for commons-io Java7Support and Jackson reflection.
        val worker = Executors.newSingleThreadExecutor { job ->
            Thread(job, "YouTubeEngine").apply {
                contextClassLoader = YouTubeService::class.java.classLoader
            }
        }
        val canceller = Executors.newSingleThreadExecutor()
    }

    private val engine by lazy { AndroidYouTubeEngine(applicationContext) }
    private val requests = ConcurrentHashMap<IBinder, Request>()

    private fun enforceHost() {
        val uid = Binder.getCallingUid()
        if (uid != packageManager.getPackageUid(HOST, 0) ||
            packageManager.checkSignatures(uid, applicationInfo.uid) != PackageManager.SIGNATURE_MATCH
        ) throw SecurityException("Unexpected engine client")
    }

    private inner class Request(val callback: IEngineCallback) : IBinder.DeathRecipient {
        val process = UUID.randomUUID().toString()
        @Volatile var cancelled = false
        override fun binderDied() = cancel()

        fun cancel() {
            cancelled = true
            canceller.execute { runCatching { engine.cancel(process) } }
        }

        fun fail(error: Throwable) {
            if (!cancelled) runCatching { callback.failed(error.message.orEmpty().takeLast(2048)) }
        }

        fun run(output: ParcelFileDescriptor?, operation: Int, id: String, audio: AudioRequest?) {
            val dir = File(cacheDir, process)
            try {
                if (cancelled) return
                if (operation == IYouTubeEngine.VERSION || operation == IYouTubeEngine.UPDATE) engine.init()
                if (cancelled) return
                var updated = false
                val value = when (operation) {
                    IYouTubeEngine.VERSION -> engine.version()
                    IYouTubeEngine.UPDATE -> {
                        updated = engine.update()
                        engine.version()
                    }
                    IYouTubeEngine.INFO -> {
                        val json = engine.getInfo(id, process)
                        ParcelFileDescriptor.AutoCloseOutputStream(requireNotNull(output)).use {
                            it.write(json.toByteArray())
                        }
                        ""
                    }
                    IYouTubeEngine.DOWNLOAD -> {
                        check(dir.mkdirs())
                        ParcelFileDescriptor.AutoCloseOutputStream(requireNotNull(output)).use { out ->
                            val result = engine.download(requireNotNull(audio), dir, process, out.channel) {
                                if (!cancelled) try {
                                    callback.progress(it.bytes, it.total, it.percent, it.eta)
                                } catch (_: RemoteException) {
                                    cancel()
                                }
                            }
                            if (cancelled) return
                            result.file?.inputStream()?.use { input ->
                                val src = input.channel
                                val dst = out.channel
                                val size = src.size()
                                var pos = 0L
                                var useTransfer = size > 0L
                                while (pos < size && !cancelled) {
                                    if (useTransfer) {
                                        val moved = try {
                                            src.transferTo(pos, minOf(2L * 1024 * 1024, size - pos), dst)
                                        } catch (_: IOException) {
                                            useTransfer = false
                                            0L
                                        }
                                        if (moved > 0L) {
                                            pos += moved
                                            continue
                                        }
                                        useTransfer = false
                                    }
                                    src.position(pos)
                                    val buffer = ByteBuffer.allocate(256 * 1024)
                                    while (pos < size && !cancelled) {
                                        buffer.clear()
                                        val count = src.read(buffer)
                                        if (count < 0) break
                                        buffer.flip()
                                        while (buffer.hasRemaining()) dst.write(buffer)
                                        pos += count
                                    }
                                    break
                                }
                                check(cancelled || pos == size)
                            }
                            result.extension
                        }
                    }
                    else -> error("Unknown operation")
                }
                if (!cancelled) callback.complete(value.take(128), updated)
            } catch (e: Exception) {
                fail(e)
            } catch (e: LinkageError) {
                android.util.Log.w("YouTubeService", "Engine linkage failed", e)
                fail(e)
            } finally {
                requests.remove(callback.asBinder())
                runCatching { callback.asBinder().unlinkToDeath(this, 0) }
                runCatching { output?.close() }
                dir.deleteRecursively()
            }
        }
    }

    private val binder = object : IYouTubeEngine.Stub() {
        override fun submit(
            protocol: Int, operation: Int, videoId: String, duration: Int, start: Int, end: Int,
            estimatedBytes: Long, estimatedSeconds: Long, output: ParcelFileDescriptor?, callback: IEngineCallback
        ) {
            try {
                enforceHost()
                require(protocol == IYouTubeEngine.PROTOCOL)
                val audio = when (operation) {
                    IYouTubeEngine.VERSION, IYouTubeEngine.UPDATE -> null
                    IYouTubeEngine.INFO -> {
                        require(output != null && videoId.matches(Regex("[A-Za-z0-9_-]{11}")))
                        null
                    }
                    IYouTubeEngine.DOWNLOAD -> {
                        requireNotNull(output)
                        AudioRequest(videoId, duration, start, end, Estimate(estimatedBytes, estimatedSeconds))
                    }
                    else -> error("Unknown operation")
                }
                val request = Request(callback)
                val token = callback.asBinder()
                check(requests.putIfAbsent(token, request) == null)
                try {
                    token.linkToDeath(request, 0)
                    worker.execute { request.run(output, operation, videoId, audio) }
                } catch (e: Exception) {
                    requests.remove(token)
                    throw e
                }
            } catch (e: Exception) {
                output?.close()
                throw e
            }
        }

        override fun cancel(callback: IEngineCallback) {
            enforceHost()
            requests[callback.asBinder()]?.cancel()
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        requests.values.forEach { it.cancel() }
        super.onDestroy()
    }
}
