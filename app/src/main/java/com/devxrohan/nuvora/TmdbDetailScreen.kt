package com.devxrohan.nuvora

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import java.util.Locale

private const val TmdbEpisodeRangeSize = 10

internal data class TmdbEpisodeSelection(val season: TmdbSeason, val episode: TmdbEpisode)

@Composable
internal fun TmdbDetailDialog(
    title: TmdbTitle,
    settings: SettingsState,
    catalog: TmdbService,
    anime: AniListCatalog,
    history: HistoryRepository,
    selectedSeason: Int?,
    selectSeason: (Int) -> Unit,
    downloads: DownloadRepository,
    bookmarked: Boolean,
    bookmark: (TmdbTitle, Boolean) -> Unit,
    requestPlayback: (TmdbTitle, TmdbEpisodeSelection?, String?) -> Unit,
    requestResume: (TmdbTitle, HistoryItem) -> Unit,
    requestDownload: (TmdbTitle, TmdbEpisodeSelection?) -> Unit,
    providers: List<ProviderRef>,
    providerCatalog: ProviderCatalog,
    nuvioOnly: Boolean,
    openProvider: (ProviderTitle) -> Unit,
    foreground: Boolean = true,
    openRecommendation: (TmdbTitle) -> Unit,
    play: (MediaItem, StreamResult) -> Unit,
    close: () -> Unit,
) {
    val language = settings.exploreLanguage
    val downloadEntries = rememberDownloadEntries(downloads)
    var progressId by remember(title.key) { mutableStateOf<Long?>(null) }
    var manageId by remember(title.key) { mutableStateOf<Long?>(null) }
    var retry by remember(title.key) { mutableIntStateOf(0) }
    var failure by remember(title.key, language, settings.tmdbKey, retry) { mutableStateOf<String?>(null) }
    val details by key(title.key, language, settings.tmdbKey, retry) {
        val cached = if (title.anilist) anime.cachedDetails(title) else catalog.cachedDetails(title, settings.tmdbKey, language)
        produceState(cached, foreground) {
            if (!foreground || title.kind == "movie" || value?.seasons?.isNotEmpty() == true) return@produceState
            if (!title.anilist && !hasTmdbCatalog(settings.tmdbKey)) return@produceState
            try {
                value = if (title.anilist) anime.details(title) else catalog.detailsForEpisodes(title, settings.tmdbKey, language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = catalogErrorMessage(error, "Couldn't load episodes.")
            }
        }
    }
    var relatedRequested by remember(title.key) { mutableStateOf(false) }
    var relatedFailed by remember(title.key) { mutableStateOf(false) }
    var extraRecommendations by remember(title.key) { mutableStateOf<List<TmdbTitle>?>(null) }
    LaunchedEffect(title.key, relatedRequested, foreground) {
        if (!foreground || !relatedRequested || extraRecommendations != null) return@LaunchedEffect
        try {
            extraRecommendations = catalog.recommendations(title, settings.tmdbKey, language)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            relatedFailed = true
            relatedRequested = false
        }
    }
    val current = details?.title?.let {
        title.copy(year = it.year.takeIf(String::isNotBlank) ?: title.year,
            imdbId = it.imdbId ?: title.imdbId, mappedTmdbId = it.mappedTmdbId ?: title.mappedTmdbId)
    } ?: title
    val providerMatches = rememberTmdbProviderMatches(current, providers, providerCatalog, foreground)
    val savedProgressParents = remember(current.key, providerMatches.titles) {
        (listOf(current.key) + providerMatches.titles.map(ProviderTitle::url)).distinct()
    }
    val recent by history.items.collectAsState()
    val resumePlayback = recent.resumeEntry(savedProgressParents)
    val television = usesTelevisionLayout()
    val detailList = rememberLazyListState()
    val seasons = details?.seasons.orEmpty()
    val activeSeason = seasons.firstOrNull { it.number == selectedSeason }
        ?: seasons.firstOrNull { it.number == 1 } ?: seasons.firstOrNull()
    val seasonNumber = activeSeason?.number
    var episodeRetry by remember(current.key, seasonNumber) { mutableIntStateOf(0) }
    var episodeLoadFailed by remember(current.key, language, settings.tmdbKey, seasonNumber, episodeRetry) { mutableStateOf(false) }
    val inlineEpisodes = details?.inlineEpisodes
    val loadedEpisodes by key(current.key, settings.tmdbKey, language, seasonNumber, episodeRetry) {
        val cached = if (current.anilist || seasonNumber == null) null
            else catalog.cachedEpisodes(current, seasonNumber, settings.tmdbKey, language)
        produceState(cached, foreground, inlineEpisodes) {
            if (!foreground || current.anilist || inlineEpisodes != null || seasonNumber == null || value != null) return@produceState
            try {
                value = catalog.episodes(current, seasonNumber, settings.tmdbKey, language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                episodeLoadFailed = true
            }
        }
    }
    val activeEpisodes = inlineEpisodes ?: loadedEpisodes
    val saveEpisodeScroll = rememberEpisodeScrollRestore(detailList, !activeEpisodes.isNullOrEmpty())
    val series = current.kind == "tv" && !current.searchContentType.equals("animemovie", ignoreCase = true)
    val (ascending, reverseOrder) = rememberEpisodeOrder()
    var rangeSeason by rememberSaveable(current.key) { mutableStateOf<Int?>(null) }
    var chosenRange by rememberSaveable(current.key) { mutableIntStateOf(0) }
    fun chooseRange(index: Int) {
        rangeSeason = seasonNumber
        chosenRange = index
    }
    val rangeCount = activeEpisodes.orEmpty().let { if (it.isEmpty()) 0 else (it.lastIndex / TmdbEpisodeRangeSize) + 1 }
    val rangeIndex = chosenRange.takeIf { rangeSeason == seasonNumber && it in 0 until rangeCount }
        ?: if (ascending) 0 else (rangeCount - 1).coerceAtLeast(0)
    val rangeStart = rangeIndex * TmdbEpisodeRangeSize
    val range = activeEpisodes?.let { it.subList(rangeStart, minOf(rangeStart + TmdbEpisodeRangeSize, it.size)) }
    var pickingSeason by remember(current.key) { mutableStateOf(false) }
    var pickingRange by remember(current.key, seasonNumber) { mutableStateOf(false) }
    DetailsScreenDialog(close) {
        val wide = television || maxWidth >= tabletLayoutWidth
        val inset = if (wide) 32.dp else 16.dp
        Column(Modifier.fillMaxSize()) {
        DetailNavigationBar(close, bookmarked) { bookmark(current, !bookmarked) }
        val showActions = resumePlayback != null || !series || !current.anilist
        val primaryActions: @Composable () -> Unit = {
            Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val playAction = {
                    if (resumePlayback != null) {
                        (resumePlayback.season ?: resumePlayback.item.playbackSeason)?.let(selectSeason)
                        requestResume(current, resumePlayback)
                    } else requestPlayback(current, null, details?.logo)
                }
                if (television) TelevisionDetailActions(bookmarked, { bookmark(current, !bookmarked) },
                    play = playAction, resume = resumePlayback)
                else DetailPlayButton(resumePlayback, play = playAction)
                if (!series) {
                    DetailWatchProgress(resumePlayback)
                    val movieEntry = downloadEntries.findForItem(current.toMediaItem().url)
                    DetailDownloadButton(movieEntry, onStart = { requestDownload(current, null) },
                        onManage = { manageId = it.id }, onProgress = { progressId = it.id },
                        modifier = if (television) Modifier.widthIn(min = 150.dp) else Modifier.fillMaxWidth())
                }
            }
        }
        DetailContentLayout(state = detailList, spacing = 16.dp, overview = {
            item(key = "hero") {
                val image = current.backdrop?.takeIf(String::isNotBlank) ?: current.poster
                if (wide) Box(if (television) Modifier else Modifier.padding(horizontal = inset)) {
                    DetailHero(image, catalog, true, poster = current.poster) { TmdbDetailHeading(current, details, catalog) }
                } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MobileDetailArtwork(image, catalog)
                    TmdbDetailHeading(current, details, catalog, Modifier.padding(horizontal = inset), showLogo = false)
                }
            }
            if (television) item(key = "primary-actions", contentType = "actions") { primaryActions() }
            if (title.kind == "tv" && details == null && failure == null && (title.anilist || hasTmdbCatalog(settings.tmdbKey))) item {
                DetailMetadataPlaceholder()
            }
            if (failure != null) item {
                TextButton(onClick = { retry++ }) {
                    Text(if (details == null) "$failure Retry" else "Some details are unavailable. Retry")
                }
            }
            if (current.overview.isNotBlank()) item {
                Box(Modifier.padding(horizontal = inset)) { ExpandableText(current.overview) }
            }
            if (!details?.genres.isNullOrEmpty()) item {
                FlowRow(Modifier.padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    details?.genres.orEmpty().distinct().take(5).forEach { tag ->
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                            Text(tag, Modifier.padding(horizontal = 11.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (!nuvioOnly && providers.isNotEmpty()) item(key = "provider-matches") {
                Box(Modifier.padding(horizontal = inset)) { TmdbProviderMatches(providerMatches, catalog, providerCatalog, openProvider) }
            }
            if (!television && showActions) item(key = "primary-actions", contentType = "actions") { primaryActions() }
        }, episodes = {
            if (series && activeSeason != null) {
                item(key = "season-episodes", contentType = "episode-filters") {
                    FlowRow(Modifier.padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickingSeason = true }, modifier = Modifier.tvFocusHighlight()) {
                            Text(activeSeason.name)
                        }
                        if (rangeCount > 1 && range != null) {
                            OutlinedButton(onClick = { pickingRange = true }, modifier = Modifier.tvFocusHighlight()) {
                                Text(tmdbEpisodeRangeLabel(range.first().number, range.last().number))
                            }
                        }
                        OutlinedButton(onClick = {
                            if (!range.isNullOrEmpty()) chooseRange(rangeIndex)
                            reverseOrder()
                        }, modifier = Modifier.tvFocusHighlight()) {
                            Text(appStringResource(if (ascending) R.string.ui_oldest_first else R.string.ui_newest_first))
                        }
                    }
                }
                when {
                    episodeLoadFailed -> item {
                        TextButton(onClick = { episodeRetry++ }, modifier = Modifier.padding(horizontal = inset).tvFocusHighlight()) {
                            Text(appStringResource(R.string.app_text_couldn_t_load_episodes_retry))
                        }
                    }
                    range == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = inset)) }
                    range.isEmpty() -> item {
                        Text(appStringResource(R.string.app_text_no_episodes_available_for_this_season), Modifier.padding(horizontal = inset))
                    }
                    else -> tmdbEpisodeRows(current, activeSeason, if (ascending) range else range.asReversed(), catalog,
                        inset, downloadEntries, onProgress = { progressId = it.id }, onManage = { manageId = it.id },
                        watchHistory = { episode -> history.detailEpisodeHistory(savedProgressParents, activeSeason.number, episode) },
                        play = {
                            selectSeason(activeSeason.number)
                            chooseRange(rangeIndex)
                            saveEpisodeScroll()
                            requestPlayback(current, it, details?.logo)
                        },
                        download = { requestDownload(current, it) })
                }
            }
        }, related = {
            val recommendations = extraRecommendations ?: details?.recommendations.orEmpty()
            if (recommendations.isNotEmpty()) item {
                Box(Modifier.padding(horizontal = inset)) { RecommendedTitles(recommendations, catalog, openRecommendation) }
            } else if (!title.anilist && hasTmdbCatalog(settings.tmdbKey) && extraRecommendations == null) item {
                TextButton(
                    onClick = { relatedFailed = false; relatedRequested = true },
                    enabled = !relatedRequested,
                    modifier = Modifier.padding(horizontal = inset).tvFocusHighlight(),
                ) { Text(appStringResource(when {
                    relatedRequested -> R.string.ui_loading
                    relatedFailed -> R.string.setup_retry
                    else -> R.string.ui_load_related_titles
                })) }
            }
        })
        }
    }
    if (pickingSeason && activeSeason != null) {
        SeasonPicker(seasons, activeSeason.number, close = { pickingSeason = false }) { selectSeason(it.number) }
    }
    if (pickingRange && activeEpisodes != null && rangeCount > 1) {
        val choices = remember(activeEpisodes, rangeCount) {
            List(rangeCount) { index ->
                val start = index * TmdbEpisodeRangeSize
                val end = minOf(start + TmdbEpisodeRangeSize, activeEpisodes.size) - 1
                index.toString() to tmdbEpisodeRangeLabel(activeEpisodes[start].number, activeEpisodes[end].number)
            }
        }
        ChoiceDialog(appStringResource(R.string.ui_episodes), choices, rangeIndex.toString(), close = { pickingRange = false }) {
            chooseRange(it.toInt())
        }
    }
    DownloadEntryDialogs(
        repository = downloads,
        progressEntry = downloadEntries.firstOrNull { it.id == progressId },
        manageEntry = downloadEntries.firstOrNull { it.id == manageId },
        closeProgress = { progressId = null },
        closeManage = { manageId = null },
        play = play,
    )
}

