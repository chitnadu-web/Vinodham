package com.devxrohan.nuvora


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

private data class CatalogRow(val addon: InstalledAddon, val catalog: AddonCatalog) {
    val title get() = if (addon.catalogs.count { it.name == catalog.name } <= 1) catalog.name
        else when (catalog.type.lowercase()) {
            "movie" -> catalog.name + " movies"
            "series", "tv" -> catalog.name + " series"
            else -> catalog.name + " · " + catalog.type
        }
    val key get() = addon.catalogKey(catalog)
}

@Composable
internal fun AddonExploreScreen(
    store: AddonRepository,
    artwork: TmdbService,
    history: SearchHistory,
    tmdbKey: String,
    pickMode: (ExploreMode) -> Unit,
    heroActions: HeroActions<AddonMedia>,
    open: (AddonMedia) -> Unit,
) {
    val continueWatching = LocalCatalogContinueWatching.current
    val installed by store.installed.collectAsState()
    val catalogAddons by produceState(installed.filter(InstalledAddon::enabled), installed) {
        value = installed.filter(InstalledAddon::enabled)
        value = store.catalogAddons(installed)
    }
    val mainKey by store.preferredCatalog.collectAsState()
    val available = remember(catalogAddons) {
        catalogAddons.filter { it.enabled && it.hasResource("catalog") }.flatMap { addon ->
            addon.catalogs.filter { "search" !in it.requiredOptions }.map { CatalogRow(addon, it) }
        }.distinctBy(CatalogRow::key)
    }
    val mainOptions = remember(available) { available.map(CatalogRow::addon).distinctBy(InstalledAddon::streamOrigin) }
    val main = mainOptions.firstOrNull { it.matchesMainCatalog(mainKey) }
    val activeCatalogs = if (main == null) available else available.filter { it.addon.streamOrigin == main.streamOrigin }
    var genre by rememberSaveable(mainKey) { mutableStateOf<String?>(null) }
    var year by rememberSaveable(mainKey) { mutableStateOf<String?>(null) }
    val picker = BuildConfig.CATALOG_PREVIEW == "picker"
    var filter by rememberSaveable { mutableStateOf(if (picker) "Catalog" else "Genre") }
    val years = remember(activeCatalogs) { activeCatalogs.flatMap { it.catalog.years }.distinct().sortedDescending() }
    val genres = remember(activeCatalogs) { activeCatalogs.flatMap { it.catalog.genres }.distinct().sorted() }
    val rows = remember(activeCatalogs, genre, year) {
        activeCatalogs.filter { row ->
            val catalog = row.catalog
            catalog.requiredOptions.all { option ->
                (option == "genre" && (genre in catalog.genres || year in catalog.genreYears)) ||
                    (option == "year" && year in catalog.years && year !in catalog.genreYears)
            } && (year == null || year in catalog.years) && (genre == null || genre in catalog.genres)
        }
    }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val active = rows.firstOrNull { it.key == expanded }

    if (active != null) {
        BackHandler { expanded = null }
        key(active.key) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                key(genre, year) {
                    var offset by remember { mutableIntStateOf(0) }
                    var lastPage by remember { mutableStateOf(emptySet<String>()) }
                    ExploreGrid(active.title, null, AddonMedia::key, load = {
                        val titles = store.browse(active.addon, active.catalog, skip = offset, genre = genre, year = year)
                        val next = titles.map(AddonMedia::key).toSet()
                        val hasMore = active.catalog.pageable && next.isNotEmpty() && next != lastPage
                        offset += titles.size
                        lastPage = next
                        ExplorePage(titles, hasMore)
                    }, close = { expanded = null }) { title, _ ->
                        AddonPoster(title, artwork, Modifier.fillMaxWidth(), catalogCard = true) { open(title) }
                    }
                }
            }
        }
        return
    }

    ExploreCatalogSearch(if (main == null) "Search add-ons" else "Search ${main.name}", installed to mainKey,
        history, artwork, tmdbKey = tmdbKey, useTmdbSuggestions = main == null,
        itemKey = AddonMedia::key, titleOf = AddonMedia::posterTitle,
        search = { term, _ -> ExplorePage(store.search(term), false) },
        searchProviders = if (main == null) catalogAddons.filter { addon -> addon.catalogs.any(AddonCatalog::searchable) }
            .map { SearchProviderOption(it.address, it.name, it.manifest.text("logo")) } else emptyList(),
        scopedProvider = main?.let { SearchProviderOption(it.address, it.name, it.manifest.text("logo")) },
        scopedSearch = if (main == null) ({ term, _, keys, order -> ExplorePage(store.search(term, keys, providerOrder = order), false) }) else null,
        open = open) { _, openSearch ->
        val state = rememberLazyListState()
        val featured by produceState<List<AddonMedia>?>(null, rows, genre, year) {
            value = null
            for (row in rows.take(4)) {
                val titles = loadAddonShelf(store, row, genre, year)
                if (!titles.isNullOrEmpty()) {
                    value = titles.take(5)
                    return@produceState
                }
            }
            value = emptyList()
        }
        CatalogBrowseFrame(state, heroAtTop = rows.isNotEmpty(), actions = {
            ExploreCatalogSelector(ExploreMode.stremio, pickMode) {
                if (!picker && available.isNotEmpty()) {
                    Text(appStringResource(R.string.stremio_main_catalog), style = MaterialTheme.typography.titleSmall)
                    ExploreInlineChoices(listOf("" to appStringResource(R.string.stremio_all_catalogs)) + mainOptions.map { it.streamOrigin to it.name },
                        main?.streamOrigin.orEmpty()) { store.setMainCatalog(it.ifBlank { null }) }
                    if (main != null && (main.catalogs.none { it.searchable && it.requiredOptions.all { option -> option == "search" } })) {
                        Text(appStringResource(R.string.stremio_catalog_browse_only), style = MaterialTheme.typography.bodySmall)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (picker) item {
                        CatalogChoiceChip(filter == "Catalog", { filter = "Catalog" },
                            label = { Text(main?.name ?: appStringResource(R.string.stremio_main_catalog)) })
                    }
                    if (picker || genres.isNotEmpty()) item {
                        CatalogChoiceChip(filter == "Genre", { filter = "Genre" }, label = { Text(genre ?: "All genres") })
                    }
                    if (picker || years.isNotEmpty()) item {
                        CatalogChoiceChip(filter == "Year", { filter = "Year" }, label = { Text(year ?: "Year") })
                    }
                }
                if (picker && filter == "Catalog") {
                    ExploreInlineChoices(listOf("" to appStringResource(R.string.stremio_all_catalogs)) +
                        mainOptions.map { it.streamOrigin to it.name }, main?.streamOrigin.orEmpty()) {
                        store.setMainCatalog(it.ifBlank { null })
                    }
                    if (main != null && main.catalogs.none { it.searchable && it.requiredOptions.all { option -> option == "search" } }) {
                        Text(appStringResource(R.string.stremio_catalog_browse_only), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (if (picker) filter == "Year" else years.isNotEmpty() && (filter == "Year" || genres.isEmpty())) {
                    YearChoices(listOf("" to "All years") + years.map { it to it }, year.orEmpty()) {
                        year = it.ifBlank { null }
                        if (year != null) genre = null
                    }
                } else if (picker || genres.isNotEmpty()) {
                    ExploreInlineChoices(listOf("" to "All genres") + genres.map { it to it }, genre.orEmpty()) {
                        genre = it.ifBlank { null }
                        if (genre != null) year = null
                    }
                }
            }
            CatalogSearchIcon(openSearch)
        }) { topPadding ->
            LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = topPadding, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (rows.isNotEmpty()) item(key = "stremio-hero") {
                    val hero = featured
                    when {
                        hero == null -> HomeHeroPlaceholder(usesTelevisionLayout())
                        hero.isEmpty() -> MissingCatalogHero()
                        else -> CatalogHero(hero.map { title ->
                            CatalogHeroSlide(title.item.title, title.item.bannerUrl ?: title.item.posterUrl,
                                mediaPresentationLabels(title.item), title.item.logoUrl)
                        }, artwork, usesTelevisionLayout(), heroActions.forItems { index: Int -> hero[index] })
                    }
                }
                if (rows.isEmpty()) item {
                    Text(appStringResource(R.string.app_text_no_titles_in_these_catalogs), Modifier.padding(horizontal = 16.dp))
                }
                if (continueWatching != null) item(key = "continue-watching") { continueWatching() }
                items(rows, key = CatalogRow::key) { row ->
                    AddonCatalogShelf(store, artwork, row, genre, year, open) { expanded = row.key }
                }
            }
        }
    }
}

private suspend fun loadAddonShelf(store: AddonRepository, row: CatalogRow, genre: String?, year: String?): List<AddonMedia>? =
    try { store.browse(row.addon, row.catalog, genre = genre, year = year) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

@Composable
private fun AddonCatalogShelf(
    store: AddonRepository,
    artwork: TmdbService,
    row: CatalogRow,
    genre: String?,
    year: String?,
    open: (AddonMedia) -> Unit,
    expand: () -> Unit,
) {
    var retry by remember { mutableIntStateOf(0) }
    var titles by remember(row, genre, year, retry) { mutableStateOf<List<AddonMedia>?>(null) }
    var failed by remember(row, genre, year, retry) { mutableStateOf(false) }
    LaunchedEffect(row, genre, year, retry) {
        titles = loadAddonShelf(store, row, genre, year)
        failed = titles == null
    }
    if (titles?.isEmpty() == true) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(row.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(row.addon.name, style = MaterialTheme.typography.bodySmall)
            }
            if (!titles.isNullOrEmpty()) ShelfViewAll(expand)
        }
        when {
            failed -> TextButton(onClick = { retry++ }, Modifier.padding(horizontal = 16.dp)) { Text(appStringResource(R.string.app_text_couldn_t_load_catalog_retry)) }
            titles == null -> CatalogShelfPlaceholder()
            else -> MediaHorizontalList(titles.orEmpty(), AddonMedia::key) { item ->
                AddonPoster(item, artwork, Modifier.width(122.dp), catalogCard = true) { open(item) }
            }
        }
    }
}

@Composable
private fun AddonPoster(title: AddonMedia, catalog: TmdbService, modifier: Modifier, catalogCard: Boolean = false, open: () -> Unit) {
    PosterCard(title.posterTitle(), catalog, overlay = false, modifier = modifier, catalogCard = catalogCard, open = open)
}


private fun AddonMedia.posterTitle() = TmdbTitle(
    0, type, item.title, item.posterUrl, item.bannerUrl, item.year?.toString().orEmpty(), item.description.orEmpty(),
)

@Composable
internal fun AddonExploreDetails(
    preview: AddonMedia,
    store: AddonRepository,
    artwork: TmdbService,
    downloads: DownloadRepository,
    history: HistoryRepository,
    close: () -> Unit,
    initialEpisodeToken: String? = null,
    preferredSeason: Int? = null,
    selectSeason: (Int) -> Unit = {},
    requestPlayback: (MediaItem, suspend () -> PlaybackLaunch?) -> Unit,
    requestResume: (HistoryItem) -> Unit,
    preference: QualityPreference,
    filter: QualityFilterMode,
    play: (PlaybackLaunch) -> Unit,
    download: (MediaItem, StreamResult) -> Unit,
    bookmarked: Boolean = false,
    bookmark: ((MediaItem, Boolean) -> Unit)? = null,
) {
    val downloaded = rememberDownloadEntries(downloads)
    var issue by remember(preview.key) { mutableStateOf<String?>(null) }
    var retry by remember(preview.key) { mutableIntStateOf(0) }
    val loaded by produceState<Pair<AddonMedia, List<AddonEpisode>>?>(null, preview.key, retry) {
        if (preview.item.kind == MediaKind.movie || preview.item.kind == MediaKind.livestream) {
            value = preview to emptyList()
            return@produceState
        }
        try { value = store.describe(preview) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { issue = "Couldn't load title details" }
    }
    val media = loaded?.first ?: preview
    val episodic = media.item.kind != MediaKind.movie && media.item.kind != MediaKind.livestream
    val episodes = loaded?.second.orEmpty().takeIf { episodic }.orEmpty()
    val item = media.item.copy(episodes = episodes.map(AddonEpisode::toMediaEpisode))
    val groups = episodes.groupBy { it.season ?: 0 }
    val recent by history.items.collectAsState()
    val resumePlayback = recent.resumeEntry(listOf(preview.item.url, item.url).distinct())
    var customSeason by remember(preview.key) { mutableStateOf(preferredSeason) }
    var seasonPicker by remember { mutableStateOf(false) }
    val (ascending, reverseOrder) = rememberEpisodeOrder()
    val season = customSeason?.takeIf(groups::containsKey) ?: groups.keys.sorted().firstOrNull { it > 0 } ?: groups.keys.firstOrNull()
    var resume by remember(preview.key, initialEpisodeToken) { mutableStateOf(initialEpisodeToken) }
    var downloadOptions by remember(preview.key) { mutableStateOf<DownloadSourceRequest?>(null) }
    var progressId by remember { mutableStateOf<Long?>(null) }
    var manageId by remember { mutableStateOf<Long?>(null) }

    val detailList = rememberLazyListState()
    val saveEpisodeScroll = rememberEpisodeScrollRestore(detailList, !groups[season].isNullOrEmpty())
    fun playVideo(video: AddonEpisode?) {
        if (video != null) saveEpisodeScroll()
        val episode = video?.toMediaEpisode()
        if (episode != null) selectSeason(episode.season)
        requestPlayback(episode?.let { episodeMediaItem(item, it) } ?: item) {
            val firstToken = episode?.url ?: media.id
            val completed = mutableSetOf<String>()
            var continuous: ContinuousProviderScan? = null
            val refresh: suspend (String, MediaEpisode?, StreamResult) -> List<StreamResult> = { token, ep, expired ->
                store.refreshSources(media, token, ep?.season, ep?.episode, expired)
            }
            val playback = resolveDirectPlayback(item, media.id, episode, downloads, preference, filter,
                chooseSource = true, refreshSources = refresh) { token, ep ->
                if (token != firstToken) store.allSources(media, token, ep?.season, ep?.episode)
                else {
                    val run = startProviderScan { emit ->
                        store.allSources(media, token, ep?.season, ep?.episode,
                            onProgress = { _, _, streams -> emit(streams) })
                    }
                    continuous = run
                    run?.first() ?: store.firstSources(media, token, ep?.season, ep?.episode, completed)
                }
            }
            if (playback == null || playback.stream.appLocalMedia) playback
            else if (continuous != null) playback.copy(autoLoadAdditionalSources = true, streamAdditionalSources = continuous?.let { it::updates })
            else playback.copy(
                streamAdditionalSources = { emit -> store.allSources(media, firstToken, episode?.season, episode?.episode,
                    excludedOrigins = completed, onProgress = { _, _, streams -> emit(streams) }) },
                autoLoadAdditionalSources = true,
            )
        }
    }

    fun downloadVideo(episode: AddonEpisode?) {
        val target = episode?.let { episodeMediaItem(item, it.toMediaEpisode()) } ?: item
        if (downloadOptions != null) return
        downloadOptions = DownloadSourceRequest(target.title) { publish ->
            store.allSources(media, episode?.id ?: media.id, episode?.season, episode?.episode,
                onProgress = { _, _, sources -> publish(target, orderSources(sources, preference, filter)) })
        }
    }

    LaunchedEffect(loaded, resume) {
        val token = resume ?: return@LaunchedEffect
        if (loaded == null) return@LaunchedEffect
        val video = episodes.firstOrNull { it.id == token }
        resume = null
        if (video == null) issue = "The saved episode is no longer listed"
        else { customSeason = video.season ?: 0; playVideo(video) }
    }

    DetailsScreenDialog(close) {
        val wide = usesTelevisionLayout() || maxWidth >= tabletLayoutWidth
        val inset = if (wide) 32.dp else 16.dp
        Column(Modifier.fillMaxSize()) {
            DetailNavigationBar(close, bookmarked) { bookmark?.invoke(item, !bookmarked) }
            val visible = groups[season].orEmpty()
            val television = usesTelevisionLayout()
            val movieOrLive = item.kind == MediaKind.movie || item.kind == MediaKind.livestream
            val showActions = resumePlayback != null || movieOrLive
            val primaryActions: @Composable () -> Unit = {
                Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val playAction: (() -> Unit)? = when {
                        resumePlayback != null -> ({
                            (resumePlayback.season ?: resumePlayback.item.playbackSeason)?.let(selectSeason)
                            requestResume(resumePlayback)
                        })
                        movieOrLive -> ({ playVideo(null) })
                        else -> visible.firstOrNull()?.let { episode -> { playVideo(episode) } }
                    }
                    if (television) TelevisionDetailActions(bookmarked, { bookmark?.invoke(item, !bookmarked) },
                        play = playAction, resume = resumePlayback)
                    else if (playAction != null) DetailPlayButton(resumePlayback, play = playAction)
                    if (item.kind == MediaKind.movie) {
                        DetailWatchProgress(resumePlayback)
                        DetailDownloadButton(downloaded.findForItem(item.url),
                            onStart = { downloadVideo(null) }, onManage = { manageId = it.id }, onProgress = { progressId = it.id },
                            modifier = if (television) Modifier.widthIn(min = 150.dp) else Modifier.fillMaxWidth())
                    }
                }
            }
            DetailContentLayout(state = detailList, overview = {
                item {
                    val heading: @Composable () -> Unit = {
                        DetailHeadingActions { Text(item.title, style = MaterialTheme.typography.headlineMedium) }
                        val meta = mediaPresentationLabels(item, tags = 0) + listOfNotNull(item.contentRating)
                        if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val image = item.bannerUrl?.takeIf(String::isNotBlank) ?: item.posterUrl.takeIf(String::isNotBlank)
                    if (wide) Box(if (television) Modifier else Modifier.padding(horizontal = inset)) { DetailHero(image, artwork, true, poster = item.posterUrl.takeIf(String::isNotBlank), heading = heading) }
                    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MobileDetailArtwork(image, artwork)
                        Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(6.dp)) { heading() }
                    }
                }
                if (television) item(key = "primary-actions", contentType = "actions") { primaryActions() }
                item {
                    Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        item.description?.takeIf(String::isNotBlank)?.let { ExpandableText(it) }
                        if (item.tags.isNotEmpty()) Text(item.tags.distinct().take(5).joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        issue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (loaded == null && issue == null) DetailMetadataPlaceholder()
                        if (loaded == null && issue != null) TextButton(onClick = { issue = null; retry++ }) { Text(appStringResource(R.string.setup_retry)) }
                    }
                }
                if (!television && showActions) item(key = "primary-actions", contentType = "actions") { primaryActions() }
            }, episodes = {
                if (visible.isNotEmpty()) {
                    item {
                        Row(Modifier.padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { seasonPicker = true }, modifier = Modifier.tvFocusHighlight()) {
                                Text(if (season != null && season > 0) appStringResource(R.string.ui_season_number, season) else "Specials")
                            }
                            OutlinedButton(onClick = reverseOrder, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(if (ascending) R.string.ui_oldest_first else R.string.ui_newest_first)) }
                        }
                    }
                    items(if (ascending) visible else visible.asReversed(), key = AddonEpisode::id) { video ->
                        val target = episodeMediaItem(item, video.toMediaEpisode())
                        val entry = downloaded.findForItem(target.url)
                        Box(Modifier.padding(horizontal = inset)) {
                            DetailEpisodeRow(listOfNotNull(video.episode?.let { "$it." }, video.name).joinToString(" "),
                                video.thumbnail ?: item.bannerUrl, null, artwork, play = { playVideo(video) },
                                watchHistory = history.progressFor(target), focusKey = video.id) {
                                DetailDownloadButton(entry, onStart = { downloadVideo(video) },
                                    onManage = { manageId = it.id }, onProgress = { progressId = it.id }, iconOnly = true)
                            }
                        }
                    }
                }
            })
        }
    }
    if (seasonPicker) SeasonPicker(groups.keys.sorted().map { TmdbSeason(it, if (it > 0) "Season $it" else "Specials") }, season,
        close = { seasonPicker = false }) { customSeason = it.number; selectSeason(it.number) }
    downloadOptions?.let { request ->
        DownloadSourcePickerDialog(request, close = { downloadOptions = null }) { target, chosen ->
            downloadOptions = null
            download(target, chosen)
        }
    }
    DownloadEntryDialogs(downloads, downloaded.firstOrNull { it.id == progressId }, downloaded.firstOrNull { it.id == manageId },
        closeProgress = { progressId = null }, closeManage = { manageId = null },
        play = { target, stream -> play(PlaybackLaunch(target, stream)) })
}
