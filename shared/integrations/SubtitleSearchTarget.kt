package com.devxrohan.nuvora

internal data class SubtitleSearchTarget(
    val title: String,
    val imdbId: String?,
    val tmdbId: Int?,
    val season: Int?,
    val episode: Int?,
    val stremioType: String? = null,
    val stremioVideoId: String? = null,
    val stremioHints: Map<String, String> = emptyMap(),
    val includeOtherStremioAddons: Boolean = true,
) {
    val hasId get() = imdbId != null || tmdbId != null || stremioVideoId != null

    fun withQuery(query: String): SubtitleSearchTarget {
        val text = query.trim()
        return if (text == title) this else copy(title = text, imdbId = null, tmdbId = null, stremioVideoId = null, stremioHints = emptyMap())
    }

    companion object
}
