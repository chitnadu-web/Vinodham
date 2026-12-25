package com.devxrohan.nuvora

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.lingjhf.vlc_player.NativePlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import kotlin.math.roundToInt


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackScreen(
    launch: PlaybackLaunch,
    history: HistoryRepository,
    artwork: TmdbService,
    settings: SettingsState,
    settingsRepository: SettingsRepository,
    subtitleSearch: SubtitleSearchService,
    pip: PlaybackPip,
    debrid: DebridService,
    onSourcePlayed: (StreamResult) -> Unit,
    retain: (PlaybackLaunch) -> Unit,
    sync: (MediaItem, String, Double, String) -> Unit,
    onSwitchChannel: ((LiveChannel) -> Unit)? = null,
    onClose: (MediaItem, MediaEpisode?) -> Unit,
) {
    var channelDrawerOpen by remember { mutableStateOf(false) }
    val view = LocalView.current
    val log = remember(launch) { PlaybackDiagnostics() }
    val diagnostics = log.takeIf { settings.playbackDiagnostics }
    val context = view.context
    val accessibleNavigation = playerAccessibleNavigation(context)
    val remote = usesTelevisionLayout()

    val panelHeight = remember { view.display?.mode?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0 }
    val hardwareFirst = settings.videoDecoding != DecoderMode.SoftwareThenHardware
    val adaptiveDeviceHeight = remember(panelHeight, hardwareFirst) {
        deviceAdaptiveHeight(context, panelHeight, hardwareFirst)
    }
    val allowVlcFallback = settings.videoDecoding != DecoderMode.Hardware &&
        settings.audioDecoding != DecoderMode.Hardware
    val createdSubtitleSize = remember { relativeSubtitleSize(settings.subtitleSize) }
    val scope = rememberCoroutineScope()
    val player = remember {
        AdaptivePlaybackEngine(
            context, scope,
            options = listOf(
                "--aout=android_audiotrack,opensles",
                "--adaptive-logic=predictive",
                "--adaptive-maxheight=$adaptiveDeviceHeight",
            ) + settings.subtitleVlcOptions() + PlayerDebugFlags.vlcOptions,
            fit = settings.resizeMode.vlcFit,
        )
    }
    val device = remember(player, remote) { com.lingjhf.vlc_player.NativePlayerDevice(context, useMediaVolumeKeys = !remote) }
    val volume = remember(player, device, remote) { PlaybackVolume(player, device, television = remote) }
    val volumeRequests = remember(volume) { Channel<Int>(Channel.CONFLATED) }
    val nativeSnapshot = player.state.collectAsState()
    val state by nativeSnapshot.selectPlayerValue(select = { it.chromeSnapshot() })
    val volumeMinimum = if (remote && !player.usesMedia3) 100 else 0
    val volumeMaximum = settings.maxVolumePercent
    val inPip by pip.inPip.collectAsState()
    val torrent = remember(context) { TorrentPlaybackSession(context) }
    var torrentInfo by remember { mutableStateOf<TorrentPlaybackInfo?>(null) }
    var torrentStats by remember { mutableStateOf<TorrentStatus?>(null) }
    var torrentFileOverride by remember(launch) { mutableStateOf(launch.startTorrentFile) }
    var desiredSpeed by remember(launch) { mutableFloatStateOf(launch.startPlaybackSpeed) }
    var desiredAudioDelay by remember(launch) { mutableLongStateOf(launch.startAudioDelayUs) }
    var torrentOpenJob by remember { mutableStateOf<Job?>(null) }
    var torrentWarmJob by remember { mutableStateOf<Job?>(null) }
    var torrentOpening by remember { mutableStateOf(false) }
    var debridOpening by remember { mutableStateOf(false) }
    var relay by remember { mutableStateOf<Pair<StreamResult, LocalPlaybackRelay>?>(null) }
    val triedDebrid = remember(launch) { mutableSetOf<Triple<String, Int?, Int?>>() }
    val debridAccount by debrid.account.collectAsState()
    LaunchedEffect(debridAccount) { triedDebrid.clear() }


    var currentItem by remember(launch) { mutableStateOf(launch.item) }
    LaunchedEffect(launch) {
        val load = launch.hydrateEpisodes ?: return@LaunchedEffect
        try {
            val episodes = kotlinx.coroutines.withTimeoutOrNull(20_000L) { load() }.orEmpty()
            if (episodes.isNotEmpty() && currentItem.url == launch.item.url) currentItem = currentItem.copy(episodes = episodes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The saved source can still play if episode metadata is unavailable.
        }
    }
    var candidates by remember(launch) { mutableStateOf(launch.candidates.ifEmpty { listOf(launch.stream) }) }
    var activeStream by remember(launch) { mutableStateOf(launch.stream) }
    var extraSourcesRequested by remember(launch) { mutableStateOf(launch.autoLoadAdditionalSources) }
    var loadingAdditionalSources by remember(launch) { mutableStateOf(false) }
    LaunchedEffect(launch, currentItem.url, extraSourcesRequested) {
        if (!extraSourcesRequested) return@LaunchedEffect
        val load = launch.additionalSources
        val progressive = launch.streamAdditionalSources
        if (load == null && progressive == null) return@LaunchedEffect
        if (currentItem.url != launch.item.url) return@LaunchedEffect
        loadingAdditionalSources = true
        try {
            fun append(streams: List<StreamResult>) {
                candidates = (candidates + streams.filter(StreamResult::canPlayInApp)).distinctBy(StreamResult::sourceChoiceKey)
            }
            if (progressive != null) progressive(::append)
            else kotlinx.coroutines.withTimeoutOrNull(35_000L) { load?.invoke()?.let(::append) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { }
        finally { loadingAdditionalSources = false }
    }
    var activeSourceIndex by remember(launch) {
        mutableIntStateOf(launch.candidates.indexOfFirst { it.sourceChoiceKey() == launch.stream.sourceChoiceKey() }.coerceAtLeast(0))
    }
    var failedSources by remember(launch) { mutableStateOf(emptySet<Int>()) }
    var playedSources by remember(launch) { mutableStateOf(emptySet<Int>()) }
    var sourceChecks by remember(launch) { mutableStateOf(emptyMap<Int, SourceReachability>()) }
    val refreshedItems = remember(launch) { mutableSetOf<String>() }

    var controlsVisible by remember { mutableStateOf(true) }
    var leavingPlayer by remember { mutableStateOf(false) }
    var skippedFinding by remember(launch) { mutableStateOf(launch.skipFindingScreen) }
    var awaitingResumePlay by remember(launch) { mutableStateOf(launch.resumeOnPlay) }
    var chromeInteraction by remember { mutableIntStateOf(0) }
    var bottomControlsHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    var controlsLocked by remember { mutableStateOf(false) }
    var lockEscapeDeadlineMs by remember { mutableLongStateOf(0L) }
    var fitIndex by remember { mutableIntStateOf(settings.resizeMode.ordinal) }

    val gestureStatus = remember { PlayerTransientMessage() }
    var recoveryLabel by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val verification = remember { PlaybackVerification(SystemClock::elapsedRealtime, PlaybackSourceChecker::check) }
    val verificationNotice by verification.notice.collectAsState()
    var verificationJob by remember { mutableStateOf<Job?>(null) }
    var showingVerification by remember { mutableStateOf(false) }
    var switchingEpisode by remember { mutableStateOf(false) }
    var sourceSwitch by remember { mutableStateOf<Job?>(null) }
    var heldSwitchFrame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var sourceSwitchPosition by remember { mutableStateOf<Long?>(null) }
    var sourceSwitchOpenGeneration by remember { mutableIntStateOf(0) }
    val bypassedRelaySources = remember(launch) { mutableSetOf<StreamResult>() }
    var episodeRetry by remember { mutableStateOf<MediaEpisode?>(null) }

    var rememberedAudio by remember(currentItem.url) { mutableStateOf<RememberedTrack?>(null) }
    var rememberedSubtitle by remember(currentItem.url) { mutableStateOf<RememberedTrack?>(null) }
    var subtitlePicked by remember(currentItem.url) { mutableStateOf(false) }
    var subtitleExplicitOff by remember(currentItem.url) { mutableStateOf(false) }
    var selectedSidecar by remember(currentItem.url) { mutableStateOf<SidecarTrack?>(null) }
    var manualSidecars by remember(currentItem.url) { mutableStateOf<List<SidecarTrack>>(emptyList()) }
    val sourceSidecars = remember(activeStream) { activeStream.playerSidecars() }
    var sidecarTimeline by remember(selectedSidecar) { mutableStateOf<SubtitleTimeline?>(null) }
    var sidecarLoading by remember(selectedSidecar) { mutableStateOf(false) }
    var sidecarFallback by remember(selectedSidecar) { mutableStateOf(false) }
    var panelTab by remember { mutableStateOf<PlayerPanelTab?>(null) }
    var resumeAfterPanel by remember(player) { mutableStateOf(false) }
    LaunchedEffect(torrentInfo?.hash, panelTab == PlayerPanelTab.Files) {
        val hash = torrentInfo?.hash
        torrentStats = null
        if (hash == null || panelTab != PlayerPanelTab.Files) return@LaunchedEffect
        while (true) {
            torrentStats = torrent.status(hash)
            delay(2_000L)
        }
    }
    var speedDialog by remember { mutableStateOf(false) }
    var volumeDialogLevel by remember { mutableStateOf<Int?>(null) }
    var audioTracks by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var scrub by remember { mutableStateOf<Float?>(null) }

    var endedCardVisible by remember(currentItem.url, activeStream.url) { mutableStateOf(false) }

    var resumeTargetMs by remember(currentItem.url) { mutableLongStateOf(launch.startPositionMs ?: history.resumeFor(currentItem) ?: 0L) }
    var resumeHintMs by remember(launch) { mutableLongStateOf(history.resumeFor(launch.item) ?: 0L) }
    var resumeHintDismissed by remember(launch) { mutableStateOf(launch.explicitResume) }
    var hadFrames by remember(activeStream.url, currentItem.url) { mutableStateOf(false) }
    var displayedEpisode by remember(launch, currentItem.url) { mutableStateOf(false) }
    var openGeneration by remember { mutableIntStateOf(0) }
    val activeManifestInfo = remember(activeStream) { mutableStateOf<AdaptiveManifestInfo?>(null) }
    var qualityPick by remember(launch) { mutableStateOf<Int?>(null) }
    var adaptiveRecoveryCap by remember(launch) { mutableIntStateOf(adaptiveDeviceHeight) }
    var softwareRetry by remember(launch) { mutableStateOf(false) }
    var autoQualityCap by remember { mutableIntStateOf(adaptiveDeviceHeight) }
    var openedQualityCap by remember { mutableIntStateOf(adaptiveDeviceHeight) }
    var openedQualityManual by remember { mutableStateOf(false) }
    val engineManifest by player.adaptiveInfo.collectAsState()
    val qualityLadder = (engineManifest ?: activeManifestInfo.value)?.heights.orEmpty().takeIf { it.size > 1 }.orEmpty()
    var sameSourceRetries by remember { mutableIntStateOf(0) }
    var sessionReopens by remember { mutableIntStateOf(0) }
    var recovering by remember { mutableStateOf(false) }
    var liveSeekJob by remember { mutableStateOf<Job?>(null) }
    var lastSeekAtMs by remember { mutableLongStateOf(0L) }
    var healthyPlayMs by remember { mutableLongStateOf(0L) }
    var lastArrivalBytes by remember { mutableLongStateOf(-1L) }
    var lastBufferedPosition by remember { mutableLongStateOf(-1L) }
    var bytesArrivedAtMs by remember { mutableLongStateOf(0L) }
    var lastStallAction by remember { mutableStateOf(StallAction.None) }
    val stallClock = remember { androidStallClock() }
    val firstFrameWatch = remember { androidFirstFrameWatch() }
    val videoHealthWatch = remember { VideoHealthWatch() }
    val bufferEstimator = remember { BufferedAheadEstimator() }
    var bufferFraction by remember { mutableFloatStateOf(0f) }
    var bufferCapacityBytes by remember { mutableLongStateOf(VLC_DEFAULT_PREFETCH_BYTES) }
    var pendingBufferSeekMs by remember { mutableStateOf<Long?>(null) }
    var seekDisplayMs by remember(currentItem.url) { mutableStateOf<Long?>(null) }
    val starvedVideoWatch = remember { StarvedVideoWatch() }
    val adaptiveSource = remember(activeStream.url, activeStream.streamType) { activeStream.adaptiveMimeType() != null }
    val triedSources = remember(currentItem.url) { mutableSetOf(activeSourceIndex) }

    val playerFocus = remember { FocusRequester() }
    val playPauseFocus = remember { FocusRequester() }
    val tvActionFocus = remember { FocusRequester() }
    val tvToolsFocus = remember { FocusRequester() }
    val tvSeekFocus = remember { FocusRequester() }
    val tvNextFocus = remember { FocusRequester() }
    val tvBackFocus = remember { FocusRequester() }
    val tvEpisodesFocus = remember { FocusRequester() }
    val tvFailureFocus = remember { FocusRequester() }
    val dispatch by rememberUpdatedState(sync)
    var reported by remember(launch) { mutableStateOf<String?>(null) }
    var trackingSession by remember(launch) { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    var trackingCompleted by remember(launch) { mutableStateOf(false) }

    var currentEpisode by remember(launch) { mutableStateOf(launch.initialEpisode ?: currentEpisodeOf(launch.item)) }
    val watchRevision by history.episodeWatchUpdates.collectAsState()
    val completion = remember(currentItem.url, currentEpisode, openGeneration) { EpisodeCompletionCheck() }
    val endProgress = remember(player) { PlaybackEndProgress() }
    var completedHistoryUrl by remember(launch) { mutableStateOf<String?>(null) }
    val episodeProgress: (MediaEpisode) -> EpisodeWatchState = remember(currentItem, watchRevision) {
        { episode -> history.episodeWatchState(episodeMediaItem(currentItem, episode), episode) }
    }
    val episodes = remember(currentItem, currentEpisode) { effectiveEpisodes(currentItem, currentEpisode) }
    val hasEpisodePanel = episodes.size > 1 && launch.resolveEpisodeSources != null
    val nextEpisode = remember(currentItem, currentEpisode) { nextEpisodeFor(currentItem, currentEpisode) }
    val episodeRequests = remember(launch) { RequestCoalescer<MediaEpisode, List<StreamResult>>() }
    var nextPrefetch by remember(launch) { mutableStateOf<Pair<MediaEpisode, List<StreamResult>>?>(null) }
    val nearPrefetchPoint by nativeSnapshot.selectPlayerValue {
        it.duration > 0L && it.duration - it.position in 1..45_000L && it.position >= it.duration * 3 / 4
    }
    suspend fun episodeSources(episode: MediaEpisode): List<StreamResult> =
        episodeRequests.await(episode) {
            nextPrefetch?.takeIf { it.first == episode && it.second.isNotEmpty() }?.second ?: launch.resolveEpisodeSources?.invoke(episode).orEmpty()
        }

    val prefetchAllowed = !inPip && !switchingEpisode && state.state == "playing"
    LaunchedEffect(nextEpisode, nearPrefetchPoint, prefetchAllowed) {
        val next = nextEpisode ?: return@LaunchedEffect
        if (!nearPrefetchPoint || !prefetchAllowed || launch.resolveEpisodeSources == null ||
            nextPrefetch?.first == next || isTorrentAddress(activeStream.url) ||
            context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false) {
            return@LaunchedEffect
        }
        try {
            val sources = kotlinx.coroutines.withTimeoutOrNull(20_000L) { episodeSources(next) }.orEmpty()
            nextPrefetch = next to sources.takeUnless { it.any(StreamResult::mayExpireQuickly) }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            nextPrefetch = next to emptyList()
        }
    }

    val skipSegments by produceState<List<SkipSegment>>(emptyList(), currentItem, settings.introDb, settings.animeSkipClient, settings.tmdbKey) {
        value = emptyList()
        val original = currentItem
        val episode = original.playbackEpisode
        val identified = if (settings.introDb && episode != null && episode > 0 &&
            original.imdbId == null && original.tmdbId == null) {
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) {
                    artwork.resolveProviderIdentity(original.copy(title = original.title.substringBeforeLast(" · ")),
                        settings.tmdbKey, settings.exploreLanguage)
                } ?: original
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { original }
        } else original
        value = SkipServices.forEpisode(identified, settings.introDb, settings.animeSkipClient)
    }
    val availableSkips = remember(skipSegments, state.duration) { sanitizeSegments(skipSegments, state.duration / 1000.0) }
    val lacksRanges = sourceChecks[activeSourceIndex] == SourceReachability.NoRanges
    val activeSkip by nativeSnapshot.selectPlayerValue(availableSkips, endedCardVisible, lacksRanges) {
        if (it.isSeekable && !endedCardVisible && !lacksRanges) segmentAt(availableSkips, it.position)
            ?.takeUnless { segment -> segment.end == Double.MAX_VALUE } else null
    }

    val liveSource = remember(currentItem, activeStream.url) { isLiveSource(currentItem, activeStream.url) }
    val isLive = state.isLive || liveSource
    val manifestSegmentMs = (engineManifest ?: activeManifestInfo.value)?.segmentMs
    val canSeek by nativeSnapshot.selectPlayerValue(isLive, manifestSegmentMs, switchingEpisode, lacksRanges) {
        !switchingEpisode && (if (isLive) LiveWindow.from(it, manifestSegmentMs) != null else it.isSeekable && !lacksRanges)
    }
    val playableNext = nextEpisode?.takeIf { launch.resolveEpisodeSources != null && torrentFileOverride == null && !isLive }
    val showNext by nativeSnapshot.selectPlayerValue(playableNext, availableSkips, switchingEpisode, hadFrames) {
        playableNext != null && !switchingEpisode && hadFrames &&
            shouldOfferNextEpisode(it.position, it.duration, availableSkips)
    }
    val skipAction = activeSkip?.takeUnless { it.type == SkipType.Outro && showNext }
    val timedAction = if (hadFrames && !state.pictureHeld && !switchingEpisode && !awaitingResumePlay && failure == null && seekDisplayMs == null && scrub == null) {
        if (skipAction != null) skipAction to null
        else playableNext?.takeIf { showNext }?.let { null to it }
    } else null
    val hasTimedAction = timedAction != null
    var previousTimedAction by remember(currentItem.url) { mutableStateOf<Pair<SkipSegment?, MediaEpisode?>?>(null) }
    SideEffect { if (timedAction != null) previousTimedAction = timedAction }

    fun persist(snapshotItem: MediaItem = currentItem, snapshotStream: StreamResult = activeStream) {
        val latest = player.state.value
        if (settings.recordHistory && !torrentOpening && snapshotItem.url == currentItem.url && snapshotStream == activeStream) {
            torrentInfo?.let { info ->
                torrent.saveHint(info, latest.position, latest.duration, player.bufferedPositionMs(), player.torrentReaderOffset())
            }
        }
        if (!settings.recordHistory || torrentFileOverride != null || torrentOpening || completedHistoryUrl == snapshotItem.url) return
        val live = latest.isLive || isLiveSource(snapshotItem, snapshotStream.url)
        if (live && latest.state !in listOf("playing", "paused")) return
        if (!live && (latest.duration <= 0 || latest.position <= 0)) return
        val summary = snapshotItem.copy(episodes = emptyList(), streams = emptyList(), recommendations = emptyList())
        val ep = if (snapshotItem.url == currentItem.url) currentEpisode else currentEpisodeOf(snapshotItem)
        history.saveProgress(
            HistoryItem(
                summary,
                if (live) 0L else latest.position.coerceAtMost(latest.duration),
                if (live) 0L else latest.duration,
                lastStreamUrl = snapshotStream.url,
                lastEpisodeUrl = snapshotItem.url.takeIf { snapshotItem.playbackEpisode != null },
                resumeEpisodeToken = ep?.url,
                season = snapshotItem.playbackSeason,
                episode = snapshotItem.playbackEpisode,
                episodeTitle = ep?.name,
                episodePosterUrl = ep?.posterUrl,
                episodePosterHeaders = ep?.headers.orEmpty(),
                stream = snapshotStream,
            ),
            episodeProgressParentUrl = launch.episodeProgressParentUrl,
        )
    }

    val preferVlc = remember(launch) { mutableSetOf<String>() }
    val rejectedMultiAudioVlc = remember(launch) { mutableSetOf<String>() }

    fun needsMultiAudioVlc(source: StreamResult): Boolean =
        source.isUnencrypted() && source.adaptiveMimeType() == "application/x-mpegURL" &&
            source.hasAdvertisedAudioLanguages() && source.url !in rejectedMultiAudioVlc

    suspend fun openCurrentStream(startMs: Long, keepPicture: Boolean, liveDelayMs: Long = PlayerDebugFlags.liveDelayMs, autoPlay: Boolean = true) {
        awaitingResumePlay = false
        torrentWarmJob?.cancel()
        val job = coroutineContext[Job]
        torrentOpenJob?.takeUnless { it == job }?.cancel()
        val source = activeStream
        val license = source.playbackLicense()
        val useMedia3 = license != null || canTryMedia3(source) &&
            source.url !in preferVlc && !needsMultiAudioVlc(source)
        val fileOverride = torrentFileOverride
        val torrentSource = isTorrentAddress(source.url)
        if (relay?.first != source) {
            relay?.second?.close()
            relay = null
        }
        torrentOpenJob = job.takeIf { torrentSource }
        torrentOpening = torrentSource
        debridOpening = false
        diagnostics?.opened(activeSourceIndex, source, startMs, keepPicture)
        liveSeekJob?.cancel()
        liveSeekJob = null
        openGeneration++
        endProgress.reset()
        val generation = openGeneration
        if (sourceSwitchPosition != null) sourceSwitchOpenGeneration = generation
        scrub = null
        endedCardVisible = false
        failure = null
        verification.clear()
        showingVerification = false
        hadFrames = false
        stallClock.reset()
        firstFrameWatch.restart()
        videoHealthWatch.reset()
        starvedVideoWatch.reset()
        bufferEstimator.reset()
        bufferFraction = 0f
        pendingBufferSeekMs = null
        healthyPlayMs = 0L
        lastSeekAtMs = 0L
        bytesArrivedAtMs = 0L
        lastStallAction = StallAction.None
        lastArrivalBytes = -1L
        lastBufferedPosition = -1L
        val preferred = vlcLanguageCodes(settings.audioLanguage)
        val live = isLiveSource(currentItem, activeStream.url)
        val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        val quality = if (metered) settings.mobileQuality else settings.wifiQuality
        autoQualityCap = preferredAdaptiveHeight(adaptiveRecoveryCap, quality)
        val adaptiveMaxHeight = if (activeStream.appLocalMedia) Int.MAX_VALUE else qualityPick ?: autoQualityCap
        openedQualityCap = adaptiveMaxHeight
        openedQualityManual = qualityPick != null
        val bufferPlan = if (live || useMedia3 || activeStream.appLocalMedia) null else networkBufferPlan(
            context = context,
            stream = activeStream,
            measuredRuntimeMs = history.progressFor(currentItem)?.duration,
            runtimeMinutes = currentEpisode?.runtime?.takeIf { it > 0 } ?: currentItem.duration,
            overrideMb = settings.bufferOverrideMb,
            metered = metered,
            adaptiveMaxHeight = adaptiveMaxHeight,
        )
        bufferCapacityBytes = bufferPlan?.capacityBytes ?: VLC_DEFAULT_PREFETCH_BYTES
        val options = buildList {
            add(if (live) ":network-caching=1500" else ":network-caching=1000")
            if (live) add(":adaptive-livedelay=$liveDelayMs")
            bufferPlan?.let { add(it.mediaOption) }
            if (adaptiveMaxHeight != adaptiveDeviceHeight) add(":adaptive-maxheight=$adaptiveMaxHeight")
            add(if (qualityPick != null) ":adaptive-logic=highest" else ":adaptive-logic=predictive")
            if (!useMedia3 && (!hardwareFirst || softwareRetry)) add(":codec=all")
            if (preferred.isNotEmpty()) add(":audio-language=${preferred.joinToString(",")}")
        }
        try {
            val openUrl = if (torrentSource) {
                if (torrentInfo == null || fileOverride != null) player.stop()
                val season = currentItem.playbackSeason
                val episode = currentItem.playbackEpisode
                val debridKey = Triple(source.url, season, episode)
                val direct = if (debridAccount != null && fileOverride == null &&
                    TorrentSelection.fromMagnet(source.url) != null && triedDebrid.add(debridKey)) {
                    debridOpening = true
                    try { debrid.resolve(source.url, season, episode) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: java.io.IOException) { null }
                    finally { if (generation == openGeneration) debridOpening = false }
                } else null
                if (generation != openGeneration || activeStream != source) return
                if (direct != null) {
                    torrentInfo = null
                    torrent.release()
                    direct
                } else {
                    val resolved = torrent.open(source, fileOverride, season, episode)
                    if (generation != openGeneration || activeStream != source) return
                    torrentInfo = resolved
                    if (startMs >= 15_000L) {
                        val knownDuration = history.progressFor(currentItem)?.duration
                        torrentWarmJob = scope.launch { torrent.warmSeek(resolved, startMs, knownDuration) }
                    }
                    resolved.url
                }
            } else {
                torrentInfo = null
                torrent.release()
                if (generation != openGeneration || activeStream != source) return
                // VLC 3 accepts User-Agent and Referer only. Preserve other source headers on media requests.
                if (useMedia3) source.url else {
                    if (relay == null && needsDirectPlaybackRelay(source)) {
                        relay = runCatching { source to LocalPlaybackRelay(context, source, cacheSegments = !live && source !in bypassedRelaySources) }.getOrNull()
                    }
                    relay?.second?.url ?: source.url
                }
            }
            player.open(
                openUrl,
                if (torrentSource || openUrl == relay?.second?.url) emptyMap()
                else if (source.url.toHttpUrlOrNull() != null) source.headers.withDefaultMediaUserAgent()
                else source.headers,
                options = options,
                start = if (live || sourceChecks[activeSourceIndex] == SourceReachability.NoRanges) 0L else startMs,
                keepPicture = keepPicture,
                live = live,
                useMedia3 = useMedia3,
                videoDecoding = settings.videoDecoding,
                audioDecoding = settings.audioDecoding,
                formatUrl = source.url,
                formatMime = source.adaptiveMimeType(),
                subtitlesOff = subtitleExplicitOff || !subtitlePicked && settings.subtitlesOff,
                qualityCap = adaptiveMaxHeight,
                manualQualityHeight = qualityPick,
                audioLanguages = preferred,
                metered = metered,
                bufferMb = settings.bufferOverrideMb,
                autoPlay = autoPlay,
                license = license,
                diagnostics = diagnostics,
                trackTorrentOffset = torrentInfo != null,
            )
            if (desiredSpeed != 1f) player.setSpeed(desiredSpeed)
            if (desiredAudioDelay != 0L) player.setAudioDelay(desiredAudioDelay)
            if (generation == 1 && launch.startVolume != 100) player.setVolume(launch.startVolume.coerceIn(0, settings.maxVolumePercent))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generation == openGeneration) {
                if (torrentSource) torrentInfo = null
                failure = error.message ?: "Couldn't play this source"
            }
        } finally {
            if (generation == openGeneration) {
                torrentOpening = false
                debridOpening = false
                torrentOpenJob = null
            }
        }
    }

    fun switchSource(index: Int, keepPicture: Boolean = true, manual: Boolean = false) {
        if (switchingEpisode || index !in candidates.indices) return
        episodeRetry = null
        skippedFinding = true
        controlsVisible = true
        val pos = sourceSwitchPosition ?: player.state.value.position.takeIf { it > 0 } ?: resumeTargetMs
        if (manual) {
            sessionReopens = 0
            triedSources.clear()
        }
        resumeTargetMs = pos
        val next = candidates[index]
        val capture = manual && keepPicture && sourceSwitchPosition == null && activeStream.playbackLicense() == null
        if (manual || sourceSwitchPosition != null) {
            sourceSwitchPosition = if (isLiveSource(currentItem, next.url)) 0L else pos
            sourceSwitchOpenGeneration = openGeneration + 1
        }
        activeSourceIndex = index
        activeStream = next
        torrentFileOverride = null
        triedSources.add(index)
        sameSourceRetries = 0
        recoveryLabel = null
        sourceSwitch?.cancel()
        sourceSwitch = scope.launch {
            if (capture) {
                heldSwitchFrame = try {
                    kotlinx.coroutines.withTimeoutOrNull(400L) { player.captureSwitchFrame() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            openCurrentStream(pos, keepPicture = keepPicture || heldSwitchFrame != null)
        }
    }

    fun stopScrobble() {
        if (reported == null || trackingCompleted) return
        reported = null
        val current = player.state.value
        if (current.duration > 0) {
            dispatch(currentItem, "stop", (current.position.toDouble() / current.duration).coerceIn(0.0, 1.0), trackingSession)
        }
    }

    fun switchEpisode(target: MediaEpisode) {
        if (launch.resolveEpisodeSources == null || switchingEpisode || target.url.isBlank()) return
        sourceSwitch?.cancel()
        sourceSwitchPosition = null
        heldSwitchFrame = null
        persist()
        val nextItem = episodeMediaItem(currentItem, target)
        skippedFinding = true
        controlsVisible = true
        switchingEpisode = true
        endedCardVisible = false
        episodeRetry = target
        failure = null
        recoveryLabel = "Loading S${target.season} E${target.episode}…"
        scope.launch {
            try {
                if (player.state.value.state in setOf("playing", "buffering")) player.pause()
                val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
                val pref = if (metered) settings.mobileQuality else settings.wifiQuality
                val resolved = orderSources(episodeSources(target).filter(StreamResult::canPlayInApp), pref, settings.qualityFilter)
                if (resolved.isEmpty()) {
                    failure = "No playback sources found for S${target.season} E${target.episode}"
                    recoveryLabel = null
                    return@launch
                }
                recoveryLabel = "Checking playback sources…"
                val firstIndex = if (resolved.first().hasDeclaredPlayableFormat() || resolved.first().playbackLicense() != null) 0 else chooseStartupSource(resolved)
                stopScrobble()
                reported = null
                trackingSession = java.util.UUID.randomUUID().toString()
                trackingCompleted = false
                currentItem = nextItem
                currentEpisode = target
                candidates = resolved
                activeSourceIndex = firstIndex
                activeStream = resolved[firstIndex]
                torrentFileOverride = null
                triedSources.clear()
                triedSources.add(firstIndex)
                failedSources = emptySet()
                playedSources = emptySet()
                sourceChecks = emptyMap()
                sameSourceRetries = 0
                sessionReopens = 0
                endedCardVisible = false
                resumeTargetMs = history.resumeFor(nextItem) ?: 0L
                resumeHintMs = resumeTargetMs
                resumeHintDismissed = false
                recoveryLabel = null
                episodeRetry = null
                openCurrentStream(resumeTargetMs, keepPicture = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                failure = e.message ?: "Couldn't switch episode"
                recoveryLabel = null
            } finally {
                switchingEpisode = false
            }
        }
    }

    LaunchedEffect(extraSourcesRequested, candidates.size, failure) {
        if (!extraSourcesRequested || failure == null || recovering) return@LaunchedEffect
        val next = nextFailoverIndex(activeSourceIndex, candidates.size, triedSources) ?: return@LaunchedEffect
        switchSource(next, keepPicture = false)
    }

    fun completeHistory() {
        if (isLive || torrentOpening || torrentFileOverride != null) return
        if (!trackingCompleted && currentItem.trackingTargetValid()) {
            trackingCompleted = true
            dispatch(currentItem, "watched", 1.0, trackingSession)
        }
        if (!settings.recordHistory || completedHistoryUrl == currentItem.url) return
        val series = currentItem.kind == MediaKind.series || currentItem.kind == MediaKind.anime
        if (currentItem.playbackEpisode != null || currentEpisode != null) {
            history.setEpisodeWatched(currentItem, currentEpisode, watched = true)
        }
        val next = nextEpisode
        when {
            next != null && next.url.isNotBlank() && launch.resolveEpisodeSources != null -> {
                persist()
                history.advanceToNextEpisode(currentItem, next)
            }
            series && next == null && currentEpisode != null && launch.episodeListComplete &&
                launch.resolveEpisodeSources != null && episodes.any { it == currentEpisode } -> history.remove(currentItem.parentPlaybackUrl)
            !series && currentItem.kind == MediaKind.movie -> history.remove(currentItem.parentPlaybackUrl)
            else -> return
        }
        completedHistoryUrl = currentItem.url
    }

    fun finishPlayback() {
        diagnostics?.ended()
        completeHistory()
        val next = playableNext
        if (next != null) {
            switchEpisode(next)
        } else {
            endedCardVisible = true
            controlsVisible = true
        }
    }

    suspend fun recoverPlayback(reason: String, keepPicture: Boolean, resumeAtMs: Long?, checkSource: Boolean) {
        if (sourceSwitch?.isActive == true || torrentOpening || recovering || switchingEpisode || endedCardVisible || episodeRetry != null) return
        val playback = player.state.value
        if (!isLive && hadFrames && endProgress.hasReachedEnd(playback.position, playback.duration)) {
            finishPlayback()
            return
        }
        diagnostics?.recovery(activeSourceIndex, sameSourceRetries)
        recovering = true
        try {
            val pos = sourceSwitchPosition ?: resumeAtMs ?: player.state.value.position.takeIf { it > 0 } ?: resumeTargetMs
            val generation = openGeneration
            val stream = activeStream
            val engineHttpStatus = if (checkSource) player.httpFailureStatus() else null
            resumeTargetMs = pos
            if (sessionReopens >= SESSION_REOPEN_CAP) {
                failure = reason
                recoveryLabel = null
                return
            }
            val tryVlc = !hadFrames && player.usesMedia3 && allowVlcFallback &&
                stream.isUnencrypted() && engineHttpStatus !in setOf(401, 403, 404, 410) && stream.url !in preferVlc
            if (tryVlc) {
                preferVlc.add(stream.url)
                sessionReopens++
                skippedFinding = true
                recoveryLabel = "Opening with VLC…"
                openCurrentStream(pos, keepPicture = false)
                recoveryLabel = null
                return
            }
            if (stream.appLocalMedia) {
                failure = if (hadFrames) reason else "Couldn't open this downloaded file."
                recoveryLabel = null
                return
            }
            val cachedRelay = relay?.takeIf { it.first == stream && it.second.usesSegmentCache }
            if (!player.usesMedia3 && !isLive && cachedRelay != null && bypassedRelaySources.add(stream)) {
                cachedRelay.second.close()
                relay = null
                openCurrentStream(pos, keepPicture = keepPicture && hadFrames)
                return
            }
            val check = if (sameSourceRetries == 0 && checkSource &&
                !(launch.selectedSourceOnly && !hadFrames && engineHttpStatus != null)) {
                recoveryLabel = "Checking source…"
                PlaybackSourceChecker.check(stream).also {
                    diagnostics?.checked(it)
                    if (generation != openGeneration || stream != activeStream || switchingEpisode) return
                    if (it != null) sourceChecks = sourceChecks + (activeSourceIndex to it.reachability)
                }
            } else null
            val rejectedStatus = (engineHttpStatus ?: check?.status) in setOf(401, 403, 404, 410)
            val refresh = launch.refreshSources
            if (refresh != null && (rejectedStatus || launch.retrySavedSourceOnFailure && stream == launch.stream) && check?.access == null && !isLive &&
                !stream.appLocalMedia && stream.isUnencrypted() && !isTorrentAddress(stream.url) &&
                refreshedItems.add(currentItem.url)
            ) {
                recoveryLabel = "Refreshing playback link…"
                val refreshed = try {
                    kotlinx.coroutines.withTimeoutOrNull(8_000L) { refresh(currentEpisode, stream) }.orEmpty()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                if (generation != openGeneration || stream != activeStream || switchingEpisode) return
                val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
                val preference = if (metered) settings.mobileQuality else settings.wifiQuality
                val viable = orderSources(refreshed.filter {
                    it.canPlayInApp() && (it.url != stream.url || it.headers != stream.headers)
                }, preference, settings.qualityFilter)
                val replacement = viable.firstOrNull { it.source == stream.source && it.quality == stream.quality }
                    ?: viable.firstOrNull()
                if (replacement != null) {
                    val replacementIndex = candidates.indexOfFirst { it.url == replacement.url && it.headers == replacement.headers }
                    val index = replacementIndex.takeIf { it >= 0 } ?: candidates.size
                    if (replacementIndex < 0) candidates = candidates + replacement
                    failedSources = failedSources + activeSourceIndex - index
                    activeSourceIndex = index
                    activeStream = replacement
                    triedSources.add(index)
                    sameSourceRetries = 0
                    sessionReopens++
                    skippedFinding = true
                    openCurrentStream(pos, keepPicture = keepPicture && hadFrames)
                    recoveryLabel = null
                    return
                }
                recoveryLabel = null
            }
            val noRanges = sourceChecks[activeSourceIndex] == SourceReachability.NoRanges
            val cannotResume = !isLive && pos > 0L && (noRanges || hadFrames && !playback.isSeekable)
            val unsuitable = if (pos > 0L && !isLive) sourceChecks.filterValues { it == SourceReachability.NoRanges }.keys else emptySet()
            val pinned = launch.selectedSourceOnly && currentItem.url == launch.item.url
            val nextIdx = if (pinned) null else nextFailoverIndex(activeSourceIndex, candidates.size, triedSources + unsuitable)
            val invalidLicense = stream.playbackLicense() != null &&
                reason in setOf("ERROR_CODE_DRM_DEVICE_REVOKED", "ERROR_CODE_DRM_CONTENT_ERROR", "ERROR_CODE_DRM_SCHEME_UNSUPPORTED")
            val invalidSource = invalidLicense || rejectedStatus ||
                check?.reachability == SourceReachability.NotVideo || check?.kind == SourceCheckClass.Gone
            val retryAfterMs = check?.retryAfterMs ?: 0L
            val failedVlcStartup = !hadFrames && !player.usesMedia3 && stream.url in preferVlc
            val preferNextSource = nextIdx != null && (retryAfterMs > 15_000L || failedVlcStartup || cannotResume)
            val retryLimit = if (pinned && !hadFrames) 1 else RECOVERY_BACKOFF_MS.size
            if (!invalidSource && !preferNextSource && sameSourceRetries < retryLimit) {
                val delayMs = maxOf(RECOVERY_BACKOFF_MS[sameSourceRetries], retryAfterMs.coerceAtMost(15_000L))
                sameSourceRetries++
                sessionReopens++
                recoveryLabel = "Reconnecting…"
                delay(delayMs)
                if (generation != openGeneration || stream != activeStream || switchingEpisode) return
                if (sameSourceRetries == 1 && !player.usesMedia3 && !hadFrames && needsMultiAudioVlc(stream)) {
                    rejectedMultiAudioVlc.add(stream.url)
                } else if (sameSourceRetries == 1 && player.usesMedia3 && allowVlcFallback && stream.isUnencrypted()) {
                    preferVlc.add(stream.url)
                } else if (!player.usesMedia3 && !isLive && sameSourceRetries == 1 && relay == null &&
                    (canRelayDirectSource(stream) || canRelayAdaptiveSource(stream)) &&
                    check?.reachability in setOf(SourceReachability.Reached, SourceReachability.NoRanges)) {
                    relay = runCatching { stream to LocalPlaybackRelay(context, stream, cacheSegments = !isLive && stream !in bypassedRelaySources) }.getOrNull()
                }
                if (cannotResume) {
                    sourceSwitchPosition = null
                    heldSwitchFrame = null
                    gestureStatus.show("Seeking isn't available on this source. Restarting playback.")
                }
                openCurrentStream(if (isLive || cannotResume) 0L else pos, keepPicture = keepPicture && hadFrames && !cannotResume)
                recoveryLabel = null
            } else {
                failedSources = failedSources + activeSourceIndex
                if (nextIdx != null) {
                    diagnostics?.failover(nextIdx)
                    sessionReopens++
                    recoveryLabel = "Switching source…"
                    delay(400)
                    if (generation != openGeneration || stream != activeStream || switchingEpisode) return
                    switchSource(nextIdx, keepPicture = false)
                } else if ((launch.additionalSources != null || launch.streamAdditionalSources != null) && !extraSourcesRequested && currentItem.url == launch.item.url) {
                    extraSourcesRequested = true
                    failure = reason
                    recoveryLabel = null
                } else {
                    if (check?.access == SourceAccess.Verification) {
                        verification.show(stream, check.site ?: "Provider")
                    }
                    failure = when {
                        check?.reachability == SourceReachability.Encrypted -> "This source uses encrypted media."
                        check?.access != null -> sourceAccessMessage(check.access, check.site)
                        check?.reachability == SourceReachability.NotVideo -> "The source returned a web page."
                        rejectedStatus || check?.kind == SourceCheckClass.Gone -> "This playback link is unavailable."
                        else -> reason
                    }
                    recoveryLabel = null
                }
            }
        } finally {
            recovering = false
        }
    }

    var recoveryJob by remember(launch) { mutableStateOf<Job?>(null) }
    fun triggerRecovery(reason: String, keepPicture: Boolean, resumeAtMs: Long? = null, checkSource: Boolean = false) {
        if (recoveryJob?.isActive == true) return
        val generation = openGeneration
        val stream = activeStream
        recoveryJob = scope.launch {
            // State observers are restarted when the engine or open generation changes.
            // Own the operation in the player scope so the retry can finish opening.
            sourceSwitch?.join()
            if (generation == openGeneration && stream == activeStream && failure == null) {
                recoverPlayback(reason, keepPicture, resumeAtMs, checkSource)
            }
        }
    }

    suspend fun recoverVideo(reading: VideoHealthReading, positionMs: Long) {
        if (reading.health != VideoHealth.Healthy) diagnostics?.health(reading.smoothness)
        if (reading.health != VideoHealth.Healthy &&
            reading.smoothness in setOf(PlaybackSmoothness.SourceCorrupt, PlaybackSmoothness.SourceDiscontinuous)
        ) {
            triggerRecovery("Video source is unstable", keepPicture = true, checkSource = true)
            return
        }
        when (reading.health) {
            VideoHealth.Healthy -> Unit
            VideoHealth.Absent -> {
                if (!player.usesMedia3 && allowVlcFallback && hardwareFirst && !softwareRetry && reading.lostPictures == 0) {
                    softwareRetry = true
                    val softwareCap = deviceAdaptiveHeight(context, panelHeight, hardwareDecoding = false)
                    adaptiveRecoveryCap = minOf(adaptiveRecoveryCap, softwareCap)
                    qualityPick = qualityPick?.coerceAtMost(adaptiveRecoveryCap)
                    openCurrentStream(positionMs, keepPicture = true)
                } else {
                    triggerRecovery("Video stopped displaying", keepPicture = true)
                }
            }
            VideoHealth.Overwhelmed -> {
                if (!adaptiveSource) return
                val lowerCap = stepDownAdaptiveHeight(openedQualityCap) ?: return
                if (qualityPick != null) qualityPick = lowerCap
                else adaptiveRecoveryCap = lowerCap
                openCurrentStream(positionMs, keepPicture = true)
            }
        }
    }

    val activity = remember(context) { context.findActivity() }
    val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    val lifecycleState = lifecycle?.currentStateFlow?.collectAsState()?.value
    val foreground = lifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) != false
    var titleStarted by remember(currentItem.url) { mutableStateOf(false) }
    LaunchedEffect(hadFrames, currentItem.url) { if (hadFrames) titleStarted = true }
    val advisoryParent = currentItem.parentPlaybackUrl
    val advisoryId = sequenceOf(currentItem.imdbId, currentItem.syncData["imdb"],
        currentItem.syncData["imdbId"], currentItem.syncData["imdb_id"])
        .filterNotNull().map(String::trim).firstOrNull { it.matches(Regex("tt[0-9]+")) }
    val providerRating = currentItem.contentRating?.takeIf(String::isNotBlank)
    val advisoryLines by produceState(emptyList<String>(), advisoryId, advisoryParent, providerRating) {
        value = emptyList()
        if (currentItem.kind == MediaKind.livestream) return@produceState
        val apiKey = if (currentItem.syncData["nuvoraDiscovery"] == "nuvio") settings.nuvioTmdbKey else settings.tmdbKey
        val metadata = try {
            kotlinx.coroutines.withTimeoutOrNull(6_000) {
                artwork.playbackAdvisoryMetadata(
                    currentItem.copy(imdbId = advisoryId, contentRating = providerRating),
                    settings.exploreLanguage, apiKey,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val guide = PlaybackAdvisories.forTitle(metadata?.first ?: advisoryId)
        value = (listOfNotNull(metadata?.second ?: providerRating) + guide).distinct()
    }
    var advisoryDismissed by remember(currentItem.url) { mutableStateOf(false) }
    var revealedAdvisories by remember(currentItem.url) { mutableIntStateOf(0) }
    val showAdvisory = titleStarted && !advisoryDismissed && advisoryLines.isNotEmpty() && foreground
    LaunchedEffect(showAdvisory, advisoryLines, currentItem.url) {
        if (showAdvisory) {
            revealedAdvisories = 0
            delay(240)
            repeat(advisoryLines.size) {
                delay(155)
                revealedAdvisories = it + 1
            }
            delay(4_250)
            advisoryDismissed = true
        }
    }
    val released = remember(player) { java.util.concurrent.atomic.AtomicBoolean() }
    val releasePlayback by rememberUpdatedState<(Boolean) -> Unit> { backgrounded ->
        if (released.compareAndSet(false, true)) {
            scope.coroutineContext.cancelChildren()
            val latest = player.state.value
            retain(launch.copy(
                item = currentItem,
                stream = activeStream,
                candidates = candidates,
                initialEpisode = currentEpisode,
                resumeFraction = if (latest.position > 0) null else launch.resumeFraction,
                startPositionMs = if (isLive) 0L else latest.position.takeIf { it > 0 } ?: resumeTargetMs,
                startPaused = backgrounded || latest.state == "paused" && !resumeAfterPanel,
                resumeOnPlay = backgrounded,
                skipFindingScreen = launch.skipFindingScreen || backgrounded,
                startTorrentFile = torrentFileOverride,
                startPlaybackSpeed = desiredSpeed,
                startAudioDelayUs = desiredAudioDelay,
                startVolume = latest.volume,
                additionalSources = launch.additionalSources.takeIf { currentItem.url == launch.item.url },
                streamAdditionalSources = launch.streamAdditionalSources.takeIf { currentItem.url == launch.item.url },
            ))
            persist()
            stopScrobble()
            val activeRelay = relay?.second
            val closeResources = Runnable {
                player.close()
                torrent.close()
                activeRelay?.close()
            }
            if (leavingPlayer) {
                // Give the returning screen time to draw before main-thread player release.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(closeResources, 32L)
            } else closeResources.run()
        }
    }
    DisposableEffect(player, lifecycle) {
        var backgroundRelease: Job? = null
        var resumeInPlace = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    if (activity?.isInPictureInPictureMode != true && backgroundRelease == null) {
                        resumeInPlace = player.state.value.state in setOf("playing", "buffering")
                        backgroundRelease = scope.launch {
                            player.pause()
                            delay(60_000)
                            releasePlayback(true)
                        }
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    val stillOpen = backgroundRelease != null && !released.get()
                    backgroundRelease?.cancel()
                    backgroundRelease = null
                    if (stillOpen && resumeInPlace) scope.launch { player.play() }
                    resumeInPlace = false
                }
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            backgroundRelease?.cancel()
            lifecycle?.removeObserver(observer)
            releasePlayback(lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == false)
        }
    }

    DisposableEffect(device, volumeRequests) {
        onDispose {
            volumeRequests.close()
            device.close()
        }
    }
    LaunchedEffect(volume, settings.maxVolumePercent) {
        for (request in volumeRequests) {
            try {
                val actual = volume.set(request, settings.maxVolumePercent)
                if (volumeDialogLevel == request) volumeDialogLevel = actual
                gestureStatus.show("Volume $actual%")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                gestureStatus.show("Volume is unavailable")
            }
        }
    }

    val subtitleLook = settings.subtitleLiveLook(createdSubtitleSize)
    LaunchedEffect(player, subtitleLook) {
        try {
            player.setSubtitleLook(
                textScale = subtitleLook.textScale,
                color = subtitleLook.color,
                backgroundColor = subtitleLook.boxColor,
                backgroundOpacity = subtitleLook.boxOpacity,
                outlineThickness = subtitleLook.outline,
                raise = subtitleLook.raise,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
        }
    }

    // Initial open
    LaunchedEffect(launch) {
        if (!launch.resumeOnPlay) openCurrentStream(resumeTargetMs, keepPicture = false, autoPlay = !launch.startPaused)
    }

    LaunchedEffect(player, openGeneration, activeStream, liveSource) {
        if (openGeneration == 0 || activeStream.adaptiveMimeType() == null) return@LaunchedEffect
        val generation = openGeneration
        val stream = activeStream
        val cached = activeManifestInfo.value
        val info = if (cached != null) cached else {
            val ready = player.state.first {
                it.videoWidth > 0 || (!liveSource && it.duration > 0) ||
                    it.state in setOf("error", "ended", "stopped")
            }
            if (ready.videoWidth <= 0 && (liveSource || ready.duration <= 0)) return@LaunchedEffect
            if (player.usesMedia3) return@LaunchedEffect
            val read = cachedPlaybackManifest(stream, liveSource || ready.isLive)
            read ?: return@LaunchedEffect
        }
        if (generation == openGeneration && stream == activeStream) {
            activeManifestInfo.value = info
            info.durationMs?.let(player::setMeasuredDuration)
        }
    }

    // Periodic history save
    LaunchedEffect(player, settings.recordHistory) {
        if (!settings.recordHistory) return@LaunchedEffect
        player.state.map { it.state }.distinctUntilChanged().collectLatest { playbackState ->
            if (playbackState == "paused") persist()
            if (playbackState == "playing") while (true) {
                delay(15_000)
                persist()
            }
        }
    }

    LaunchedEffect(sourceSidecars, currentItem.url, settings.subtitlesOff, settings.subtitleLanguage) {
        val previous = selectedSidecar
        if (previous?.fromSource == false || subtitleExplicitOff) return@LaunchedEffect
        if (previous != null && previous !in sourceSidecars) {
            val language = languageCodeOf(previous.language) ?: languageCodeOfTrack(previous.label)
            val matchingLanguage = sourceSidecars.filter {
                (languageCodeOf(it.language) ?: languageCodeOfTrack(it.label)) == language
            }
            selectedSidecar = sourceSidecars.firstOrNull { it.url == previous.url }
                ?: matchingLanguage.firstOrNull { it.label == previous.label }
                ?: matchingLanguage.firstOrNull { language != null }
        }
        if (selectedSidecar == null && !subtitlePicked && !settings.subtitlesOff) {
            val preferred = languageCodeOf(settings.subtitleLanguage)
            if (preferred != null) selectedSidecar = sourceSidecars.firstOrNull { track ->
                (languageCodeOf(track.language) ?: languageCodeOfTrack(track.label)) == preferred
            }
        }
    }

    LaunchedEffect(selectedSidecar, settings.subtitleEncoding) {
        val track = selectedSidecar ?: return@LaunchedEffect
        sidecarLoading = true
        sidecarFallback = false
        sidecarTimeline = null
        try {
            val timeline = loadSidecar(
                context, track, settings.subtitleEncoding,
                player.state.value.position.takeIf { it > 0 } ?: resumeTargetMs,
            ) { partial ->
                withContext(Dispatchers.Main.immediate) { if (selectedSidecar == track) sidecarTimeline = partial }
            }
            if (selectedSidecar == track) {
                sidecarTimeline = timeline
                sidecarFallback = timeline == null
            }
        } finally {
            sidecarLoading = false
        }
    }

    LaunchedEffect(selectedSidecar, sidecarFallback, openGeneration) {
        val track = selectedSidecar ?: return@LaunchedEffect
        if (!sidecarFallback) return@LaunchedEffect
        val ready = player.state.first { it.state in setOf("playing", "paused", "error", "ended", "stopped") }
        if (ready.state != "playing" && ready.state != "paused") return@LaunchedEffect
        try {
            player.addSubtitle(track.url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            gestureStatus.show("Couldn't open subtitle file")
            selectedSidecar = null
        }
    }

    // Track refresh + preference enforcement
    LaunchedEffect(
        player, openGeneration, state.trackRevision, state.state, state.subtitleTrack, seekDisplayMs == null,
        selectedSidecar, sidecarTimeline != null, subtitleExplicitOff, hadFrames,
        settings.audioLanguage, settings.subtitleLanguage, settings.subtitlesOff,
    ) {
        if (state.state != "playing" && state.state != "paused") return@LaunchedEffect
        val generation = openGeneration
        try {
            val rawAudio = player.getAudioTracks()
            val rawSubtitles = player.getSubtitleTracks()
            val (audioLanguages, subtitleLanguages) = try {
                player.getTrackLanguages()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                emptyList<String?>() to emptyList<String?>()
            }
            val audio = withTrackLanguageLabels(rawAudio, audioLanguages)
            val subtitles = withTrackLanguageLabels(rawSubtitles, subtitleLanguages)
            if (generation != openGeneration) return@LaunchedEffect
            audioTracks = audio
            subtitleTracks = subtitles

            val audioMemory = rememberedAudio
            val activeAudio = player.state.value.audioTrack
            val targetAudio = audioMemory?.let { findRememberedTrack(audio, it)?.first }
                ?: preferredAudioTrack(audio, settings.audioLanguage, activeAudio)
                ?: audio.firstOrNull { it.first >= 0 }?.first?.takeIf { activeAudio < 0 }
            if (targetAudio != null && targetAudio != activeAudio) {
                player.setAudioTrack(targetAudio)
                if (!player.usesMedia3 && seekDisplayMs == null) {
                    delay(500)
                    if (generation == openGeneration && player.state.value.audioTrack < 0) player.setAudioTrack(targetAudio)
                }
            }
            if (generation != openGeneration) return@LaunchedEffect

            val activeSubtitle = player.state.value.subtitleTrack
            if (sidecarTimeline != null || subtitleExplicitOff ||
                (!subtitlePicked && selectedSidecar == null && settings.subtitlesOff)
            ) {
                if (activeSubtitle >= 0) player.setSubtitleTrack(-1)
            } else if (selectedSidecar == null) {
                val subtitleMemory = rememberedSubtitle
                val targetSubtitle = if (subtitleMemory != null) findRememberedTrack(subtitles, subtitleMemory)?.first
                    else if (!subtitlePicked && panelTab != PlayerPanelTab.Subtitles)
                        preferredSubtitleTrack(subtitles, settings.subtitleLanguage, activeSubtitle)
                    else null
                if (targetSubtitle != null && targetSubtitle != activeSubtitle) {
                    player.setSubtitleTrack(targetSubtitle)
                } else if (targetSubtitle == null && activeSubtitle < 0 && !subtitlePicked &&
                    hadFrames && panelTab != PlayerPanelTab.Subtitles
                ) {
                    selectedSidecar = sourceSidecars.lastOrNull()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    // Track whether source has produced frames & resume position
    val onPicture by rememberUpdatedState<(Long) -> Unit>({ position ->
        if (torrentOpening || sourceSwitchPosition != null && openGeneration < sourceSwitchOpenGeneration) return@rememberUpdatedState
        if (!hadFrames) {
            hadFrames = true
            displayedEpisode = true
            diagnostics?.firstPicture(activeSourceIndex)
            if (activeSourceIndex !in playedSources) onSourcePlayed(activeStream)
            playedSources = playedSources + activeSourceIndex
            recoveryLabel = null
        }
        val target = sourceSwitchPosition
        if (target != null && player.state.value.state == "playing" && !player.state.value.pictureHeld &&
            (target == 0L || position >= target - 350L)) {
            sourceSwitchPosition = null
            heldSwitchFrame = null
        }
        if (position > 0 && sourceSwitchPosition == null) resumeTargetMs = position
    })
    LaunchedEffect(failure) {
        if (failure != null) {
            sourceSwitchPosition = null
            heldSwitchFrame = null
        }
    }
    LaunchedEffect(player, openGeneration) {
        player.state.collect { latest ->
            if ((!hadFrames && player.hasRenderedAdaptiveFrame) || (hadFrames && latest.state == "playing")) {
                onPicture(latest.position)
            }
        }
    }

    LaunchedEffect(player, openGeneration, hadFrames, sourceSwitchPosition) {
        val target = sourceSwitchPosition?.takeIf { it > 0 } ?: return@LaunchedEffect
        if (!hadFrames || openGeneration < sourceSwitchOpenGeneration) return@LaunchedEffect
        delay(1_200L)
        val current = player.state.value
        if (current.position >= target - 350L) return@LaunchedEffect
        if (sourceChecks[activeSourceIndex] == SourceReachability.NoRanges ||
            current.state in setOf("playing", "paused") && !current.isSeekable) {
            sourceSwitchPosition = null
            heldSwitchFrame = null
            gestureStatus.show("This source plays from the beginning because it can't seek.")
            return@LaunchedEffect
        }
        val reached = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
            player.state.first { it.position >= target - 350L }
        }
        if (reached == null && sourceSwitchPosition == target && failure == null) {
            sourceSwitchPosition = null
            heldSwitchFrame = null
            gestureStatus.show("Couldn't resume at the saved position on this source.")
        }
    }

    val finishHistory by rememberUpdatedState { completeHistory() }
    LaunchedEffect(player, completion, isLive) {
        player.state.map { Triple(it.position, it.duration, it.state) }.distinctUntilChanged()
            .collect { (pos, length, stage) ->
                if (stage == "playing" || stage == "buffering" || stage == "paused") {
                    endProgress.remember(pos, length)
                }
                if (!isLive && (stage == "playing" || stage == "ended") && completion.observe(pos, length)) finishHistory()
            }
    }

    // Trakt scrobble
    LaunchedEffect(player, currentItem.url, state.state, state.duration > 0, torrentOpening, torrentFileOverride) {
        if (torrentOpening || torrentFileOverride != null || state.duration <= 0 || trackingCompleted) return@LaunchedEffect
        val action = when (state.state) {
            "playing" -> "start"
            "paused" -> if (reported != null) "pause" else null
            else -> null
        }
        if (action != null && action != reported) {
            reported = action
            dispatch(currentItem, action, (player.state.value.position.toDouble() / state.duration).coerceIn(0.0, 1.0), trackingSession)
        }
    }

    // Some progressive streams report a container/source error on their final bytes.
    LaunchedEffect(state.state, openGeneration) {
        if (switchingEpisode || recovering || failure != null || endedCardVisible) return@LaunchedEffect
        val latest = player.state.value
        when (latest.state) {
            "ended" -> {
                if (endProgress.isInterrupted(latest.position, latest.duration, isLive)) {
                    triggerRecovery("Stream ended unexpectedly", keepPicture = true)
                } else finishPlayback()
            }
            "error" -> {
                if (!isLive && endProgress.hasReachedEnd(latest.position, latest.duration)) {
                    finishPlayback()
                } else {
                    triggerRecovery(latest.error ?: "Playback failed", keepPicture = true, checkSource = true)
                }
            }
        }
    }

    val monitorPlayback = !inPip && !endedCardVisible && failure == null &&
        state.state in setOf("opening", "buffering", "playing")
    LaunchedEffect(openGeneration, activeStream, currentItem.url, monitorPlayback) {
        if (!monitorPlayback) {
            stallClock.restart()
            return@LaunchedEffect
        }
        stallClock.restart()
        val generation = openGeneration
        var watchedSeekAtMs = lastSeekAtMs
        while (true) {
            val media3 = player.usesMedia3
            val interval = when {
                media3 && hadFrames && healthyPlayMs >= HEALTHY_RESET_MS -> 1500L
                media3 || hadFrames -> 1000L
                else -> 250L
            }
            delay(interval)
            val snap = player.state.value
            if (inPip || switchingEpisode || recovering || endedCardVisible || failure != null ||
                snap.state in setOf("paused", "idle", "stopped", "ended", "error")
            ) {
                stallClock.restart()
                videoHealthWatch.reset()
                starvedVideoWatch.reset()
                bufferFraction = 0f
                continue
            }
            if (watchedSeekAtMs != lastSeekAtMs) {
                watchedSeekAtMs = lastSeekAtMs
                stallClock.restart()
                videoHealthWatch.reset()
                starvedVideoWatch.reset()
                continue
            }

            val stats = try {
                player.getMediaStats()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (generation != openGeneration || switchingEpisode || recovering) continue
            val adaptive = adaptiveSource
            val nowMs = SystemClock.elapsedRealtime()
            val arrivalBytes = if (stats != null) {
                if (media3 || !adaptive) stats.readBytes else stats.demuxReadBytes
            } else 0L
            val bufferedPosition = if (media3) player.bufferedPositionMs() else null
            val bufferAdvanced = bufferedPosition != null && lastBufferedPosition >= 0L &&
                bufferedPosition > lastBufferedPosition
            lastBufferedPosition = bufferedPosition ?: -1L
            if (stats != null && (arrivalBytes > lastArrivalBytes || bufferAdvanced)) {
                lastArrivalBytes = arrivalBytes
                bytesArrivedAtMs = nowMs
            }
            val arriving = stats != null && (nowMs - bytesArrivedAtMs) <= 5000L

            if (!hadFrames) {
                if ((stats?.displayedPictures ?: 0) > 0 && snap.state in setOf("playing", "buffering", "paused")) {
                    onPicture(snap.position)
                    continue
                }
                firstFrameWatch.sample(
                    state = snap.state,
                    prebuffer = snap.bufferingProgress,
                    readBytes = stats?.readBytes ?: 0L,
                    demuxReadBytes = stats?.demuxReadBytes ?: 0L,
                    decodedVideo = stats?.decodedVideo ?: 0,
                    decodedAudio = stats?.decodedAudio ?: 0,
                )
                val earlyFallback = media3 && allowVlcFallback && activeStream.isUnencrypted() &&
                    !isTorrentAddress(activeStream.url) && !recovering
                val alternateAfterVlc = !media3 && activeStream.url in preferVlc &&
                    nextFailoverIndex(activeSourceIndex, candidates.size, triedSources) != null
                if (firstFrameWatch.timedOut(
                    idleLimitMs = when {
                        earlyFallback -> 8_000L
                        alternateAfterVlc -> 12_000L
                        else -> 30_000L
                    },
                    totalLimitMs = if (earlyFallback || alternateAfterVlc) 20_000L else 60_000L,
                )) {
                    triggerRecovery("Source timed out before starting", keepPicture = false, checkSource = true)
                }
                continue
            }

            val moved = stallClock.tick(snap.position)
            val pendingSeek = pendingBufferSeekMs
            if (media3 && !isLive) {
                bufferFraction = player.bufferedFraction() ?: 0f
                if (pendingSeek != null) pendingBufferSeekMs = null
            } else if (!isLive && stats?.available == true && hadFrames) {
                val ahead = bufferEstimator.sample(
                    readBytes = stats.readBytes,
                    demuxBytes = stats.demuxReadBytes,
                    positionMs = pendingSeek ?: snap.position,
                    atMs = nowMs,
                    seeked = pendingSeek != null,
                    speed = snap.playbackSpeed,
                    capacityBytes = bufferCapacityBytes,
                )
                if (pendingSeek != null) pendingBufferSeekMs = null
                bufferFraction = if (moved && pendingSeek == null) bufferedFraction(snap.position, snap.duration, ahead) else 0f
            } else {
                bufferFraction = 0f
            }
            if (moved) {
                lastStallAction = StallAction.None
                healthyPlayMs += interval
                if (healthyPlayMs >= HEALTHY_RESET_MS) {
                    sameSourceRetries = 0
                }
                if (stats != null && stats.available && snap.videoWidth > 0 && snap.videoHeight > 0 &&
                    liveSeekJob?.isActive != true
                ) {
                    val starvedAt = if (adaptive) starvedVideoWatch.sample(
                        decoded = stats.decodedVideo,
                        positionMs = snap.position,
                        running = snap.state == "playing",
                        remainingMs = snap.duration.takeIf { it > 0 }?.minus(snap.position),
                    ) else null
                    if (starvedAt != null) {
                        videoHealthWatch.reset()
                        starvedVideoWatch.reset()
                        triggerRecovery("Video stopped receiving frames", keepPicture = true, resumeAtMs = starvedAt)
                        continue
                    }
                    videoHealthWatch.sample(stats, nowMs)?.let { recoverVideo(it, snap.position) }
                } else {
                    videoHealthWatch.reset()
                    starvedVideoWatch.reset()
                }
            } else {
                healthyPlayMs = 0L
                videoHealthWatch.reset()
                val afterSeek = (nowMs - lastSeekAtMs) <= 2000L || stallClock.stalledForMs > 0L && (nowMs - lastSeekAtMs) <= STALL_RECOVER_AFTER_SEEK_MS
                val action = stallActionFor(
                    stalledForMs = stallClock.stalledForMs,
                    hadFrames = true,
                    lastAction = lastStallAction,
                    arriving = arriving,
                    afterSeek = afterSeek,
                    adaptive = adaptive,
                )
                if (action == StallAction.Nudge && !media3 && liveSeekJob?.isActive != true) {
                    lastStallAction = StallAction.Nudge
                    runCatching { player.play() }
                } else if (action == StallAction.Recover) {
                    lastStallAction = StallAction.Recover
                    triggerRecovery("Playback stalled", keepPicture = true,
                        checkSource = !isLive && !adaptive && activeStream.url.toHttpUrlOrNull() != null)
                }
            }
        }
    }

    // Auto-hide controls while playing
    val showResumeHint = resumeHintMs > 0 && !resumeHintDismissed && canSeek && !isLive && state.state in setOf("playing", "paused") &&
        !controlsLocked && panelTab == null && !endedCardVisible && !inPip && failure == null
    LaunchedEffect(resumeHintMs, showResumeHint, accessibleNavigation, remote) {
        if (showResumeHint && !accessibleNavigation && !remote) {
            delay(6_000)
            resumeHintDismissed = true
        }
    }
    val chromeHeld = panelTab != null || channelDrawerOpen || speedDialog || volumeDialogLevel != null || failure != null ||
        switchingEpisode || endedCardVisible || scrub != null || showResumeHint || accessibleNavigation
    LaunchedEffect(controlsVisible, state.state, chromeHeld, controlsLocked, chromeInteraction) {
        if (!controlsVisible || state.state != "playing" || chromeHeld) return@LaunchedEffect
        delay(if (controlsLocked) 3000L else 3800L)
        controlsVisible = false
        if (remote) playerFocus.requestFocus()
    }

    fun adjustTrackDelay(delta: Long?, audio: Boolean) {
        val generation = openGeneration
        scope.launch {
            if (generation != openGeneration) return@launch
            val current = player.state.value
            val previous = if (audio) current.audioDelay else current.subtitleDelay
            val value = delta?.let { previous + it } ?: 0L
            try {
                if (audio) {
                    player.setAudioDelay(value)
                    desiredAudioDelay = value.coerceIn(-5_000_000L, 5_000_000L)
                } else player.setSubtitleDelay(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                // The readout stays at the last delay the engine accepted.
            }
        }
    }

    fun command(action: suspend () -> Unit) {
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { failure = error.message ?: "Player action failed" }
        }
    }


    fun pauseForOptions() {
        resumeAfterPanel = player.state.value.state in setOf("playing", "buffering")
        if (resumeAfterPanel) command { player.pause() }
    }

    fun showPanel(tab: PlayerPanelTab) {
        if (panelTab == null) pauseForOptions()
        panelTab = tab
    }

    fun closePanel(resumePlayback: Boolean = true) {
        panelTab = null
        if (resumePlayback && resumeAfterPanel) command { player.play() }
        resumeAfterPanel = false
    }

    fun closeVolume() {
        volumeDialogLevel = null
        closePanel()
    }

    fun closeSpeed() {
        speedDialog = false
        closePanel()
    }

    fun seekLive(fraction: Float, toLive: Boolean = false) {
        val before = player.state.value
        val window = LiveWindow.from(before, activeManifestInfo.value?.segmentMs) ?: return
        val destination = window.clamp(fraction)
        val target = window.positionAt(before.position, destination)
        val generation = openGeneration
        val stream = activeStream
        val itemUrl = currentItem.url
        liveSeekJob?.cancel()
        liveSeekJob = scope.launch {
            try {
                lastSeekAtMs = SystemClock.elapsedRealtime()
                player.seekToFraction(destination)
                val first = awaitLiveSeek(player, before.position, target)
                if (generation != openGeneration || stream != activeStream || itemUrl != currentItem.url ||
                    !first.canContinueLiveSeek() || liveSeekLanded(first.position, before.position, target)
                ) return@launch

                val updatedWindow = LiveWindow.from(first, activeManifestInfo.value?.segmentMs) ?: return@launch
                lastSeekAtMs = SystemClock.elapsedRealtime()
                player.seekToFraction(updatedWindow.fractionAt(target, first.position))
                val second = awaitLiveSeek(player, first.position, target)
                if (generation != openGeneration || stream != activeStream || itemUrl != currentItem.url ||
                    !second.canContinueLiveSeek() || recovering || switchingEpisode ||
                    kotlin.math.abs(second.position - target) <= window.segmentMs * 1.5
                ) return@launch

                liveSeekJob = null
                openCurrentStream(
                    startMs = 0,
                    keepPicture = true,
                    liveDelayMs = if (toLive) PlayerDebugFlags.liveDelayMs else window.behind(destination),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == openGeneration && stream == activeStream) {
                    failure = error.message ?: "Couldn't seek in the live stream"
                }
            }
        }
    }

    val seekCommands = remember(player) { kotlinx.coroutines.channels.Channel<Pair<Int, Long>>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    fun seekTo(targetMs: Long) {
        if (switchingEpisode) return
        val latest = player.state.value
        diagnostics?.seek(targetMs)
        if (liveSource || latest.isLive) {
            LiveWindow.from(latest, activeManifestInfo.value?.segmentMs)?.step(targetMs - latest.position)?.let { seekLive(it) }
            return
        }
        if (!latest.isSeekable || sourceChecks[activeSourceIndex] == SourceReachability.NoRanges) {
            gestureStatus.show("Seeking isn't available on this source.")
            return
        }
        val clamped = if (latest.duration > 0) targetMs.coerceIn(0L, latest.duration) else targetMs.coerceAtLeast(0L)
        endProgress.reset()
        lastSeekAtMs = SystemClock.elapsedRealtime()
        seekDisplayMs = clamped
        pendingBufferSeekMs = clamped
        bufferFraction = 0f
        torrentWarmJob?.cancel()
        val torrentTarget = torrentInfo
        if (torrentTarget != null && kotlin.math.abs(clamped - latest.position) >= 30_000L) {
            torrentWarmJob = scope.launch { torrent.warmSeek(torrentTarget, clamped, latest.duration) }
        }
        val generation = openGeneration
        seekCommands.trySend(generation to clamped)
    }
    LaunchedEffect(player) {
        for (first in seekCommands) {
            delay(70)
            val (generation, position) = seekCommands.tryReceive().getOrNull() ?: first
            if (generation != openGeneration || switchingEpisode || !player.state.value.isSeekable ||
                sourceChecks[activeSourceIndex] == SourceReachability.NoRanges) continue
            try {
                player.seekTo(position)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                seekDisplayMs = null
            }
        }
    }
    LaunchedEffect(seekDisplayMs, lastSeekAtMs) {
        val target = seekDisplayMs ?: return@LaunchedEffect
        val reached = kotlinx.coroutines.withTimeoutOrNull(6_000L) {
            player.state.first { sample -> kotlin.math.abs(sample.position - target) <= 1_500L }
        }
        if (reached == null) {
            val generation = openGeneration
            val stream = activeStream
            val index = activeSourceIndex
            if (stream.adaptiveMimeType() == null && stream.url.toHttpUrlOrNull() != null &&
                sourceChecks[index] == null &&
                PlaybackSourceChecker.check(stream)?.reachability == SourceReachability.NoRanges &&
                generation == openGeneration && stream == activeStream) {
                sourceChecks = sourceChecks + (index to SourceReachability.NoRanges)
                gestureStatus.show("Seeking isn't available on this source.")
            }
        }
        if (seekDisplayMs == target) seekDisplayMs = null
    }

    LaunchedEffect(player, launch) {
        val fraction = launch.resumeFraction ?: return@LaunchedEffect
        val ready = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
            player.state.first { snap ->
                snap.duration > 0 && snap.isSeekable && !snap.isLive && snap.state in setOf("playing", "paused")
            }
        } ?: return@LaunchedEffect
        val target = resumePositionFromProgress(fraction, ready.duration) ?: return@LaunchedEffect
        if (currentItem.url != launch.item.url || liveSource || switchingEpisode || lastSeekAtMs > 0L) return@LaunchedEffect
        if (kotlin.math.abs(ready.position - target) > 1_000L) {
            resumeHintMs = target
            seekTo(target)
        }
    }

    fun pickQuality(height: Int?) {
        if (height == qualityPick || (height != null && height !in qualityLadder)) return
        qualityPick = height
        val cap = height ?: autoQualityCap
        val manual = height != null
        // Media3 applies manual locks and Auto ABR live without restarting playback.
        if (player.setVideoQuality(height, autoQualityCap)) {
            openedQualityCap = cap
            openedQualityManual = manual
            return
        }
        if (cap == openedQualityCap && manual == openedQualityManual) return
        val latest = player.state.value
        val position = latest.position.takeIf { it > 0 } ?: resumeTargetMs
        command { openCurrentStream(startMs = position, keepPicture = true) }
    }

    // PiP listener
    val currentSeek by rememberUpdatedState<(Long) -> Unit>(::seekTo)
    val currentCanSeek by rememberUpdatedState(canSeek)
    DisposableEffect(player, pip, remote) {
        if (!remote) pip.attach { action ->
            val latest = player.state.value
            command {
                when (action) {
                    PlaybackPip.Command.Play -> player.play()
                    PlaybackPip.Command.Pause -> player.pause()
                    PlaybackPip.Command.Rewind, PlaybackPip.Command.Forward -> {
                        if (currentCanSeek) {
                            val delta = if (action == PlaybackPip.Command.Rewind) -10_000L else 10_000L
                            currentSeek(latest.position + delta)
                        }
                    }
                }
            }
        }
        onDispose { pip.detach() }
    }
    val autoPip = !remote && !leavingPlayer && failure == null &&
        (state.state == "playing" || state.state == "buffering" && hadFrames)
    LaunchedEffect(inPip, autoPip, state.state, state.isSeekable, state.videoWidth, state.videoHeight) {
        if (!remote) pip.update(player.state.value, player.view, autoPip)
        if (inPip) {
            panelTab = null
            speedDialog = false
            volumeDialogLevel = null
        }
    }

    fun selectSidecar(track: SidecarTrack) {
        settingsRepository.setSubtitlesOff(false)
        rememberedSubtitle = null
        subtitlePicked = true
        subtitleExplicitOff = false
        selectedSidecar = track
    }

    fun addSidecar(uri: Uri, label: String) {
        val track = SidecarTrack(uri.toString(), label)
        manualSidecars = (manualSidecars.filterNot { it.url == track.url } + track)
        selectSidecar(track)
    }

    val localSubtitle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addSidecar(uri, "Local subtitle")
    }

    val findingEpisode = currentItem
    val finishPlayer by rememberUpdatedState(onClose)
    fun close() {
        if (leavingPlayer) return
        leavingPlayer = true
        finishPlayer(currentItem, currentEpisode)
    }
    fun togglePlayback() = command {
        if (switchingEpisode) return@command
        when {
            awaitingResumePlay -> openCurrentStream(resumeTargetMs, keepPicture = false)
            state.state == "playing" -> player.pause()
            else -> player.play()
        }
    }
    val finding = !activeStream.appLocalMedia && !displayedEpisode && !awaitingResumePlay && !skippedFinding &&
        ((!hadFrames && state.state != "paused") || switchingEpisode) && state.state != "ended" &&
        failure == null && !endedCardVisible && panelTab == null
    var pauseDetailsDismissed by remember(state.state, currentItem.url) { mutableStateOf(false) }
    val pauseDetailsReady by produceState(false, remote, state.state, displayedEpisode, panelTab, failure, showResumeHint, seekDisplayMs == null) {
        value = false
        if (remote && state.state == "paused" && displayedEpisode && panelTab == null && failure == null &&
            !showResumeHint && seekDisplayMs == null) {
            delay(700)
            value = true
        }
    }
    val showPauseDetails = pauseDetailsReady && state.state == "paused" && !pauseDetailsDismissed && !switchingEpisode
    LaunchedEffect(remote, timedAction, panelTab, controlsLocked, endedCardVisible, inPip, showPauseDetails) {
        if (remote && timedAction != null && panelTab == null && !controlsLocked && !endedCardVisible && !inPip && !showPauseDetails) {
            withFrameNanos { }
            tvNextFocus.requestFocus()
        }
    }
    LaunchedEffect(remote, controlsVisible, panelTab, channelDrawerOpen, endedCardVisible, inPip, failure, finding, showResumeHint, showPauseDetails) {
        if (!remote || showResumeHint || channelDrawerOpen) return@LaunchedEffect
        if (panelTab == null && !inPip) {
            if (showPauseDetails) {
                playerFocus.requestFocus()
            } else if (endedCardVisible) {
                withFrameNanos { }
                playPauseFocus.requestFocus()
            } else if (controlsVisible && failure == null && !finding) {
                withFrameNanos { }
                if (!hasTimedAction || !tvNextFocus.requestFocus()) playPauseFocus.requestFocus()
            } else if (failure != null) {
                withFrameNanos { }
                tvFailureFocus.requestFocus()
            } else if (!finding) playerFocus.requestFocus()
        }
    }
    BackHandler(enabled = !inPip) {
        val now = SystemClock.elapsedRealtime()
        when {
            channelDrawerOpen -> channelDrawerOpen = false
            panelTab != null -> closePanel()
            finding -> close()
            volumeDialogLevel != null -> closeVolume()
            speedDialog -> closeSpeed()
            controlsLocked -> {
                if (now <= lockEscapeDeadlineMs) {
                    controlsLocked = false
                    close()
                } else {
                    lockEscapeDeadlineMs = now + 2000L
                    controlsVisible = true
                    gestureStatus.show("Press Back again to exit")
                }
            }
            showResumeHint && !remote -> resumeHintDismissed = true
            else -> close()
        }
    }

    Box(
        Modifier.fillMaxSize().background(PlayerDebugFlags.screenBackdrop)
            .then(if (foreground && !inPip && (torrentOpening || keepsScreenOnForPlayback(state.state))) Modifier.keepScreenOn() else Modifier)
            .focusRequester(playerFocus)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (controlsVisible) chromeInteraction++
                }
            }
            .onPreviewKeyEvent { event ->
                if (channelDrawerOpen) return@onPreviewKeyEvent false
                if (showPauseDetails) {
                    if (event.key.activatesPlayerControl()) {
                        if (event.type == KeyEventType.KeyUp) togglePlayback()
                        return@onPreviewKeyEvent true
                    }
                    if (event.key in setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Menu)) {
                        if (event.type == KeyEventType.KeyDown) {
                            pauseDetailsDismissed = true
                            controlsVisible = true
                            chromeInteraction++
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                if (remote && panelTab == null && !finding && !endedCardVisible && failure == null) {
                    val keyCode = event.nativeKeyEvent.keyCode
                    when (keyCode) {
                        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                        android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
                        android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                        android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                        android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                        android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                            if (event.type == KeyEventType.KeyUp) {
                                controlsVisible = true
                                chromeInteraction++
                                when (keyCode) {
                                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePlayback()
                                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> if (state.state != "playing") togglePlayback()
                                    android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> if (state.state == "playing" || state.state == "buffering") command { player.pause() }
                                    else -> if (canSeek) {
                                        val rewind = keyCode == android.view.KeyEvent.KEYCODE_MEDIA_REWIND ||
                                            keyCode == android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD
                                        val step = if (rewind) -settings.seekSeconds else settings.seekSeconds
                                        seekTo((seekDisplayMs ?: player.state.value.position) + step * 1000L)
                                        gestureStatus.showSeek(step.toLong(), rewind)
                                    }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                if (!remote || event.type != KeyEventType.KeyDown || panelTab != null || endedCardVisible) {
                    return@onPreviewKeyEvent false
                }
                if (!controlsVisible) {
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            if (canSeek) {
                                val step = (if (event.key == Key.DirectionLeft) -1 else 1) * settings.seekSeconds
                                seekTo((seekDisplayMs ?: player.state.value.position) + step * 1000L)
                                gestureStatus.showSeek(step.toLong(), step < 0)
                            }
                            true
                        }
                        Key.DirectionUp, Key.DirectionDown, Key.Menu -> {
                            controlsVisible = true
                            true
                        }
                        Key.MediaPlayPause -> {
                            togglePlayback()
                            true
                        }
                        else -> event.key.activatesPlayerControl().also { if (it) controlsVisible = true }
                    }
                } else {
                    chromeInteraction++
                    if (event.key == Key.MediaPlayPause) {
                        togglePlayback()
                        true
                    } else false
                }
            }
            .focusable(remote && panelTab == null && !channelDrawerOpen),
    ) {
        AndroidView(factory = { player.view }, modifier = Modifier.fillMaxSize().background(PlayerDebugFlags.rendererBackdrop))
        heldSwitchFrame?.let { frame ->
            Image(frame.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds)
        }
        sidecarTimeline?.let { timeline ->
            val controlInset = if (controlsVisible && !controlsLocked && !endedCardVisible && !inPip) {
                with(density) { bottomControlsHeight.toDp() }
            } else 0.dp
            SidecarSubtitleView(timeline, player, openGeneration, lastSeekAtMs, settings, controlInset)
        }
        if (inPip) return@Box
        if (finding) {
            PlaybackFindingScreen(findingEpisode, artwork) {
                PlaybackFindingProgress()
                if (activeStream.url.isNotBlank() && !torrentOpening && !debridOpening) {
                    SkipFindingButton {
                        skippedFinding = true
                        controlsVisible = true
                    }
                }
            }
            return@Box
        }
        androidx.compose.animation.AnimatedVisibility(showPauseDetails, enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut()) {
            TelevisionPauseDetails(currentItem, artwork)
        }

        if (!remote && !controlsLocked && panelTab == null) {
            PlaybackGestures(
                settings = settings,
                snapshot = { player.state.value.copy(isSeekable = canSeek && !isLive) },
                device = device,
                volume = volume,
                showControls = { controlsVisible = true },
                toggleControls = { controlsVisible = !controlsVisible },
                message = gestureStatus,
                seek = ::seekTo,
            )
        } else if (!remote && controlsLocked && panelTab == null) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures(onTap = { controlsVisible = !controlsVisible })
            })
        }

        gestureStatus.Overlay(when {
            debridOpening -> "Checking debrid availability…"
            torrentOpening -> "Loading torrent metadata…"
            else -> if (sourceSwitchPosition != null || sourceSwitch?.isActive == true) null else recoveryLabel
        }, Modifier.fillMaxSize())

        val loadingPlayback = failure == null && panelTab == null && (sourceSwitchPosition != null || switchingEpisode ||
            !awaitingResumePlay && !endedCardVisible && recoveryLabel == null && !torrentOpening &&
                (state.state == "opening" || state.state == "buffering" ||
                    skippedFinding && !hadFrames && state.state !in setOf("paused", "ended")))
        val transportVisible = controlsVisible && !showPauseDetails && !controlsLocked && !endedCardVisible && panelTab == null &&
            failure == null && !showResumeHint
        if (loadingPlayback && !transportVisible) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = Color.White, strokeWidth = 3.dp)
        }

        if (controlsLocked && controlsVisible) {
            FilledTonalIconButton(
                onClick = { controlsLocked = false },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp),
            ) {
                Icon(painterResource(R.drawable.ic_player_unlock), appStringResource(R.string.app_text_unlock_controls))
            }
        }

        val advisoryInHeader = showAdvisory && panelTab == null && failure == null &&
            !showPauseDetails && !showResumeHint && !controlsLocked
        androidx.compose.animation.AnimatedVisibility(
            visible = advisoryInHeader,
            modifier = Modifier.align(Alignment.TopStart),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            Box(Modifier.statusBarsPadding().padding(start = if (remote) 18.dp else 12.dp, top = 10.dp)) {
                    Column(Modifier.heightIn(min = 48.dp).padding(end = 12.dp, top = 10.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                        Box(Modifier.width(30.dp).height(2.dp).background(MaterialTheme.colorScheme.primary))
                        advisoryLines.forEachIndexed { index, text ->
                            androidx.compose.animation.AnimatedVisibility(index < revealedAdvisories,
                                enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInHorizontally { -it / 5 },
                                exit = androidx.compose.animation.fadeOut()) {
                                Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall)
                            }
                        }

                    }
            }
        }
        // Top Bar
        androidx.compose.animation.AnimatedVisibility(
            visible = !advisoryInHeader && (controlsVisible || endedCardVisible || failure != null) && !showPauseDetails && !controlsLocked && panelTab == null,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)))
                    .statusBarsPadding().padding(start = if (remote) 18.dp else 12.dp,
                        end = if (remote) PlayerChromeStyle.TvEdge else 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val backModifier = if (remote) Modifier.focusRequester(tvBackFocus).focusProperties {
                    down = when {
                        endedCardVisible -> playPauseFocus
                        failure != null -> tvFailureFocus
                        else -> tvActionFocus
                    }
                } else Modifier
                PlayerIcon(R.drawable.ic_player_back, appStringResource(R.string.setup_previous), modifier = backModifier, onClick = ::close)
                Column(Modifier.weight(1f).padding(start = 8.dp, end = 8.dp, top = 11.dp)) {
                    Text(
                        playbackDisplayTitle(episodeRetry?.let { episodeMediaItem(currentItem, it) } ?: currentItem),
                        color = Color.White,
                        style = if (remote) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        activeStream.displaySource,
                        modifier = Modifier.titleMarquee(remote && panelTab == null),
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hadFrames) StreamFormatBadges(activeStream, artwork, playerHeader = true,
                        decodedHeight = state.videoHeight.takeIf { it > 0 })
                }
                if (remote && hasEpisodePanel) {
                    TvPlayerAction(R.drawable.ic_player_episodes, appStringResource(R.string.ui_episodes),
                        Modifier.focusRequester(tvEpisodesFocus).focusProperties { down = playPauseFocus }) {
                        showPanel(PlayerPanelTab.Episodes)
                    }
                }
                Spacer(Modifier.width(8.dp))
                MtiviClock()
            }
        }

        val navigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val timedActionInset = if (controlsVisible && bottomControlsHeight > 0)
            with(density) { bottomControlsHeight.toDp() } + 6.dp else navigationInset + 24.dp
        androidx.compose.animation.AnimatedVisibility(
            visible = hasTimedAction && !showPauseDetails && !controlsLocked && !endedCardVisible && panelTab == null,
            modifier = Modifier.align(Alignment.BottomEnd).padding(
                end = if (remote) PlayerChromeStyle.TvEdge else PlayerChromeStyle.Edge,
                bottom = timedActionInset,
            ),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            val (skip, next) = (timedAction ?: previousTimedAction) ?: return@AnimatedVisibility
            val label = skip?.type?.label ?: appStringResource(R.string.ui_player_next_episode)
            val focus = if (remote) Modifier.focusRequester(tvNextFocus).focusProperties {
                up = tvActionFocus
                down = if (canSeek && state.duration > 0) tvSeekFocus else tvToolsFocus
            } else Modifier
            LightPlaybackButton(
                onClick = {
                    if (skip != null) seekTo((skip.end * 1000).toLong())
                    else next?.let(::switchEpisode)
                },
                enabled = hasTimedAction,
                modifier = focus,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            ) { Text(label) }
        }

        if (endedCardVisible && panelTab == null && !inPip) {
            PlayerMattePill(
                text = "", label = appStringResource(R.string.player_replay_current),
                onClick = {
                    endedCardVisible = false
                    completedHistoryUrl = null
                    reported = null
                    trackingSession = java.util.UUID.randomUUID().toString()
                    trackingCompleted = false
                    command { openCurrentStream(0L, keepPicture = false) }
                },
                modifier = Modifier.align(Alignment.Center).focusRequester(playPauseFocus)
                    .focusProperties { up = tvBackFocus },
                remote = remote, primary = true, icon = R.drawable.ic_player_replay,
            )
        }

        val playbackFailure = failure
        if (playbackFailure != null && panelTab == null && !inPip) {
            val needsVerification = verificationNotice != null
            val hasOtherSources = candidates.size > 1 || (launch.additionalSources != null || launch.streamAdditionalSources != null)
            PlayerFailureMessage(
                message = playbackFailure,
                actionLabel = appStringResource(if (needsVerification) R.string.app_text_verification else R.string.setup_retry),
                actionFocus = if (remote) Modifier.focusRequester(tvFailureFocus).focusProperties { up = tvBackFocus } else Modifier,
                modifier = Modifier.align(Alignment.Center),
                onAction = {
                    if (needsVerification) showingVerification = true else {
                        sameSourceRetries = 0
                        sessionReopens = 0
                        val failedEpisode = episodeRetry
                        if (failedEpisode != null) switchEpisode(failedEpisode)
                        else command { openCurrentStream(resumeTargetMs, keepPicture = false) }
                    }
                },
                openSources = if (hasOtherSources) ({ showPanel(PlayerPanelTab.Sources) }) else null,
            )
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = transportVisible,
            modifier = Modifier.align(Alignment.Center),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            val transport = if (remote) Modifier.focusRequester(tvActionFocus).focusRestorer(playPauseFocus) else Modifier
            val transportStep = if (remote) settings.seekSeconds else 10
            PlayerTransport(
                playing = state.state == "playing",
                seekSeconds = transportStep,
                canSeek = canSeek,
                remote = remote,
                focus = playPauseFocus,
                loading = loadingPlayback,
                rewind = {
                    seekTo((seekDisplayMs ?: player.state.value.position) - transportStep * 1000L)
                    gestureStatus.showSeek(-transportStep.toLong(), left = true)
                },
                toggle = ::togglePlayback,
                forward = {
                    seekTo((seekDisplayMs ?: player.state.value.position) + transportStep * 1000L)
                    gestureStatus.showSeek(transportStep.toLong(), left = false)
                },
                holdSeek = if (remote || liveSource) null else { direction ->
                    val latest = player.state.value
                    if (latest.duration > 0 && latest.isSeekable && !latest.isLive) {
                        val base = scrub?.let { (it * latest.duration).toLong() }
                            ?: seekDisplayMs ?: latest.position
                        val target = (base + direction * 10_000L).coerceIn(0L, latest.duration)
                        scrub = target.toFloat() / latest.duration
                    }
                },
                finishHold = { commit ->
                    if (commit) scrub?.let { seekTo((it * player.state.value.duration).toLong()) }
                    scrub = null
                },
                modifier = transport,
                controlModifier = if (remote) Modifier.focusProperties {
                    up = if (hasEpisodePanel) tvEpisodesFocus else tvBackFocus
                    down = when {
                        hasTimedAction -> tvNextFocus
                        canSeek && state.duration > 0 -> tvSeekFocus
                        else -> tvToolsFocus
                    }
                } else Modifier,
            )
        }

        // Bottom Controls
        androidx.compose.animation.AnimatedVisibility(
            visible = panelTab == null && controlsVisible && !channelDrawerOpen && !showPauseDetails && !controlsLocked && !endedCardVisible && failure == null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            val liveChannels = LiveTvMemory.loadedChannels
            val activeLive = LiveTvMemory.currentChannel
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f))))
                    .onSizeChanged { bottomControlsHeight = it.height }
                    .navigationBarsPadding().padding(
                        horizontal = if (remote) PlayerChromeStyle.TvEdge else PlayerChromeStyle.Edge, vertical = 14.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isLive) {
                    MtiviLiveInfoBar(
                        channelName = activeLive?.name ?: playbackDisplayTitle(currentItem),
                        category = activeLive?.category.orEmpty(),
                        country = activeLive?.country.orEmpty(),
                        isPaused = state.state != "playing",
                        onJumpToLive = {
                            chromeInteraction++
                            val window = LiveWindow.from(player.state.value, activeManifestInfo.value?.segmentMs)
                            if (window != null) {
                                seekLive(1f, toLive = true)
                                if (player.state.value.state != "playing") command { player.play() }
                            } else {
                                command { openCurrentStream(0L, keepPicture = false) }
                            }
                            gestureStatus.show("Live")
                        },
                    )
                }
                if (hadFrames && !isLive && !canSeek) {
                    Text("Seeking isn't available on this source.", color = Color.White.copy(alpha = .8f),
                        style = MaterialTheme.typography.labelMedium)
                }
                PlayerSeekControls(
                    snapshot = nativeSnapshot,
                    isLive = isLive,
                    segmentMs = manifestSegmentMs,
                    remote = remote,
                    canSeek = canSeek,
                    stepMs = settings.seekSeconds * 1000L,
                    showRemaining = settings.showRemainingTime,
                    toggleRemaining = { settingsRepository.setShowRemainingTime(!settings.showRemainingTime) },
                    bufferFraction = { bufferFraction },
                    pendingSeek = seekDisplayMs,
                    scrub = scrub,
                    updateScrub = { scrub = it },
                    seekTo = ::seekTo,
                    seekLive = { fraction, edge -> seekLive(fraction, edge) },
                    sliderModifier = if (remote && failure == null) Modifier.focusRequester(tvSeekFocus)
                        .focusProperties {
                            up = playPauseFocus
                            down = tvToolsFocus
                        } else Modifier,
                )
                val actionRow = if (remote && failure == null) {
                    Modifier.focusRequester(tvToolsFocus).focusRestorer().focusGroup()
                } else Modifier
                Row(
                    actionRow.align(Alignment.CenterHorizontally).horizontalScroll(rememberScrollState())
                        .padding(horizontal = if (remote) 8.dp else 0.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tvAction = Modifier.focusProperties {
                        up = when {
                            failure != null -> tvFailureFocus
                            canSeek && state.duration > 0 -> tvSeekFocus
                            hasTimedAction -> tvNextFocus
                            else -> tvActionFocus
                        }
                    }
                    val action: @Composable (Int, String, () -> Unit) -> Unit = { icon, label, run ->
                        MtiviActionTile(
                            icon = icon,
                            label = label,
                            modifier = if (remote) tvAction else Modifier,
                            onClick = run,
                        )
                    }
                    if (isLive && onSwitchChannel != null && liveChannels.isNotEmpty()) {
                        MtiviActionTile(
                            icon = R.drawable.ic_launcher_live,
                            label = "Channels",
                            highlighted = channelDrawerOpen,
                            modifier = if (remote) tvAction else Modifier,
                            onClick = {
                                chromeInteraction++
                                channelDrawerOpen = !channelDrawerOpen
                            },
                        )
                    }
                    if (!remote) action(R.drawable.ic_player_lock, "Lock") { controlsLocked = true }
                    action(R.drawable.ic_player_resize, "Resize") {
                        fitIndex = (fitIndex + 1) % ResizeMode.entries.size
                        val fit = ResizeMode.entries[fitIndex]
                        command { player.setFit(fit.vlcFit) }
                        gestureStatus.show(fit.label)
                    }
                    action(R.drawable.ic_player_sources, "Source") { showPanel(PlayerPanelTab.Sources) }
                    action(R.drawable.ic_player_tracks, "Tracks") { showPanel(PlayerPanelTab.Tracks) }
                }
            }
        }

        // mtivi-style slide-in Live TV Channel Drawer
        androidx.compose.animation.AnimatedVisibility(
            visible = channelDrawerOpen && isLive && onSwitchChannel != null && LiveTvMemory.loadedChannels.isNotEmpty() && panelTab == null && !inPip,
            modifier = Modifier.align(Alignment.CenterStart),
            enter = androidx.compose.animation.slideInHorizontally { -it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutHorizontally { -it } + androidx.compose.animation.fadeOut(),
        ) {
            MtiviLiveChannelDrawer(
                channels = LiveTvMemory.loadedChannels,
                currentUrl = LiveTvMemory.currentChannel?.url ?: currentItem.url,
                onSelectChannel = { next ->
                    channelDrawerOpen = false
                    onSwitchChannel?.invoke(next)
                },
                onClose = { channelDrawerOpen = false },
            )
        }

        if (!remote && controlsVisible && !controlsLocked && !finding && panelTab == null &&
            !endedCardVisible && failure == null && episodes.size > 1 && launch.resolveEpisodeSources != null) {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
                PlayerIcon(R.drawable.ic_player_panel, appStringResource(R.string.ui_episodes)) { showPanel(PlayerPanelTab.Episodes) }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = showResumeHint,
            modifier = Modifier.align(Alignment.Center),
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            PlayerResumeHint(resumeHintMs, remote, resume = {
                chromeInteraction++
                resumeHintDismissed = true
            }, restart = {
                chromeInteraction++
                resumeHintDismissed = true
                resumeTargetMs = 0
                seekTo(0)
            })
        }

        val renderPanel: @Composable (PlayerPanelTab, androidx.compose.animation.AnimatedVisibilityScope?) -> Unit = { tab, motion ->
            PlayerSidePanel(
                initialTab = tab,
                episodeMotion = motion,
                item = currentItem,
                data = PlayerPanelData(
                    sources = candidates, activeSource = if (failure == null) activeSourceIndex else -1,
                    activeSourceHasPicture = hadFrames, failedSources = failedSources, playedSources = playedSources,
                    sourceChecks = sourceChecks, qualityLadder = qualityLadder, qualityPick = qualityPick,
                    episodes = episodes, currentEpisode = currentEpisode,
                ),
                playbackState = state,
                loadingAdditionalSources = loadingAdditionalSources,
                onFindMoreSources = if ((launch.additionalSources != null || launch.streamAdditionalSources != null) && !extraSourcesRequested) ({ extraSourcesRequested = true }) else null,
                onPickQuality = { height ->
                    if (height == qualityPick) closePanel()
                    else {
                        val reopen = !player.usesMedia3 &&
                            ((height ?: autoQualityCap) != openedQualityCap || (height != null) != openedQualityManual)
                        closePanel(resumePlayback = !reopen)
                        pickQuality(height)
                    }
                },
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
                sidecarTracks = sourceSidecars + manualSidecars,
                activeStream = activeStream,
                selectedSidecar = selectedSidecar,
                sidecarLoading = sidecarLoading,
                onPickSidecar = ::selectSidecar,
                artwork = artwork,
                episodeProgress = episodeProgress,
                settings = settings,
                settingsRepository = settingsRepository,
                subtitleSearch = subtitleSearch,
                onPickSource = { idx ->
                    if (idx == activeSourceIndex && failure == null) closePanel()
                    else {
                        closePanel(resumePlayback = false)
                        switchSource(idx, keepPicture = true, manual = true)
                    }
                },
                onPickAudio = { id ->
                    rememberedAudio = audioTracks.firstOrNull { it.first == id }?.let { RememberedTrack(it.first, it.second) }
                    command { player.setAudioTrack(id) }
                },
                onPickSubtitle = { id ->
                    settingsRepository.setSubtitlesOff(id < 0)
                    subtitlePicked = true
                    subtitleExplicitOff = id < 0
                    rememberedSubtitle = subtitleTracks.firstOrNull { it.first == id && id >= 0 }
                        ?.let { RememberedTrack(it.first, it.second) }
                    selectedSidecar = null
                    command { player.setSubtitleTrack(id) }
                },
                onOpenLocalSubtitle = { localSubtitle.launch(arrayOf("*/*")) },
                onApplySubtitleUri = { uri -> addSidecar(uri, "Online subtitle") },
                onStepAudioDelay = { delta -> adjustTrackDelay(delta, audio = true) },
                onStepSubtitleDelay = { delta -> adjustTrackDelay(delta, audio = false) },
                onPickEpisode = { episode ->
                    if (panelTab == PlayerPanelTab.Episodes) {
                        if (episode == currentEpisode) closePanel()
                        else {
                            closePanel(resumePlayback = false)
                            switchEpisode(episode)
                        }
                    }
                },
                torrentInfo = torrentInfo,
                torrentStatus = torrentStats,
                onPickTorrentFile = { file ->
                    if (file.index != torrentInfo?.selected?.index) {
                        closePanel(resumePlayback = false)
                        persist()
                        stopScrobble()
                        torrentFileOverride = file.index
                        command { openCurrentStream(0L, keepPicture = false) }
                    }
                },
                onClose = { if (panelTab != null) closePanel() },
            )
        }
        panelTab?.takeUnless { it == PlayerPanelTab.Episodes }?.let { renderPanel(it, null) }
        androidx.compose.animation.AnimatedVisibility(
            visible = panelTab == PlayerPanelTab.Episodes,
            enter = androidx.compose.animation.EnterTransition.None,
            exit = androidx.compose.animation.ExitTransition.None,
        ) {
            renderPanel(PlayerPanelTab.Episodes, this)
        }
    }

    if (showingVerification) verificationNotice?.let { notice ->
        PlaybackVerificationDialog(notice, close = {
            showingVerification = false
            verificationJob?.cancel()
        }) {
            val source = activeStream
            val generation = openGeneration
            verificationJob = scope.launch {
                if (verification.check(source) && showingVerification &&
                    generation == openGeneration && source == activeStream) {
                    showingVerification = false
                    sameSourceRetries = 0
                    sessionReopens = 0
                    openCurrentStream(resumeTargetMs, keepPicture = false)
                }
            }
        }
    }
    volumeDialogLevel?.let { level ->
        val maximum = volumeMaximum
        fun changeVolume(value: Int) {
            val next = value.coerceIn(volumeMinimum, maximum)
            if (next != volumeDialogLevel) {
                volumeDialogLevel = next
                volumeRequests.trySend(next)
            }
        }
        AlertDialog(
            onDismissRequest = ::closeVolume,
            title = { Text(appStringResource(R.string.app_text_volume)) },
            text = {
                Column {
                    Text("$level%", style = MaterialTheme.typography.headlineSmall)
                    if (maximum > volumeMinimum) {
                        Slider(
                            value = level.toFloat(),
                            onValueChange = { changeVolume(it.roundToInt()) },
                            valueRange = volumeMinimum.toFloat()..maximum.toFloat(),
                            steps = ((maximum - volumeMinimum) / 5 - 1).coerceAtLeast(0),
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            repeat(5) { index ->
                                val point = volumeMinimum + (maximum - volumeMinimum) * index / 4.0
                                val preset = ((point / 5).roundToInt() * 5).coerceIn(volumeMinimum, maximum)
                                DialogActionButton(onClick = { changeVolume(preset) }, contentPadding = PaddingValues(4.dp)) {
                                    Text("$preset%")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { DialogActionButton(onClick = ::closeVolume) { Text(appStringResource(R.string.nuvora_close)) } },
        )
    }

    if (speedDialog) {
        ChoiceDialog(appStringResource(R.string.ui_eigengraumode_settings),
            listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f).map { it.toString() to "${it}×" },
            state.playbackSpeed.toString(),
            close = ::closeSpeed,
        ) { selected ->
            command {
                val speed = selected.toFloat()
                player.setSpeed(speed)
                desiredSpeed = speed
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSeekControls(
    snapshot: State<NativePlaybackState>,
    isLive: Boolean,
    segmentMs: Long?,
    remote: Boolean,
    canSeek: Boolean,
    stepMs: Long,
    showRemaining: Boolean,
    toggleRemaining: () -> Unit,
    bufferFraction: () -> Float,
    pendingSeek: Long?,
    scrub: Float?,
    updateScrub: (Float?) -> Unit,
    seekTo: (Long) -> Unit,
    seekLive: (Float, Boolean) -> Unit,
    sliderModifier: Modifier = Modifier,
) {
    val state by snapshot
    if (!isLive && state.duration <= 0) return
    val liveWindow = if (isLive) LiveWindow.from(state, segmentMs) else null
    val displayPos = scrub?.let { (it * state.duration).toLong() } ?: pendingSeek ?: state.position
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (liveWindow != null) {
            val behind = liveWindow.behind(scrub ?: liveWindow.fraction)
            TextButton(onClick = { seekLive(liveWindow.endFraction, true) }) {
                Text(if (scrub == null && liveWindow.atLive) "LIVE" else "−${formatClock(behind)}")
            }
        } else if (isLive) {
            Text(appStringResource(R.string.ui_player_is_live), color = Color.White, style = MaterialTheme.typography.bodySmall)
        } else {
            Text(formatClock(displayPos), modifier = Modifier.width(if (state.duration >= 3_600_000L) 64.dp else 42.dp),
                color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        val fraction = scrub ?: liveWindow?.fraction
            ?: if (state.duration > 0) (displayPos.toDouble() / state.duration).toFloat() else 0f
        if (!isLive || liveWindow != null) {
            val range = liveWindow?.let { it.startFraction..it.endFraction } ?: (0f..1f)
            val displayedFraction = fraction.coerceIn(range)
            val seekState = remember(range) { SliderState(displayedFraction, 0, range) }
            var sliderFocused by remember { mutableStateOf(false) }
            var remoteTarget by remember { mutableStateOf<Long?>(null) }
            var dragging by remember(seekState) { mutableStateOf(false) }
            val setScrub by rememberUpdatedState(updateScrub)
            DisposableEffect(seekState, canSeek) {
                onDispose {
                    if (dragging || remoteTarget != null) {
                        dragging = false
                        remoteTarget = null
                        setScrub(null)
                    }
                }
            }
            SideEffect { if (!dragging) seekState.value = displayedFraction }
            Slider(
                state = seekState,
                onValueChange = {
                    dragging = true
                    seekState.value = it
                    updateScrub(it)
                },
                enabled = canSeek && state.duration > 0,
                onValueChangeFinished = {
                    val target = seekState.value
                    if (liveWindow != null) seekLive(liveWindow.clamp(target), false)
                    else seekTo((target * state.duration).toLong())
                    dragging = false
                    updateScrub(null)
                },
                thumb = {
                    Box(Modifier.size(if (sliderFocused) 23.dp else if (remote) 18.dp else 15.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(Color.White.copy(alpha = if (canSeek) 1f else .45f)))
                },
                track = { slider ->
                    val progress = (slider.value - range.start) / (range.endInclusive - range.start)
                    PlaybackSeekTrack(progress, if (isLive) 0f else bufferFraction(), remote)
                },
                modifier = Modifier.weight(1f).then(sliderModifier).onFocusChanged {
                    sliderFocused = remote && it.isFocused
                    if (!sliderFocused && remoteTarget != null) {
                        remoteTarget = null
                        updateScrub(null)
                    }
                }.onPreviewKeyEvent { event ->
                    if (!remote || !canSeek ||
                        event.key !in setOf(Key.DirectionLeft, Key.DirectionRight)
                    ) return@onPreviewKeyEvent false
                    val direction = if (event.key == Key.DirectionLeft) -1 else 1
                    if (event.type == KeyEventType.KeyDown) {
                        val base = remoteTarget ?: pendingSeek ?: state.position
                        val target = (base + direction * stepMs).coerceIn(0L, state.duration)
                        remoteTarget = target
                        updateScrub(target.toFloat() / state.duration)
                    } else if (event.type == KeyEventType.KeyUp) {
                        remoteTarget?.let(seekTo)
                        remoteTarget = null
                        updateScrub(null)
                    }
                    true
                },
            )
        }
        if (!isLive) {
            val endTime = if (showRemaining) "−${formatClock((state.duration - displayPos).coerceAtLeast(0L))}"
                else formatClock(state.duration)
            TextButton(onClick = toggleRemaining,
                modifier = Modifier.width(if (state.duration >= 3_600_000L) 92.dp else 72.dp)
                    .focusProperties { canFocus = !remote }) {
                Text(endTime, color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PlaybackSeekTrack(progress: Float, buffered: Float, remote: Boolean) {
    val active = MaterialTheme.colorScheme.primary
    val thickness = if (remote) 6.dp else 4.dp
    Canvas(Modifier.fillMaxWidth().height(thickness)) {
        val center = size.height / 2
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun point(fraction: Float): Offset =
            Offset(size.width * (if (rtl) 1f - fraction else fraction), center)
        val start = point(0f)
        drawLine(PlayerChromeStyle.Track, start, point(1f), size.height, StrokeCap.Round)
        if (buffered > progress) {
            drawLine(PlayerChromeStyle.Buffered, start, point(buffered.coerceIn(0f, 1f)), size.height, StrokeCap.Round)
        }
        if (progress > 0f) {
            drawLine(active, start, point(progress.coerceAtMost(1f)), size.height, StrokeCap.Round)
        }
    }
}

@Composable
private fun PlayerResumeHint(positionMs: Long, remote: Boolean, resume: () -> Unit, restart: () -> Unit) {
    val resumeFocus = remember { FocusRequester() }
    LaunchedEffect(remote) {
        if (remote) {
            withFrameNanos { }
            resumeFocus.requestFocus()
        }
    }
    Column(
        Modifier.background(Brush.radialGradient(listOf(Color.Black.copy(alpha = .67f), Color.Transparent)))
            .padding(horizontal = 52.dp, vertical = 24.dp).focusGroup(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(appStringResource(R.string.ui_resume_from_position, formatClock(positionMs)), style = MaterialTheme.typography.titleLarge, color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = restart, modifier = Modifier.tvFocusHighlight()) {
                Text(appStringResource(R.string.app_text_start_over), color = Color.White)
            }
            LightPlaybackButton(onClick = resume, modifier = Modifier.focusRequester(resumeFocus)) {
                Text(appStringResource(R.string.ui_resume))
            }
        }
    }
}

@Composable
private fun playerAccessibleNavigation(context: Context): Boolean {
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    fun active() = manager?.let {
        it.isTouchExplorationEnabled || it.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
    } == true
    var enabled by remember(manager) { mutableStateOf(active()) }
    DisposableEffect(manager) {
        val touch = AccessibilityManager.TouchExplorationStateChangeListener { enabled = active() }
        val state = AccessibilityManager.AccessibilityStateChangeListener { enabled = active() }
        manager?.addTouchExplorationStateChangeListener(touch)
        manager?.addAccessibilityStateChangeListener(state)
        enabled = active()
        onDispose {
            manager?.removeTouchExplorationStateChangeListener(touch)
            manager?.removeAccessibilityStateChangeListener(state)
        }
    }
    return enabled
}

private fun formatClock(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
    else String.format(Locale.getDefault(), "%02d:%02d", m, s)
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun StreamResult.playerSidecars(): List<SidecarTrack> {
        val baseUrl = this.url.toHttpUrlOrNull()
        return this.subtitles.mapNotNull { subtitle ->
            val url = subtitle.url.trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val address = baseUrl?.resolve(url) ?: url.toHttpUrlOrNull() ?: return@mapNotNull null
            val headers = if (baseUrl == null || address.host == baseUrl.host &&
                address.scheme == baseUrl.scheme && address.port == baseUrl.port) this.headers
                else this.headers.filterKeys { it.equals("Referer", true) || it.equals("User-Agent", true) }
            SidecarTrack(address.toString(), subtitle.label, subtitle.language, headers + subtitle.headers, fromSource = true)
        }.distinctBy(SidecarTrack::url)
    }
