package com.personal.vibratuner.youtube

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

internal class AndroidYouTubeEngine(private val context: Context) {
    private val dl get() = YoutubeDL.getInstance()
    private val cancelHooks = ConcurrentHashMap<String, () -> Unit>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val parallelDownloader = ParallelHttpDownloader()

    // Сервис пересоздаётся между INFO и DOWNLOAD. Обращения идут через общую очередь worker.
    private companion object {
        private const val TAG = "AndroidYouTubeEngine"
        var recent: VideoInfo? = null
    }

    fun init() = dl.init(context)

    private fun initFfmpeg() {
        init()
        FFmpeg.getInstance().init(context)
    }

    // SharedPreferences у библиотеки содержат версию только после обновления.
    fun version(): String =
        dl.execute(YoutubeDLRequest(emptyList()).addOption("--version")).out.trim().also {
            check(it.isNotBlank())
        }

    fun update(): Boolean {
        recent = null
        return checkNotNull(
            dl.updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
        ) == YoutubeDL.UpdateStatus.DONE
    }

    private val cache get() = File(context.cacheDir, "yt-dlp")

    fun getInfo(id: String, process: String): String {
        recent?.forVideo(id)?.let { return it.compactJson }
        val info = extractInfo(id, process)
        recent = info
        return info.compactJson
    }

    private fun extractInfo(id: String, process: String): VideoInfo {
        checkNotCancelled(process)
        val direct = try {
            PlayerInfo.fetch(id) { hook ->
                registerCancel(process, hook)
                checkNotCancelled(process)
            }
        } catch (e: Exception) {
            checkNotCancelled(process)
            Log.i(TAG, "Player request failed: ${e.javaClass.simpleName}")
            null
        } finally {
            cancelHooks.remove(process)
        }
        checkNotCancelled(process)
        if (direct != null) return direct

        Log.i(TAG, "No direct player audio, using yt-dlp")
        init()
        checkNotCancelled(process)
        val raw = dl.execute(videoRequest(id, cache).addOption("--dump-json"), process).out
        val parsed = InfoJsonParser.parse(raw)
        return VideoInfo(
            id = id,
            json = raw,
            compactJson = parsed?.compactJson ?: raw,
            directStream = parsed?.directStream
        )
    }

    fun download(
        job: AudioRequest, dir: File, process: String, output: FileChannel, report: (DownloadProgress) -> Unit
    ): AudioResult {
        val previous = recent?.forVideo(job.id)
        recent = null // Повтор после ошибки всегда получает новые ссылки.
        try {
            val cached = previous ?: extractInfo(job.id, process)
            checkNotCancelled(process)

            val stream = cached.directStream
            var directRejectedUrl = false
            if (stream != null) {
                val range = job.section
                if (range == null) {
                    try {
                        parallelDownloader.download(
                            stream = stream,
                            channel = output,
                            onCancelHandle = { hook -> registerCancel(process, hook) },
                            report = report
                        )
                        recent = cached
                        return AudioResult(stream.ext)
                    } catch (e: Exception) {
                        if (isCancelled(process) || e is InterruptedException) throw e
                        directRejectedUrl = isExpiredOrThrottled(e.message.orEmpty())
                        output.truncate(0).position(0)
                        Log.i(TAG, "Parallel download fell back to yt-dlp: ${e.javaClass.simpleName}")
                    } finally {
                        cancelHooks.remove(process)
                    }
                } else {
                    val outFormat = ffmpegOutputFormat(stream.ext)
                    if (outFormat != null) {
                        val target = File(dir, "audio.${stream.ext}")
                        try {
                            downloadClipWithProxy(job, stream, outFormat, target, process, report)
                            recent = cached
                            return AudioResult(stream.ext, target)
                        } catch (e: Exception) {
                            target.delete()
                            if (isCancelled(process) || e is InterruptedException) throw e
                            directRejectedUrl = isExpiredOrThrottled(e.message.orEmpty())
                            Log.i(TAG, "Proxied clip download fell back to yt-dlp: ${e.message}")
                        } finally {
                            cancelHooks.remove(process)
                        }
                    }
                }
            }

            checkNotCancelled(process)
            if (job.section != null) initFfmpeg() else init()
            val fallbackJson = cached.json?.takeUnless { directRejectedUrl }
            val request = job.downloadRequest(dir, cache, fallbackJson)
            val progress = ProgressReader(job.end - job.start, job.estimate)
            dl.execute(request, process, redirectErrorStream = true) { _, _, line ->
                progress.read(line)?.let(report)
            }
            val file = checkNotNull(dir.listFiles()?.singleOrNull {
                it.isFile && it.length() > 0 && it.name.matches(Regex("audio\\.[a-zA-Z0-9]{1,8}")) &&
                    it.extension != "part"
            })
            return AudioResult(file.extension, file)
        } finally {
            cancelHooks.remove(process)
            cancelledIds.remove(process)
        }
    }

