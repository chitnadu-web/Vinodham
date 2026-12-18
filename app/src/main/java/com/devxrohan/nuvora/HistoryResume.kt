package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal fun List<HistoryItem>.resumeEntry(parentUrls: List<String>): HistoryItem? =
    firstOrNull { entry ->
        (entry.item.parentPlaybackUrl in parentUrls || entry.detailParentUrl?.let(parentUrls::contains) == true) &&
            entry.item.kind != MediaKind.livestream &&
            (entry.position > 0 && entry.progress < EPISODE_WATCHED_FRACTION ||
                entry.position == 0L && entry.episode != null && entry.resumeEpisodeToken != null)
    }

internal fun HistoryItem.catalogEpisodeSelection(): TmdbEpisodeSelection? {
    val number = episode ?: item.playbackEpisode ?: return null
    val seasonNumber = season ?: item.playbackSeason ?: return null
    val name = episodeTitle ?: "Episode $number"
    return TmdbEpisodeSelection(
        TmdbSeason(seasonNumber, "Season $seasonNumber"),
        TmdbEpisode(number, name, null, episodePosterUrl, null, null),
    )
}

internal fun HistoryItem.savedStream(): StreamResult? {
    val saved = stream ?: lastStreamUrl?.takeIf(String::isNotBlank)?.let { StreamResult(it, "Last played") }
        ?: return null
    return if (saved.url.startsWith("file:", ignoreCase = true) ||
        saved.url.startsWith("content:", ignoreCase = true)
    ) saved.copy(appLocalMedia = true) else saved
}

internal fun HistoryItem.parentItem(): MediaItem {
    val media = item
    val suffix = episodeTitle?.let { " · $it" }
    val display = when {
        media.url == media.parentPlaybackUrl -> media.title
        suffix != null && media.title.endsWith(suffix) -> media.title.removeSuffix(suffix)
        else -> media.title.substringBeforeLast(" · ")
    }
    return media.copy(url = media.parentPlaybackUrl, title = display,
        playbackEpisode = null, playbackSeason = null, playbackParentUrl = null)
}

internal fun HistoryItem.resumeEpisode(episodes: List<MediaEpisode>): MediaEpisode? {
    val targetSeason = season ?: item.playbackSeason
    val targetNumber = episode ?: item.playbackEpisode
    val token = resumeEpisodeToken
    if (token != null) {
        if (item.source == "cloudstream" && targetNumber != null && targetNumber <= 0) {
            val matching = episodes.filter { it.url == token && (targetSeason == null || it.season == targetSeason) }
            return matching.singleOrNull() ?: matching.singleOrNull { it.name == episodeTitle }
        }
        episodes.firstOrNull { it.url == token &&
            (targetSeason == null || it.season == targetSeason) &&
            (targetNumber == null || it.episode == targetNumber)
        }?.let { return it }
    }
    if (targetSeason == null || targetNumber == null || targetNumber <= 0) return null
    return episodes.filter { it.season == targetSeason && it.episode == targetNumber }.singleOrNull()
}

internal fun StreamResult.isUnencrypted() = drmKey == null && drmKid == null && licenseUrl == null && drmScheme == null

