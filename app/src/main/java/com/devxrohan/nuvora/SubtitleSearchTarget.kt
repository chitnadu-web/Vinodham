package com.devxrohan.nuvora

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun SubtitleSearchTarget.Companion.from(
    item: MediaItem, activeEpisode: MediaEpisode?, stream: StreamResult? = null,
): SubtitleSearchTarget {
    val imdbId = sequenceOf(item.imdbId, item.syncData["imdbId"], item.syncData["imdb_id"], item.syncData["imdb"])
        .mapNotNull(::subtitleImdbId).firstOrNull()
    val film = item.kind == MediaKind.movie && item.episodes.size <= 1
    val episodeSuffix = activeEpisode?.name?.let { " · $it" }
    val baseTitle = when {
        item.playbackParentUrl == null -> item.title
        episodeSuffix != null && item.title.endsWith(episodeSuffix) -> item.title.removeSuffix(episodeSuffix)
        else -> item.title.substringBeforeLast(" · ")
    }
    val addonId = item.addonType?.let { type -> item.parentPlaybackUrl.substringAfter(":$type:", "") }
    val episodeId = activeEpisode?.url ?: item.playbackParentUrl?.let { parent ->
        item.url.takeIf { it.startsWith("$parent:") }?.removePrefix("$parent:")
    }
    val filename = stream?.url?.toHttpUrlOrNull()
        ?.pathSegments?.lastOrNull()?.takeIf {
            it.length in 8..250 && it.substringAfterLast('.').lowercase() in setOf("mkv", "mp4", "webm", "avi", "m4v") &&
                it.none { char -> char.isISOControl() || char in "/\\:?" }
        }
    val hints = stream?.stremioSubtitleHints.orEmpty()
    return SubtitleSearchTarget(
        title = baseTitle.trim(), imdbId = imdbId, tmdbId = item.tmdbId?.takeIf { it > 0 },
        season = if (film) null else (activeEpisode?.season ?: item.playbackSeason)?.takeIf { it >= 0 },
        episode = if (film) null else (activeEpisode?.episode ?: item.playbackEpisode)?.takeIf { it > 0 },
        stremioType = if (film) "movie" else "series",
        stremioVideoId = if (item.source == "stremio") {
            (if (film) addonId else episodeId).takeUnless { it.isNullOrBlank() }
        } else null,
        stremioHints = if (filename == null || "filename" in hints) hints else hints + ("filename" to filename),
        includeOtherStremioAddons = item.source == "stremio",
    )
}

private val subtitleReleaseWords = Regex("""[\p{L}\p{N}]+""")
private val genericSubtitleReleaseWords = setOf("mkv", "mp4", "srt", "web", "720p", "1080p", "2160p", "x264", "x265", "hevc")

internal fun subtitleReleaseTokens(name: String): Set<String> =
    subtitleReleaseWords.findAll(name.lowercase(java.util.Locale.ROOT)).map { it.value }
        .filter { it.length > 2 && it !in genericSubtitleReleaseWords }.toSet()

private val subtitleImdbPattern = Regex("""(?:tt)?([0-9]+)""", RegexOption.IGNORE_CASE)

private fun subtitleImdbId(raw: String?): String? =
    raw?.trim()?.let { subtitleImdbPattern.matchEntire(it) }?.groupValues?.get(1)?.let { "tt$it" }
