package com.devxrohan.nuvora

internal suspend fun SkipServices.forEpisode(item: MediaItem, introDbEnabled: Boolean, animeSkipClient: String): List<SkipSegment> =
    forEpisode(SkipMedia(item.kind == MediaKind.movie, item.playbackSeason, item.playbackEpisode,
        item.imdbId, item.tmdbId, item.syncData, item.duration), introDbEnabled, animeSkipClient)