@Composable
private fun TmdbDetailHeading(title: TmdbTitle, details: TmdbDetails?, catalog: TmdbService,
    modifier: Modifier = Modifier, showLogo: Boolean = true) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val logo = details?.logo?.takeIf { showLogo }
        val logoBitmap by produceState<android.graphics.Bitmap?>(null, logo, catalog) {
            value = logo?.let { catalog.artwork(it, wide = true) }
        }
        val image = logoBitmap
        DetailHeadingActions {
            if (image == null || logo == null) {
                Text(title.title, style = MaterialTheme.typography.headlineMedium)
            } else {
                androidx.compose.foundation.Image(image.asImageBitmap(), contentDescription = title.title,
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(max = 104.dp),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            }
        }
        val item = details?.presentationItem() ?: title.toMediaItem().copy(score = title.rating)
        val imdb by produceState(item.imdbRating, item.imdbId, item.url, details != null) {
            if (details != null) value = catalog.imdbRating(item)
        }
        val metadata = mediaPresentationLabels(item, imdb, tags = 0) + listOfNotNull(details?.certification)
        Text(metadata.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurfaceVariant)
        details?.director?.let { Text(if (title.kind == "movie") "Director · $it" else "Creator · $it") }
    }
}

private fun tmdbEpisodeRangeLabel(first: Int, last: Int): String =
    if (first == last) first.toString() else "$first–$last"

