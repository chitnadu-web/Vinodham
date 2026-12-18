package com.devxrohan.nuvora

import org.json.JSONObject
import java.time.Instant

internal data class TraktProgress(
    val tmdbId: Int?, val imdbId: String?, val title: String, val movie: Boolean,
    val fraction: Double, val pausedAt: Long, val season: Int?, val episode: Int?,
) {
    val key get() = "${movie}:${tmdbId ?: imdbId}:$season:$episode"
}

internal fun readTraktProgress(row: JSONObject): TraktProgress? {
    val movie = when (row.optString("type")) {
        "movie" -> true
        "episode" -> false
        else -> return null
    }
    val media = row.optJSONObject(if (movie) "movie" else "show") ?: return null
    val title = media.progressText("title") ?: return null
    val ids = media.optJSONObject("ids") ?: return null
    val tmdb = ids.progressNumber("tmdb")?.takeIf { it > 0 }
    val imdb = ids.progressText("imdb")?.takeIf { it.matches(Regex("tt[0-9]+")) }
    if (tmdb == null && imdb == null) return null
    val fraction = row.optDouble("progress").takeIf { it.isFinite() && it > 0 && it < 100 }?.div(100) ?: return null
    val pausedAt = row.progressText("paused_at")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
    val part = row.optJSONObject("episode")
    val season = part?.progressNumber("season")?.takeIf { it >= 0 }
    val episode = part?.progressNumber("number")?.takeIf { it > 0 }
    if (!movie && (season == null || episode == null)) return null
    return TraktProgress(tmdb, imdb, title, movie, fraction, pausedAt, season, episode)
}

private fun JSONObject.progressText(name: String): String? =
    optString(name).takeIf { !isNull(name) && it.isNotBlank() }
private fun JSONObject.progressNumber(name: String): Int? = progressText(name)?.toIntOrNull()
