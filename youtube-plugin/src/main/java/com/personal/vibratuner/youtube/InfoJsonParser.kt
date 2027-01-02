package com.personal.vibratuner.youtube

import java.net.URI

internal data class DirectAudioStream(
    val url: String,
    val ext: String,
    val filesize: Long,
    val httpHeaders: Map<String, String>
)

internal data class ParsedVideoInfo(
    val compactJson: String,
    val duration: Int,
    val isLive: Boolean,
    val hasAudioFormat: Boolean,
    val directStream: DirectAudioStream?
)

/**
 * Selective streaming parser for `yt-dlp --dump-json` output.
 * Skips unused heavy subtrees (subtitles, automatic_captions, thumbnails, heatmaps, descriptions)
 * without allocating them, builds a ~1 KB compact JSON for IPC, and extracts the direct HTTPS
 * audio stream selected by `yt-dlp` when available.
 */
internal object InfoJsonParser {
    private val validExt = Regex("[a-zA-Z0-9]{1,8}")

    fun parse(rawJson: String): ParsedVideoInfo? = runCatching {
        Parser(rawJson).parseRoot()
    }.getOrNull()

    private class AudioFormatEntry(
        val ext: String,
        val acodec: String?,
        val abr: Double?,
        val tbr: Double?,
        val filesize: Long?,
        val filesizeApprox: Long?
    )

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseRoot(): ParsedVideoInfo? {
            ws()
            if (pos >= s.length || s[pos] != '{') return null
            pos++
            var title: String? = null
            var channel: String? = null
            var uploader: String? = null
            var duration = 0
            var isLive = false
            var url: String? = null
            var ext: String? = null
            var protocol: String? = null
            var filesize = 0L
            var requestedFormatsCount = 0
            var headers: Map<String, String> = emptyMap()
            var audioFormats: List<AudioFormatEntry> = emptyList()

            ws()
            if (pos < s.length && s[pos] == '}') {
                pos++
            } else {
                while (true) {
                    ws()
                    if (pos >= s.length || s[pos] != '"') return null
                    val key = readString()
                    ws()
                    if (pos >= s.length || s[pos] != ':') return null
                    pos++
                    ws()
                    when (key) {
                        "title" -> title = readNullableString()
                        "channel" -> channel = readNullableString()
                        "uploader" -> uploader = readNullableString()
                        "duration" -> duration = readNullableNumber()?.toInt() ?: 0
                        "is_live" -> isLive = readNullableBool() == true
                        "url" -> url = readNullableString()
                        "ext" -> ext = readNullableString()
                        "protocol" -> protocol = readNullableString()
                        "filesize" -> filesize = readNullableNumber()?.toLong()?.coerceAtLeast(0L) ?: 0L
                        "http_headers" -> headers = readStringMap()
                        "requested_formats" -> requestedFormatsCount = countArrayItemsAndSkip()
                        "formats" -> audioFormats = readAudioFormats()
                        else -> skipValue()
                    }
                    ws()
                    if (pos >= s.length) return null
                    when (s[pos]) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            break
                        }
                        else -> return null
                    }
                }
            }

            val direct = buildDirectStream(url, ext, protocol, filesize, requestedFormatsCount, headers)
            val compact = buildCompactJson(title, channel, uploader, duration, isLive, audioFormats)
            return ParsedVideoInfo(
                compactJson = compact,
                duration = duration,
                isLive = isLive,
                hasAudioFormat = audioFormats.isNotEmpty(),
                directStream = direct
            )
        }

        private fun buildDirectStream(
            url: String?,
            ext: String?,
            protocol: String?,
            filesize: Long,
            requestedFormatsCount: Int,
            headers: Map<String, String>
        ): DirectAudioStream? {
            if (requestedFormatsCount > 1) return null
            val safeUrl = url?.takeIf { it.startsWith("https://") } ?: return null
            val uri = runCatching { URI(safeUrl) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host.isNullOrBlank()) return null
            val safeExt = ext?.takeIf { validExt.matches(it) && it != "part" } ?: return null
            if (protocol != null && protocol != "https" && protocol != "http") return null
            return DirectAudioStream(safeUrl, safeExt, filesize, headers)
        }

        private fun readAudioFormats(): List<AudioFormatEntry> {
            ws()
            if (pos >= s.length || s[pos] != '[') {
                skipValue()
                return emptyList()
            }
            pos++
            val list = ArrayList<AudioFormatEntry>(8)
            ws()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                ws()
                if (pos < s.length && s[pos] == '{') {
                    readAudioFormatObject()?.let(list::add)
                } else {
                    skipValue()
                }
                ws()
                if (pos >= s.length) throw IllegalStateException("Unterminated formats array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalStateException("Invalid formats array")
                }
            }
        }

        private fun readAudioFormatObject(): AudioFormatEntry? {
            pos++ // '{'
            var vcodec: String? = null
            var acodec: String? = null
            var ext: String? = null
            var abr: Double? = null
            var tbr: Double? = null
            var filesize: Long? = null
            var filesizeApprox: Long? = null
            ws()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return null
            }
            while (true) {
                ws()
                val key = readString()
                ws()
                expect(':')
                ws()
                when (key) {
                    "vcodec" -> vcodec = readNullableString()
                    "acodec" -> acodec = readNullableString()
                    "ext" -> ext = readNullableString()
                    "abr" -> abr = readNullableNumber()
                    "tbr" -> tbr = readNullableNumber()
                    "filesize" -> filesize = readNullableNumber()?.toLong()
                    "filesize_approx" -> filesizeApprox = readNullableNumber()?.toLong()
                    else -> skipValue()
                }
                ws()
                if (pos >= s.length) throw IllegalStateException("Unterminated format object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        break
                    }
                    else -> throw IllegalStateException("Invalid format object")
                }
            }
            if (vcodec != "none" || acodec == "none") return null
            return AudioFormatEntry(ext.orEmpty(), acodec, abr, tbr, filesize, filesizeApprox)
        }

        private fun readStringMap(): Map<String, String> {
            ws()
            if (pos >= s.length || s[pos] != '{') {
                skipValue()
                return emptyMap()
            }
            pos++
            val map = LinkedHashMap<String, String>()
            ws()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                ws()
                val key = readString()
                ws()
                expect(':')
                ws()
                val value = readNullableString()
                if (value != null) map[key] = value
                ws()
                if (pos >= s.length) throw IllegalStateException("Unterminated map")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalStateException("Invalid map")
                }
            }
        }

        private fun countArrayItemsAndSkip(): Int {
            ws()
            if (pos >= s.length || s[pos] != '[') {
                skipValue()
                return 0
            }
            pos++
            var count = 0
            ws()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return 0
            }
            while (true) {
                skipValue()
                count++
                ws()
                if (pos >= s.length) throw IllegalStateException("Unterminated array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return count
                    }
                    else -> throw IllegalStateException("Invalid array")
                }
            }
        }

        private fun readNullableString(): String? {
            ws()
            if (pos >= s.length) throw IllegalStateException("EOF")
            if (s[pos] == '"') return readString()
            skipValue()
            return null
        }

        private fun readNullableNumber(): Double? {
            ws()
            if (pos >= s.length) throw IllegalStateException("EOF")
            val c = s[pos]
            if (c == '-' || c in '0'..'9') {
                val start = pos
                skipNumber()
                return s.substring(start, pos).toDoubleOrNull()
            }
            skipValue()
            return null
        }

        private fun readNullableBool(): Boolean? {
            ws()
            if (pos >= s.length) throw IllegalStateException("EOF")
            return when {
                s.startsWith("true", pos) -> {
                    pos += 4
                    true
                }
                s.startsWith("false", pos) -> {
                    pos += 5
                    false
                }
                else -> {
                    skipValue()
                    null
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val start = pos
            while (pos < s.length) {
                val c = s[pos]
                if (c == '"') {
                    val result = s.substring(start, pos)
                    pos++
                    return result
                }
                if (c == '\\') break
                pos++
            }
            val sb = StringBuilder(pos - start + 16)
            sb.append(s, start, pos)
            while (pos < s.length) {
                when (val c = s[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalStateException("EOF in escape")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val code = s.substring(pos, pos + 4).toInt(16)
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> throw IllegalStateException("Invalid escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalStateException("Unterminated string")
        }

        private fun skipValue() {
            ws()
            if (pos >= s.length) throw IllegalStateException("EOF")
            when (s[pos]) {
                '"' -> skipString()
                '{' -> skipContainer('{', '}')
                '[' -> skipContainer('[', ']')
                't' -> pos += 4
                'f' -> pos += 5
                'n' -> pos += 4
                else -> skipNumber()
            }
        }

        private fun skipString() {
            pos++ // '"'
            while (pos < s.length) {
                when (s[pos++]) {
                    '"' -> return
                    '\\' -> pos++
                }
            }
            throw IllegalStateException("Unterminated string")
        }

        private fun skipContainer(open: Char, close: Char) {
            var depth = 0
            while (pos < s.length) {
                when (s[pos]) {
                    '"' -> skipString()
                    open -> {
                        depth++
                        pos++
                    }
                    close -> {
                        depth--
                        pos++
                        if (depth == 0) return
                    }
                    else -> pos++
                }
            }
            throw IllegalStateException("Unterminated container")
        }

        private fun skipNumber() {
            if (pos < s.length && s[pos] == '-') pos++
            var hasDigits = false
            while (pos < s.length && s[pos] in '0'..'9') {
                hasDigits = true
                pos++
            }
            if (!hasDigits) throw IllegalStateException("Invalid number")
            if (pos < s.length && s[pos] == '.') {
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
        }

        private fun ws() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun expect(c: Char) {
            if (pos >= s.length || s[pos] != c) throw IllegalStateException("Expected $c")
            pos++
        }
    }

    private fun buildCompactJson(
        title: String?,
        channel: String?,
        uploader: String?,
        duration: Int,
        isLive: Boolean,
        formats: List<AudioFormatEntry>
    ): String {
        val sb = StringBuilder(256 + formats.size * 96)
        sb.append('{')
        var first = true
        fun field(name: String) {
            if (!first) sb.append(',')
            first = false
            appendJsonString(sb, name)
            sb.append(':')
        }
        if (title != null) {
            field("title")
            appendJsonString(sb, title)
        }
        if (channel != null) {
            field("channel")
            appendJsonString(sb, channel)
        }
        if (uploader != null) {
            field("uploader")
            appendJsonString(sb, uploader)
        }
        field("duration")
        sb.append(duration)
        if (isLive) {
            field("is_live")
            sb.append("true")
        }
        field("formats")
        sb.append('[')
        formats.forEachIndexed { index, f ->
            if (index > 0) sb.append(',')
            sb.append("{\"ext\":")
            appendJsonString(sb, f.ext)
            sb.append(",\"vcodec\":\"none\"")
            if (f.acodec != null) {
                sb.append(",\"acodec\":")
                appendJsonString(sb, f.acodec)
            }
            if (f.abr != null) sb.append(",\"abr\":").append(f.abr)
            if (f.tbr != null) sb.append(",\"tbr\":").append(f.tbr)
            if (f.filesize != null) sb.append(",\"filesize\":").append(f.filesize)
            if (f.filesizeApprox != null) sb.append(",\"filesize_approx\":").append(f.filesizeApprox)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') {
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }
}
