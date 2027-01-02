package com.personal.vibratuner.data.youtube

import com.personal.vibratuner.R
import com.personal.vibratuner.data.remote.JsonValue
import com.personal.vibratuner.data.remote.MiniJson
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object YouTubeUrlValidator {
    private val idPattern = Regex("[A-Za-z0-9_-]{11}")
    fun validId(value: String) = idPattern.matches(value)

    fun videoId(input: String): String? {
        val text = input.trim()
        val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull()
            ?: return null
        if (uri.scheme.lowercase() !in setOf("https", "http") || uri.userInfo != null || uri.port != -1) return null
        val path = uri.rawPath.trimEnd('/')
        val id = when (uri.host?.lowercase()) {
            "youtu.be" -> path.removePrefix("/")
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> when {
                path == "/watch" -> uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.drop(2)
                path.startsWith("/shorts/") -> path.removePrefix("/shorts/")
                else -> null
            }
            else -> null
        }
        return id?.takeIf(::validId)
    }
}

internal data class AudioFormat(val ext: String, val abr: Double, val size: Long, val approximate: Long)

internal data class YouTubeVideo(
    val id: String,
    val title: String,
    val artist: String,
    val seconds: Int,
    val formats: List<AudioFormat>
) {
    init {
        require(YouTubeUrlValidator.validId(id) && seconds > 0)
    }

    val suggestTrim get() = seconds >= 45 * 60

    // yt-dlp lists formats in order of increasing preference.
    fun estimatedBytes(clip: Clip): Long {
        val format = formats.lastOrNull { it.ext == "m4a" } ?: formats.lastOrNull { it.ext == "webm" }
            ?: formats.lastOrNull()
        val full = format?.size?.takeIf { it > 0 } ?: format?.approximate?.takeIf { it > 0 }
        val bytes = if (full != null) full.toDouble() * clip.length / seconds
            else (format?.abr?.takeIf { it > 0 } ?: 128.0) * 125 * clip.length
        return bytes.roundToLong().coerceAtLeast(1)
    }

    companion object {
        fun parse(id: String, json: String): YouTubeVideo {
            val fields = (MiniJson.parse(json) as JsonValue.Obj).fields
            val duration = (fields["duration"] as? JsonValue.Num)?.value?.toInt() ?: 0
            require(duration > 0 && fields["is_live"] != JsonValue.Bool(true)) { "Unavailable duration" }
            val audio = (fields["formats"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                if (f["vcodec"]?.asStringOrNull() != "none" || f["acodec"]?.asStringOrNull() == "none") {
                    return@mapNotNull null
                }
                fun number(key: String) = (f[key] as? JsonValue.Num)?.value ?: 0.0
                AudioFormat(
                    f["ext"]?.asStringOrNull().orEmpty(),
                    number("abr").takeIf { it > 0 } ?: number("tbr"),
                    number("filesize").toLong(), number("filesize_approx").toLong()
                )
            }
            return YouTubeVideo(
                id, fields["title"]?.asStringOrNull() ?: id,
                fields["channel"]?.asStringOrNull() ?: fields["uploader"]?.asStringOrNull().orEmpty(),
                duration, audio
            )
        }
    }
}

internal data class Clip(val start: Int, val end: Int) {
    init { require(start >= 0 && end > start) }
    val length get() = end - start

    fun moveThumb(range: ClosedFloatingPointRange<Float>, duration: Int): Clip {
        // Магнит у целых минут и конца записи. Между ними доступен шаг в секунду.
        val radius = (duration / 300).coerceIn(1, 12)
        fun snap(raw: Float, bounds: IntRange): Int {
            val second = raw.roundToInt().coerceIn(bounds)
            val minute = (second / 60.0).roundToInt() * 60
            val nearest = if (duration in bounds && duration - second <= abs(minute - second)) duration else minute
            return if (nearest in bounds && abs(nearest - second) <= radius) nearest else second
        }
        return if (range.start.roundToInt() != start) {
            copy(start = snap(range.start, 0 until end))
        } else {
            copy(end = snap(range.endInclusive, start + 1..duration))
        }
    }

    fun section(duration: Int): String? {
        require(end <= duration)
        return if (length == duration) null else "*$start-$end"
    }

    fun fileKey(video: YouTubeVideo): String =
        "yt_" + video.id + if (section(video.seconds) == null) "_full" else "_$start-$end"
}

internal fun youtubeTime(seconds: Int): String =
    String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)

private val invalidFileChars = Regex("""[\\/:*?"<>|\p{Cc}]+""")

internal fun YouTubeVideo.fileName(extension: String): String {
    requireAudioExtension(extension)
    val stem = title.replace(invalidFileChars, "_").trim { it.isWhitespace() || it == '.' }
        .ifBlank { id }
    // Резерв для расширения, временного префикса MediaStore и суффикса при совпадении имён.
    var end = minOf(stem.length, 220)
    if (stem[end - 1].isHighSurrogate()) end--
    while (stem.substring(0, end).toByteArray().size > 220) {
        end = stem.offsetByCodePoints(end, -1)
    }
    return stem.substring(0, end).trimEnd() + "." + extension
}

internal data class DownloadProgress(val bytes: Long, val total: Long, val percent: Int, val eta: Long) {
    // FFmpeg reports media time. Only use the finer byte ratio within the same percentage.
    val fraction: Float get() {
        val ratio = bytes.toDouble() / total.coerceAtLeast(1)
        return if ((ratio * 100).toInt() == percent) ratio.toFloat() else percent / 100f
    }
    val preparing get() = bytes == 0L && percent == 0
}

internal enum class YouTubeError(val messageRes: Int) {
    URL(R.string.youtube_invalid_url),
    CONNECTION(R.string.youtube_connection),
    INCOMPLETE(R.string.youtube_incomplete),
    EXTRACTOR(R.string.youtube_extractor),
    STORAGE(R.string.youtube_storage),
    ENGINE(R.string.youtube_init_error),
    OTHER(R.string.youtube_failed);

    val offerUpdate get() = this == EXTRACTOR || this == OTHER

    companion object {
        fun classify(message: String): YouTubeError {
            val text = message.lowercase()
            fun containsAny(vararg patterns: String) = patterns.any(text::contains)
            return when {
                containsAny("invalid url", "unsupported url", "not a valid url") -> URL
                containsAny("no space left", "permission denied", "read-only file system", "disk full") -> STORAGE
                containsAny("fragment not found", "giving up after", "incomplete read", "incompleteread",
                    "stream ends prematurely", "input/output error", "did not get any data blocks") -> INCOMPLETE
                containsAny("http error", "http 403", "403 forbidden", "forbidden") || text == "403" -> EXTRACTOR
                containsAny(
                    "timed out", "timeout", "connection reset", "connection refused", "ssl", "tls",
                    "eof", "unreachable", "unable to download webpage", "dns", "unknown host",
                    "network is offline", "network is unavailable", "connection failed", "broken pipe",
                    "network unreachable", "network error", "no internet", "connection lost", "host is down",
                    "name resolution", "name or service not known", "no address associated",
                    "failed to resolve", "no route to host", "network is down", "remote end closed",
                    "unable to connect", "connection aborted", "getaddrinfo", "unable to resolve host"
                ) -> CONNECTION
                containsAny("parse", "extract", "signature", "[youtube]", "requested format") -> EXTRACTOR
                else -> OTHER
            }
        }
    }
}
