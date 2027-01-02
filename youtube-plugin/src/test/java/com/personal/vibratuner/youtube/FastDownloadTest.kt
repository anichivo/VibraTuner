package com.personal.vibratuner.youtube

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class FastDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun infoJsonParserExtractsDirectStreamAndBuildsCompactIpcJson() {
        val raw = """
            {
              "id": "AbCd0123_-z",
              "title": "Rain \"Forest\" \\ 10h",
              "channel": "Nature",
              "uploader": "Fallback",
              "duration": 3600,
              "is_live": false,
              "description": "Huge unused description with {braces} and [brackets]",
              "automatic_captions": {"en": [{"url": "https://example.com/a"}], "ru": [{"url": "https://example.com/b"}]},
              "url": "https://rr1---sn.googlevideo.com/videoplayback?itag=140",
              "ext": "m4a",
              "protocol": "https",
              "filesize": 57600000,
              "http_headers": {"User-Agent": "TestUA/1.0", "Accept": "*/*"},
              "formats": [
                {"ext": "mp4", "vcodec": "avc1", "acodec": "none", "filesize": 99999999},
                {"ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.5, "filesize": 57600000},
                {"ext": "webm", "vcodec": "none", "acodec": "opus", "tbr": 140.0, "filesize_approx": 60000000}
              ]
            }
        """.trimIndent()

        val parsed = InfoJsonParser.parse(raw)!!
        assertEquals(3600, parsed.duration)
        assertFalse(parsed.isLive)
        assertTrue(parsed.hasAudioFormat)
        assertNotNull(parsed.directStream)
        assertEquals("m4a", parsed.directStream!!.ext)
        assertEquals(57600000L, parsed.directStream!!.filesize)
        assertEquals("TestUA/1.0", parsed.directStream!!.httpHeaders["User-Agent"])

        assertTrue(parsed.compactJson.length < raw.length / 2)
        assertFalse(parsed.compactJson.contains("automatic_captions"))
        assertFalse(parsed.compactJson.contains("avc1"))
        assertTrue(parsed.compactJson.contains("Rain \\\"Forest\\\" \\\\ 10h"))
        assertTrue(parsed.compactJson.contains("\"abr\":129.5"))
        assertTrue(parsed.compactJson.contains("\"filesize_approx\":60000000"))
    }

    @Test fun infoJsonParserSkipsDirectStreamForNonHttpsOrMultiFormat() {
        val hls = """
            {"title":"T","duration":100,"url":"https://example.com/a.m3u8","ext":"m4a","protocol":"m3u8_native",
             "formats":[{"ext":"m4a","vcodec":"none","acodec":"aac"}]}
        """.trimIndent()
        assertNull(InfoJsonParser.parse(hls)!!.directStream)

        val merged = """
            {"title":"T","duration":100,"url":"https://example.com/a","ext":"m4a","protocol":"https",
             "requested_formats":[{},{}],"formats":[{"ext":"m4a","vcodec":"none","acodec":"aac"}]}
        """.trimIndent()
        assertNull(InfoJsonParser.parse(merged)!!.directStream)
    }

    @Test fun parallelDownloaderFetchesMultipleChunksConcurrentlyAndMatchesExactBytes() {
        val payload = ByteArray(1_600_000) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val rangeRequests = AtomicInteger(0)
        val server = startLocalRangeServer(payload, rangeRequests)
        try {
            val stream = DirectAudioStream(
                url = "http://127.0.0.1:${server.localPort}/audio.m4a",
                ext = "m4a",
                filesize = payload.size.toLong(),
                httpHeaders = mapOf("User-Agent" to "UnitTest")
            )
            val target = File(folder.newFolder(), "audio.m4a")
            val progressEvents = CopyOnWriteArrayList<DownloadProgress>()
            val downloader = ParallelHttpDownloader(maxConnections = 4)
            target.outputStream().use { out ->
                downloader.download(stream, out.channel, {}) { progressEvents.add(it) }
            }
            assertArrayEquals(payload, target.readBytes())
            assertEquals(4, rangeRequests.get())
            assertTrue(progressEvents.isNotEmpty())
            assertEquals(payload.size.toLong(), progressEvents.last().bytes)
        } finally {
            server.close()
        }
    }

    @Test fun chunkedRangeProxyTranslatesOpenEndedRangesIntoBoundedChunks() {
        val payload = ByteArray(400_000) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        val rangeRequests = AtomicInteger(0)
        val server = startLocalRangeServer(payload, rangeRequests)
        try {
            val stream = DirectAudioStream(
                url = "http://127.0.0.1:${server.localPort}/audio.m4a",
                ext = "m4a",
                filesize = payload.size.toLong(),
                httpHeaders = emptyMap()
            )
            ChunkedRangeProxy(
                stream = stream,
                chunkSize = 64 * 1024,
                prefetchAhead = 2,
                prefetchTriggerBytes = 32 * 1024
            ).use { proxy ->
                val url = proxy.start()
                assertEquals(payload.size.toLong(), proxy.totalBytes)

                // Simulate ffmpeg seeking to offset 100_000 with open-ended Range: bytes=100000-
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=100000-")
                }
                assertEquals(206, conn.responseCode)
                assertEquals("bytes 100000-${payload.size - 1}/${payload.size}", conn.getHeaderField("Content-Range"))
                val received = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                assertArrayEquals(payload.copyOfRange(100_000, payload.size), received)
                assertTrue("Expected multiple bounded upstream requests", rangeRequests.get() >= 4)

                // Wrong path must be rejected with 404.
                val bad = (URL("http://127.0.0.1:${URL(url).port}/wrong").openConnection() as HttpURLConnection)
                assertEquals(404, bad.responseCode)
                bad.disconnect()
            }
        } finally {
            server.close()
        }
    }

    @Test fun startsSixRangesBeforeFirstBlockCompletes() {
        val payload = ByteArray(6 * 512 * 1024) { (it * 7).toByte() }
        val others = CountDownLatch(5)
        val overlapped = AtomicBoolean()
        val requests = AtomicInteger()
        val server = startLocalRangeServer(payload, requests, afterPrefix = { start ->
            if (start == 0) overlapped.set(others.await(3, TimeUnit.SECONDS))
            else others.countDown()
        })
        server.use {
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", payload.size.toLong(), emptyMap())
            val target = folder.newFile()
            target.outputStream().use { out ->
                ParallelHttpDownloader().download(stream, out.channel, {}) {}
            }
            assertTrue(overlapped.get())
            assertEquals(6, requests.get())
            assertArrayEquals(payload, target.readBytes())
        }
    }

    @Test fun interruptedReadsResumeExactlyOnce() {
        val payload = ByteArray(400_000) { (it * 7).toByte() }
        val starts = CopyOnWriteArrayList<Int>()
        val server = startLocalRangeServer(payload, AtomicInteger()) { start, length ->
            starts.add(start)
            when (start) {
                0 -> 81_337
                81_337 -> 12_345
                else -> length
            }
        }
        server.use {
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", payload.size.toLong(), emptyMap())
            val target = folder.newFile()
            target.outputStream().use { out ->
                ParallelHttpDownloader().download(stream, out.channel, {}) {}
            }
            assertEquals(listOf(0, 81_337, 81_337 + 12_345), starts)
            assertArrayEquals(payload, target.readBytes())
        }
    }

    @Test fun proxyResumesAfterShortResponse() {
        val payload = ByteArray(3 * 1024 * 1024) { (it * 7).toByte() }
        val starts = CopyOnWriteArrayList<Int>()
        val server = startLocalRangeServer(payload, AtomicInteger()) { start, length ->
            starts.add(start)
            if (start == 128 * 1024) 1023 else length
        }
        server.use {
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", payload.size.toLong(), emptyMap())
            ChunkedRangeProxy(stream).use { proxy ->
                val conn = URL(proxy.start()).openConnection() as HttpURLConnection
                conn.setRequestProperty("Range", "bytes=131072-631071")
                assertEquals(206, conn.responseCode)
                assertArrayEquals(payload.copyOfRange(131072, 631072), conn.inputStream.use { it.readBytes() })
                conn.disconnect()
            }
            assertEquals(listOf(0, 131072, 132095), starts)
        }
    }

    @Test fun clipStreamsFirstPacketsWithoutWaitingForTheRestOfTheBlock() {
        val payload = ByteArray(2 * 1024 * 1024) { (it * 31).toByte() }
        val gate = CountDownLatch(1)
        val offset = 128 * 1024
        val server = startLocalRangeServer(payload, AtomicInteger(), afterPrefix = { start ->
            if (start == offset) gate.await(5, TimeUnit.SECONDS)
        })
        server.use {
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", payload.size.toLong(), emptyMap())
            ChunkedRangeProxy(stream).use { proxy ->
                val conn = URL(proxy.start()).openConnection() as HttpURLConnection
                conn.setRequestProperty("Range", "bytes=$offset-800000")
                conn.readTimeout = 1500
                try {
                    conn.inputStream.use { input ->
                        val first = input.readNBytes(8192)
                        gate.countDown()
                        assertArrayEquals(payload.copyOfRange(offset, 800001), first + input.readBytes())
                    }
                } finally {
                    gate.countDown()
                    conn.disconnect()
                }
            }
        }
    }

    @Test fun seekSkipsUnusedBytesAndSlowReadResumesAtExactOffset() {
        val payload = ByteArray(2 * 1024 * 1024) { (it * 13).toByte() }
        val starts = CopyOnWriteArrayList<Int>()
        val seek = 401_234
        val resume = CountDownLatch(1)
        val server = startLocalRangeServer(payload, AtomicInteger(), afterPrefix = { start ->
            if (start == seek) resume.await(3, TimeUnit.SECONDS)
        }) { start, length ->
            starts.add(start)
            if (start > seek) resume.countDown()
            length
        }
        val reads = AtomicInteger()
        server.use {
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", payload.size.toLong(), emptyMap())
            ChunkedRangeProxy(stream, nowMs = {
                if (starts.lastOrNull() == seek && reads.getAndIncrement() > 0) 4100L else 0L
            }).use { proxy ->
                val conn = URL(proxy.start()).openConnection() as HttpURLConnection
                conn.setRequestProperty("Range", "bytes=$seek-600000")
                conn.readTimeout = 2500
                try {
                    assertArrayEquals(payload.copyOfRange(seek, 600001), conn.inputStream.use { it.readBytes() })
                    assertEquals(3, starts.size)
                    assertEquals(seek, starts[1])
                    assertTrue(starts[2] in (seek + 1)..(seek + 16384))
                } finally {
                    resume.countDown()
                    conn.disconnect()
                }
            }
        }
    }

    @Test fun accessDeniedImmediatelyHandsOffToFallback() {
        val requests = AtomicInteger()
        startLocalRangeServer(ByteArray(512), requests, status = 403).use { server ->
            val stream = DirectAudioStream("http://127.0.0.1:${server.localPort}/audio",
                "m4a", 512, emptyMap())
            folder.newFile().outputStream().use { out ->
                val error = assertThrows(DirectDownloadException::class.java) {
                    ParallelHttpDownloader().download(stream, out.channel, {}) {}
                }
                assertEquals("HTTP 403", error.message)
            }
            ChunkedRangeProxy(stream).use { proxy ->
                assertThrows(DirectDownloadException::class.java) { proxy.start() }
            }
            assertEquals(2, requests.get())
        }
    }

    @Test fun playerInfoSelectsDefaultAudioAndKeepsSignedUrlOutOfIpc() {
        val id = "AbCd0123_-z"
        val url = "https://test.googlevideo.com/videoplayback?test=1"
        val json = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$id","title":"Rain","lengthSeconds":"50","author":"Test"},
             "streamingData":{"adaptiveFormats":[
               {"mimeType":"audio/mp4; codecs=mp4a","url":"$url","contentLength":"810000","bitrate":129000},
               {"mimeType":"audio/mp4; codecs=mp4a","url":"${url}2","bitrate":64000},
               {"mimeType":"audio/mp4; codecs=mp4a","url":"${url}3","bitrate":160000,
                "audioTrack":{"audioIsDefault":false}},
               {"mimeType":"audio/webm; codecs=opus","url":"${url}4","bitrate":160000}
             ]}}
        """.trimIndent()
        val info = checkNotNull(PlayerInfo.parse(id, json))
        assertEquals(url, info.directStream?.url)
        assertEquals(810000L, info.directStream?.filesize)
        assertFalse(info.compactJson.contains("googlevideo"))
        assertEquals(50, InfoJsonParser.parse(info.compactJson)?.duration)
        assertNull(PlayerInfo.parse(id, json.replace("OK", "LOGIN_REQUIRED")))
        assertNull(PlayerInfo.parse(id, json.replace("test.googlevideo.com", "fakegooglevideo.com")))
        assertNull(PlayerInfo.parse(id, json.replace("https:", "http:")))
        assertNull(PlayerInfo.parse(id, json.replace("url", "signatureCipher")))
        assertNull(PlayerInfo.parse(id, json.replace(id, "AbCd0123_-y")))
        assertNull(PlayerInfo.parse(id, json.replace("50", "0")))
    }

    private fun startLocalRangeServer(
        payload: ByteArray,
        counter: AtomicInteger,
        status: Int = 206,
        afterPrefix: ((Int) -> Unit)? = null,
        responseSize: (Int, Int) -> Int = { _, length -> length }
    ): ServerSocket {
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                pool.execute {
                    socket.use { s ->
                        val inp = BufferedInputStream(s.getInputStream())
                        val lines = ArrayList<String>()
                        while (true) {
                            val sb = StringBuilder()
                            while (true) {
                                val b = inp.read()
                                if (b == -1 || b == '\n'.code) break
                                if (b != '\r'.code) sb.append(b.toChar())
                            }
                            if (sb.isEmpty()) break
                            lines.add(sb.toString())
                        }
                        val rangeLine = lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
                        val m = rangeLine?.let { Regex("""bytes=(\d+)-(\d*)""").find(it) }
                        val out = s.getOutputStream()
                        if (m != null) {
                            counter.incrementAndGet()
                            if (status == 403) {
                                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                return@execute
                            }
                            val start = m.groupValues[1].toInt()
                            val rawEnd = m.groupValues[2].toIntOrNull() ?: (payload.size - 1)
                            val end = minOf(rawEnd, payload.size - 1)
                            val len = end - start + 1
                            val count = responseSize(start, len)
                            out.write(
                                ("HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                    "Content-Length: $len\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray()
                            )
                            out.flush()
                            try {
                                val prefix = if (afterPrefix == null) 0 else minOf(count, 16384)
                                if (prefix > 0) {
                                    out.write(payload, start, prefix)
                                    out.flush()
                                    afterPrefix?.invoke(start)
                                }
                                out.write(payload, start + prefix, count - prefix)
                            } catch (_: java.net.SocketException) {
                                // The proxy can close a range early when retrying or stopping.
                                return@execute
                            }
                        } else {
                            out.write(
                                ("HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${payload.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray()
                            )
                            out.write(payload)
                        }
                        out.flush()
                    }
                }
            }
            pool.shutdownNow()
        }.apply {
            isDaemon = true
            start()
        }
        return server
    }
}
