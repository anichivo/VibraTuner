package com.personal.vibratuner.youtube

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Loopback-only HTTP Range proxy for `ffmpeg` clip extraction (`-ss ... -t ... -i http://127.0.0.1:...`).
 * Translates ffmpeg's open-ended HTTP stream reads (which YouTube CDN aggressively throttles)
 * into parallel bounded chunk requests with read-ahead caching.
 */
internal class ChunkedRangeProxy(
    private val stream: DirectAudioStream,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val prefetchAhead: Int = DEFAULT_PREFETCH_AHEAD,
    private val prefetchTriggerBytes: Int = DEFAULT_PREFETCH_TRIGGER_BYTES,
    private val maxCachedChunks: Int = DEFAULT_MAX_CACHED_CHUNKS,
    private val connectTimeoutMs: Int = ParallelHttpDownloader.CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = 5_000,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
) : Closeable {

    companion object {
        const val DEFAULT_CHUNK_SIZE = 512 * 1024
        private const val HEADER_BYTES = 128 * 1024
        const val DEFAULT_PREFETCH_AHEAD = 4
        const val DEFAULT_PREFETCH_TRIGGER_BYTES = HEADER_BYTES
        const val DEFAULT_MAX_CACHED_CHUNKS = 14
        private const val MAX_RETRIES = 3
        private const val SLOW_RANGE_MS = 4_000L
        private const val SLOW_RANGE_BPS = 64 * 1024L
        private const val MAX_REDIRECTS = 5
        private val reqRangeRegex = Regex("""bytes=(\d+)-(\d*)""", RegexOption.IGNORE_CASE)
    }

    // FFmpeg often reads only the container header before seeking to the clip.
    private val headerSize = minOf(chunkSize, HEADER_BYTES).toLong()
    private fun chunkStart(index: Long) = if (index == 0L) 0L else headerSize + (index - 1) * chunkSize
    private fun chunkAt(position: Long) = if (position < headerSize) 0L else 1 + (position - headerSize) / chunkSize

    private val token = UUID.randomUUID().toString()
    private val closed = AtomicBoolean(false)
    private val activeConnections = Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())
    private val resolvedUrl = AtomicReference(stream.url)
    // One writer appends to the array. Readers may use its published prefix immediately.
    private class Chunk(val start: Long) {
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private var available = 0
        private var failure: Throwable? = null
        lateinit var data: ByteArray
            private set

        fun publish(buffer: ByteArray, received: Int) = lock.withLock {
            data = buffer
            available = received
            changed.signalAll()
        }

        fun fail(error: Throwable) = lock.withLock {
            failure = error
            changed.signalAll()
        }

        fun awaitBytes(offset: Int): Int = lock.withLock {
            while (available <= offset) {
                failure?.let { throw it }
                changed.await()
            }
            available - offset
        }
    }

    private val cache = ConcurrentHashMap<Long, Chunk>()
    private val size = CompletableFuture<Long>()
    private val fetchPool = Executors.newFixedThreadPool(prefetchAhead) { job ->
        Thread(job, "YtProxyFetch").apply { isDaemon = true }
    }
    private val clientPool = Executors.newCachedThreadPool { job ->
        Thread(job, "YtProxyClient").apply { isDaemon = true }
    }

    private val rejected = AtomicReference<DirectDownloadException?>(null)
    fun checkAccess() { rejected.get()?.let { throw it } }

    private lateinit var server: ServerSocket
    private var acceptThread: Thread? = null
    @Volatile var totalBytes: Long = 0L
        private set

    val localUrl: String
        get() = "http://127.0.0.1:${server.localPort}/$token"

    /** Start FFmpeg as soon as Content-Range is validated, while the header is still arriving. */
    fun start(): String {
        getOrScheduleChunk(0L)
        totalBytes = try {
            size.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
        if (closed.get()) throw IOException("Proxy closed")

        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        if (closed.get()) {
            server.close()
            throw IOException("Proxy closed")
        }
        acceptThread = Thread({ acceptLoop() }, "YtProxyAccept").apply {
            isDaemon = true
            start()
        }
        return localUrl
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            clientPool.execute { handleClient(socket) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1]
                var rangeHeader: String? = null
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }
                val out = s.getOutputStream()
                if (path != "/$token" || (method != "GET" && method != "HEAD")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val total = totalBytes
                val reqRange = rangeHeader?.let { parseRequestRange(it, total) }
                val start: Long
                val end: Long
                val statusLine: String
                if (rangeHeader != null) {
                    if (reqRange == null) {
                        out.write(
                            "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray()
                        )
                        out.flush()
                        return
                    }
                    start = reqRange.first
                    end = reqRange.second
                    statusLine = "HTTP/1.1 206 Partial Content"
                } else {
                    start = 0L
                    end = total - 1L
                    statusLine = "HTTP/1.1 200 OK"
                }
                val contentLength = end - start + 1L
                val headers = buildString {
                    append(statusLine).append("\r\n")
                    append("Content-Type: application/octet-stream\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    if (rangeHeader != null) {
                        append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n")
                    }
                    append("Content-Length: ").append(contentLength).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(headers.toByteArray())
                out.flush()
                if (method == "HEAD") return

                var pos = start
                var sent = 0L
                val lastChunk = chunkAt(end)
                while (pos <= end && !closed.get()) {
                    val chunkIdx = chunkAt(pos)
                    // Do not fetch the unused beginning of a block after a seek.
                    val chunk = getOrScheduleChunk(chunkIdx, pos)
                    val offset = (pos - chunk.start).toInt()
                    if (pos == start || offset == 0) {
                        if (start >= headerSize || sent >= prefetchTriggerBytes) {
                            for (ahead in (chunkIdx + 1)..minOf(lastChunk, chunkIdx + prefetchAhead)) {
                                getOrScheduleChunk(ahead)
                            }
                        }
                    }
                    val available = chunk.awaitBytes(offset)
                    val toWrite = minOf(available.toLong(), end - pos + 1L).toInt()
                    out.write(chunk.data, offset, toWrite)
                    pos += toWrite
                    sent += toWrite
                    if (pos > end || chunkAt(pos) != chunkIdx) evictOldChunks(chunkIdx)
                }
                out.flush()
            }
        }
    }

    @Synchronized
    private fun getOrScheduleChunk(index: Long, start: Long = chunkStart(index)): Chunk {
        if (closed.get()) throw IOException("Proxy closed")
        cache[index]?.let { if (it.start <= start) return it }
        val chunk = Chunk(start)
        cache[index] = chunk
        fetchPool.execute {
            try {
                val end = if (index == 0L) minOf(headerSize, stream.filesize.takeIf { it > 0 } ?: headerSize) - 1
                    else minOf(chunkStart(index + 1), totalBytes) - 1
                fetchExactRange(chunk, end, allowShortEnd = index == 0L)
            } catch (e: Throwable) {
                if (index == 0L) size.completeExceptionally(e)
                cache.remove(index, chunk)
                chunk.fail(e)
            }
        }
        return chunk
    }

    private fun evictOldChunks(currentChunk: Long) {
        if (cache.size <= maxCachedChunks) return
        val keys = cache.keys.filter { it != 0L && (it < currentChunk - 1L || it > currentChunk + prefetchAhead + 2L) }
        for (k in keys) {
            if (cache.size <= maxCachedChunks) break
            cache.remove(k)
        }
    }

    private fun fetchExactRange(chunk: Chunk, end: Long, allowShortEnd: Boolean) {
        val start = chunk.start
        var lastError: Throwable? = null
        var data: ByteArray? = null
        var received = 0
        repeat(MAX_RETRIES) { attempt ->
            checkAccess()
            val offset = start + received
            if (closed.get()) throw IOException("Proxy closed")
            val useUrl = if (attempt == 0) resolvedUrl.get() else stream.url
            var currentUrl = useUrl
            val originalScheme = URL(stream.url).protocol
            try {
                var conn: HttpURLConnection? = null
                var code = 0
                for (hop in 0..MAX_REDIRECTS) {
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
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
                        setRequestProperty("Range", "bytes=$offset-$end")
                    }
                    activeConnections.add(c)
                    val responseCode = try {
                        c.responseCode
                    } catch (e: Exception) {
                        activeConnections.remove(c)
                        runCatching { c.disconnect() }
                        throw e
                    }
                    if (responseCode in setOf(301, 302, 303, 307, 308)) {
                        val loc = c.getHeaderField("Location") ?: throw DirectDownloadException("Missing redirect Location")
                        val next = URL(URL(currentUrl), loc)
                        if (originalScheme == "https" && next.protocol != "https") {
                            throw DirectDownloadException("Blocked HTTPS downgrade redirect")
                        }
                        currentUrl = next.toString()
                        activeConnections.remove(c)
                        c.disconnect()
                        continue
                    }
                    conn = c
                    code = responseCode
                    break
                }
                val activeConn = conn ?: throw DirectDownloadException("Too many redirects")
                try {
                    if (code != HttpURLConnection.HTTP_PARTIAL) {
                        if (code in setOf(403, 404, 410)) {
                            val error = DirectDownloadException("HTTP $code")
                            rejected.compareAndSet(null, error)
                            throw error
                        }
                        throw IOException("HTTP $code")
                    }
                    resolvedUrl.set(currentUrl)
                    val parsed = ParallelHttpDownloader.parseContentRange(activeConn.getHeaderField("Content-Range"))
                        ?: throw DirectDownloadException("Missing Content-Range")
                    val (rStart, rEnd, rTotal) = parsed
                    if (rStart != offset || rEnd != minOf(end, rTotal - 1) ||
                        (!allowShortEnd && rTotal != totalBytes) || (stream.filesize > 0 && rTotal != stream.filesize)
                    ) {
                        throw DirectDownloadException("Unexpected Content-Range $parsed")
                    }
                    val expected = (rEnd - start + 1L).toInt()
                    val buffer = data ?: ByteArray(expected).also { data = it }
                    if (buffer.size != expected) throw DirectDownloadException("Range size changed")
                    if (allowShortEnd && !size.complete(rTotal) && size.get() != rTotal) {
                        throw DirectDownloadException("Audio length changed")
                    }
                    val began = nowMs()
                    val previous = received
                    activeConn.inputStream.use { inp ->
                        while (received < expected) {
                            if (closed.get()) throw IOException("Proxy closed")
                            val n = inp.read(buffer, received, expected - received)
                            if (n < 0) throw IOException("Short chunk $received/$expected")
                            received += n
                            chunk.publish(buffer, received)
                            val elapsed = nowMs() - began
                            if (attempt == 0 && received < expected && elapsed >= SLOW_RANGE_MS &&
                                (received - previous) * 1000L < SLOW_RANGE_BPS * elapsed
                            ) throw IOException("Slow range, resume unread bytes")
                        }
                    }
                    return
                } finally {
                    activeConnections.remove(activeConn)
                    runCatching { activeConn.disconnect() }
                }
            } catch (e: DirectDownloadException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (useUrl != stream.url) resolvedUrl.set(stream.url)
            }
        }
        throw DirectDownloadException("Proxy chunk fetch failed", lastError)
    }

    private fun parseRequestRange(header: String, total: Long): Pair<Long, Long>? {
        val m = reqRangeRegex.find(header) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val end = m.groupValues[2].toLongOrNull() ?: (total - 1L)
        if (start < 0L || start >= total || end < start) return null
        return start to minOf(end, total - 1L)
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder(64)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (prev == '\r'.code && sb.isNotEmpty()) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { if (::server.isInitialized) server.close() }
        activeConnections.forEach { runCatching { it.disconnect() } }
        size.cancel(true)
        cache.values.forEach { it.fail(IOException("Proxy closed")) }
        cache.clear()
        fetchPool.shutdownNow()
        clientPool.shutdownNow()
        acceptThread?.interrupt()
    }
}