private fun LazyListScope.tmdbEpisodeRows(
    title: TmdbTitle,
    season: TmdbSeason,
    episodes: List<TmdbEpisode>,
    catalog: TmdbService,
    inset: androidx.compose.ui.unit.Dp,
    downloadEntries: List<DownloadEntry>,
    onProgress: (DownloadEntry) -> Unit,
    onManage: (DownloadEntry) -> Unit,
    watchHistory: (Int) -> HistoryItem?,
    play: (TmdbEpisodeSelection) -> Unit,
    download: (TmdbEpisodeSelection) -> Unit,
) {
    items(episodes, key = { "episode:${season.number}:${it.number}" }, contentType = { "episode-row" }) { episode ->
        val selection = TmdbEpisodeSelection(season, episode)
        val entry = downloadEntries.findForItem("${title.key}:S${season.number}E${episode.number}")
        Box(Modifier.padding(horizontal = inset)) {
            DetailEpisodeRow("${episode.number}. ${episode.name}", episode.still, episode.runtime, catalog,
                play = { play(selection) }, watchHistory = watchHistory(episode.number),
                focusKey = "${season.number}:${episode.number}") {
                DetailDownloadButton(entry, onStart = { download(selection) }, onManage = onManage,
                    onProgress = onProgress, iconOnly = true)
            }
        }
    }
}

