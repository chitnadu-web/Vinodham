package com.devxrohan.nuvora

internal data class PlaybackLaunch(
    val item: MediaItem,
    val stream: StreamResult,
    val candidates: List<StreamResult> = listOf(stream),
    val initialEpisode: MediaEpisode? = null,
    val episodeListComplete: Boolean = true,
    val resumeFraction: Double? = null,
    val startPositionMs: Long? = null,
    val startPaused: Boolean = false,
    val skipFindingScreen: Boolean = false,
    val selectedSourceOnly: Boolean = false,
    val startTorrentFile: Int? = null,
    val startPlaybackSpeed: Float = 1f,
    val startAudioDelayUs: Long = 0L,
    val startVolume: Int = 100,
    val additionalSources: (suspend () -> List<StreamResult>)? = null,
    val streamAdditionalSources: (suspend ((List<StreamResult>) -> Unit) -> Unit)? = null,
    val autoLoadAdditionalSources: Boolean = false,
    val episodeProgressParentUrl: String? = null,
    val explicitResume: Boolean = false,
    val resumeOnPlay: Boolean = false,
    val hydrateEpisodes: (suspend () -> List<MediaEpisode>)? = null,
    val retrySavedSourceOnFailure: Boolean = false,
    val refreshSources: (suspend (MediaEpisode?, StreamResult) -> List<StreamResult>)? = null,
    val resolveEpisodeSources: (suspend (MediaEpisode) -> List<StreamResult>)? = null,
)

private val onDemandPath = Regex("/(vod|movies?|series)/")
private val liveUrlShape = Regex("""/live/|/iptv/|stream\.m3u8|chunklist|(type|output)=m3u8""")

internal fun isLiveSource(item: MediaItem, url: String): Boolean {
    val source = url.lowercase()
    val scheme = source.substringBefore(':')
    if (scheme in setOf("file", "content") || isTorrentAddress(url) || source.startsWith('/')) {
        return false
    }
    if (item.kind == MediaKind.livestream || scheme in setOf("rtmp", "rtsp", "mms", "udp", "rtp")) return true
    return !onDemandPath.containsMatchIn(source) && liveUrlShape.containsMatchIn(source)
}

internal fun effectiveEpisodes(item: MediaItem, current: MediaEpisode?): List<MediaEpisode> {
    val episodes = item.episodes
    if (episodes.isEmpty()) return emptyList()
    if (item.kind != MediaKind.series && item.kind != MediaKind.anime) return episodes
    val hasSubbed = episodes.any { it.dubStatus == DubStatus.subbed }
    val hasDubbed = episodes.any { it.dubStatus == DubStatus.dubbed }
    if (!hasSubbed || !hasDubbed) return episodes
    if (current == null || current.dubStatus == DubStatus.none) return episodes
    val filtered = episodes.filter { it.dubStatus == current.dubStatus }
    return filtered.ifEmpty { episodes }
}

internal fun currentEpisodeOf(item: MediaItem): MediaEpisode? {
    item.episodes.firstOrNull { it.url == item.url }?.let { return it }
    if (item.source == "stremio") {
        item.episodes.firstOrNull { "${item.parentPlaybackUrl}:${it.url}" == item.url }?.let { return it }
    }
    val season = item.playbackSeason
    val episode = item.playbackEpisode
    if (season != null && episode != null) {
        item.episodes.firstOrNull { it.season == season && it.episode == episode }?.let { return it }
    }
    return item.episodes.firstOrNull { "${item.parentPlaybackUrl}:S${it.season}E${it.episode}" == item.url }
}

internal fun nextEpisodeFor(item: MediaItem, current: MediaEpisode? = currentEpisodeOf(item)): MediaEpisode? {
    if (item.kind != MediaKind.series && item.kind != MediaKind.anime) return null
    val listed = effectiveEpisodes(item, current)
    val episodes = if (listed.all { it.episode > 0 }) {
        listed.sortedWith(compareBy(MediaEpisode::season, MediaEpisode::episode))
    } else listed
    if (episodes.isEmpty()) return null
    val idx = indexOfEpisode(episodes, current, item)
    if (idx < 0 || idx >= episodes.lastIndex) return null
    return episodes.subList(idx + 1, episodes.size).firstOrNull {
        it.url.isNotBlank() && it.url != episodes[idx].url
    }
}

internal fun previousEpisodeFor(item: MediaItem, current: MediaEpisode? = currentEpisodeOf(item)): MediaEpisode? {
    if (item.kind != MediaKind.series && item.kind != MediaKind.anime) return null
    val episodes = effectiveEpisodes(item, current)
    if (episodes.isEmpty()) return null
    val idx = indexOfEpisode(episodes, current, item)
    if (idx <= 0) return null
    return episodes[idx - 1]
}

private fun indexOfEpisode(episodes: List<MediaEpisode>, current: MediaEpisode?, item: MediaItem): Int {
    if (current != null) {
        val exact = episodes.indexOfFirst { it.url == current.url }
        if (exact >= 0) return exact
        if (current.season > 0 && current.episode > 0) {
            val numbered = episodes.indexOfFirst { it.season == current.season && it.episode == current.episode }
            if (numbered >= 0) return numbered
        }
    }
    val season = item.playbackSeason
    val episode = item.playbackEpisode
    if (season != null && episode != null) {
        val byNumbers = episodes.indexOfFirst { it.season == season && it.episode == episode }
        if (byNumbers >= 0) return byNumbers
    }
    return episodes.indexOfFirst { it.url == item.url }
}

internal fun episodeDisplayTag(season: Int?, episode: Int?): String? {
    if (episode == null || episode <= 0) return null
    return if (season != null && season > 0) "S${season} E${episode}" else "E$episode"
}

private val playerEpisodeSuffix = Regex("""\s+·\s+S(\d+)\s*E(\d+)$""")

internal fun playbackDisplayTitle(item: MediaItem): String = playerEpisodeSuffix.replace(item.title) { match ->
    if (item.kind == MediaKind.movie) ""
    else episodeDisplayTag(match.groupValues[1].toIntOrNull(), match.groupValues[2].toIntOrNull())
        ?.let { " · $it" }.orEmpty()
}

internal fun episodeMediaItem(parent: MediaItem, episode: MediaEpisode): MediaItem {
    val baseUrl = parent.parentPlaybackUrl
    val episodeSuffix = currentEpisodeOf(parent)?.name?.let { " · $it" }
    val baseTitle = when {
        parent.playbackParentUrl == null -> parent.title
        parent.source == "stremio" && episodeSuffix != null && parent.title.endsWith(episodeSuffix) ->
            parent.title.removeSuffix(episodeSuffix)
        else -> parent.title.substringBeforeLast(" · ")
    }
    val epUrl = when (parent.source) {
        "stremio" -> "$baseUrl:${episode.url}"
        else -> "$baseUrl:S${episode.season}E${episode.episode}"
    }
    return parent.copy(
        title = listOfNotNull(baseTitle,
            if (parent.source == "stremio") episode.name.takeIf { episode.episode > 0 && it.isNotBlank() }
            else episodeDisplayTag(episode.season, episode.episode)).joinToString(" · "),
        url = epUrl,
        playbackSeason = episode.season,
        playbackEpisode = episode.episode,
        playbackParentUrl = baseUrl,
    )
}
