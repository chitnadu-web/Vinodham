package com.devxrohan.nuvora

import org.json.JSONObject

internal data class TmdbTitle(
    val id: Int,
    val kind: String,
    val title: String,
    val poster: String?,
    val backdrop: String?,
    val year: String,
    val overview: String,
    val imdbId: String? = null,
    val anilist: Boolean = false,
    val mappedTmdbId: Int? = null,
    val malId: Int? = null,
    val searchContentType: String? = null,
    val rating: Double? = null,
) {
    val key get() = if (anilist) "anilist:$id" else "$kind:$id"
    val playbackTmdbId get() = if (anilist) mappedTmdbId else id
}

internal fun parseTmdbTitle(json: JSONObject, kind: String): TmdbTitle? {
    if (kind !in setOf("movie", "tv") || json.optBoolean("adult")) return null
    val id = json.optInt("id")
    val title = json.optString(if (kind == "movie") "title" else "name")
    if (id <= 0 || title.isBlank()) return null
    fun image(name: String) = json.optString(name).takeIf { it.startsWith("/") }
    return TmdbTitle(id, kind, title, image("poster_path"), image("backdrop_path"),
        json.optString(if (kind == "movie") "release_date" else "first_air_date").take(4),
        json.optString("overview"), searchContentType = json.optJSONArray("genre_ids")?.let { ids ->
            if ((0 until ids.length()).any { ids.optInt(it) == 99 }) "documentary" else null
        }, rating = json.optDouble("vote_average").takeIf { it > 0.0 })
}
