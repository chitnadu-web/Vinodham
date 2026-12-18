package com.devxrohan.nuvora

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

private const val PLAYLIST_LIMIT_BYTES = 4L * 1024 * 1024
private val playlistClient = AppNetwork.builder().callTimeout(8, TimeUnit.SECONDS).build()

internal data class AdaptiveManifestInfo(
    val heights: List<Int>,
    val durationMs: Long? = null,
    val segmentMs: Long? = null,
)

internal suspend fun readHlsPlaylistInfo(stream: StreamResult, live: Boolean): AdaptiveManifestInfo? =
    withContext(Dispatchers.Default) {
        val url = stream.url.toHttpUrlOrNull()?.takeIf { stream.adaptiveMimeType() == "application/x-mpegURL" } ?: return@withContext null
        val (openedUrl, opened) = fetchHlsPlaylist(url, stream.headers) ?: return@withContext null
        val heights = hlsQualityLadder(opened)
        val segment = if (live) hlsTargetDurationMs(opened) else null
        val variant = if (segment == null) firstVariant(openedUrl, opened, requireRendition = !live) else null
        val media = variant?.let { fetchHlsPlaylist(it, headersForVariant(url, it, stream.headers))?.second }
        AdaptiveManifestInfo(
            heights,
            durationMs = if (!live) hlsVodLengthMs(media ?: opened) else null,
            segmentMs = segment ?: if (live) media?.let(::hlsTargetDurationMs) else null,
        )
    }

private val hlsResolution = Regex("""(?:^|[:,])RESOLUTION=\d+x(\d+)""")

internal fun hlsQualityLadder(playlist: String): List<Int> = playlist.lineSequence()
    .map(String::trim)
    .filter { it.startsWith("#EXT-X-STREAM-INF:") }
    .mapNotNull { hlsResolution.find(it)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { height -> height > 0 } }
    .distinct()
    .sortedDescending()
    .toList()

internal fun hlsQualityLabel(height: Int): String = when {
    height >= 2160 -> "4K"
    height >= 1440 -> "2K"
    else -> "${height}p"
}

private fun headersForVariant(origin: HttpUrl, variant: HttpUrl, headers: Map<String, String>): Map<String, String> =
    if (origin.scheme == variant.scheme && origin.host == variant.host && origin.port == variant.port) headers
    else headers.filterKeys { it.equals("User-Agent", true) || it.equals("Referer", true) }

private suspend fun fetchHlsPlaylist(url: HttpUrl, headers: Map<String, String>): Pair<HttpUrl, String>? {
    return try {
        val request = Request.Builder().url(url).apply { headers.withDefaultMediaUserAgent().forEach { (name, value) -> header(name, value) } }.build()
        playlistClient.read(request) { response ->
            if (!response.isSuccessful) return@read null
            val body = response.body
            if (body.contentLength() > PLAYLIST_LIMIT_BYTES) return@read null
            val source = body.source()
            source.request(1024)
            val prefix = source.peek().readUtf8(minOf(source.buffer.size, 1024L))
            if (!prefix.trimStart().startsWith("#EXTM3U")) return@read null
            if (source.request(PLAYLIST_LIMIT_BYTES + 1)) return@read null
            response.request.url to source.readUtf8()
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun firstVariant(base: HttpUrl, text: String, requireRendition: Boolean): HttpUrl? {
    var hasRenditions = false
    var awaitingVariant = false
    var variant: HttpUrl? = null
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("#EXT-X-MEDIA:") && "URI=\"" in line -> hasRenditions = true
            line.startsWith("#EXT-X-STREAM-INF:") -> awaitingVariant = true
            awaitingVariant && line.isNotEmpty() && !line.startsWith('#') -> {
                if (variant == null) variant = base.resolve(line)
                awaitingVariant = false
            }
        }
    }
    return variant.takeIf { !requireRendition || hasRenditions }
}

internal fun hlsVodLengthMs(text: String): Long? {
    if (!text.trimStart().startsWith("#EXTM3U")) return null
    var ended = false
    var targetSeconds = 0.0
    var pendingSeconds: Double? = null
    var totalSeconds = 0.0
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("#EXTINF:") -> pendingSeconds =
                line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
            line.startsWith("#EXT-X-TARGETDURATION:") -> targetSeconds =
                line.substringAfter(':').trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
            line == "#EXT-X-ENDLIST" -> ended = true
            line.startsWith("#EXT-X-PLAYLIST-TYPE:") && line.substringAfter(':').trim() == "VOD" -> ended = true
            line.isNotEmpty() && !line.startsWith('#') -> {
                totalSeconds += pendingSeconds ?: targetSeconds
                pendingSeconds = null
            }
        }
    }
    return (totalSeconds * 1000).takeIf { ended && it.isFinite() && it >= 1 }?.roundToLong()
}

private data class ManifestLookup(val stream: StreamResult, val live: Boolean)
private data class ManifestRecord(val info: AdaptiveManifestInfo?, val until: Long)
private val playbackManifests = android.util.LruCache<ManifestLookup, ManifestRecord>(20)
private val manifestRequests = RequestCoalescer<ManifestLookup, AdaptiveManifestInfo?>()

internal suspend fun cachedPlaybackManifest(stream: StreamResult, live: Boolean): AdaptiveManifestInfo? {
    val key = ManifestLookup(stream, live)
    return manifestRequests.await(key) {
        val now = android.os.SystemClock.elapsedRealtime()
        val stored = playbackManifests.get(key)
        if (stored != null && now < stored.until) stored.info else {
            val info = if (stream.adaptiveMimeType() == "application/dash+xml") readDashManifest(stream)
                else readHlsPlaylistInfo(stream, live)
            val ttl = if (live || info == null) 20_000L else 300_000L
            playbackManifests.put(key, ManifestRecord(info, now + ttl))
            info
        }
    }
}
