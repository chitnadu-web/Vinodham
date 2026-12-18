package com.devxrohan.nuvora

import okio.BufferedSource

internal const val SourceProbeBytes = 1024L

internal enum class MediaPrefix { Hls, Dash, Html, Json, IsoMedia, Unknown }

private val htmlStart = Regex("""^(?:<!--[\s\S]*?-->\s*)*<(?:!doctype\s+html|html|head|body)\b""")
private val dashStart = Regex("""^(?:(?:<\?xml[^>]*\?>|<!--[\s\S]*?-->)\s*)*<(?:[a-z_][\w.-]*:)?mpd\b""")
private val jsonError = Regex("""^\{\s*"(?:(?:error|message|status)(?:"|_))""")

internal fun mediaPrefix(bytes: ByteArray): MediaPrefix {
    if (isIsoMediaPrefix(bytes)) return MediaPrefix.IsoMedia
    val text = bytes.decodeToString().removePrefix("\uFEFF").trimStart().lowercase(java.util.Locale.ROOT)
    return when {
        text.startsWith("#extm3u") -> MediaPrefix.Hls
        dashStart.containsMatchIn(text) -> MediaPrefix.Dash
        htmlStart.containsMatchIn(text) -> MediaPrefix.Html
        jsonError.containsMatchIn(text) -> MediaPrefix.Json
        else -> MediaPrefix.Unknown
    }
}

internal fun BufferedSource.inspectMediaPrefix(): MediaPrefix {
    val limit = SourceProbeBytes
    val preview = peek()
    preview.request(limit)
    return mediaPrefix(preview.readByteArray(minOf(preview.buffer.size, limit)))
}

internal fun MediaPrefix.blocksDirectDownload(): Boolean =
    this in setOf(MediaPrefix.Hls, MediaPrefix.Dash, MediaPrefix.Html, MediaPrefix.Json)
