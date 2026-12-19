package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal fun MediaItem.firstPlayableEpisode(): MediaEpisode? =
    episodes.filter { it.url.isNotBlank() }.minWithOrNull(compareBy<MediaEpisode> { it.season <= 0 }
        .thenBy { it.season }.thenBy { it.episode })

internal suspend fun resolveDirectPlayback(
    item: MediaItem, token: String?, episode: MediaEpisode?, downloads: DownloadRepository,
    preference: QualityPreference, filter: QualityFilterMode,
    downloadOnly: Boolean = false,
    chooseSource: Boolean = false,
    refreshSources: (suspend (String, MediaEpisode?, StreamResult) -> List<StreamResult>)? = null,
    allowOffline: Boolean = true,
    getSources: suspend (String, MediaEpisode?) -> List<StreamResult>,
): PlaybackLaunch? {
    val target = episode?.let { episodeMediaItem(item, it) } ?: item
    val saved = if (downloadOnly || !allowOffline) null else downloads.entries().findForItem(target.url)?.offlineStream()
    val candidates = if (saved != null) listOf(saved) else {
        val playbackToken = episode?.url ?: token ?: return null
        val available = getSources(playbackToken, episode)
            .filter { if (downloadOnly) it.isDownloadCandidate() else it.canPlayInApp() }
        val ranked = orderSources(available, preference, filter)
        if (chooseSource) (ranked + available).distinctBy(StreamResult::sourceChoiceKey) else ranked
    }
    val source = saved ?: candidates.firstOrNull()?.takeIf { downloadOnly || chooseSource || it.hasDeclaredPlayableFormat() || it.playbackLicense() != null }
        ?: firstPlayableLink(candidates) ?: return null
    val refresh: (suspend (MediaEpisode?, StreamResult) -> List<StreamResult>)? =
        if (saved != null || downloadOnly || refreshSources == null) null else { current, expired ->
            val currentToken = current?.url ?: token
            if (currentToken.isNullOrBlank()) emptyList() else refreshSources(currentToken, current, expired)
        }
    return PlaybackLaunch(target, source, candidates, initialEpisode = episode, refreshSources = refresh) { next ->
        getSources(next.url, next)
    }
}

private suspend fun firstPlayableLink(candidates: List<StreamResult>): StreamResult? = coroutineScope {
    val unverified = mutableListOf<StreamResult>()
    for ((index, group) in candidates.chunked(3).withIndex()) {
        val answers = Channel<Pair<StreamResult, PlaybackSourceCheck?>>(group.size)
        val probes = group.mapIndexed { offset, stream ->
            launch {
                if (offset > 0) delay(offset * 180L)
                answers.send(stream to PlaybackSourceChecker.check(stream))
            }
        }
        try {
            repeat(group.size) {
                val (stream, response) = answers.receive()
                when {
                    response?.reachability in setOf(SourceReachability.Reached, SourceReachability.NoRanges) ->
                        return@coroutineScope stream
                    response == null || response.kind == SourceCheckClass.Network -> unverified += stream
                }
            }
        } finally {
            probes.forEach { it.cancel() }
            answers.cancel()
        }
        if (index >= 1 && unverified.isNotEmpty()) return@coroutineScope candidates.first { it in unverified }
    }
    candidates.firstOrNull { it in unverified }
}

