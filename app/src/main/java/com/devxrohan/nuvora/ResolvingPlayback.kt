package com.devxrohan.nuvora

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.rotate
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import dev.devxrohan.cs3engine.host.BrokerClock
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope

internal class PendingPlayback(
    val item: MediaItem,
    val resolve: suspend () -> PlaybackLaunch?,
    val returnToDetail: ((PlaybackLaunch) -> Unit)?,
    val chooseSource: Boolean = false,
) {
    var openedPlayer by mutableStateOf(false)
    var prepared by mutableStateOf<PlaybackLaunch?>(null)
    var candidates by mutableStateOf(emptyList<StreamResult>())
    var scanning by mutableStateOf(false)
    var provider by mutableStateOf<String?>(null)
    var resumeScan = false
    var loadedAt = 0L
    private var scanRoot: Job? = null

    fun scanContext(scope: CoroutineScope, forceRefresh: Boolean = false): ProviderScanSession {
        val root = scanRoot ?: SupervisorJob(scope.coroutineContext[Job]).also { scanRoot = it }
        return ProviderScanSession(CoroutineScope(scope.coroutineContext + root), forceRefresh)
    }

    fun stopScan() {
        scanRoot?.cancel()
        scanRoot = null
    }

    fun collectMore(launch: PlaybackLaunch, scope: CoroutineScope) {
        val progressive = launch.streamAdditionalSources
        val load = launch.additionalSources
        if (progressive == null && load == null) return
        scanning = true
        scanContext(scope).scope.launch {
            fun append(streams: List<StreamResult>) {
                candidates = (candidates + streams.filter(StreamResult::canPlayInApp)).distinctBy(StreamResult::sourceChoiceKey)
            }
            try {
                if (progressive != null) progressive(::append) else load?.invoke()?.let(::append)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the sources already found.
            } finally {
                scanning = false
            }
        }
    }
}

internal data class LinkPageKey(val title: String, val season: Int?, val episode: Int?, val episodeId: String? = null) {
    constructor(item: MediaItem) : this(item.parentPlaybackUrl, item.playbackSeason, item.playbackEpisode,
        item.url.takeIf { item.source == "stremio" && it != item.parentPlaybackUrl })
}

internal class LinkPageSession {
    private data class Page(val launch: PlaybackLaunch, val provider: String?, val loadedAt: Long, val partial: Boolean)
    private val pages = android.util.LruCache<LinkPageKey, Page>(12)

    fun restore(key: LinkPageKey, request: PendingPlayback, resumePosition: Long?) {
        val page = pages.remove(key) ?: return
        if (android.os.SystemClock.elapsedRealtime() - page.loadedAt >= 180_000L) return
        request.prepared = page.launch.copy(startPositionMs = resumePosition, explicitResume = resumePosition != null)
        request.candidates = page.launch.candidates
        request.provider = page.provider
        request.loadedAt = page.loadedAt
        request.resumeScan = page.partial
    }

    fun save(key: LinkPageKey, request: PendingPlayback) {
        val prepared = request.prepared ?: return
        if (request.candidates.isEmpty()) return
        val saved = prepared.copy(candidates = request.candidates, additionalSources = null,
            streamAdditionalSources = null, autoLoadAdditionalSources = false)
        pages.put(key, Page(saved, request.provider, request.loadedAt, request.scanning || request.resumeScan))
    }
}

