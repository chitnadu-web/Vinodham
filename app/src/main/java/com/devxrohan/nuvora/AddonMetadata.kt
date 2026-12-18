package com.devxrohan.nuvora

import org.json.JSONObject

private val imdbPattern = Regex("""tt\d+""", RegexOption.IGNORE_CASE)
private val yearPattern = Regex("""\b(?:18|19|20)\d{2}\b""")

internal fun addonMetadata(base: MediaItem, row: JSONObject, id: String): MediaItem {
    val imdbId = sequenceOf(row.text("imdb_id"), row.text("imdbId"), row.text("imdb"), base.imdbId,
        id.takeIf { it.startsWith("tt", ignoreCase = true) })
        .mapNotNull { text -> text?.let { imdbPattern.find(it)?.value?.lowercase() } }.firstOrNull()
    val tmdbId = sequenceOf(row.number("moviedb_id"), row.number("tmdbId"), row.number("tmdb_id"), base.tmdbId)
        .filterNotNull().firstOrNull { it > 0 }
    val year = row.number("year")?.takeIf { it in 1801..2099 }
        ?: sequenceOf("releaseInfo", "released", "releaseDate")
            .mapNotNull { key -> row.text(key)?.let { yearPattern.find(it)?.value?.toInt() } }
            .firstOrNull() ?: base.year
    val tags = (row.addonStrings("genres") + row.addonStrings("genre")).distinct()
    val score = row.text("imdbRating")?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..10.0 }
    return base.copy(
        title = row.text("name") ?: base.title,
        posterUrl = row.text("poster") ?: base.posterUrl,
        bannerUrl = row.text("background") ?: base.bannerUrl,
        logoUrl = row.text("logo") ?: base.logoUrl,
        description = row.text("description") ?: base.description,
        year = year, score = score ?: base.score, tags = tags.ifEmpty { base.tags },
        imdbRating = score ?: base.imdbRating,
        duration = (row.number("runtime") ?: row.text("runtime")?.let { text ->
            val hours = Regex("""(?i)(\d+)\s*(?:hours?|hrs?|h)\b""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val minutes = Regex("""(?i)(\d+)\s*(?:minutes?|mins?|m)\b""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            (hours * 60 + minutes).takeIf { it > 0 }
        } ?: row.number("duration"))?.takeIf { it > 0 } ?: base.duration,
        status = row.text("status") ?: row.text("releaseInfo")?.takeIf {
            Regex("""^\d{4}\s*[-–—]\s*$""").matches(it)
        }?.let { "Ongoing" } ?: base.status,
        imdbId = imdbId, tmdbId = tmdbId,
        contentRating = row.text("certification") ?: row.text("contentRating") ?: base.contentRating,
    )
}

private fun JSONObject.addonStrings(key: String): List<String> {
    val values = optJSONArray(key) ?: return emptyList()
    return (0 until values.length()).mapNotNull { (values.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
}

internal data class AddonEpisode(
    val id: String,
    val name: String,
    val season: Int?,
    val episode: Int?,
    val released: String?,
    val thumbnail: String?,
    val overview: String?,
) {
    fun toMediaEpisode() = MediaEpisode(
        name = name, url = id, season = season ?: 0, episode = episode ?: 0, description = overview,
        posterUrl = thumbnail, headers = emptyMap(), rating = null, runtime = null, airDate = released,
        airedAt = null, dubStatus = DubStatus.none, playbackPolicy = null, streams = emptyList(),
    )

    companion object {
        fun from(row: JSONObject): AddonEpisode? {
            val id = row.text("id") ?: return null
            val number = (row.number("episode") ?: row.number("number"))?.takeIf { it >= 0 }
            return AddonEpisode(
                id, row.text("title") ?: row.text("name") ?: number?.let { "Episode $it" } ?: id,
                row.number("season")?.takeIf { it >= 0 }, number,
                row.text("released") ?: row.text("firstAired"), row.text("thumbnail"),
                row.text("overview") ?: row.text("description"),
            )
        }
    }
}