private data class TmdbMatches(
    val loading: Boolean, val titles: List<ProviderTitle>, val searched: Boolean, val find: () -> Unit,
)

@Composable
private fun rememberTmdbProviderMatches(
    title: TmdbTitle,
    providers: List<ProviderRef>,
    providerCatalog: ProviderCatalog,
    foreground: Boolean,
): TmdbMatches {
    val key = remember(title.key, title.title, title.year, providers) {
        providerCatalog.matchKey(title, providers)
    }
    val cached = remember(providerCatalog, key) { providerCatalog.cachedMatches(key) }
    val enabled = providers.isNotEmpty()
    var loading by remember(key) { mutableStateOf(false) }
    var request by remember(key) { mutableIntStateOf(0) }
    var handled by remember(key) { mutableIntStateOf(0) }
    var searched by remember(key) { mutableStateOf(cached != null) }
    val matches = remember(key) { mutableStateMapOf<Int, List<ProviderTitle>>() }
    LaunchedEffect(providerCatalog, key, request) {
        if (!enabled || request == handled) return@LaunchedEffect
        handled = request
        loading = true
        matches.clear()
        var failedProviders = 0
        try {
            providerCatalog.searchAll(providers, title.title, onFailure = { _, _, _ -> failedProviders++ }) { index, section ->
                val found = section.titles.filter { matchingProviderTitle(title, it) }.take(2)
                if (found.isNotEmpty()) matches[index] = found
            }
            if (failedProviders < providers.size && matches.isEmpty()) providerCatalog.storeMatches(key, emptyList())
        } finally {
            if (matches.isNotEmpty()) {
                providerCatalog.storeMatches(key, matches.toSortedMap().values.flatten().distinctBy(ProviderTitle::key))
            }
            searched = true
            loading = false
        }
    }
    val results = if (handled == 0) cached.orEmpty()
        else matches.toSortedMap().values.flatten().distinctBy(ProviderTitle::key)
    return TmdbMatches(loading, results, searched) { if (foreground) request++ }
}

