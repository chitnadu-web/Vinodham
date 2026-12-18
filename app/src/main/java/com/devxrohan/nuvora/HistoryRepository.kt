package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal data class HistoryItem(
    val item: MediaItem,
    val position: Long,
    val duration: Long,
    val lastStreamUrl: String? = null,
    val lastEpisodeUrl: String? = null,
    val resumeEpisodeToken: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val episodePosterUrl: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val stream: StreamResult? = null,
    val detailParentUrl: String? = null,
    val episodePosterHeaders: Map<String, String> = emptyMap(),
) {
    val progress get() = if (duration > 0) position.toDouble() / duration else 0.0

    fun json() = item.json().put("position", position).put("duration", duration)
        .put("lastStreamUrl", lastStreamUrl.takeIf { stream?.isUnencrypted() != false }).put("lastEpisodeUrl", lastEpisodeUrl)
        .put("resumeEpisodeToken", resumeEpisodeToken)
        .put("season", season).put("episode", episode).put("episodeTitle", episodeTitle)
        .put("episodePosterUrl", episodePosterUrl).put("timestamp", timestamp).put("detailParentUrl", detailParentUrl)
        .put("episodePosterHeaders", JSONObject(episodePosterHeaders))
        .put("stream", stream?.takeIf(StreamResult::isUnencrypted)?.json()).put("appLocalMedia", stream?.appLocalMedia == true)

    companion object {
        fun from(json: JSONObject) = HistoryItem(
            item = MediaItem.from(json),
            position = json.optLong("position"),
            duration = json.optLong("duration"),
            lastStreamUrl = json.text("lastStreamUrl"),
            lastEpisodeUrl = json.text("lastEpisodeUrl"),
            resumeEpisodeToken = json.text("resumeEpisodeToken"),
            season = json.number("season"),
            episode = json.number("episode"),
            episodeTitle = json.text("episodeTitle"),
            episodePosterUrl = json.text("episodePosterUrl"),
            episodePosterHeaders = json.stringMap("episodePosterHeaders"),
            detailParentUrl = json.text("detailParentUrl"),
            timestamp = json.optLong("timestamp"),
            stream = json.optJSONObject("stream")?.let(StreamResult::from)?.takeIf { it.url.isNotBlank() }
                ?.copy(appLocalMedia = json.optBoolean("appLocalMedia")),
        )
    }
}

internal class HistoryRepository(context: Context) {
    private val history = context.getSharedPreferences("history", Context.MODE_PRIVATE)
    private val episodes = context.getSharedPreferences("episode_progress", Context.MODE_PRIVATE)
    private val watchOverrides = context.getSharedPreferences("episode_watch_overrides_v1", Context.MODE_PRIVATE)
    private val watchUpdates = MutableStateFlow(0L)
    val episodeWatchUpdates = watchUpdates.asStateFlow()
    private val entries = MutableStateFlow(read())
    val items = entries.asStateFlow()

    @Synchronized
    fun saveProgress(entry: HistoryItem, episodeProgressParentUrl: String? = null) {
        val alias = if (episodeProgressParentUrl != null && entry.season != null && entry.episode != null) {
            "$episodeProgressParentUrl:S${entry.season}E${entry.episode}"
        } else null
        require(entry.item.url.isNotBlank())
        val key = entry.item.parentPlaybackUrl
        val previous = entries.value.firstOrNull { it.item.parentPlaybackUrl == key }
        if (previous != null && previous.position == entry.position && previous.duration == entry.duration &&
            previous.lastEpisodeUrl == entry.lastEpisodeUrl && previous.stream == entry.stream &&
            (alias == null || episodes.contains(alias))) return
        val saved = entry.copy(detailParentUrl = episodeProgressParentUrl ?: previous?.detailParentUrl)
        val encoded = saved.json().toString()
        history.edit().putString(key, encoded).apply()
        val episodeUrl = entry.lastEpisodeUrl?.takeIf(String::isNotBlank)
        if (episodeUrl != null || alias != null) {
            episodes.edit().apply {
                episodeUrl?.let { putString(it, encoded) }
                if (alias != null && alias != episodeUrl) putString(alias, encoded)
            }.apply()
        }
        entries.value = listOf(saved) + entries.value.filterNot { it.item.parentPlaybackUrl == key }
    }