    private fun downloadClipWithProxy(
        job: AudioRequest,
        stream: DirectAudioStream,
        outFormat: String,
        target: File,
        processId: String,
        report: (DownloadProgress) -> Unit
    ) {
        initFfmpeg()
        val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.isFile) throw DirectDownloadException("FFmpeg binary missing")

        ChunkedRangeProxy(stream).use { proxy ->
            registerCancel(processId) { proxy.close() }
            checkNotCancelled(processId)
            val localUrl = proxy.start()
            checkNotCancelled(processId)

            val packagesDir = File(context.noBackupFilesDir, "youtubedl-android/packages")
            val ldPath = listOf(
                File(packagesDir, "ffmpeg/usr/lib").absolutePath,
                File(packagesDir, "python/usr/lib").absolutePath
            ).joinToString(":")

            val command = listOf(
                ffmpegBin.absolutePath,
                "-y",
                "-hide_banner",
                "-loglevel", "warning",
                "-stats", "-stats_period", "0.1",
                "-xerror",
                "-ss", job.start.toString(),
                "-t", (job.end - job.start).toString(),
                "-i", localUrl,
                "-c", "copy",
                "-f", outFormat,
                target.absolutePath
            )
            val pb = ProcessBuilder(command).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = ldPath
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val proc = pb.start()
            registerCancel(processId) {
                runCatching { proc.destroyForcibly() }
                proxy.close()
            }
            try {
                val progress = ProgressReader(job.end - job.start, job.estimate)
                val lastOutput = StringBuilder()
                readLinesCrLf(proc.inputStream) { line ->
                    if (line.isNotBlank()) {
                        if (lastOutput.length > 512) lastOutput.delete(0, lastOutput.length - 512)
                        lastOutput.append(line).append('\n')
                        progress.read(line)?.let(report)
                    }
                }
                val exit = proc.waitFor()
                checkNotCancelled(processId)
                if (exit != 0 || !target.isFile || target.length() <= 0L) {
                    proxy.checkAccess()
                    throw DirectDownloadException("ffmpeg exit $exit: ${lastOutput.toString().takeLast(256)}")
                }
            } finally {
                if (proc.isAlive) runCatching { proc.destroyForcibly() }
            }
        }
    }

    private fun registerCancel(process: String, hook: () -> Unit) {
        cancelHooks[process] = hook
        if (isCancelled(process)) {
            runCatching(hook)
        }
    }

    private fun isCancelled(process: String) = process in cancelledIds || Thread.currentThread().isInterrupted

    private fun checkNotCancelled(process: String) {
        if (isCancelled(process)) throw InterruptedException("Cancelled")
    }

    fun cancel(process: String) {
        cancelledIds.add(process)
        cancelHooks.remove(process)?.let { runCatching(it) }
        dl.destroyProcessById(process)
    }
}

// Direct downloads already reside in the host's descriptor.
internal data class AudioResult(val extension: String, val file: File? = null)