@Composable
internal fun ResolvingPlayback(request: PendingPlayback, artwork: TmdbService, scanScope: CoroutineScope,
    providerIcon: (StreamResult) -> String?, close: () -> Unit, handingOff: Boolean = false,
    landscapeReady: Boolean = true,
    play: (PlaybackLaunch) -> Unit) {
    var failure by remember(request) { mutableStateOf(false) }
    var attempt by remember(request) { mutableIntStateOf(0) }
    var closing by remember(request) { mutableStateOf(false) }
    val candidates = request.candidates
    val owner = LocalContext.current.findActivity() as? androidx.lifecycle.LifecycleOwner
    LaunchedEffect(request, attempt, owner, closing) {
        if (closing) return@LaunchedEffect
        suspend fun resolve() {
            try {
                val found = coroutineScope {
                    val work = async {
                        if (request.chooseSource) withContext(request.scanContext(scanScope, forceRefresh = attempt > 0)) { request.resolve() }
                        else request.resolve()
                    }
                    try {
                        if (request.chooseSource || BrokerClock.shared.await(work, 40_000)) work.await() else null
                    } finally {
                        work.cancel()
                    }
                }
                if (found == null) {
                    request.stopScan()
                    failure = true
                } else if (!request.chooseSource || found.stream.appLocalMedia) {
                    request.stopScan()
                    play(found)
                } else {
                    request.prepared = found
                    request.candidates = (request.candidates + found.candidates.ifEmpty { listOf(found.stream) })
                        .distinctBy(StreamResult::sourceChoiceKey)
                    request.loadedAt = android.os.SystemClock.elapsedRealtime()
                    request.resumeScan = false
                    request.collectMore(found, scanScope)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                request.stopScan()
                failure = true
            }
        }
        if (request.prepared != null && !request.resumeScan) return@LaunchedEffect
        if (request.chooseSource || owner == null) resolve()
        else owner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            if (!failure && request.prepared == null) resolve()
            awaitCancellation()
        }
    }
    val transition = remember(request) { androidx.compose.animation.core.Animatable(if (request.openedPlayer) 1f else 0f) }
    LaunchedEffect(request, closing) {
        if (!request.chooseSource) return@LaunchedEffect
        transition.animateTo(if (closing) 0f else 1f,
            androidx.compose.animation.core.tween(durationMillis = if (closing) 185 else 235))
        if (closing) close()
    }
    if (!request.chooseSource) BackHandler(onBack = close)
    val ready = request.prepared
    if (request.chooseSource) {
        fun refresh() {
            request.stopScan()
            request.prepared = null
            request.candidates = emptyList()
            request.provider = null
            request.resumeScan = false
            failure = false
            attempt++
        }
        val groups = candidates.groupBy { it.addonOrigin ?: it.providerName }
        val visibleGroups = groups.filterKeys { request.provider == null || request.provider == it }
        val remote = usesTelevisionLayout()
        val backFocus = remember { FocusRequester() }
        Dialog(onDismissRequest = { if (!handingOff) closing = true },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            val view = LocalView.current
            SideEffect {
                (view.parent as? DialogWindowProvider)?.window?.let { window ->
                    window.setWindowAnimations(0)
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    window.setBackgroundDrawableResource(android.R.color.transparent)
                }
            }
            LaunchedEffect(remote, handingOff) {
                if (remote && !handingOff) {
                    withFrameNanos { }
                    runCatching { backFocus.requestFocus() }
                }
            }
            BackHandler { if (!handingOff) closing = true }
            if (handingOff && landscapeReady) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(36.dp))
                }
                return@Dialog
            }
            Box(Modifier.fillMaxSize()
                .focusGroup()
                .graphicsLayer {
                    alpha = transition.value
                    translationX = 18.dp.toPx() * (1f - transition.value)
                }
                .background(Color.Black).safeDrawingPadding()) {
                Column(Modifier.align(Alignment.Center).fillMaxHeight().widthIn(max = 760.dp).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val item = ready?.item ?: request.item
                    PlayerIcon(R.drawable.ic_player_back, appStringResource(R.string.setup_previous),
                        modifier = Modifier.focusRequester(backFocus)) { closing = true }
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Box(Modifier.fillMaxWidth().height(if (remote) 148.dp else 136.dp)) {
                            TmdbArtwork(item.bannerUrl ?: item.posterUrl.takeIf(String::isNotBlank),
                                wide = true, catalog = artwork, modifier = Modifier.matchParentSize(), headers = item.headers)
                            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = .88f)),
                            )))
                            Text(item.title, Modifier.align(Alignment.BottomStart).padding(14.dp),
                                color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    val searching = request.scanning || ready == null && !failure
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val rotation = if (searching) {
                            androidx.compose.animation.core.rememberInfiniteTransition(label = "Source refresh")
                                .animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(
                                    androidx.compose.animation.core.tween(1000, easing = androidx.compose.animation.core.LinearEasing)
                                ), label = "Source refresh rotation").value
                        } else 0f
                        IconButton(onClick = ::refresh, enabled = !searching,
                            modifier = Modifier.size(44.dp).background(Color(0xFF26272A),
                                androidx.compose.foundation.shape.CircleShape).tvIconFocus()) {
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_action_refresh),
                                appStringResource(R.string.setup_retry), Modifier.size(24.dp).rotate(rotation),
                                tint = Color.White)
                        }
                        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            item {
                                FilterChip(request.provider == null, onClick = { request.provider = null },
                                    label = { Text("All providers") }, modifier = Modifier.tvFocusHighlight())
                            }
                            items(groups.keys.toList(), key = { it }) { key ->
                                val first = groups.getValue(key).first()
                                FilterChip(request.provider == key, onClick = { request.provider = key },
                                    label = { Text(first.providerName) },
                                    leadingIcon = { ProviderBadge(first.providerName, providerIcon(first), artwork, Modifier.size(21.dp)) },
                                    modifier = Modifier.tvFocusHighlight())
                            }
                        }
                    }
                    if (request.scanning || ready == null && !failure) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (failure && ready == null) {
                        Text(appStringResource(R.string.app_text_no_playable_link_found), color = Color.White)
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        visibleGroups.forEach { (origin, sources) ->
                            item(key = "heading:$origin") {
                                Text(sources.first().providerName, Modifier.padding(start = 4.dp, top = 4.dp),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            items(sources, key = { "${it.addonOrigin ?: it.providerName}\u0000${it.url}\u0000${it.headers.toSortedMap()}" }) { stream ->
                                val label = playerSourceLabel(stream)
                                Surface(
                                    onClick = {
                                        if (ready == null || closing || handingOff) return@Surface
                                        request.openedPlayer = true
                                        play(ready.copy(stream = stream, candidates = candidates,
                                            skipFindingScreen = true, selectedSourceOnly = true, refreshSources = null,
                                            additionalSources = null,
                                            streamAdditionalSources = if (request.scanning) ({ emit ->
                                                snapshotFlow { request.candidates to request.scanning }.first { (links, running) ->
                                                    emit(links)
                                                    !running
                                                }
                                            }) else null,
                                            autoLoadAdditionalSources = request.scanning))
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp).tvFocusHighlight(),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f)),
                                ) {
                                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        ProviderBadge(stream.providerName, providerIcon(stream), artwork, Modifier.size(35.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (stream.addonOrigin != null) {
                                                LinkCardDetails(stream, ready?.item ?: request.item, ready?.initialEpisode, artwork)
                                            } else {
                                                Text(label.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.titleSmall)
                                                StreamFormatBadges(stream, artwork, size = label.size)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    PlaybackFindingScreen(request.item, artwork) {
        if (failure) {
            Text(
                if (request.item.kind == MediaKind.livestream) "This channel is currently unavailable."
                else appStringResource(R.string.app_text_no_playable_link_found),
                color = VinodhamColors.TextPrimary,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = close,
                    border = BorderStroke(1.dp, VinodhamColors.Border),
                    modifier = Modifier.tvFocusHighlight(),
                ) { Text(appStringResource(R.string.setup_previous), color = VinodhamColors.TextPrimary) }
                Button(
                    onClick = { failure = false; attempt++ },
                    colors = ButtonDefaults.buttonColors(containerColor = VinodhamColors.Crimson, contentColor = Color.White),
                    modifier = Modifier.tvFocusHighlight(),
                ) { Text(appStringResource(R.string.setup_retry)) }
            }
        } else {
            PlaybackFindingProgress(isLive = request.item.kind == MediaKind.livestream)
        }
    }
}

@Composable
internal fun PlaybackFindingScreen(item: MediaItem, artwork: TmdbService,
    content: @Composable ColumnScope.() -> Unit = { PlaybackFindingProgress(isLive = item.kind == MediaKind.livestream) },
) {
    val logo by produceState<android.graphics.Bitmap?>(null, item.logoUrl, item.posterUrl) {
        value = (item.logoUrl ?: item.posterUrl.takeIf { item.kind == MediaKind.livestream && it.isNotBlank() })?.let { artwork.artwork(it, wide = true) }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF230A11), VinodhamColors.Background, Color(0xFF060609)),
                    radius = 1200f,
                ),
            )
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            color = VinodhamColors.SurfaceCard.copy(alpha = 0.88f),
            border = BorderStroke(1.dp, VinodhamColors.Border),
            modifier = Modifier.widthIn(max = 460.dp).padding(24.dp),
        ) {
            Column(
                Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (item.kind == MediaKind.livestream) {
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
                        color = VinodhamColors.Crimson.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, VinodhamColors.CrimsonBright.copy(alpha = 0.55f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .background(VinodhamColors.CrimsonBright, androidx.compose.foundation.shape.CircleShape),
                            )
                            Text(
                                "LIVE TV",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }
                }
                val mark = logo
                if (mark == null) {
                    Text(
                        playbackDisplayTitle(item),
                        color = VinodhamColors.TextPrimary,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Image(mark.asImageBitmap(), item.title, Modifier.heightIn(max = 112.dp), contentScale = ContentScale.Fit)
                    if (item.kind == MediaKind.livestream) {
                        Text(
                            playbackDisplayTitle(item),
                            color = VinodhamColors.TextPrimary,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                content()
            }
        }
    }
}

@Composable
internal fun SkipFindingButton(skip: () -> Unit) {
    val skipFocus = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    LaunchedEffect(remote) { if (remote) skipFocus.requestFocus() }
    OutlinedButton(
        onClick = skip,
        border = BorderStroke(1.dp, VinodhamColors.Border),
        modifier = Modifier.focusRequester(skipFocus).tvFocusHighlight(),
    ) {
        Text(appStringResource(R.string.app_text_skip), color = VinodhamColors.TextPrimary)
    }
}

@Composable
internal fun PlaybackFindingProgress(isLive: Boolean = false) {
    CircularProgressIndicator(Modifier.size(26.dp), color = VinodhamColors.Amber, strokeWidth = 2.5.dp)
    Text(
        if (isLive) "Tuning channel…" else appStringResource(R.string.app_text_finding_links),
        color = VinodhamColors.TextMuted,
        style = MaterialTheme.typography.bodyMedium,
    )
}