    @Synchronized
    fun advanceToNextEpisode(item: MediaItem, next: MediaEpisode) {
        val target = episodeMediaItem(item, next).copy(
            episodes = emptyList(), streams = emptyList(), recommendations = emptyList(),
        )
        val previous = progressFor(target)
        val entry = HistoryItem(
            item = target,
            position = previous?.position ?: 0L,
            duration = previous?.duration ?: 0L,
            lastEpisodeUrl = target.url,
            resumeEpisodeToken = next.url,
            season = next.season,
            episode = next.episode,
            episodeTitle = next.name,
            episodePosterUrl = next.posterUrl,
            episodePosterHeaders = next.headers,
            detailParentUrl = entries.value.firstOrNull { it.item.parentPlaybackUrl == target.parentPlaybackUrl }?.detailParentUrl,
        )
        // Point the shelf at the next episode without replacing its own saved progress.
        history.edit().putString(target.parentPlaybackUrl, entry.json().toString()).apply()
        entries.value = listOf(entry) + entries.value.filterNot { it.item.parentPlaybackUrl == target.parentPlaybackUrl }
    }

    fun resumeFor(item: MediaItem): Long? = progressFor(item)?.position?.coerceAtLeast(0)

    fun detailEpisodeHistory(parentUrls: List<String>, season: Int, episode: Int): HistoryItem? =
        parentUrls.mapNotNull { parent -> decode(episodes.getString("$parent:S${season}E${episode}", null)) }
            .maxByOrNull(HistoryItem::timestamp)

    fun progressFor(item: MediaItem): HistoryItem? {
        val episode = if (item.playbackEpisode != null) decode(episodes.getString(item.url, null)) else null
        val recent = entries.value.firstOrNull { it.item.url == item.url }
        val legacy = if (recent == null) decode(history.getString(item.url, null)) else null
        return episode ?: recent ?: legacy ?: unnumberedProviderProgress(item)
    }

    private fun unnumberedProviderProgress(item: MediaItem): HistoryItem? {
        if (item.source != "cloudstream" || (item.playbackEpisode ?: 0) <= 0 || item.episodes.isEmpty()) return null
        val parent = item.parentPlaybackUrl
        val oldProgress = decode(episodes.getString("$parent:S${item.playbackSeason}E0", null))
        val latest = entries.value.firstOrNull { it.item.parentPlaybackUrl == parent }
        return listOfNotNull(oldProgress, latest).filter { entry ->
            if (entry.episode != 0 || entry.resumeEpisodeToken.isNullOrBlank()) false
            else entry.resumeEpisode(item.episodes)?.let {
                it.episode == item.playbackEpisode && it.season == item.playbackSeason
            } == true
        }.maxByOrNull(HistoryItem::timestamp)
    }

    fun episodeWatchState(item: MediaItem, episode: MediaEpisode? = null): EpisodeWatchState {
        val key = watchKey(item, episode)
        val progress = progressFor(item)?.progress?.coerceIn(0.0, 1.0) ?: 0.0
        val watched = if (watchOverrides.contains(key)) watchOverrides.getBoolean(key, false)
            else progress >= EPISODE_WATCHED_FRACTION
        return EpisodeWatchState(watched, progress.toFloat())
    }

    @Synchronized
    fun setEpisodeWatched(item: MediaItem, episode: MediaEpisode?, watched: Boolean) {
        val key = watchKey(item, episode)
        if (watchOverrides.contains(key) && watchOverrides.getBoolean(key, false) == watched) return
        watchOverrides.edit().putBoolean(key, watched).apply()
        watchUpdates.value++
    }

    private fun watchKey(item: MediaItem, episode: MediaEpisode?) = episodeWatchKey(
        item.parentPlaybackUrl, episode?.season ?: item.playbackSeason, episode?.episode ?: item.playbackEpisode,
        item.url, episode?.dubStatus ?: DubStatus.none,
    )

    @Synchronized
    fun remove(url: String) {
        val group = entries.value.firstOrNull { it.item.url == url }?.item?.parentPlaybackUrl ?: url
        val latest = history.edit()
        val progress = episodes.edit()
        history.all.forEach { (key, raw) ->
            if (key == group || decode(raw)?.item?.parentPlaybackUrl == group) latest.remove(key)
        }
        episodes.all.forEach { (key, raw) ->
            if (decode(raw)?.item?.parentPlaybackUrl == group) progress.remove(key)
        }
        latest.apply()
        progress.apply()
        entries.value = entries.value.filterNot { it.item.parentPlaybackUrl == group }
    }

    @Synchronized
    fun clearProgress() {
        history.edit().clear().apply()
        episodes.edit().clear().apply()
        watchUpdates.value++
        entries.value = emptyList()
    }

    @Synchronized
    fun clear() {
        watchOverrides.edit().clear().apply()
        clearProgress()
    }

    private fun decode(raw: Any?): HistoryItem? = (raw as? String)
        ?.let { runCatching { HistoryItem.from(JSONObject(it)) }.getOrNull() }

    private fun read(): List<HistoryItem> = history.all.values.mapNotNull(::decode)
        .sortedByDescending(HistoryItem::timestamp).distinctBy { it.item.parentPlaybackUrl }
}
