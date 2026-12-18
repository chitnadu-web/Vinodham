package com.devxrohan.nuvora

import org.json.JSONObject

internal data class SyncProgressItem(
    val tmdbId: Int?,
    val imdbId: String?,
    val title: String,
    val kind: MediaKind,
    val fraction: Double,
    val pausedAt: Long,
    val season: Int? = null,
    val episode: Int? = null,
) {
    val key get() = "$kind:${tmdbId ?: imdbId}:$season:$episode"

    fun matchesTitle(item: MediaItem): Boolean =
        (item.kind == kind || kind == MediaKind.series && item.kind == MediaKind.anime) &&
            sameTrackerIdentity(tmdbId, imdbId, item.tmdbId, item.imdbId)

    fun matchesEpisode(item: MediaItem): Boolean =
        matchesTitle(item) && (kind == MediaKind.movie || (season == item.playbackSeason && episode == item.playbackEpisode))

    fun selection(): TmdbEpisodeSelection? {
        val s = season ?: return null
        val e = episode ?: return null
        return TmdbEpisodeSelection(TmdbSeason(s, "Season $s"), TmdbEpisode(e, "Episode $e", null, null, null, null))
    }
}

internal fun parseTraktProgress(row: JSONObject): SyncProgressItem? =
    readTraktProgress(row)?.let {
        SyncProgressItem(it.tmdbId, it.imdbId, it.title, if (it.movie) MediaKind.movie else MediaKind.series,
            it.fraction, it.pausedAt, it.season, it.episode)
    }

internal fun List<SyncProgressItem>.visibleSyncedProgress(history: List<HistoryItem>): List<SyncProgressItem> =
    sortedByDescending(SyncProgressItem::pausedAt).distinctBy(SyncProgressItem::key)
        .filterNot { remote -> history.any { it.timestamp >= remote.pausedAt && remote.matchesTitle(it.item) } }
        .take(24)
