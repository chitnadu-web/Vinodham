package com.devxrohan.nuvora

import java.util.Locale

internal fun formatMediaRating(value: Double?): String? =
    value?.takeIf { it.isFinite() && it > 0 && it <= 10 }?.let { String.format(Locale.getDefault(), "%.1f", it) }

internal fun mediaKindLabel(kind: MediaKind): String? = when (kind) {
    MediaKind.movie -> "Movie"
    MediaKind.series -> "Series"
    MediaKind.anime -> "Anime"
    MediaKind.livestream -> "Live TV"
    MediaKind.other -> null
}

private fun mediaStatus(status: String?): String? = when (status?.trim()?.lowercase()) {
    "returning series", "ongoing", "airing", "currently airing", "in production" -> "Ongoing"
    "ended", "completed", "finished", "released" -> null
    "canceled", "cancelled" -> "Cancelled"
    "planned", "upcoming", "not yet released" -> "Upcoming"
    else -> null
}

internal fun mediaPresentationLabels(item: MediaItem, imdb: Double? = item.imdbRating, tags: Int = 2): List<String> =
    (listOfNotNull(mediaKindLabel(item.kind), item.year?.toString(),
        formatMediaRating(imdb)?.let { "IMDb $it" } ?: formatMediaRating(item.score)?.let { "★ $it" },
        item.duration?.takeIf { it > 0 }?.let { "$it min" },
        mediaStatus(item.status).takeIf { item.kind != MediaKind.movie },
    ) + item.tags.map(String::trim).filter(String::isNotBlank).distinct().take(tags)).distinct()

internal fun TmdbDetails.presentationItem(): MediaItem = title.toMediaItem().copy(
    score = rating, duration = duration, status = status, tags = genres, contentRating = certification,
)