internal fun quickHistoryPlayback(
    entry: HistoryItem,
    providers: ProviderRepository,
    catalog: ProviderCatalog,
    addons: AddonRepository,
    nuvio: NuvioRepository,
    runtime: NuvioRuntime,
    artwork: TmdbService,
    nuvioKey: String,
): PlaybackLaunch? {
    val saved = entry.savedStream()?.takeIf { !it.appLocalMedia && it.canPlayInApp() } ?: return null
    val parent = entry.parentItem()
    val token = entry.resumeEpisodeToken
    val isEpisode = token != null && (entry.episode != null || entry.item.playbackEpisode != null)
    val episode = if (isEpisode) MediaEpisode.from(org.json.JSONObject().put("url", token)
        .put("name", entry.episodeTitle).put("season", entry.season ?: entry.item.playbackSeason)
        .put("episode", entry.episode ?: entry.item.playbackEpisode).put("posterUrl", entry.episodePosterUrl)
        .put("headers", org.json.JSONObject(entry.episodePosterHeaders))) else null
    suspend fun title(): ProviderTitle? {
        providers.restore()
        val registered = providers.registeredProviders()
        val provider = registered.firstOrNull { it.key == parent.syncData["providerKey"] }
            ?: registered.firstOrNull { it.name == parent.provider } ?: return null
        return ProviderTitle(provider, parent.title, parent.url, parent.posterUrl.ifBlank { null }, parent.kind, parent.year)
    }
    val sourceFamily = parent.syncData["nuvoraDiscovery"] ?: parent.source
    fun addonMedia(): AddonMedia? {
        addons.bookmarkedMedia(parent)?.let { return it }
        val owner = addons.installed.value.firstOrNull { it.enabled && it.streamOrigin == saved.addonOrigin } ?: return null
        val id = parent.imdbId ?: parent.tmdbId?.let { "tmdb:$it" }
            ?: parent.syncData["anilist"]?.let { "anilist:$it" } ?: return null
        return AddonMedia(owner, if (parent.kind == MediaKind.movie) "movie" else "series", id, parent)
    }
    val sources: (suspend (MediaEpisode?, Boolean) -> List<StreamResult>)? = when (sourceFamily) {
        "cloudstream" -> ({ selected, refresh ->
            val providerTitle = title()
            val data = selected?.url ?: token ?: providerTitle?.let { catalog.details(it).movieData }
            if (providerTitle != null && data != null) catalog.sources(providerTitle, data, refresh)
            else emptyList()
        })
        "stremio" -> ({ selected, refresh ->
            val media = addonMedia()
            if (media == null) emptyList()
            else {
                val season = selected?.season ?: entry.season
                val number = selected?.episode ?: entry.episode
                val data = if (parent.source == "stremio") selected?.url ?: token ?: media.id
                    else if (season == null || number == null) media.id else "${media.id}:$season:$number"
                if (saved.addonOrigin != null) addons.originSources(media, data, season, number, saved, refresh)
                else addons.ownSources(media, data, season, number)
            }
        })
        "nuvio" -> ({ selected, _ ->
            val original = parent.toTmdbTitle()
            val mapped = original?.let { artwork.resolveNuvioTitle(it, nuvioKey) }
            if (mapped == null) emptyList() else {
                val matches = nuvio.repositories.value.sourceScrapers(mapped.kind)
                    .filter { (_, scraper) -> scraper.name == saved.providerName }
                scanNuvioSources(matches) { (repo, scraper) ->
                    runtime.sources(nuvio.code(repo, scraper), scraper, mapped,
                        selected?.season ?: entry.season, selected?.episode ?: entry.episode, nuvio.options(repo, scraper), nuvioKey)
                }
            }
        })
        else -> null
    }
    val hydrate: (suspend () -> List<MediaEpisode>)? = when {
        !isEpisode -> null
        parent.source == "cloudstream" -> ({ title()?.let { catalog.details(it).item.episodes }.orEmpty() })
        parent.source == "stremio" -> ({ addons.bookmarkedMedia(parent)?.let { addons.describe(it).second.map(AddonEpisode::toMediaEpisode) }.orEmpty() })
        else -> null
    }
    return PlaybackLaunch(entry.item, saved, initialEpisode = episode, episodeListComplete = hydrate == null,
        startPositionMs = entry.position, explicitResume = true, skipFindingScreen = true,
        hydrateEpisodes = hydrate, retrySavedSourceOnFailure = sources != null,
        additionalSources = sources?.takeUnless { saved.appLocalMedia }?.let { load ->
            { load(episode, false).filter(StreamResult::canPlayInApp) }
        },
        autoLoadAdditionalSources = sources != null && !saved.appLocalMedia,
        refreshSources = sources?.let { load -> { selected, _ -> load(selected, true) } },
        resolveEpisodeSources = sources?.let { load -> { selected -> load(selected, false).filter(StreamResult::canPlayInApp) } })
}

