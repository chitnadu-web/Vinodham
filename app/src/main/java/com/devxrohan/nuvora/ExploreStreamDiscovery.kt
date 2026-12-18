package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal class ExploreDiscoveryCache {
    private val results = android.util.LruCache<List<Any?>, DiscoveryResult>(24)

    fun read(key: List<Any?>): DiscoveryResult? = results.get(key)?.takeIf {
        android.os.SystemClock.elapsedRealtime() - it.savedAt < 10 * 60_000L
    }

    fun write(key: List<Any?>, result: DiscoveryResult) { results.put(key, result) }
}

internal data class DiscoveryResult(
    val streams: List<StreamResult> = emptyList(),
    val message: String? = null,
    val nuvioTitle: TmdbTitle? = null,
    val stremioMedia: AddonMedia? = null,
    val savedAt: Long = android.os.SystemClock.elapsedRealtime(),
)

internal val LocalExploreDiscoveryCache = staticCompositionLocalOf<ExploreDiscoveryCache> {
    error("Explore discovery requires a session cache")
}

internal data class DiscoveryEpisodes(
    val seasons: List<Int>,
    val season: Int?,
    val episodes: List<MediaEpisode>,
    val episode: MediaEpisode?,
    val selectSeason: (Int) -> Unit,
    val selectEpisode: (MediaEpisode) -> Unit,
)

@Composable
internal fun rememberDiscoveryEpisodes(
    owner: String,
    titleKey: String,
    seasons: List<Int>,
    defaultSeason: Int?,
    defaultEpisode: String?,
    episodes: (Int?) -> List<MediaEpisode>,
): DiscoveryEpisodes {
    var chosenSeason by rememberSaveable(owner, titleKey) { mutableStateOf<Int?>(null) }
    val season = chosenSeason?.takeIf { it in seasons } ?: defaultSeason
    val entries = episodes(season)
    var chosenEpisode by rememberSaveable(owner, titleKey, season) { mutableStateOf<String?>(null) }
    val episode = entries.firstOrNull { it.url == (chosenEpisode ?: defaultEpisode) } ?: entries.firstOrNull()
    return DiscoveryEpisodes(seasons, season, entries, episode, { chosenSeason = it }, { chosenEpisode = it.url })
}

@Composable
private fun DiscoveryEpisodeControls(selection: DiscoveryEpisodes) {
    var seasonPicker by remember { mutableStateOf(false) }
    val season = selection.season
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (season != null) {
            val currentLabel = discoverySeasonLabel(season)
            if (selection.seasons.size > 1) {
                OutlinedButton(onClick = { seasonPicker = true }, modifier = Modifier.tvFocusHighlight()) {
                    Text(currentLabel)
                }
                if (seasonPicker) ChoiceDialog(
                    currentLabel, selection.seasons.map { it.toString() to discoverySeasonLabel(it) },
                    season.toString(), { seasonPicker = false },
                ) { value ->
                    value.toIntOrNull()?.let(selection.selectSeason)
                    seasonPicker = false
                }
            } else Text(currentLabel, style = MaterialTheme.typography.labelLarge)
        }
        selection.episode?.let { StreamEpisodePicker(selection.episodes, it, selection.selectEpisode) }
    }
}

@Composable
private fun discoverySeasonLabel(season: Int): String =
    if (season > 0) appStringResource(R.string.ui_season_number, season) else "Specials"

