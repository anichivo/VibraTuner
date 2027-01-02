package com.personal.vibratuner.youtube

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Same client as the bundled extractor's android_sdkless. Unsupported responses go to yt-dlp. */
internal object PlayerInfo {
    private const val VERSION = "20.10.38"
    private const val UA = "com.google.android.youtube/$VERSION (Linux; U; Android 11) gzip"
    private const val ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false" +
        "&fields=playabilityStatus(status),videoDetails(videoId,title,author,lengthSeconds,isLive,isUpcoming)," +
        "streamingData(adaptiveFormats(mimeType,bitrate,averageBitrate,contentLength,url,audioTrack))"

    fun fetch(id: String, register: (() -> Unit) -> Unit): VideoInfo? {
        require(id.matches(Regex("[A-Za-z0-9_-]{11}")))
        val client = JSONObject().put("clientName", "ANDROID").put("clientVersion", VERSION)
            .put("userAgent", UA).put("osName", "Android").put("osVersion", "11")
        val body = JSONObject().put("videoId", id).put("context", JSONObject().put("client", client))
            .toString().toByteArray()
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.requestMethod = "POST"
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", UA)
            connection.setRequestProperty("X-YouTube-Client-Name", "3")
            connection.setRequestProperty("X-YouTube-Client-Version", VERSION)
            register { connection.disconnect() }
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            return connection.inputStream.bufferedReader().use { parse(id, it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    fun parse(id: String, raw: String): VideoInfo? {
        val root = JSONObject(raw)
        if (root.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
        val details = root.optJSONObject("videoDetails") ?: return null
        val seconds = details.optInt("lengthSeconds")
        val title = details.optString("title")
        if (details.optString("videoId") != id || title.isBlank() || seconds <= 0 ||
            details.optBoolean("isLive") || details.optBoolean("isUpcoming")) return null

        val formats = root.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return null
        val best = (0 until formats.length()).mapNotNull { index ->
            val item = formats.optJSONObject(index) ?: return@mapNotNull null
            val mime = item.optString("mimeType")
            val ext = when {
                mime.startsWith("audio/mp4;") && "mp4a" in mime -> "m4a"
                mime.startsWith("audio/webm;") && "opus" in mime -> "webm"
                else -> return@mapNotNull null
            }
            if (item.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == false) return@mapNotNull null
            val url = item.optString("url")
            val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.host?.endsWith(".googlevideo.com") != true ||
                uri.userInfo != null || uri.port != -1 || uri.path != "/videoplayback") return@mapNotNull null
            val rate = item.optInt("averageBitrate", item.optInt("bitrate"))
            if (rate <= 0) return@mapNotNull null
            DirectAudioStream(url, ext, item.optLong("contentLength"), mapOf("User-Agent" to UA)) to rate
        }.maxWithOrNull(compareBy({ it.first.ext == "m4a" }, { it.second })) ?: return null

        val (stream, rate) = best
        val format = JSONObject().put("ext", stream.ext).put("vcodec", "none")
            .put("abr", rate / 1000.0).put("filesize", stream.filesize)
        val compact = JSONObject().put("title", title).put("duration", seconds)
            .put("channel", details.optString("author")).put("formats", JSONArray().put(format))
        return VideoInfo(id, json = null, compactJson = compact.toString(), directStream = stream)
    }
}