@Composable
private fun TmdbProviderMatches(
    matches: TmdbMatches, artwork: TmdbService, catalog: ProviderCatalog, openProvider: (ProviderTitle) -> Unit,
) {
    val results = matches.titles
    SourceSectionCard("Find in providers", results.size.takeIf { it > 0 }?.toString()) {
        if (results.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(results, key = ProviderTitle::key) { result ->
                    Box {
                        ProviderPoster(result, artwork, catalog) { openProvider(result) }
                        val logo = result.provider.iconUrl
                        if (!logo.isNullOrBlank()) {
                            Surface(Modifier.align(Alignment.TopEnd).padding(6.dp),
                                shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface) {
                                TmdbArtwork(logo, false, artwork, Modifier.size(29.dp), fit = true, providerIcon = true)
                            }
                        } else {
                            Surface(Modifier.align(Alignment.TopEnd).padding(6.dp), shape = MaterialTheme.shapes.small) {
                                Text(result.provider.name.take(2).uppercase(), Modifier.padding(5.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        } else if (!matches.loading) {
            if (matches.searched) Text("No results found")
            OutlinedButton(onClick = matches.find, modifier = Modifier.tvFocusHighlight()) {
                Text(if (matches.searched) appStringResource(R.string.setup_retry) else "Find in providers")
            }
        }
        if (matches.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