internal suspend fun firstCatalogPlayback(
    title: TmdbTitle, providers: List<ProviderRef>, catalog: ProviderCatalog,
    resolve: suspend (ProviderTitle, ProviderTitleDetail) -> PlaybackLaunch?,
): PlaybackLaunch? = withTimeoutOrNull(24_000) {
    channelFlow {
        val gate = Semaphore(4)
        val expected = foldForSearch(title.title).trim()
        val year = title.year.toIntOrNull()
        val kind = if (title.anilist) MediaKind.anime else MediaKind.from(title.kind)
        val known = catalog.cachedMatches(catalog.matchKey(title, providers)).orEmpty().groupBy { it.provider.key }
        val targets = providers.sortedByDescending { it.key in known }
        targets.forEach { provider ->
            launch {
                gate.withPermit {
                    try {
                        withTimeoutOrNull(12_000) {
                            suspend fun findCandidates() = catalog.search(provider, title.title).filter { item ->
                                val name = foldForSearch(item.name).trim()
                                (name == expected || name.startsWith("$expected (") || name.startsWith("$expected [")) &&
                                    (item.kind == kind || kind == MediaKind.anime && item.kind == MediaKind.series) &&
                                    (year == null || item.year == null || item.year == year)
                            }.take(2)
                            val attempted = mutableSetOf<String>()
                            suspend fun tryCandidates(candidates: List<ProviderTitle>): Boolean {
                                for (item in candidates) {
                                    if (!attempted.add(item.key)) continue
                                    val details = catalog.details(item)
                                    if (year != null && details.item.year != null && details.item.year != year) continue
                                    val playback = resolve(item, details)
                                    if (playback != null) {
                                        send(playback)
                                        return true
                                    }
                                }
                                return false
                            }
                            if (!tryCandidates(known[provider.key].orEmpty())) tryCandidates(findCandidates())
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { }
                }
            }
        }
    }.firstOrNull()
}

internal suspend fun resolveNuvioQuickPlay(
    title: TmdbTitle, store: NuvioRepository, runtime: NuvioRuntime, catalog: TmdbService,
    settings: SettingsState, downloads: DownloadRepository, preference: QualityPreference,
    selectedEpisode: TmdbEpisodeSelection? = null,
    downloadOnly: Boolean = false,
    allowOffline: Boolean = true,
): PlaybackLaunch? {
    val apiKey = settings.nuvioTmdbKey
    val plugins = store.repositories.value.sourceScrapers(title.kind).sortedByDescending { store.sourceUsage(it.second.id) }
    if (plugins.isEmpty()) return null
    val mapped = catalog.resolveNuvioTitle(title, apiKey) ?: return null
    val season = selectedEpisode?.season ?: if (mapped.kind == "tv") catalog.seasons(mapped, apiKey, settings.exploreLanguage)
        .let { it.firstOrNull { season -> season.number > 0 } ?: it.firstOrNull() ?: return null } else null
    val episodes = season?.let { selected ->
        catalog.episodes(mapped, selected.number, apiKey, settings.exploreLanguage).map { ep ->
            MediaEpisode(ep.name, "${selected.number}:${ep.number}", selected.number, ep.number, ep.overview, ep.still,
                emptyMap(), null, ep.runtime, ep.airDate, null, DubStatus.none, null, emptyList())
        }
    }.orEmpty()
    val details = catalog.cachedDetails(mapped, apiKey, settings.exploreLanguage)
        ?: catalog.cachedDetails(mapped, settings.tmdbKey, settings.exploreLanguage)
    val media = mapped.toMediaItem()
    val item = media.copy(
        episodes = episodes,
        contentRating = details?.certification,
        imdbId = details?.title?.imdbId ?: media.imdbId,
        syncData = media.syncData + ("nuvoraDiscovery" to "nuvio"),
    )
    val episode = if (selectedEpisode != null)
        item.episodes.firstOrNull { it.episode == selectedEpisode.episode.number } ?: return null
    else if (season != null) item.firstPlayableEpisode() ?: return null else null
    suspend fun resolvePlugin(plugin: Pair<NuvioManifest, NuvioScraper>, selected: MediaEpisode?): List<StreamResult> {
        val (repo, scraper) = plugin
        try {
            return runtime.sources(store.code(repo, scraper), scraper, mapped, selected?.season, selected?.episode,
                store.options(repo, scraper), apiKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogger.warn("Nuvio scraper ${scraper.name} failed", failure)
            throw failure
        }
    }
    val finished = mutableSetOf<Pair<NuvioManifest, NuvioScraper>>()
    var continuous: ContinuousProviderScan? = null
    val playback = resolveDirectPlayback(item, item.url, episode, downloads, preference, settings.qualityFilter, downloadOnly,
        chooseSource = !downloadOnly, allowOffline = allowOffline, refreshSources = refresh@{ _, selected, expired ->
            val (repo, scraper) = plugins.singleOrNull { (_, entry) -> entry.name == expired.providerName }
                ?: return@refresh emptyList()
            runtime.sources(store.code(repo, scraper), scraper, mapped, selected?.season, selected?.episode,
                store.options(repo, scraper), apiKey, refresh = true)
        },
    ) { _, selected ->
        if (downloadOnly || selected?.url != episode?.url) {
            scanNuvioSources(plugins) { resolvePlugin(it, selected) }
        } else {
            val run = startProviderScan { emit ->
                scanNuvioSources(plugins, onProgress = { emit(it.streams) }) { resolvePlugin(it, selected) }
            }
            continuous = run
            run?.first() ?: firstPlayableProviderBatch(plugins, finished, workers = NUVIO_SCAN_WORKERS) { resolvePlugin(it, selected) }
        }
    }
    if (playback == null || downloadOnly || finished.size >= plugins.size || playback.stream.appLocalMedia) return playback
    continuous?.let { run ->
        return playback.copy(autoLoadAdditionalSources = true, streamAdditionalSources = run::updates)
    }
    val remaining = plugins.filterNot(finished::contains)
    return playback.copy(autoLoadAdditionalSources = true, streamAdditionalSources = { emit ->
        scanNuvioSources(remaining, onProgress = { emit(it.streams) }) { resolvePlugin(it, episode) }
    })
}