internal class VideoInfo(
    private val id: String,
    val json: String?,
    val compactJson: String,
    val directStream: DirectAudioStream? = null,
    private val created: Long = System.nanoTime()
) {
    fun forVideo(videoId: String, now: Long = System.nanoTime()): VideoInfo? =
        takeIf { id == videoId && now - created in 0 until 300_000_000_000L }
}

internal const val FALLBACK_EXTRACTOR_ARGS =
    "youtube:player_skip=initial_data;skip=translated_subs"

internal fun ffmpegOutputFormat(ext: String): String? = when (ext.lowercase()) {
    "m4a" -> "ipod"
    "webm", "weba" -> "webm"
    "mp4" -> "mp4"
    "opus" -> "opus"
    "ogg" -> "ogg"
    "mp3" -> "mp3"
    "aac" -> "adts"
    "flac" -> "flac"
    else -> null
}

private fun isExpiredOrThrottled(message: String): Boolean {
    val text = message.lowercase()
    return listOf("http 403", "http 410", "throttled").any(text::contains)
}

private fun readLinesCrLf(input: InputStream, onLine: (String) -> Unit) {
    val sb = StringBuilder(128)
    val buf = ByteArray(4096)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        for (i in 0 until n) {
            val c = (buf[i].toInt() and 0xFF).toChar()
            if (c == '\r' || c == '\n') {
                if (sb.isNotEmpty()) {
                    onLine(sb.toString())
                    sb.setLength(0)
                }
            } else {
                sb.append(c)
            }
        }
    }
    if (sb.isNotEmpty()) onLine(sb.toString())
}

internal fun videoRequest(
    id: String,
    cache: File,
    info: File? = null
): YoutubeDLRequest {
    // --load-info-json сам повторяет запрос по webpage_url при отказе сервера.
    val request = if (info != null) {
        YoutubeDLRequest(emptyList()).addOption("--load-info-json", info.absolutePath)
    } else {
        YoutubeDLRequest("https://www.youtube.com/watch?v=$id")
            .addOption("--extractor-args", FALLBACK_EXTRACTOR_ARGS)
    }
    return request.addOption("--cache-dir", cache.absolutePath)
        .addOption("--no-playlist")
        .addOption("--no-mtime")
        .addOption("--no-warnings")
        .addOption("--socket-timeout", 15)
        .addOption("-f", "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio")
}

internal data class AudioRequest(
    val id: String, val duration: Int, val start: Int, val end: Int, val estimate: Estimate
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{11}")))
        require(start >= 0 && end > start && end <= duration)
    }

    val section get() = if (start == 0 && end == duration) null else "*$start-$end"

    fun downloadRequest(dir: File, cache: File, json: String?): YoutubeDLRequest {
        val info = json?.let { File(dir, "video.info.json").apply { writeText(it) } }
        val request = videoRequest(id, cache, info)
            .addOption("-o", File(dir, "audio.%(ext)s").absolutePath)
            .addOption("--newline")
            .addOption("--abort-on-unavailable-fragments")
            .addOption("--retries", 5)
            .addOption("--fragment-retries", 5)
            .addOption("--retry-sleep", "fragment:exp=1:5")
            .addOption("--progress-delta", "0.1")
            .addOption("--progress-template",
                "download:VT|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|" +
                    "%(progress.total_bytes_estimate)s|%(progress.eta)s")
        val range = section
        if (range == null) {
            request.addOption("--concurrent-fragments", 6)
                .addOption("--buffer-size", "64K")
                .addOption("--http-chunk-size", "2M")
                .addOption("--throttled-rate", "200K")
        } else {
            request.addOption("--download-sections", range)
                .addOption("--downloader-args", "ffmpeg_o:-stats -stats_period 0.1 -xerror")
                .addOption("--downloader-args", "ffmpeg_i:-reconnect 1 -reconnect_streamed 1 -reconnect_delay_max 5")
        }
        return request
    }
}
