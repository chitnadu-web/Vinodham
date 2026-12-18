package com.devxrohan.nuvora

import android.net.Uri
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lingjhf.vlc_player.NativePlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class PlayerPanelTab(val label: String) {
    Sources("Sources"),
    Tracks("Tracks"),
    Quality("Quality"),
    Audio("Audio"),
    Subtitles("Subtitles"),
    Episodes("Episodes"),
    Files("Files"),
}

private enum class SubtitleSubPage { Main, SearchOnline, Style }

@Composable
internal fun PlayerSidePanel(
    initialTab: PlayerPanelTab,
    episodeMotion: AnimatedVisibilityScope?,
    item: MediaItem,
    data: PlayerPanelData,
    playbackState: NativePlaybackState,
    onPickQuality: (Int?) -> Unit,
    onFindMoreSources: (() -> Unit)?,
    loadingAdditionalSources: Boolean = false,
    audioTracks: List<Pair<Int, String>>,
    subtitleTracks: List<Pair<Int, String>>,
    sidecarTracks: List<SidecarTrack>,
    activeStream: StreamResult,
    selectedSidecar: SidecarTrack?,
    sidecarLoading: Boolean,
    onPickSidecar: (SidecarTrack) -> Unit,
    artwork: TmdbService,
    episodeProgress: (MediaEpisode) -> EpisodeWatchState,
    settings: SettingsState,
    settingsRepository: SettingsRepository,
    subtitleSearch: SubtitleSearchService,
    onPickSource: (Int) -> Unit,
    onPickAudio: (Int) -> Unit,
    onPickSubtitle: (Int) -> Unit,
    onOpenLocalSubtitle: () -> Unit,
    onApplySubtitleUri: (Uri) -> Unit,
    onStepAudioDelay: (Long?) -> Unit,
    onStepSubtitleDelay: (Long?) -> Unit,
    onPickEpisode: (MediaEpisode) -> Unit,
    torrentInfo: TorrentPlaybackInfo?,
    torrentStatus: TorrentStatus?,
    onPickTorrentFile: (TorrentMediaFile) -> Unit,
    onClose: () -> Unit,
) {
    val currentEpisode = data.currentEpisode
    val season = currentEpisode?.season ?: item.playbackSeason
    val episodes = remember(data.episodes, season) {
        data.episodes.filter { season == null || it.season == season }
    }
    val qualityLadder = data.qualityLadder
    val qualityPick = data.qualityPick
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var subPage by remember(initialTab) { mutableStateOf(SubtitleSubPage.Main) }
    var searchFromSources by remember(initialTab) { mutableStateOf(false) }
    val panelFocus = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    val metrics = PlayerPanelMetrics.forTelevision(remote)
    val panelRowShape = MaterialTheme.shapes.small
    val subtitlesState = rememberLazyListState()
    val onlineFocus = remember { FocusRequester() }
    val styleFocus = remember { FocusRequester() }
    val embeddedSubtitles = remember(subtitleTracks) { subtitleTracks.filter { it.first >= 0 } }
    val rawTarget = remember(item, currentEpisode, activeStream) { SubtitleSearchTarget.from(item, currentEpisode, activeStream) }
    val showAddonSubtitles = selectedTab == PlayerPanelTab.Sources || selectedTab == PlayerPanelTab.Subtitles
    val target by produceState(rawTarget, rawTarget, showAddonSubtitles) {
        value = rawTarget
        if (showAddonSubtitles && !activeStream.appLocalMedia && item.kind != MediaKind.livestream) {
            value = subtitleSearch.resolveTarget(rawTarget, item, artwork, settings)
        }
    }
    val addonSubtitles by produceState(emptyList<SidecarTrack>(), target, showAddonSubtitles) {
        value = emptyList()
        if (!showAddonSubtitles || activeStream.appLocalMedia || item.kind == MediaKind.livestream) return@produceState
        try {
            value = subtitleSearch.addonTracks(target)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { }
    }
    val linkedSubtitles = remember(sidecarTracks, addonSubtitles) { (sidecarTracks + addonSubtitles).distinctBy(SidecarTrack::url) }
    var restorePage by remember { mutableStateOf<SubtitleSubPage?>(null) }
    fun backToSubtitles() {
        if (searchFromSources) {
            searchFromSources = false
            selectedTab = PlayerPanelTab.Sources
        } else restorePage = subPage
        subPage = SubtitleSubPage.Main
    }
    LaunchedEffect(selectedTab, remote) {
        if (remote && selectedTab == PlayerPanelTab.Subtitles && subPage == SubtitleSubPage.Main) panelFocus.requestFocus()
    }
    LaunchedEffect(restorePage, subPage, remote) {
        val target = restorePage ?: return@LaunchedEffect
        if (subPage != SubtitleSubPage.Main) return@LaunchedEffect
        if (remote) {
            subtitlesState.scrollToItem(1 + embeddedSubtitles.size.coerceAtLeast(1) + linkedSubtitles.size)
            withFrameNanos { }
            if (target == SubtitleSubPage.SearchOnline) onlineFocus.requestFocus() else styleFocus.requestFocus()
        }
        restorePage = null
    }

    if (selectedTab == PlayerPanelTab.Sources || selectedTab == PlayerPanelTab.Tracks) {
        PlayerSelectionDialog(
            sourcesMode = selectedTab == PlayerPanelTab.Sources,
            data = data, playbackState = playbackState, artwork = artwork, audioTracks = audioTracks,
            subtitleTracks = embeddedSubtitles, sidecarTracks = linkedSubtitles, selectedSidecar = selectedSidecar,
            onFindMoreSources = onFindMoreSources, loadingAdditionalSources = loadingAdditionalSources, onPickSource = onPickSource, onPickQuality = onPickQuality,
            onPickAudio = onPickAudio, onPickSubtitle = onPickSubtitle, onPickSidecar = onPickSidecar,
            onOpenLocalSubtitle = onOpenLocalSubtitle,
            onSearchSubtitles = {
                searchFromSources = true
                subPage = SubtitleSubPage.SearchOnline
                selectedTab = PlayerPanelTab.Subtitles
            },
            onClose = onClose,
            subtitleSettings = { modifier ->
                SubtitleStylePanel(settings, settingsRepository, modifier) {
                    DelayStepperRow("Subtitle delay", playbackState.subtitleDelay, onStepSubtitleDelay)
                }
            },
        )
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val episodePanel = selectedTab == PlayerPanelTab.Episodes
        if (episodePanel) {
            val scrimMotion = episodeMotion?.let { motion ->
                with(motion) { Modifier.animateEnterExit(fadeIn(tween(220)), fadeOut(tween(175))) }
            } ?: Modifier
            Box(Modifier.matchParentSize().then(scrimMotion).background(Brush.horizontalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = .35f)),
            )))
        } else if (remote) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .46f)))
        }
        val side = remote || episodePanel
        val panelWidth = if (remote) maxOf(maxWidth * .62f, 380.dp).coerceAtMost(maxWidth)
            else (maxWidth * .45f).coerceIn(minOf(240.dp, maxWidth), minOf(360.dp, maxWidth))
        if (side) {
            Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(maxWidth - panelWidth)
                .focusProperties { canFocus = false }.clickable(onClickLabel = appStringResource(R.string.app_text_close_options), onClick = onClose))
        }
        val panel = if (side) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(panelWidth) else Modifier.fillMaxSize()
        val drawerMotion = episodeMotion?.let { motion ->
            with(motion) {
                Modifier.animateEnterExit(
                    slideInHorizontally(tween(220)) { it },
                    slideOutHorizontally(tween(175)) { it },
                )
            }
        } ?: Modifier
        Surface(
            modifier = if (remote && !episodePanel) panel.pageEntrance(selectedTab to subPage) else panel.then(drawerMotion),
            color = if (remote) Color(0xFF151619) else Color(0xFF10141D),
            contentColor = Color.White,
            tonalElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxSize().focusGroup().statusBarsPadding().navigationBarsPadding().padding(metrics.panelPadding)) {
                if (selectedTab == PlayerPanelTab.Subtitles && subPage != SubtitleSubPage.Main) {
                    val title = if (subPage == SubtitleSubPage.SearchOnline) "Search subtitles" else "Subtitle style"
                    PlayerPanelPage(title, metrics.divider, ::backToSubtitles, onClose) {
                        when (subPage) {
                            SubtitleSubPage.SearchOnline -> SubtitleOnlineSearchView(
                                target = target,
                                settings = settings,
                                settingsRepository = settingsRepository,
                                service = subtitleSearch,
                                onApply = { uri ->
                                    onApplySubtitleUri(uri)
                                    subPage = SubtitleSubPage.Main
                                    onClose()
                                },
                            )
                            SubtitleSubPage.Style -> SubtitleStylePanel(settings, settingsRepository)
                            SubtitleSubPage.Main -> Unit
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(selectedTab.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (selectedTab != PlayerPanelTab.Episodes) IconButton(onClick = onClose, modifier = Modifier.focusRequester(panelFocus).tvFocusHighlight()) {
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_action_back), appStringResource(R.string.setup_previous), tint = Color.White)
                        }
                    }
                    HorizontalDivider(color = metrics.divider)
                    Spacer(Modifier.height(8.dp))
                    when (selectedTab) {
                        PlayerPanelTab.Tracks, PlayerPanelTab.Sources -> Unit
                        PlayerPanelTab.Quality -> {
                            val picked = qualityPick?.let { cap ->
                                qualityLadder.firstOrNull { it <= cap } ?: qualityLadder.lastOrNull()
                            }
                            val playing = playbackState.videoHeight.takeIf { it > 0 }?.let { height ->
                                qualityLadder.minByOrNull { kotlin.math.abs(it - height) }
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                item {
                                    QualityRow(
                                        label = if (qualityPick == null && playing != null) "Auto · ${hlsQualityLabel(playing)}"
                                        else "Auto",
                                        selected = qualityPick == null,
                                        open = { onPickQuality(null) },
                                    )
                                }
                                items(qualityLadder, key = { it }) { height ->
                                    QualityRow(hlsQualityLabel(height), picked == height) { onPickQuality(height) }
                                }
                            }
                        }
                        PlayerPanelTab.Audio -> LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val listed = audioTracks.filter { it.first >= 0 }
                            if (listed.isEmpty()) item { Text(appStringResource(R.string.app_text_no_audio_tracks_reported), color = Color.White.copy(alpha = 0.7f)) }
                            items(listed, key = { it.first }) { (id, label) ->
                                val active = playbackState.audioTrack == id
                                ListItem(
                                    headlineContent = { Text(label, color = Color.White) },
                                    trailingContent = { if (active) Text(appStringResource(R.string.app_text_on), color = MaterialTheme.colorScheme.primary) },
                                    colors = ListItemDefaults.colors(containerColor = if (active) Color.White.copy(alpha = 0.12f) else Color.Transparent),
                                    modifier = Modifier.tvFocusHighlight(panelRowShape).clickable { onPickAudio(id) },
                                )
                            }
                            item {
                                Spacer(Modifier.height(10.dp))
                                DelayStepperRow("Audio delay", playbackState.audioDelay, onStepAudioDelay)
                            }
                        }
                        PlayerPanelTab.Subtitles -> LazyColumn(state = subtitlesState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            item {
                                val off = playbackState.subtitleTrack < 0 && selectedSidecar == null
                                ListItem(
                                    headlineContent = { Text(appStringResource(R.string.app_text_off), color = Color.White) },
                                    trailingContent = { if (off) Text(appStringResource(R.string.app_text_on), color = MaterialTheme.colorScheme.primary) },
                                    colors = ListItemDefaults.colors(containerColor = if (off) Color.White.copy(alpha = 0.12f) else Color.Transparent),
                                    modifier = Modifier.tvFocusHighlight(panelRowShape).clickable { onPickSubtitle(-1) },
                                )
                            }
                            if (embeddedSubtitles.isEmpty()) item { Text(appStringResource(R.string.app_text_no_embedded_subtitles), color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                            items(embeddedSubtitles, key = { it.first }) { (id, label) ->
                                val active = selectedSidecar == null && playbackState.subtitleTrack == id
                                ListItem(
                                    headlineContent = { Text(label, color = Color.White) },
                                    trailingContent = { if (active) Text(appStringResource(R.string.app_text_on), color = MaterialTheme.colorScheme.primary) },
                                    colors = ListItemDefaults.colors(containerColor = if (active) Color.White.copy(alpha = 0.12f) else Color.Transparent),
                                    modifier = Modifier.tvFocusHighlight(panelRowShape).clickable { onPickSubtitle(id) },
                                )
                            }
                            items(linkedSubtitles, key = { "file:${it.url}" }) { track ->
                                val active = selectedSidecar == track
                                ListItem(
                                    headlineContent = { Text(track.label.ifBlank { "Subtitle file" }, color = Color.White) },
                                    supportingContent = if (track.language.isNullOrBlank()) null else ({ Text(track.language) }),
                                    trailingContent = {
                                        if (active) Text(appStringResource(if (sidecarLoading) R.string.ui_loading else R.string.ui_action_on), color = MaterialTheme.colorScheme.primary)
                                    },
                                    colors = ListItemDefaults.colors(containerColor = if (active) Color.White.copy(alpha = 0.12f) else Color.Transparent),
                                    modifier = Modifier.tvFocusHighlight(panelRowShape).clickable { onPickSidecar(track) },
                                )
                            }
                            item {
                                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color.White.copy(alpha = 0.14f))
                                ListItem(
                                    headlineContent = { Text(appStringResource(R.string.app_text_load_subtitle_file), color = Color.White) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier.tvFocusHighlight(panelRowShape).clickable(onClick = onOpenLocalSubtitle),
                                )
                                ListItem(
                                    headlineContent = { Text(appStringResource(R.string.app_text_search_subtitles_online), color = Color.White) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier.focusRequester(onlineFocus).tvFocusHighlight(panelRowShape).clickable { subPage = SubtitleSubPage.SearchOnline },
                                )
                                ListItem(
                                    headlineContent = { Text(appStringResource(R.string.app_text_subtitle_style), color = Color.White) },
                                    supportingContent = { Text("Size ${settings.subtitleSize} · Raise ${(settings.subtitleRaise * 100).toInt()}%", color = Color.White.copy(alpha = 0.7f)) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier.focusRequester(styleFocus).tvFocusHighlight(panelRowShape).clickable { subPage = SubtitleSubPage.Style },
                                )
                                Spacer(Modifier.height(6.dp))
                                DelayStepperRow("Subtitle delay", playbackState.subtitleDelay, onStepSubtitleDelay)
                            }
                        }
                        PlayerPanelTab.Files -> torrentInfo?.let { info ->
                            PlayerTorrentFilesTab(info, torrentStatus) { file ->
                                onClose()
                                onPickTorrentFile(file)
                            }
                        }
                        PlayerPanelTab.Episodes -> PlayerEpisodesTab(
                            episodes, currentEpisode, item, artwork, episodeProgress,
                            focusCurrent = initialTab == PlayerPanelTab.Episodes,
                            onPick = onPickEpisode,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DelayStepperRow(label: String, delayUs: Long, onStep: (Long?) -> Unit) {
    val ms = delayUs / 1000L
    val sign = if (ms >= 0) "+" else "-"
    val magnitude = kotlin.math.abs(ms)
    val formatted = if (magnitude < 1000L) "$sign${magnitude}ms"
    else String.format(java.util.Locale.getDefault(), "%s%.1fs", sign, magnitude / 1000.0)
    PlayerStepperRow(
        label, formatted,
        decrease = { onStep(-100_000L) },
        increase = { onStep(100_000L) },
        reset = if (delayUs != 0L) ({ onStep(null) }) else null,
        decreaseCoarse = { onStep(-500_000L) },
        increaseCoarse = { onStep(500_000L) },
    )
}

@Composable
private fun SubtitleOnlineSearchView(
    target: SubtitleSearchTarget,
    settings: SettingsState,
    settingsRepository: SettingsRepository,
    service: SubtitleSearchService,
    onApply: (Uri) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by remember(target) { mutableStateOf(target.title) }
    var loading by remember { mutableStateOf(false) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<OnlineSubtitle>?>(null) }
    var searchTrigger by remember(target) { mutableIntStateOf(0) }
    var submitted by remember(target) { mutableStateOf<SubtitleSearchTarget?>(target) }

    fun runSearch() {
        if (query.isBlank()) return
        submitted = target.withQuery(query)
        searchTrigger++
    }

    LaunchedEffect(submitted, searchTrigger, settings.subtitleLanguage) {
        val request = submitted ?: return@LaunchedEffect
        loading = true
        error = null
        results = null
        try {
            results = service.search(request, settings.subtitleLanguage, settings).results
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = e.message ?: "Subtitle search failed"
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(appStringResource(R.string.app_text_title_or_release)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { runSearch() }),
            trailingIcon = {
                TextButton(onClick = ::runSearch, enabled = !loading) { Text(appStringResource(R.string.nuvora_search)) }
            },
            modifier = Modifier.fillMaxWidth().remoteTextField(),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(playerLanguages, key = { it.first }) { (code, name) ->
                CatalogChoiceChip(
                    selected = settings.subtitleLanguage == code,
                    onClick = { settingsRepository.setSubtitleLanguage(code) },
                    label = { Text(name) },
                )
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = Color(0xFFEF9A9A)) }
        val list = results
        if (list != null && list.isEmpty() && !loading) {
            Text(appStringResource(R.string.app_text_no_subtitles_found), color = Color.White.copy(alpha = 0.7f))
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(list.orEmpty(), key = { "${it.source}:${it.id}" }) { sub ->
                val busy = downloadingId == sub.id
                ListItem(
                    headlineContent = { Text(sub.name, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(
                            buildString {
                                append(sub.source)
                                if (sub.hearingImpaired) append(" · HI")
                            },
                            color = Color.White.copy(alpha = 0.7f),
                        )
                    },
                    trailingContent = { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(enabled = downloadingId == null) {
                        downloadingId = sub.id
                        error = null
                        scope.launch {
                            try {
                                val uri = service.downloadAndPrepare(sub, target.season, target.episode, settings)
                                if (uri != null) onApply(uri)
                                else error = "Couldn't download or extract subtitle"
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                error = e.message ?: "Subtitle download failed"
                            } finally {
                                downloadingId = null
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, selected: Boolean, open: () -> Unit) {
    ListItem(
        headlineContent = { Text(label, color = Color.White) },
        trailingContent = { if (selected) Text(appStringResource(R.string.app_text_on), color = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent),
        modifier = Modifier.clickable(onClick = open),
    )
}
