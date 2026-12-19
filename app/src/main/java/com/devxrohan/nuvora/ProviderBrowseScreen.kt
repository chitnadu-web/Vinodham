package com.devxrohan.nuvora



import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
private fun ProviderDetailArtwork(
    item: MediaItem?, title: ProviderTitle, artwork: TmdbService, apiKey: String,
    language: String, modifier: Modifier,
) {
    var target by remember { mutableStateOf<ArtworkTarget?>(null) }
    val bitmap by key(item?.url, title, artwork, target, apiKey, language) {
        produceState<android.graphics.Bitmap?>(null, item) {
            val size = target ?: return@produceState
            val banner = item?.bannerUrl?.takeIf(String::isNotBlank)
            val poster = title.poster?.takeIf(String::isNotBlank) ?: item?.posterUrl?.takeIf(String::isNotBlank)
            val providerHeaders = item?.headers.orEmpty().ifEmpty { title.posterHeaders }
            val bannerImage = banner?.let { artwork.artwork(it, true, hero = true, target = size, headers = providerHeaders) }
            value = bannerImage
            if (bannerImage != null && bannerImage.width >= bannerImage.height * 1.25f) return@produceState
            val posterImage = if (poster == banner) bannerImage else poster?.let {
                val headers = if (it == title.poster) title.posterHeaders.ifEmpty { providerHeaders } else providerHeaders
                artwork.artwork(it, true, hero = true, target = size, headers = headers)
            }
            value = posterImage ?: bannerImage
            if (posterImage != null && posterImage.width >= posterImage.height * 1.25f) return@produceState
            if (item != null) {
                val backdrop = try { artwork.providerBackdrop(item, apiKey, language) }
                catch (_: java.io.IOException) { null }
                if (backdrop != null) {
                    artwork.artwork(backdrop, true, hero = true, target = size)?.let { value = it }
                }
            }
        }
    }
    Box(modifier.onSizeChanged { target = artworkTarget(it.width, it.height, fit = false) }
        .background(MaterialTheme.colorScheme.surfaceContainer)) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
internal fun ProviderDetailDialog(
    title: ProviderTitle,
    catalog: ProviderCatalog,
    artwork: TmdbService,
    downloads: DownloadRepository,
    history: HistoryRepository,
    tmdbKey: String,
    tmdbLanguage: String,
    close: () -> Unit,
    initialEpisodeToken: String? = null,
    preferredSeason: Int?,
    selectSeason: (Int) -> Unit,
    preference: QualityPreference,
    filter: QualityFilterMode,
    download: (MediaItem, StreamResult) -> Unit,
    bookmarked: Boolean,
    bookmark: (MediaItem, Boolean) -> Unit,
    refreshBookmarkCategory: (MediaItem) -> Unit,
    requestPlayback: (MediaItem, suspend () -> PlaybackLaunch?) -> Unit,
    requestResume: (HistoryItem) -> Unit,
    play: (PlaybackLaunch) -> Unit,
) {
    val downloadEntries = rememberDownloadEntries(downloads)
    var detail by remember(title) { mutableStateOf<ProviderTitleDetail?>(null) }
    var error by remember(title) { mutableStateOf<String?>(null) }
    var episode by remember(title) { mutableStateOf<MediaEpisode?>(null) }
    var initialResume by remember(title, initialEpisodeToken) { mutableStateOf(initialEpisodeToken) }
    var selectedSeason by rememberSaveable(title.key) { mutableIntStateOf(preferredSeason ?: 0) }
    var dub by rememberSaveable(title.key, selectedSeason) { mutableStateOf(DubStatus.none) }
    var chosenPage by rememberSaveable(title.key, selectedSeason, dub) { mutableIntStateOf(-1) }
    var rangePicker by remember { mutableStateOf(false) }
    val (ascending, reverseOrder) = rememberEpisodeOrder()
    var sourceToken by remember(title) { mutableStateOf<String?>(null) }
    val sourceEpisodeKey = episode?.let(::providerEpisodeKey)
    var sourceRevision by remember(title, sourceToken, sourceEpisodeKey) { mutableIntStateOf(0) }
    var sources by remember(title, sourceToken, sourceEpisodeKey, sourceRevision) { mutableStateOf<List<StreamResult>?>(null) }
    var sourceQuery by remember(title, sourceToken) { mutableStateOf("") }
    var hdOnly by remember(title, sourceToken) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var downloadSourcePick by remember(title) { mutableStateOf<DownloadSourceRequest?>(null) }
    var progressId by remember { mutableStateOf<Long?>(null) }
    var manageId by remember { mutableStateOf<Long?>(null) }

    fun launchDownload(target: MediaItem, token: String) {
        if (downloadSourcePick != null) return
        downloadSourcePick = DownloadSourceRequest(target.title) { publish ->
            publish(target, orderSources(catalog.sources(title, token), preference, filter))
        }
    }

    LaunchedEffect(title, revision) {
        try {
            val loaded = catalog.details(title)
            detail = loaded
            val requested = initialResume
            val resume = requested?.let { token -> loaded.item.episodes.firstOrNull { it.url == token } }
            val available = loaded.item.episodes
            selectedSeason = resume?.season ?: selectedSeason.takeIf { number -> available.any { it.season == number } }
                ?: available.firstOrNull()?.season ?: 0
            if (available.isNotEmpty()) selectSeason(selectedSeason)
            if (resume != null) {
                episode = resume
                sourceToken = resume.url
            } else if (requested != null) {
                error = "The saved episode is no longer listed."
            }
            initialResume = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = providerIssue(failure).message
        }
    }
    LaunchedEffect(title, sourceToken, sourceEpisodeKey, sourceRevision) {
        val token = sourceToken ?: return@LaunchedEffect
        sources = null
        error = null
        try { sources = catalog.sources(title, token) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = providerIssue(failure).message }
    }

    val loaded = detail
    val current = loaded?.item
    val bookmarkItem = current?.copy(url = title.url, provider = title.provider.name, source = "cloudstream",
        syncData = current.syncData + ("providerKey" to title.provider.key))
    LaunchedEffect(bookmarked, bookmarkItem) {
        if (bookmarked && bookmarkItem != null) refreshBookmarkCategory(bookmarkItem)
    }
    val recent by history.items.collectAsState()
    val resumePlayback = recent.resumeEntry(listOfNotNull(title.url, current?.parentPlaybackUrl))
    val episodes = remember(current?.episodes) { ProviderEpisodeCatalog(current?.episodes.orEmpty()) }
    val pages = remember(episodes, selectedSeason, dub) { episodes.pages(selectedSeason, dub) }
    val page = chosenPage.takeIf { it in pages.indices } ?: if (ascending) 0 else pages.lastIndex.coerceAtLeast(0)
    val visibleEpisodes = pages.getOrNull(page).orEmpty()
    val ordered = remember(sources, preference, filter) { orderSources(sources.orEmpty(), preference, filter) }
    val playable = remember(ordered) { ordered.filter(StreamResult::canPlayInApp) }
    val visibleSources = remember(ordered, sourceQuery, hdOnly) { ordered.filterSourceRows(sourceQuery, hdOnly) }
    val television = usesTelevisionLayout()

    val titleList = rememberLazyListState()
    val saveEpisodeScroll = rememberEpisodeScrollRestore(titleList, visibleEpisodes.isNotEmpty() && sourceToken == null)

    fun playTitle(item: MediaItem, token: String?, selected: MediaEpisode?) {
        if (selected != null && sourceToken == null) saveEpisodeScroll()
        selected?.season?.let(selectSeason)
        requestPlayback(item) {
            resolveDirectPlayback(item, token, selected, downloads, preference, filter,
                refreshSources = { value, _, _ -> catalog.sources(title, value, refresh = true) },
            ) { value, _ ->
                catalog.sources(title, value)
            }
        }
    }

    fun back() {
        if (sourceToken == null) close()
        else {
            sourceToken = null
            error = null
            episode = null
        }
    }

    val sourceList = key(sourceToken, sourceEpisodeKey) { rememberLazyListState() }
    DetailsScreenDialog(::back) {
        val wide = television || maxWidth >= tabletLayoutWidth
        val inset = if (wide) 32.dp else 16.dp
        Column(Modifier.fillMaxSize()) {
            DetailNavigationBar(if (television) close else ::back, bookmarked) {
                bookmark(bookmarkItem ?: title.watchlistItem(), !bookmarked)
            }
            val episodic = current != null && current.kind != MediaKind.movie && current.kind != MediaKind.livestream &&
                !title.contentType.equals("AnimeMovie", ignoreCase = true)
            val providerHasMedia = loaded?.movieData?.let { !catalog.hasNoPublishedSources(title, it) }
                ?: current?.episodes.orEmpty().any { it.url.isNotBlank() }
            val hasOffline = current != null && downloadEntries.findForItem(current.url)?.offlineStream() != null ||
                resumePlayback?.savedStream()?.appLocalMedia == true
            val comingSoon = current != null && !hasOffline && (current.comingSoon || !providerHasMedia)
            val hasEpisodePane = sourceToken == null && episodic && episodes.seasons.isNotEmpty() &&
                loaded?.movieData == null && !comingSoon
            val first = if (loaded?.movieData == null) visibleEpisodes.firstOrNull { it.url.isNotBlank() } else null
            val showActions = current != null && (resumePlayback != null || loaded?.movieData != null || first != null ||
                downloadEntries.findForItem(current.url)?.offlineStream() != null)
            val primaryActions: @Composable (MediaItem) -> Unit = { media ->
                val token = loaded?.movieData ?: first?.url
                val target = first?.let { episodeMediaItem(media, it) } ?: media
                val entry = downloadEntries.findForItem(target.url)
                val playable = token != null || entry?.offlineStream() != null || resumePlayback != null
                val playAction = {
                    if (resumePlayback != null) {
                        (resumePlayback.season ?: resumePlayback.item.playbackSeason)?.let(selectSeason)
                        requestResume(resumePlayback)
                    } else playTitle(media, token, first)
                }
                if (television || playable) {
                    Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (television) TelevisionDetailActions(bookmarked, { bookmark(media, !bookmarked) },
                            play = playAction.takeIf { playable }, resume = resumePlayback)
                        else DetailPlayButton(resumePlayback, play = playAction)
                        if (media.kind == MediaKind.movie) DetailWatchProgress(resumePlayback)
                        if (token != null && media.kind != MediaKind.livestream &&
                            (episodes.seasons.isEmpty() || media.kind == MediaKind.movie)) DetailDownloadButton(
                            entry = entry, onStart = { launchDownload(target, token) },
                            onManage = { manageId = it.id }, onProgress = { progressId = it.id },
                            modifier = if (television) Modifier.widthIn(min = 150.dp) else Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            DetailContentLayout(state = if (sourceToken == null) titleList else sourceList, overview = {
            if (sourceToken == null) item(key = "hero") {
                val poster = current?.posterUrl?.takeIf(String::isNotBlank) ?: title.poster
                val heroArtwork: @Composable (Modifier) -> Unit = { modifier ->
                    ProviderDetailArtwork(current, title, artwork, tmdbKey, tmdbLanguage, modifier)
                }
                val heading: @Composable () -> Unit = {
                    DetailHeadingActions {
                        Text(current?.title ?: title.name, style = MaterialTheme.typography.headlineMedium, maxLines = 3,
                            overflow = TextOverflow.Ellipsis)
                    }
                    val item = current ?: title.watchlistItem()
                    val imdb by produceState(item.imdbRating, item.url, item.imdbId, current != null) {
                        if (current != null && value == null) value = artwork.imdbRating(item)
                    }
                    val metadata = listOfNotNull(title.provider.name, item.contentRating) +
                        mediaPresentationLabels(item, imdb, tags = 0)
                    Text(metadata.distinct().joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (wide) Box(if (television) Modifier else Modifier.padding(horizontal = inset)) {
                    DetailHero(current?.bannerUrl, artwork, true, poster = poster, artworkContent = heroArtwork, heading = heading)
                }
                else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MobileDetailArtwork(poster, artwork, artworkContent = heroArtwork)
                    Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(7.dp)) { heading() }
                }
            }
            val issue = error
            if (issue != null) item(key = "issue") {
                Text(issue, color = MaterialTheme.colorScheme.error)
                if (current == null || sourceToken != null) TextButton(onClick = {
                    error = null
                    if (sourceToken != null) sourceRevision++ else revision++
                }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.setup_retry)) }
            }
            if (current == null) {
                if (issue == null) item(key = "loading-details") { DetailMetadataPlaceholder() }
            } else if (sourceToken != null) {
                val selected = episode
                val item = selected?.let { episodeMediaItem(current, it) } ?: current
                item(key = "source-title") {
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (sources == null && issue == null) item(key = "finding-sources") { PlaybackStartupProgress("Finding sources…") }
                if (sources?.isEmpty() == true) item(key = "no-sources") { Text(appStringResource(R.string.app_text_no_playback_sources)) }
                if (ordered.isNotEmpty()) item(key = "source-filters") {
                    SourceSheetFilters(sourceQuery, { sourceQuery = it }, hdOnly, { hdOnly = !hdOnly })
                    if (visibleSources.isEmpty()) Text(appStringResource(R.string.app_text_no_sources_match_these_filters))
                }
                items(visibleSources, key = { it.url + "\u0000" + it.headers.toSortedMap() }) { stream ->
                    if (stream !in playable) {
                        ListItem(headlineContent = { Text(stream.displaySource) }, supportingContent = { Text(encryptedSourceDescription(stream)) })
                    } else SourceSheetRow(stream, play = {
                        val savedToken = sourceToken ?: return@SourceSheetRow
                        play(PlaybackLaunch(item, stream, playable, initialEpisode = selected,
                            refreshSources = { ep, _ -> catalog.sources(title, ep?.url ?: savedToken, refresh = true) },
                        ) { ep -> catalog.sources(title, ep.url) })
                    }, download = { download(item, stream) })
                }
            } else {
                if (comingSoon) item(key = "coming-soon") {
                    Text(appStringResource(R.string.detail_coming_soon), Modifier.padding(horizontal = inset),
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (television) item(key = "primary-actions", contentType = "actions") { primaryActions(current) }
                current.description?.takeIf(String::isNotBlank)?.let { text ->
                    item(key = "description") { Box(Modifier.padding(horizontal = inset)) { ExpandableText(text) } }
                }
                if (current.tags.isNotEmpty()) item(key = "tags") {
                    FlowRow(Modifier.padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        current.tags.distinct().take(5).forEach { tag ->
                            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                                Text(tag, Modifier.padding(horizontal = 11.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                if (!television && showActions && !comingSoon) item(key = "primary-actions", contentType = "actions") { primaryActions(current) }
            }
            }, episodes = {
                if (hasEpisodePane && current != null) {
                    item(key = "episode-filters") {
                        val seasons = episodes.seasons.map { id ->
                            val name = current.seasonNames.firstOrNull { it.number("season") == id }?.text("name")
                            id to if (id <= 0 && (name.isNullOrBlank() || name.equals("Season $id", true))) "Specials" else (name ?: "Season $id")
                        }
                        Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ProviderEpisodeFilters(seasonName = seasons.firstOrNull { it.first == selectedSeason }?.second
                                ?: if (selectedSeason == 0) "Specials" else "Season $selectedSeason", seasons = seasons, selectedSeason = selectedSeason,
                                chooseSeason = { selectedSeason = it; selectSeason(it) }, dub = dub.takeIf { episodes.hasDubChoices(selectedSeason) },
                                changeDub = { dub = it }, currentRange = if (pages.size < 2) null else episodeRangeLabel(page, visibleEpisodes),
                                chooseRange = { rangePicker = true }, ascending = ascending, reverse = reverseOrder)
                            val count = current.episodes.count { it.season == selectedSeason &&
                                (dub == DubStatus.none || it.dubStatus == dub) }
                            Text(appPluralStringResource(R.plurals.ui_episode_count, count, count), style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    val orderedEpisodes = if (ascending) visibleEpisodes else visibleEpisodes.asReversed()
                    items(orderedEpisodes, key = ::providerEpisodeKey) { choice ->
                        val epItem = episodeMediaItem(current, choice)
                        val entry = downloadEntries.findForItem(epItem.url)
                        Box(Modifier.padding(horizontal = inset)) {
                            val action: (() -> Unit)? = if (choice.url.isNotBlank() || entry?.offlineStream() != null)
                                ({ playTitle(current, choice.url, choice) }) else null
                            DetailEpisodeRow("${choice.episode}. ${choice.name.ifBlank { "Episode ${choice.episode}" }}",
                                choice.posterUrl?.takeIf(String::isNotBlank) ?: current.bannerUrl?.takeIf(String::isNotBlank)
                                    ?: current.posterUrl, choice.runtime, artwork, action,
                                watchHistory = history.progressFor(epItem), focusKey = providerEpisodeKey(choice),
                                headers = choice.headers.takeIf { !choice.posterUrl.isNullOrBlank() }.orEmpty().ifEmpty { current.headers }) {
                                if (choice.url.isNotBlank()) DetailDownloadButton(
                                    entry = entry,
                                    onStart = { launchDownload(epItem, choice.url) }, onManage = { manageId = it.id },
                                    onProgress = { progressId = it.id }, iconOnly = true,
                                )
                            }
                        }
                    }
                }
            })
        }
    }
    if (rangePicker && pages.isNotEmpty()) ChoiceDialog(appStringResource(R.string.ui_episodes),
        (if (ascending) pages.indices else pages.indices.reversed()).map { index ->
            index.toString() to episodeRangeLabel(index, pages[index])
        },
        page.toString(), close = { rangePicker = false },
    ) { selected ->
        chosenPage = selected.toIntOrNull()?.coerceIn(pages.indices) ?: -1
        rangePicker = false
    }
    downloadSourcePick?.let { request ->
        DownloadSourcePickerDialog(request, close = { downloadSourcePick = null }) { target, chosen ->
            downloadSourcePick = null
            download(target, chosen)
        }
    }
    DownloadEntryDialogs(
        repository = downloads,
        progressEntry = downloadEntries.firstOrNull { it.id == progressId },
        manageEntry = downloadEntries.firstOrNull { it.id == manageId },
        closeProgress = { progressId = null },
        closeManage = { manageId = null },
        play = { item, stream -> play(PlaybackLaunch(item, stream)) },
    )
}