@Composable
private fun StreamDiscoveryCard(
    name: String,
    artwork: TmdbService,
    streams: List<StreamResult>,
    loading: Boolean,
    emptyMessage: String,
    icon: (StreamResult) -> String?,
    requested: Boolean,
    find: (() -> Unit)?,
    selection: DiscoveryEpisodes?,
    play: (StreamResult) -> Unit,
) {
    SourceSectionCard(name, streams.size.takeIf { it > 0 }?.toString()) {
        selection?.let { DiscoveryEpisodeControls(it) }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!loading && find != null && streams.isEmpty()) {
            OutlinedButton(onClick = find, modifier = Modifier.tvFocusHighlight()) {
                Text(if (requested) appStringResource(R.string.setup_retry) else name)
            }
        }
        if (!loading && streams.isEmpty() && (requested || find == null)) {
            Text(emptyMessage, style = MaterialTheme.typography.bodyMedium)
        }
        if (streams.isNotEmpty()) LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(streams, key = { it.url + "\u0000" + it.headers.toSortedMap() }) { stream ->
                val label = playerSourceLabel(stream)
                Surface(onClick = { play(stream) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).tvFocusHighlight(),
                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProviderBadge(stream.providerName, icon(stream), artwork, Modifier.size(36.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(label.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall)
                            StreamFormatBadges(stream, artwork, size = label.size)
                        }
                        Icon(painterResource(R.drawable.ic_action_play), null, Modifier.size(17.dp))
                    }
                }
            }
        }
    }
}

internal fun catalogSourceEpisode(season: TmdbSeason, episode: TmdbEpisode) = MediaEpisode(
    name = episode.name, url = "${season.number}:${episode.number}", season = season.number, episode = episode.number,
    description = episode.overview, posterUrl = episode.still, headers = emptyMap(), rating = null,
    runtime = episode.runtime, airDate = episode.airDate, airedAt = null, dubStatus = DubStatus.none,
    playbackPolicy = null, streams = emptyList(),
)

