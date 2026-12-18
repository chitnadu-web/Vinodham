package com.devxrohan.nuvora

import okhttp3.HttpUrl
import java.util.Locale

internal fun mayBeSourcePage(contentType: String?): Boolean {
    val type = contentType.orEmpty().trim().lowercase(Locale.ROOT)
    return type.isEmpty() || "html" in type || "octet-stream" in type || "json" in type ||
        "xml" in type || type.startsWith("text/")
}

private fun isAdaptiveProbeAnswer(url: HttpUrl, contentType: String?): Boolean {
    val type = contentType.orEmpty().lowercase(Locale.ROOT)
    return url.looksLikeHls() || url.looksLikeDash() || "mpegurl" in type ||
        "dash+xml" in type
}

internal fun classifyMediaAnswer(
    url: HttpUrl,
    contentType: String?,
    status: Int,
    range: String?,
    acceptRanges: String?,
    bytes: ByteArray,
): SourceReachability {
    if (status == 416) return SourceReachability.Reached
    val prefix = mediaPrefix(bytes)
    if (prefix == MediaPrefix.Html || prefix == MediaPrefix.Json) return SourceReachability.NotVideo
    if (contentType?.substringBefore(';')?.trim()?.equals("text/vtt", ignoreCase = true) == true ||
        bytes.decodeToString(endIndex = minOf(bytes.size, 16)).trimStart().startsWith("WEBVTT")) return SourceReachability.NotVideo
    if (inspectCencTracks(bytes).isNotEmpty()) return SourceReachability.Encrypted
    val seekable = status == 206 || range != null || acceptRanges?.equals("bytes", ignoreCase = true) == true ||
        prefix == MediaPrefix.Hls || prefix == MediaPrefix.Dash || isAdaptiveProbeAnswer(url, contentType)
    return if (seekable) SourceReachability.Reached else SourceReachability.NoRanges
}