internal suspend fun resolveHistoryPlayback(
    entry: HistoryItem,
    providers: ProviderRepository,
    providerCatalog: ProviderCatalog,
    addons: AddonRepository,
    downloads: DownloadRepository,
    preference: QualityPreference,
    filter: QualityFilterMode,
): PlaybackLaunch? {
    val saved = entry.savedStream()?.takeUnless { it.appLocalMedia }
    val local = attemptResume { downloads.entries().findForItem(entry.item.url)?.offlineStream() }
    if (local != null) return PlaybackLaunch(entry.item, local, startPositionMs = entry.position,
        explicitResume = true, skipFindingScreen = true)
    val parent = entry.parentItem()
    val isEpisode = entry.episode != null || entry.item.playbackEpisode != null || entry.resumeEpisodeToken != null
    val refreshed = withTimeoutOrNull(15_000) {
        attemptResume {
            when (parent.source) {
                "cloudstream" -> {
                    providers.restore()
                    val available = providers.registeredProviders()
                    val provider = available.firstOrNull { it.key == parent.syncData["providerKey"] }
                        ?: available.firstOrNull { it.name == parent.provider } ?: return@attemptResume null
                    val title = ProviderTitle(provider, parent.title, parent.url, parent.posterUrl.ifBlank { null }, parent.kind, parent.year)
                    val details = providerCatalog.details(title)
                    prepareResume(entry, details.item, isEpisode, saved, preference, filter, details.movieData,
                        refresh = { token, _, _ -> providerCatalog.sources(title, token, refresh = true) },
                    ) { token, _, _ ->
                        providerCatalog.sources(title, token)
                    }
                }
                "stremio" -> {
                    val preview = addons.bookmarkedMedia(parent) ?: return@attemptResume null
                    val (media, episodes) = addons.describe(preview)
                    val item = media.item.copy(episodes = episodes.map(AddonEpisode::toMediaEpisode))
                    prepareResume(entry, item, isEpisode, saved, preference, filter, media.id,
                        refresh = { token, ep, expired -> addons.refreshSources(media, token, ep?.season, ep?.episode, expired) },
                    ) { token, season, episode ->
                        addons.ownSources(media, token, season, episode)
                            .ifEmpty { addons.allSources(media, token, season, episode) }
                    }
                }
                else -> null
            }
        }
    }
    return (refreshed ?: saved?.takeIf(StreamResult::canPlayInApp)?.let { PlaybackLaunch(entry.item, it) })
        ?.copy(startPositionMs = entry.position, explicitResume = true)
}

private suspend fun prepareResume(
    entry: HistoryItem, parent: MediaItem, isEpisode: Boolean, saved: StreamResult?,
    preference: QualityPreference, filter: QualityFilterMode, movieToken: String?,
    refresh: suspend (String, MediaEpisode?, StreamResult) -> List<StreamResult>,
    sources: suspend (String, Int?, Int?) -> List<StreamResult>,
): PlaybackLaunch? {
    val activeEpisode = if (isEpisode) entry.resumeEpisode(parent.episodes) ?: return null else null
    val token = activeEpisode?.url ?: movieToken ?: return null
    val available = sources(token, activeEpisode?.season, activeEpisode?.episode).filter(StreamResult::canPlayInApp)
    val playable = orderSources(available, preference, filter)
    val remembered = playable.indexOfFirst { it.url == saved?.url }
    val index = if (remembered >= 0) remembered else chooseStartupSource(playable)
    val stream = playable.getOrNull(index) ?: return null
    val latest = activeEpisode?.let { episodeMediaItem(parent, it) } ?: parent
    val item = latest.copy(url = entry.item.url, playbackParentUrl = entry.item.playbackParentUrl ?: latest.playbackParentUrl)
    return PlaybackLaunch(item, stream, playable, activeEpisode, refreshSources = { current, expired ->
        (current?.url ?: movieToken)?.let { refresh(it, current, expired) }.orEmpty()
    }) { next ->
        sources(next.url, next.season, next.episode).filter(StreamResult::canPlayInApp)
    }
}

private suspend fun <T> attemptResume(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