@Composable
internal fun StreamEpisodePicker(
    episodes: List<MediaEpisode>,
    selected: MediaEpisode,
    select: (MediaEpisode) -> Unit,
) {
    if (episodes.size <= 1) {
        Text(discoveryEpisodeLabel(selected), maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.tvFocusHighlight()) {
        Text(discoveryEpisodeLabel(selected), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (open) ChoiceDialog(appStringResource(R.string.ui_episodes),
        episodes.map { it.url to discoveryEpisodeLabel(it) }, selected.url, { open = false }) { token ->
        episodes.firstOrNull { it.url == token }?.let(select)
        open = false
    }
}

private fun discoveryEpisodeLabel(episode: MediaEpisode): String =
    if (episode.episode > 0) "E${episode.episode} · ${episode.name}" else episode.name

@Composable
internal fun rememberNuvioDetailSources(
    title: TmdbTitle,
    item: MediaItem,
    selection: DiscoveryEpisodes?,
    store: NuvioRepository,
    runtime: NuvioRuntime,
    artwork: TmdbService,
    key: String,
    foreground: Boolean,
    play: (PlaybackLaunch) -> Unit,
): @Composable () -> Unit {
    val repos by store.repositories.collectAsState()
    val scrapers = remember(repos, title.kind) { repos.sourceScrapers(title.kind) }
    val episode = selection?.episode
    val cache = LocalExploreDiscoveryCache.current
    val scraperVersions = remember(scrapers) { scrapers.map { (repo, scraper) -> repo.url to scraper } }
    fun cacheKeyFor(target: MediaEpisode?) = listOf("nuvio", title.key, target?.url, scraperVersions, key)
    val cacheKey = cacheKeyFor(episode)
    var request by remember(cacheKey) { mutableIntStateOf(0) }
    var handled by remember(cacheKey) { mutableIntStateOf(0) }
    var result by remember(cacheKey) { mutableStateOf(cache.read(cacheKey)) }
    var loading by remember(cacheKey) { mutableStateOf(false) }
    fun publish(value: DiscoveryResult) {
        result = value
        cache.write(cacheKey, value)
    }
    suspend fun sources(mapped: TmdbTitle, target: MediaEpisode?, report: (NuvioSourceProgress) -> Unit = {}): List<StreamResult> =
        scanNuvioSources(scrapers, onProgress = report) { (repo, scraper) ->
            runtime.sources(store.code(repo, scraper), scraper, mapped, target?.season, target?.episode,
                store.options(repo, scraper), key, interactive = true)
        }
    val waitingEpisode = title.kind == "tv" && episode == null
    LaunchedEffect(cacheKey, request, foreground, waitingEpisode) {
        if (!foreground || waitingEpisode || scrapers.isEmpty() || request == handled) return@LaunchedEffect
        handled = request
        loading = true
        try {
            val mapped = result?.nuvioTitle ?: artwork.resolveNuvioTitle(title, key)
            if (mapped == null) publish(DiscoveryResult(message = "Couldn't match this title to TMDB."))
            else sources(mapped, episode) { progress ->
                val playable = progress.streams.filter(StreamResult::canPlayInApp)
                if (playable.isNotEmpty() || !progress.running) {
                    publish(DiscoveryResult(playable, progress.emptyMessage(), nuvioTitle = mapped))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (result?.streams.isNullOrEmpty()) publish(DiscoveryResult(message = "Couldn't load Nuvio links."))
        } finally { loading = false }
    }
    val streams = result?.streams.orEmpty()
    return {
        StreamDiscoveryCard("Find in Nuvio", artwork, streams,
        foreground && loading,
        result?.message ?: when {
            scrapers.isEmpty() -> "No enabled Nuvio scrapers support this title."
            waitingEpisode -> "Select an episode to find Nuvio links."
            else -> "No playable Nuvio links found."
        },
        icon = { stream -> scrapers.firstOrNull { it.second.name == stream.providerName }?.second?.iconUrl },
        requested = result != null,
        find = if (scrapers.isNotEmpty() && !waitingEpisode) ({ request++ }) else null,
        selection = selection,
    ) { picked ->
        val mapped = result?.nuvioTitle ?: return@StreamDiscoveryCard
        val base = item.copy(syncData = item.syncData + ("nuvoraDiscovery" to "nuvio"))
        val target = episode?.let { episodeMediaItem(base, it) } ?: base
        play(PlaybackLaunch(target, picked, streams, initialEpisode = episode,
            episodeListComplete = false,
            refreshSources = { ep, _ -> sources(mapped, ep ?: episode) },
            resolveEpisodeSources = if (episode != null) ({ ep ->
                val targetKey = cacheKeyFor(ep)
                cache.read(targetKey)?.streams?.takeIf { it.isNotEmpty() } ?: run {
                    sources(mapped, ep).filter(StreamResult::canPlayInApp).also {
                        if (it.isNotEmpty()) cache.write(targetKey, DiscoveryResult(it, nuvioTitle = mapped))
                    }
                }
            }) else null,
        ))
        }
    }
}

@Composable
internal fun rememberStremioDetailSources(
    item: MediaItem,
    selection: DiscoveryEpisodes?,
    store: AddonRepository,
    artwork: TmdbService,
    foreground: Boolean,
    existingMedia: AddonMedia? = null,
    catalogTitle: TmdbTitle? = null,
    apiKey: String = "",
    language: String = "",
    play: (PlaybackLaunch) -> Unit,
): @Composable () -> Unit {
    val installed by store.installed.collectAsState()
    val addons = remember(installed) { installed.filter { it.enabled && it.hasResource("stream") } }
    val episode = selection?.episode
    val episodic = item.kind !in setOf(MediaKind.movie, MediaKind.livestream)
    val waitingEpisode = episodic && episode == null
    val cache = LocalExploreDiscoveryCache.current
    val addonVersions = remember(addons) {
        addons.map { it.address to it.manifest.optString("version") }
    }
    fun cacheKeyFor(target: MediaEpisode?) =
        listOf("stremio", item.url, target?.url, target?.season, target?.episode, addonVersions, apiKey, language)
    val cacheKey = cacheKeyFor(episode)
    var request by remember(cacheKey) { mutableIntStateOf(0) }
    var handled by remember(cacheKey) { mutableIntStateOf(0) }
    var result by remember(cacheKey) { mutableStateOf(cache.read(cacheKey)) }
    var loading by remember(cacheKey) { mutableStateOf(false) }
    fun publish(media: AddonMedia, streams: List<StreamResult>) {
        val value = DiscoveryResult(streams.filter(StreamResult::canPlayInApp), stremioMedia = media)
        result = value
        cache.write(cacheKey, value)
    }
    fun token(media: AddonMedia, ep: MediaEpisode?): String =
        if (existingMedia != null) ep?.url ?: media.id
        else if (ep == null) media.id else "${media.id}:${ep.season}:${ep.episode}"
    LaunchedEffect(cacheKey, request, foreground, waitingEpisode) {
        if (!foreground || waitingEpisode || addons.isEmpty() || request == handled) return@LaunchedEffect
        handled = request
        loading = true
        try {
            val media = result?.stremioMedia ?: existingMedia ?: run {
                val title = catalogTitle ?: return@LaunchedEffect
                val mapped = if (title.anilist && title.playbackTmdbId == null) {
                    try { artwork.resolveNuvioTitle(title, apiKey) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                } else title
                val imdb = item.imdbId ?: mapped?.let {
                    try { artwork.catalogImdbId(it, apiKey, language) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
                val tmdb = mapped?.playbackTmdbId ?: item.tmdbId
                val id = imdb ?: tmdb?.let { "tmdb:$it" } ?: "anilist:${title.id}"
                AddonMedia(addons.first(), if (!episodic) "movie" else if (title.anilist && imdb == null && tmdb == null) "anime" else "series",
                    id, item.copy(imdbId = imdb, tmdbId = tmdb))
            }
            val found = withTimeoutOrNull(25_000L) {
                store.allSources(media, token(media, episode), episode?.season, episode?.episode,
                    onProgress = { _, _, partial ->
                        if (partial.any(StreamResult::canPlayInApp)) publish(media, partial)
                    })
            }
            if (found != null) publish(media, found)
            else if (result == null) publish(media, emptyList())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (result?.streams.isNullOrEmpty()) {
                val failure = DiscoveryResult(message = "Couldn't load Stremio links.")
                result = failure
                cache.write(cacheKey, failure)
            }
        } finally { loading = false }
    }
    val streams = result?.streams.orEmpty()
    return {
        StreamDiscoveryCard("Find in Stremio", artwork, streams, foreground && loading,
        result?.message ?: when {
            addons.isEmpty() -> "No enabled Stremio streaming add-ons."
            waitingEpisode -> "Select an episode to find Stremio links."
            else -> "No playable Stremio links found."
        },
        icon = { stream -> addons.firstOrNull { it.streamOrigin == stream.addonOrigin }?.manifest?.text("logo") },
        requested = result != null,
        find = if (addons.isNotEmpty() && !waitingEpisode) ({ request++ }) else null,
        selection = selection,
    ) { picked ->
        val media = result?.stremioMedia ?: return@StreamDiscoveryCard
        val base = if (existingMedia != null) item else item.copy(imdbId = media.item.imdbId, tmdbId = media.item.tmdbId,
            syncData = item.syncData + ("nuvoraDiscovery" to "stremio"))
        val target = episode?.let { episodeMediaItem(base, it) } ?: base
        play(PlaybackLaunch(target, picked, streams, initialEpisode = episode,
            episodeListComplete = existingMedia != null,
            refreshSources = { ep, expired ->
                val selected = ep ?: episode
                store.refreshSources(media, token(media, selected), selected?.season, selected?.episode, expired)
            },
            resolveEpisodeSources = if (episode != null) ({ ep ->
                val targetKey = cacheKeyFor(ep)
                cache.read(targetKey)?.streams?.takeIf { it.isNotEmpty() } ?: run {
                    store.allSources(media, token(media, ep), ep.season, ep.episode)
                        .filter(StreamResult::canPlayInApp).also {
                            if (it.isNotEmpty()) cache.write(targetKey, DiscoveryResult(it, stremioMedia = media))
                        }
                }
            }) else null,
        ))
        }
    }
}
