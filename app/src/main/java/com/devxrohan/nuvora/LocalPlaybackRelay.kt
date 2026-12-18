package com.devxrohan.nuvora

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.Closeable

internal fun canRelayDirectSource(stream: StreamResult): Boolean {
    val url = publicExtensionPage(stream.url) ?: return false
    return stream.isUnencrypted() && !stream.appLocalMedia && !isTorrentAddress(stream.url) &&
        !url.looksLikeHls() && !url.looksLikeDash() && stream.headers.isNotEmpty()
}

internal fun needsDirectPlaybackRelay(stream: StreamResult): Boolean =
    (canRelayDirectSource(stream) || canRelayAdaptiveSource(stream)) && validDownloadHeaders(stream).keys.any { name ->
        !name.equals("User-Agent", true) && !name.equals("Referer", true)
    }

internal fun StreamResult.adaptiveMimeType(): String? {
    val address = url.toHttpUrlOrNull()
    return when {
        streamType.equals("DASH", true) || address?.looksLikeDash() == true -> "application/dash+xml"
        streamType.equals("M3U8", true) || streamType.equals("HLS", true) || address?.looksLikeHls() == true -> "application/x-mpegURL"
        else -> null
    }
}

internal fun canRelayAdaptiveSource(stream: StreamResult): Boolean {
    if (publicExtensionPage(stream.url) == null) return false
    return stream.isUnencrypted() && !stream.appLocalMedia && stream.adaptiveMimeType() != null
}

internal class LocalPlaybackRelay(context: android.content.Context, stream: StreamResult, cacheSegments: Boolean) : Closeable {
    val usesSegmentCache = cacheSegments && canRelayAdaptiveSource(stream) && validDownloadHeaders(stream).keys.none { name ->
        !name.equals("User-Agent", true) && !name.equals("Referer", true)
    }
    private val delegate = MediaRelay(
        requireNotNull(publicExtensionPage(stream.url)),
        stream.adaptiveMimeType().takeIf { canRelayAdaptiveSource(stream) },
        validDownloadHeaders(stream),
        if (usesSegmentCache) cachedClient(context) else MediaRelay.networkClient,
        onInvalidRequest = { AppLogger.warn("Playback relay rejected an invalid request") },
    )

    val url get() = delegate.url
    override fun close() = delegate.close()

    companion object {
        @Volatile private var sharedSegmentClient: okhttp3.OkHttpClient? = null

        fun cacheBytes(context: android.content.Context): Long = cachedClient(context).cache?.size() ?: 0L

        fun clearVideoCache(context: android.content.Context) {
            cachedClient(context).cache?.evictAll()
        }

        private fun cachedClient(context: android.content.Context): okhttp3.OkHttpClient =
            sharedSegmentClient ?: synchronized(this) {
                sharedSegmentClient ?: mediaSegmentClient(java.io.File(context.cacheDir, "playback-segments"))
                    .also { sharedSegmentClient = it }
            }
    }
}

internal fun canTryMedia3(stream: StreamResult): Boolean {
    if (!stream.isUnencrypted()) return false
    val url = stream.url
    return stream.appLocalMedia || isTorrentAddress(url) || url.startsWith('/') ||
        url.startsWith("file:", ignoreCase = true) || url.startsWith("content:", ignoreCase = true) ||
        url.toHttpUrlOrNull() != null
}

internal fun StreamResult.hasDeclaredPlayableFormat(): Boolean {
    val address = publicExtensionPage(url) ?: return false
    return adaptiveMimeType() != null ||
        address.encodedPath.substringAfterLast('.').lowercase() in setOf("mp4", "m4v", "mkv", "webm", "ts")
}
