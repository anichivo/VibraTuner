package com.personal.vibratuner.youtube

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

internal class DirectDownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Multi-connection bounded-chunk HTTP Range downloader.
 * Avoids YouTube CDN single-stream pacing and Python process startup overhead
 * by splitting HTTPS audio streams into <= 2 MiB chunks fetched concurrently with work-stealing.
 */
internal class ParallelHttpDownloader(
    private val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
    private val throttleGraceMs: Long = THROTTLE_GRACE_MS,
    private val minChunkSpeedBytesPerSec: Long = MIN_CHUNK_SPEED_BPS
) {
    companion object {
        const val DEFAULT_MAX_CONNECTIONS = 6
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 12_000
        const val THROTTLE_GRACE_MS = 4_000L
        const val MIN_CHUNK_SPEED_BPS = 150_000L
        private const val PROGRESS_INTERVAL_NS = 60_000_000L
        private const val MAX_RETRIES_PER_CHUNK = 3
        private const val MAX_REDIRECTS = 5
        private const val IO_BUFFER_SIZE = 64 * 1024

        private val contentRangeRegex = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

        internal fun chooseChunkSize(totalBytes: Long): Long = when {
            totalBytes <= 0L -> 1L * 1024 * 1024
            totalBytes <= 6L * 1024 * 1024 -> 512L * 1024
            totalBytes <= 24L * 1024 * 1024 -> 1L * 1024 * 1024
            else -> 2L * 1024 * 1024
        }

        internal fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
            val match = header?.let(contentRangeRegex::find) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = match.groupValues[3].toLongOrNull() ?: return null
            if (start < 0L || end < start || total <= end) return null
            return Triple(start, end, total)
        }
    }

    private data class OpenedRange(
        val conn: HttpURLConnection,
        val resolvedUrl: String,
        val code: Int
    )

    fun download(
        stream: DirectAudioStream,
        channel: FileChannel,
        onCancelHandle: (() -> Unit) -> Unit,
        report: (DownloadProgress) -> Unit
    ) {
        val cancelled = AtomicBoolean(false)
        val activeConnections = Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())
        val downloaded = AtomicLong(0L)
        val lastReportNs = AtomicLong(0L)
        val startNs = System.nanoTime()
        val failure = AtomicReference<Throwable?>(null)

        fun disconnectAll() {
            activeConnections.forEach { runCatching { it.disconnect() } }
        }
        onCancelHandle {
            cancelled.set(true)
            disconnectAll()
        }

        fun checkCancelled() {
            if (cancelled.get() || failure.get() != null || Thread.currentThread().isInterrupted) {
                throw InterruptedException("Download cancelled")
            }
        }

        fun openRange(urlStr: String, start: Long, end: Long): OpenedRange {
            var currentUrl = urlStr
            val originalScheme = URL(urlStr).protocol
            repeat(MAX_REDIRECTS + 1) {
                checkCancelled()
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    useCaches = false
                    for ((k, v) in stream.httpHeaders) {
                        if (!k.equals("Range", ignoreCase = true) &&
                            !k.equals("Accept-Encoding", ignoreCase = true) &&
                            !k.equals("Connection", ignoreCase = true)
                        ) {
                            setRequestProperty(k, v)
                        }
                    }
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("Connection", "keep-alive")
                    setRequestProperty("Range", "bytes=$start-$end")
                }
                activeConnections.add(conn)
                try {
                    checkCancelled()
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val location = conn.getHeaderField("Location")
                            ?: throw DirectDownloadException("Redirect without Location")
                        val next = URL(URL(currentUrl), location)
                        if (originalScheme == "https" && next.protocol != "https") {
                            throw DirectDownloadException("Blocked HTTPS downgrade redirect")
                        }
                        currentUrl = next.toString()
                        activeConnections.remove(conn)
                        conn.disconnect()
                        return@repeat
                    }
                    return OpenedRange(conn, currentUrl, code)
                } catch (e: Exception) {
                    activeConnections.remove(conn)
                    runCatching { conn.disconnect() }
                    throw e
                }
            }
            throw DirectDownloadException("Too many redirects")
        }

        fun release(range: OpenedRange) {
            activeConnections.remove(range.conn)
            runCatching { range.conn.disconnect() }
        }

        val initialSize = chooseChunkSize(stream.filesize)
        val requestEnd = minOf(initialSize, stream.filesize.takeIf { it > 0 } ?: initialSize) - 1
        val first = openRange(stream.url, 0, requestEnd)
        val total: Long
        val firstEnd: Long
        try {
            when (first.code) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    val range = parseContentRange(first.conn.getHeaderField("Content-Range"))
                        ?: throw DirectDownloadException("Missing Content-Range")
                    if (range.first != 0L || range.second > requestEnd) throw DirectDownloadException("Bad first range")
                    total = range.third
                    firstEnd = range.second
                }
                HttpURLConnection.HTTP_OK -> {
                    total = first.conn.contentLengthLong
                    if (total <= 0) throw DirectDownloadException("Missing length")
                    firstEnd = total - 1
                }
                else -> throw DirectDownloadException("HTTP ${first.code}")
            }
            if (stream.filesize > 0 && total != stream.filesize) throw DirectDownloadException("Wrong audio size")
        } catch (e: Exception) {
            release(first)
            throw e
        }

        fun emitProgress(force: Boolean = false) {
            val now = System.nanoTime()
            if (!force && now - lastReportNs.get() < PROGRESS_INTERVAL_NS) return
            synchronized(lastReportNs) {
                if (!force && now - lastReportNs.get() < PROGRESS_INTERVAL_NS) return
                lastReportNs.set(now)
                val bytes = downloaded.get()
                val fraction = bytes.toDouble() / total
                val eta = if (bytes == 0L) 0L else ((now - startNs) / 1e9 * (1 / fraction - 1)).roundToLong()
                report(DownloadProgress(bytes, total, (100 * fraction).toInt().coerceAtMost(99), eta))
            }
        }

        // Keep the successfully written prefix even if the next read throws or returns EOF.
        fun fetch(start: Long, end: Long, initial: OpenedRange?, buffer: ByteBuffer) {
            var pos = start
            repeat(MAX_RETRIES_PER_CHUNK) { attempt ->
                var range: OpenedRange? = null
                try {
                    range = if (attempt == 0 && initial != null) initial else {
                        openRange(if (attempt == 0) first.resolvedUrl else stream.url, pos, end)
                    }
                    checkCancelled()
                    if (range !== initial) {
                        if (range.code != HttpURLConnection.HTTP_PARTIAL) {
                            if (range.code >= 500) throw IOException("HTTP ${range.code}")
                            throw DirectDownloadException("HTTP ${range.code}")
                        }
                        val bounds = parseContentRange(range.conn.getHeaderField("Content-Range"))
                        if (bounds != Triple(pos, end, total)) throw DirectDownloadException("Range mismatch")
                    }
                    val began = System.nanoTime()
                    val offset = pos
                    range.conn.inputStream.use { input ->
                        while (pos <= end) {
                            checkCancelled()
                            val count = input.read(buffer.array())
                            if (count < 0) throw IOException("Short range")
                            if (count > end - pos + 1) throw DirectDownloadException("Oversized range")
                            buffer.clear().limit(count)
                            while (buffer.hasRemaining()) {
                                val n = channel.write(buffer, pos)
                                if (n <= 0) throw DirectDownloadException("Cannot write audio")
                                pos += n
                                downloaded.addAndGet(n.toLong())
                            }
                            emitProgress()
                            val ms = (System.nanoTime() - began) / 1_000_000L
                            if (attempt + 1 < MAX_RETRIES_PER_CHUNK && pos <= end &&
                                ms >= throttleGraceMs && (pos - offset) * 1000 < minChunkSpeedBytesPerSec * ms
                            ) throw IOException("Slow range")
                        }
                    }
                    return
                } catch (e: IOException) {
                    checkCancelled()
                    if (e is DirectDownloadException || first.code == HttpURLConnection.HTTP_OK ||
                        attempt + 1 == MAX_RETRIES_PER_CHUNK || pos > end) throw e
                } finally {
                    range?.let(::release)
                }
            }
        }

        // The first response headers suffice to start all workers. No serial first block.
        val chunkSize = chooseChunkSize(total)
        val next = AtomicLong(firstEnd + 1)
        val remaining = total - next.get()
        val extra = minOf((maxConnections - 1).coerceAtLeast(0).toLong(),
            (remaining + chunkSize - 1) / chunkSize).toInt()

        fun work(includeFirst: Boolean) {
            try {
                val buffer = ByteBuffer.allocate(IO_BUFFER_SIZE)
                if (includeFirst) fetch(0, firstEnd, first, buffer)
                while (true) {
                    checkCancelled()
                    val start = next.getAndAdd(chunkSize)
                    if (start >= total) break
                    fetch(start, minOf(start + chunkSize, total) - 1, null, buffer)
                }
            } catch (e: Throwable) {
                if (failure.compareAndSet(null, e)) disconnectAll()
            }
        }

        if (extra == 0) {
            work(true)
        } else {
            val pool = Executors.newFixedThreadPool(extra) { job ->
                Thread(job, "YtRangeWorker").apply { isDaemon = true }
            }
            try {
                val futures = List(extra) { pool.submit { work(false) } }
                work(true)
                // No writes may race truncation on fallback or reuse of the descriptor.
                futures.forEach { it.get() }
            } finally {
                pool.shutdown()
            }
        }
        failure.get()?.let { throw it }
        checkCancelled()
        if (downloaded.get() != total || channel.size() != total) throw DirectDownloadException("Size mismatch")
        emitProgress(force = true)
    }
}
