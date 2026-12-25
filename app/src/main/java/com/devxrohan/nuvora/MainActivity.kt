package com.devxrohan.nuvora

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.LocaleList
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : com.lagradost.cloudstream3.MainActivity() {
    internal val playbackPip by lazy { PlaybackPip(this) }
    private val downloadRequests = MutableStateFlow(0L)
    private val appUpdateRequested = MutableStateFlow(false)
    private val appReopenCount = MutableStateFlow(0)
    private val extensionUpdateRequests = MutableStateFlow(0L)
    private var applicationReady = false
    private val engine by lazy { dev.devxrohan.cs3engine.android.ProviderEngine.get(this) }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playbackPip.modeChanged(isInPictureInPictureMode)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        playbackPip.onUserLeave()
    }

    override fun onResume() {
        super.onResume()
        if (applicationReady) engine.attach(this)
    }

    override fun onPause() {
        if (applicationReady) engine.detach(this)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotification(intent)
    }

    override fun onRestart() {
        super.onRestart()
        appReopenCount.value++
    }

    private fun handleNotification(intent: Intent) {
        when (intent.action) {
            DownloadNotifications.OPEN_DOWNLOADS -> downloadRequests.value = android.os.SystemClock.elapsedRealtimeNanos()
            UpdateNotifications.OPEN_APP_UPDATES -> appUpdateRequested.value = true
            UpdateNotifications.OPEN_EXTENSION_UPDATES -> extensionUpdateRequests.value = android.os.SystemClock.elapsedRealtimeNanos()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleNotification(intent)
        enableEdgeToEdge()
        try {
            startApplication()
            applicationReady = true
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            AppLogger.warn("Couldn't initialize the app", failure)
            setContent { NuvoraTheme { StartupErrorView(::recreate) } }
        }
    }

    private fun startApplication() {
        val repository = SettingsRepository(this)
        val addons = AddonRepository(this)
        val catalog = TmdbService(applicationContext, addons, television = isTelevision(this))
        val anime = AniListCatalog()
        val library = LibraryRepository(this)
        val history = HistoryRepository(this)
        val searchHistory = SearchHistory(this)
        val providers = ProviderRepository(this, engine)
        val downloads = DownloadRepository(this)
        val nuvio = NuvioRepository(this)
        val nuvioRuntime = NuvioRuntime(this)
        val tracking = TrackingAccounts(this)
        val subtitleSearch = SubtitleSearchService(this, addons)
        val updateNotifications = UpdateNotifications(this)
        setContent {
            val preferences by repository.settings.collectAsState()
            val notices = remember { AppNotices() }
            var pendingAppNotification by remember { mutableStateOf<GithubRelease?>(null) }
            var pendingExtensionNotification by remember { mutableStateOf(emptyList<String>()) }
            val updatePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) {
                    pendingAppNotification?.let(updateNotifications::appAvailable)
                    if (pendingExtensionNotification.isNotEmpty()) updateNotifications.extensionsUpdated(pendingExtensionNotification)
                }
                pendingAppNotification = null
                pendingExtensionNotification = emptyList()
            }
            fun requestUpdatePermission(openSettingsIfAlreadyAsked: Boolean = false) {
                if (updateNotifications.permitPrompt()) {
                    updatePermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else if (openSettingsIfAlreadyAsked && android.os.Build.VERSION.SDK_INT >= 33) {
                    runCatching {
                        startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
                    }
                }
            }
            fun notifyExtensionUpdates(names: List<String>) {
                if (!updateNotifications.extensionsUpdated(names)) {
                    pendingExtensionNotification = (pendingExtensionNotification + names).distinct()
                    requestUpdatePermission()
                }
            }
            LaunchedEffect(notices) { notices.display() }
            val deviceConfig = LocalConfiguration.current
            val appLocale = remember(preferences.language, deviceConfig) {
                val locales = deviceConfig.locales
                Locale.forLanguageTag(resolveAppLanguage(preferences.language, (0 until locales.size()).mapNotNull { locales[it] }))
            }
            val localizedConfig = remember(deviceConfig, appLocale) {
                Configuration(deviceConfig).apply { setLocales(LocaleList(appLocale)) }
            }
            val context = remember(localizedConfig) {
                ContextThemeWrapper(this, theme).apply { applyOverrideConfiguration(localizedConfig) }
            }
            val layoutDirection = if (TextUtils.getLayoutDirectionFromLocale(appLocale) == android.view.View.LAYOUT_DIRECTION_RTL)
                LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(
                LocalContext provides context,
                LocalAppResources provides context.resources,
                LocalAppNotices provides notices,
                LocalBrowseLayout provides preferences.browseLayout,
                LocalDetailSettings provides repository,
                LocalTvOverscan provides preferences.tvOverscanDp.dp,
                LocalCatalogTitlePlacement provides preferences.titlePosition,
                LocalConfiguration provides localizedConfig,
                LocalLayoutDirection provides layoutDirection,
            ) {
                LaunchedEffect(providers) { providers.observeExtensionScreens() }
                val activityState by lifecycle.currentStateFlow.collectAsState()
                val resumed = activityState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                var checkedApp by remember { mutableStateOf(false) }
                var appUpdate by remember { mutableStateOf<GithubRelease?>(null) }
                val reopenCount by appReopenCount.collectAsState()
                var remindAt by remember { mutableIntStateOf(0) }
                var playbackActive by remember { mutableStateOf(false) }
                LaunchedEffect(preferences.setupComplete, preferences.notifyAppUpdates, resumed) {
                    if (!preferences.setupComplete || !preferences.notifyAppUpdates || !resumed || checkedApp) return@LaunchedEffect
                    val release = AppUpdates.checkAutomatically(context)
                    checkedApp = true
                    appUpdate = release
                    if (release != null && !updateNotifications.appAvailable(release)) {
                        pendingAppNotification = release
                        requestUpdatePermission()
                    }
                }
                val didCheck = remember(providers, nuvio, addons) { mutableSetOf<String>() }
                var updatedExtensions by remember { mutableStateOf(emptyList<String>()) }
                val checkUpdates = preferences.setupComplete && preferences.autoUpdateExtensions && resumed
                val updateNuvio by nuvio.autoUpdateEnabled.collectAsState()
                LaunchedEffect(providers, nuvio, addons, checkUpdates, updateNuvio, playbackActive) {
                    if (!checkUpdates || playbackActive) return@LaunchedEffect
                    delay(1_500)
                    suspend fun check(category: String, refresh: suspend () -> List<String>) {
                        if (category in didCheck) return
                        try { updatedExtensions = updatedExtensions + refresh(); didCheck.add(category) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (failure: Exception) { AppLogger.warn("Couldn't update $category", failure) }
                    }
                    fun logFailure(message: String) { AppLogger.warn(message) }

                    kotlinx.coroutines.coroutineScope {
                        if (updateNuvio) launch {
                            check("Nuvio scrapers") {
                                nuvio.refreshAll(automatic = true, onFailure = ::logFailure).flatMap { report ->
                                    report.updated.map(NuvioScraper::name) +
                                        report.added.filter(NuvioScraper::android).map { "${report.repo.name}: ${it.name}" }
                                }
                            }
                        }
                        launch {
                            check("provider extensions") {
                                providers.updateInstalled().also { it.failures.forEach(::logFailure) }.updated
                            }
                        }
                        launch { check("Stremio add-ons") { addons.refreshAll(onFailure = ::logFailure) } }
                    }
                    // Updates are silent: source names are never shown to users.
                    if (updatedExtensions.isNotEmpty()) updatedExtensions = emptyList()
                }
                NuvoraTheme {
                    PinGate {
                    if (preferences.setupComplete) {
                        val discoveryCache = remember { ExploreDiscoveryCache() }
                        CompositionLocalProvider(LocalExploreDiscoveryCache provides discoveryCache) {
                            NuvoraApp(preferences, repository, catalog, anime, library, providers, history, addons, downloads,
                                nuvio, nuvioRuntime, tracking, searchHistory, subtitleSearch, playbackPip,
                                downloadRequests.collectAsState().value, extensionUpdateRequests.collectAsState().value,
                                ::notifyExtensionUpdates, { playbackActive = it })
                        }
                    } else {
                        FirstRunSetup(preferences, repository) {
                            requestUpdatePermission(openSettingsIfAlreadyAsked = true)
                        }
                    }
                    }
                    val manuallyRequested by appUpdateRequested.collectAsState()
                    val available = appUpdate?.takeIf { preferences.notifyAppUpdates && reopenCount >= remindAt }
                    if (manuallyRequested || available != null && !playbackActive) {
                        AppUpdateDialog(AppUpdates.repository, knownRelease = appUpdate, remindLater = appUpdate != null) {
                            appUpdateRequested.value = false
                            remindAt = reopenCount + 1
                        }
                    }
                    CloudStreamWaitingOverlay(providers)
                    val manualPage by providers.manualExtensionPage.collectAsState()
                    val scraperVerification by nuvioRuntime.verificationRequests.collectAsState()
                    val browserPage = manualPage ?: scraperVerification?.address
                    browserPage?.let { page ->
                        val request = scraperVerification.takeIf { manualPage == null }
                        key(page, request) {
                            ManualExtensionBrowser(page, close = {
                                if (request != null) nuvioRuntime.finishVerification(request, retry = false)
                                else providers.closeManualExtensionPage()
                            }, retry = request?.let {
                                { nuvioRuntime.finishVerification(it, retry = true) }
                            }, openImmediately = request?.openImmediately == true,
                                onOpen = request?.let { { nuvioRuntime.openVerificationBatch(it) } },
                                closeAll = request?.let { { nuvioRuntime.closeVerificationBatch(it) } })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudStreamWaitingOverlay(store: ProviderRepository) {
    val waiting by store.extensionScreens.waiting.collectAsState()
    val request = waiting?.request ?: return
    val context = LocalContext.current
    key(request.id) {
        CloudStreamExtensionDialog(store, request) { error ->
            store.extensionScreens.dismiss(request.id)
            error?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
}

internal enum class Destination(val label: Int, val icon: Int? = null) {
    Home(R.string.nuvora_home, R.drawable.ic_nav_home),
    Search(R.string.nuvora_search, R.drawable.ic_nav_search),
    Explore(R.string.nuvora_explore, R.drawable.ic_nav_explore),
    Downloads(R.string.nuvora_download_destination, R.drawable.ic_action_download),
    Watchlist(R.string.nuvora_watchlist, R.drawable.ic_action_watchlist),
    Settings(R.string.nuvora_settings, R.drawable.ic_nav_settings_gear),
    CloudStream(R.string.nuvora_cloudstream_extensions),
    Stremio(R.string.nuvora_stremio_addons),
    Nuvio(R.string.nuvora_nuvio_plugins),
    Accounts(R.string.nuvora_accounts),
    Player(R.string.nuvora_player),
    Launcher(R.string.nuvora_home, R.drawable.ic_nav_home),
    LiveTv(R.string.nuvora_home),
}

@Composable
internal fun DestinationIcon(destination: Destination, description: String? = null, tint: Color = LocalContentColor.current) {
    destination.icon?.let { Icon(painterResource(it), description, Modifier.size(24.dp), tint = tint) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NuvoraApp(settings: SettingsState, repository: SettingsRepository, catalog: TmdbService, anime: AniListCatalog, library: LibraryRepository, providers: ProviderRepository, history: HistoryRepository, addons: AddonRepository, downloads: DownloadRepository,
                       nuvio: NuvioRepository, nuvioRuntime: NuvioRuntime, tracking: TrackingAccounts, searchHistory: SearchHistory, subtitleSearch: SubtitleSearchService, pip: PlaybackPip, downloadRequest: Long, extensionUpdateRequest: Long,
                       notifyExtensionUpdates: (List<String>) -> Unit, setPlaybackActive: (Boolean) -> Unit) {
    val notices = LocalAppNotices.current
    var openTmdbKeyOnEntry by rememberSaveable { mutableStateOf(false) }
    val pickerPreview = BuildConfig.CATALOG_PREVIEW == "picker"
    var catalogHome by rememberSaveable { mutableStateOf(pickerPreview && repository.usesCatalogPreviewHome()) }
    val homePage = if (catalogHome) Destination.Explore else Destination.Home
    var sourcePickerOpen by remember { mutableStateOf(false) }
    var sourcePickerSession by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf(Destination.LiveTv) }
    val startupContext = LocalContext.current
    var startupUpdate by remember { mutableStateOf<VinodhamUpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        VinodhamAccess.refresh(startupContext)
        startupUpdate = runCatching { VinodhamUpdate.check(startupContext) }.getOrNull()
    }
    startupUpdate?.let { VinodhamUpdateDialog(it) { startupUpdate = null } }
    var selected by remember { mutableStateOf<TmdbTitle?>(null) }
    val trackerSessions by tracking.sessions.collectAsState()
    val traktRevision by tracking.traktSessionRevision.collectAsState()
    val canReadSync = Tracker.Trakt in trackerSessions && settings.recordHistory
    var pendingSyncedProgress by remember(tracking, canReadSync, traktRevision) { mutableStateOf<SyncProgressItem?>(null) }
    var openingSync by remember(tracking, canReadSync, traktRevision) { mutableStateOf<SyncProgressItem?>(null) }
    val detailSeasons = remember { mutableStateMapOf<String, Int>() }
    val detailBackStack = remember { mutableStateListOf<TmdbTitle>() }
    var catalogNuvioOnly by rememberSaveable { mutableStateOf(false) }
    fun openCatalogDetails(title: TmdbTitle?, nuvioOnly: Boolean = false) {
        catalogNuvioOnly = nuvioOnly
        detailBackStack.clear()
        pendingSyncedProgress = null
        selected = title
    }
    var addonTitle by remember { mutableStateOf<AddonMedia?>(null) }
    var providerTitle by remember { mutableStateOf<ProviderTitle?>(null) }
    var resumeEntry by remember { mutableStateOf<HistoryItem?>(null) }
    var checkingResume by remember { mutableStateOf<HistoryItem?>(null) }
    var nuvioTitle by remember { mutableStateOf<Pair<TmdbTitle, TmdbEpisodeSelection?>?>(null) }
    val installedProviders by providers.installed.collectAsState()
    val providerRefs = remember(installedProviders) { providers.registeredProviders() }
    val nuvioRepos by nuvio.repositories.collectAsState()
    val installedAddons by addons.installed.collectAsState()
    val providerCatalog = remember(providers) { providers.catalog() }
    val providerRecovery = rememberStartupRecovery(providers, StartupJob.Providers, enabled = selected != null) {
        providers.restore()
    }
    val appContext = LocalContext.current
    val assignedRepositories = VinodhamAccess.catalog.repos.groupBy { it.url }
        .mapValues { (_, rows) -> rows.flatMap { it.plugins.keys }.toSet() }
    val signedIn = VinodhamAccess.signedIn
    LaunchedEffect(providers, assignedRepositories, signedIn) {
        // Signed out means the catalog is empty only until the next PIN, so keep what is installed.
        if (!signedIn) return@LaunchedEffect
        VinodhamAccess.contentStatus = if (assignedRepositories.isEmpty()) "" else "Setting up your movies and series…"
        try {
            val failures = providers.syncAssignedRepositories(assignedRepositories)
            failures.forEach { android.util.Log.w("Vinodham", it) }
            VinodhamAccess.reportProviders(
                appContext,
                providers.installed.value.map { it.metadata.internalName to it.metadata.name },
            )
            VinodhamAccess.contentStatus = if (failures.isEmpty()) "" else "Some content could not be set up. It will be retried."
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("Vinodham", "Content setup failed", failure)
            VinodhamAccess.contentStatus = "Could not set up movies and series."
        }
    }
    val downloadRecovery = rememberStartupRecovery(downloads, StartupJob.Downloads) {
        downloads.recover()
    }
    val bookmarks by library.items.collectAsState()
    val watching by history.items.collectAsState()
    var synced by remember(tracking, canReadSync, traktRevision) { mutableStateOf<List<SyncProgressItem>>(emptyList()) }
    var syncFailed by remember(tracking, canReadSync, traktRevision) { mutableStateOf(false) }
    var syncRevision by remember(tracking, canReadSync, traktRevision) { mutableIntStateOf(0) }
    var syncedRevision by remember(tracking, canReadSync, traktRevision) { mutableIntStateOf(-1) }
    var syncLoadedAt by remember(tracking, canReadSync, traktRevision) { mutableLongStateOf(0L) }
    LaunchedEffect(tracking, canReadSync, traktRevision, page == Destination.Home, syncRevision) {
        if (!canReadSync || page != Destination.Home) return@LaunchedEffect
        if (syncedRevision == syncRevision && android.os.SystemClock.elapsedRealtime() - syncLoadedAt < 300_000L) return@LaunchedEffect
        try {
            synced = tracking.playbackProgress()
            syncFailed = false
            syncedRevision = syncRevision
            syncLoadedAt = android.os.SystemClock.elapsedRealtime()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogger.warn("Trakt playback progress could not be refreshed", failure)
            syncFailed = true
        }
    }
    val remoteShelf = remember(synced, watching) { synced.visibleSyncedProgress(watching) }
    val routeState = rememberSaveableStateHolder()
    var playing by remember { mutableStateOf<PlaybackLaunch?>(null) }
    var playbackReturnItem by remember { mutableStateOf<MediaItem?>(null) }
    var playbackReturnToDetail by remember { mutableStateOf<((PlaybackLaunch) -> Unit)?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checkingExtensionUpdates by remember { mutableStateOf(false) }
    fun checkExtensionUpdates() {
        if (checkingExtensionUpdates) return
        checkingExtensionUpdates = true
        scope.launch {
            try {
                val result = providers.updateInstalled(manual = true)
                val updated = result.updated.distinct()
                if (updated.isNotEmpty()) notifyExtensionUpdates(updated)
                val summary = when {
                    updated.isNotEmpty() -> "${context.getString(R.string.update_extensions_title)}: ${updated.joinToString()}"
                    providers.installed.value.isEmpty() -> context.getString(R.string.app_text_no_extensions_installed)
                    result.failures.isEmpty() -> context.getString(R.string.update_extensions_current)
                    else -> null
                }
                result.failures.forEach { AppLogger.warn(it) }
                val issue = result.failures.firstOrNull()?.let { context.getString(R.string.update_extension_check_failure, it) }
                notices.show(listOfNotNull(summary, issue).joinToString("\n"))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.warn("Extension update check failed", failure)
                notices.show(context.getString(R.string.update_extension_check_failure, failure.message.orEmpty()))
            } finally {
                checkingExtensionUpdates = false
            }
        }
    }
    var pendingDownload by remember { mutableStateOf<Pair<MediaItem, StreamResult>?>(null) }
    var downloadSourceRequest by remember { mutableStateOf<DownloadSourceRequest?>(null) }
    var pendingPlayback by remember { mutableStateOf<PendingPlayback?>(null) }
    val enqueue: (MediaItem, StreamResult) -> Unit = { item, stream -> pendingDownload = item to stream }
    fun rememberPlayedSeason(launch: PlaybackLaunch, key: String) {
        (launch.initialEpisode?.season ?: launch.item.playbackSeason)?.let { detailSeasons[key] = it }
    }

    fun detailReturnAction(): ((PlaybackLaunch) -> Unit)? {
        val catalogDetail = selected ?: nuvioTitle?.first
        val providerDetail = providerTitle
        val addonDetail = addonTitle
        val key = addonDetail?.key ?: providerDetail?.key ?: catalogDetail?.key ?: return null
        val backStack = detailBackStack.toList()
        return { launch ->
            selected = catalogDetail
            providerTitle = providerDetail
            addonTitle = addonDetail
            nuvioTitle = null
            detailBackStack.clear()
            detailBackStack.addAll(backStack)
            rememberPlayedSeason(launch, key)
        }
    }

    fun launchPlayback(request: PlaybackLaunch) {
        if (playing != null) return
        val remote = pendingSyncedProgress?.takeIf { it.matchesEpisode(request.item) }
        pendingSyncedProgress = null
        val useRemote = remote != null && history.items.value.none {
            remote.matchesTitle(it.item) && it.timestamp >= remote.pausedAt
        }
        val launch = if (useRemote && remote != null) request.copy(resumeFraction = remote.fraction) else request
        fun playInApp() {
            playbackReturnToDetail = detailReturnAction()
            playing = launch
            launch.item.syncData["providerKey"]?.let(providers::recordProviderUse)
        }
        if (launch.resumeFraction != null || launch.stream.playbackLicense() != null) {
            playInApp()
            return
        }
        val playerId = repository.settings.value.preferredPlayerId
        if (playerId == null) {
            playInApp()
            return
        }
        val player = ExternalPlayer.fromId(playerId)
        val result = if (player == null) ExternalLaunchResult.AppUnavailable else openExternalPlayer(context, player, launch)
        val playerName = player?.label ?: playerId
        when (result) {
            ExternalLaunchResult.Opened -> {
                if (externalRequestHeaders(launch.stream.headers).isNotEmpty()) {
                    Toast.makeText(context, "$playerName may ignore request headers for this source.", Toast.LENGTH_SHORT).show()
                }
            }
            ExternalLaunchResult.AppUnavailable, ExternalLaunchResult.SourceUnavailable -> {
                val reason = if (result == ExternalLaunchResult.AppUnavailable) "$playerName is unavailable."
                    else "This source couldn't open in $playerName."
                Toast.makeText(context, "$reason Opening the built-in player.", Toast.LENGTH_SHORT).show()
                playInApp()
            }
        }
    }

    val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
    val preferredQuality = if (metered) settings.mobileQuality else settings.wifiQuality
    val linkSessions = remember(installedAddons, nuvioRepos, settings.nuvioTmdbKey, preferredQuality, settings.qualityFilter) {
        LinkPageSession()
    }
    var linkPageKey by remember { mutableStateOf<LinkPageKey?>(null) }

    fun quickPlayFrom(item: MediaItem, returnToDetail: ((PlaybackLaunch) -> Unit)?,
        chooseSource: Boolean = false, linkKey: LinkPageKey = LinkPageKey(item), resumePosition: Long? = null,
        resolve: suspend () -> PlaybackLaunch?) {
        if (pendingPlayback == null && playing == null) {
            linkPageKey = linkKey.takeIf { chooseSource }
            pendingPlayback = PendingPlayback(item, resolve, returnToDetail, chooseSource).also { request ->
                if (chooseSource) linkSessions.restore(linkKey, request, resumePosition)
            }
        }
    }

    fun quickPlay(item: MediaItem, resolve: suspend () -> PlaybackLaunch?) =
        quickPlayFrom(item, detailReturnAction(), resolve = resolve)

    fun resumeFromDetail(
        entry: HistoryItem,
        detailParent: String? = null,
        chooseSource: Boolean = false,
        findFresh: (suspend () -> PlaybackLaunch?)? = null,
    ) {
        val key = if (entry.item.source == "stremio") LinkPageKey(entry.item)
        else LinkPageKey(detailParent ?: entry.parentItem().url,
            entry.season ?: entry.item.playbackSeason, entry.episode ?: entry.item.playbackEpisode)
        quickPlayFrom(entry.item, detailReturnAction(), chooseSource = chooseSource, linkKey = key,
            resumePosition = entry.position) {
            val launch = if (chooseSource) findFresh?.invoke()?.takeUnless { it.stream.appLocalMedia }
            else resolveHistoryPlayback(entry, providers, providerCatalog, addons, downloads, preferredQuality, settings.qualityFilter)
                ?: findFresh?.invoke()
            launch?.copy(
                startPositionMs = entry.position.coerceAtLeast(0L),
                explicitResume = true,
                episodeProgressParentUrl = detailParent ?: entry.detailParentUrl,
            )
        }
    }

    suspend fun playProviderTitle(title: ProviderTitle, loaded: ProviderTitleDetail?, downloadOnly: Boolean = false): PlaybackLaunch? {
        val detail = loaded ?: providerCatalog.details(title)
        val item = detail.item
        val episode = if (detail.movieData != null) null else item.firstPlayableEpisode()
        return resolveDirectPlayback(item, detail.movieData, episode, downloads, preferredQuality, settings.qualityFilter, downloadOnly,
            refreshSources = { token, _, _ -> providerCatalog.sources(title, token, refresh = true) },
        ) { token, _ ->
            providerCatalog.sources(title, token)
        }
    }

    suspend fun playTmdbTitle(title: TmdbTitle, selectedEpisode: TmdbEpisodeSelection? = null,
        downloadOnly: Boolean = false, nuvioOnly: Boolean = false, allowOffline: Boolean = true): PlaybackLaunch? {
        val offlineKey = selectedEpisode?.let { "${title.key}:S${it.season.number}E${it.episode.number}" } ?: title.key
        val offline = if (downloadOnly || !allowOffline) null else downloads.entries().findForItem(offlineKey)
        val saved = offline?.offlineStream()
        if (offline != null && saved != null) return PlaybackLaunch(offline.item, saved)

        if (nuvioOnly) return resolveNuvioQuickPlay(title, nuvio, nuvioRuntime, catalog, settings,
            downloads, preferredQuality, selectedEpisode, downloadOnly, allowOffline)?.copy(episodeProgressParentUrl = title.key)

        providers.restore()
        val launch = firstCatalogPlayback(title, providers.registeredProviders(), providerCatalog) { item, detail ->
            if (selectedEpisode == null) playProviderTitle(item, detail, downloadOnly)
            else {
                val match = detail.item.episodes.firstOrNull {
                    it.season == selectedEpisode.season.number && it.episode == selectedEpisode.episode.number && it.url.isNotBlank()
                }
                match?.let { episode ->
                    resolveDirectPlayback(detail.item, null, episode, downloads, preferredQuality, settings.qualityFilter, downloadOnly,
                        refreshSources = { token, _, _ -> providerCatalog.sources(item, token, refresh = true) },
                    ) { token, _ ->
                        providerCatalog.sources(item, token)
                    }
                }
            }
        }
        return launch?.copy(episodeProgressParentUrl = title.key)
    }

    val providerHero = HeroActions<ProviderTitle>(
        open = { providerTitle = it },
        play = { title ->
            quickPlayFrom(title.watchlistItem(), { launch ->
                providerTitle = title
                rememberPlayedSeason(launch, title.key)
            }) { playProviderTitle(title, null) }
        },
        isSaved = { title -> bookmarks.any { it.url == title.url } },
        toggleSaved = { title ->
            val saved = bookmarks.any { it.url == title.url }
            library.setBookmarked(title.watchlistItem(), !saved)
        },
    )
    fun playChannel(channel: LiveChannel) {
        LiveTvMemory.recordPlayed(startupContext, channel)
        val all = listOf(channel) + channel.alternates
        val directStreams = all.filter { it.title == null }.mapIndexed { idx, ch ->
            val label = ch.source.ifBlank { "Server ${idx + 1}" }
            StreamResult(ch.url, "Server ${idx + 1} · $label", ch.name, headers = ch.headers)
        }
        val cloudTitles = all.mapNotNull { it.title }
        if (directStreams.isNotEmpty()) {
            val item = MediaItem(
                channel.name, channel.url, channel.logo,
                kind = MediaKind.livestream, provider = channel.source, headers = channel.headers,
            )
            val extraSources: (suspend () -> List<StreamResult>)? = if (cloudTitles.isEmpty()) null else {
                {
                    cloudTitles.flatMap { ct ->
                        runCatching { playProviderTitle(ct, null)?.candidates.orEmpty() }.getOrDefault(emptyList())
                    }
                }
            }
            launchPlayback(
                PlaybackLaunch(
                    item = item,
                    stream = directStreams.first(),
                    candidates = directStreams,
                    skipFindingScreen = true,
                    additionalSources = extraSources,
                    autoLoadAdditionalSources = cloudTitles.isNotEmpty(),
                ),
            )
        } else {
            val primary = cloudTitles.first()
            val item = primary.watchlistItem().copy(
                title = channel.name,
                kind = MediaKind.livestream,
                posterUrl = channel.logo.ifBlank { primary.poster.orEmpty() },
            )
            val extras = cloudTitles.drop(1)
            quickPlayFrom(item, returnToDetail = null) {
                val base = playProviderTitle(primary, null)?.copy(skipFindingScreen = true) ?: return@quickPlayFrom null
                if (extras.isEmpty()) base else {
                    val more = extras.flatMap { ct ->
                        runCatching { playProviderTitle(ct, null)?.candidates.orEmpty() }.getOrDefault(emptyList())
                    }
                    base.copy(candidates = (base.candidates + more).distinctBy { it.url })
                }
            }
        }
    }
    fun switchChannel(channel: LiveChannel) {
        // Clear current playback first so launchPlayback/quickPlayFrom don't ignore the channel switch.
        playing = null
        pendingPlayback = null
        playChannel(channel)
    }
    val tmdbHero = HeroActions<TmdbTitle>(
        open = { openCatalogDetails(it) },
        play = { title ->
            quickPlayFrom(title.toMediaItem(), { launch ->
                openCatalogDetails(title)
                rememberPlayedSeason(launch, title.key)
            }) { playTmdbTitle(title) }
        },
        isSaved = { title -> bookmarks.any { it.url == title.key } },
        toggleSaved = { title -> library.setBookmarked(title.toMediaItem(), bookmarks.none { it.url == title.key }) },
    )
    val nuvioHero = tmdbHero.copy(
        open = { openCatalogDetails(it, nuvioOnly = true) },
        play = { title ->
            quickPlayFrom(title.toMediaItem(), { launch ->
                openCatalogDetails(title, nuvioOnly = true)
                rememberPlayedSeason(launch, title.key)
            }, chooseSource = true) { playTmdbTitle(title, nuvioOnly = true) }
        },
    )
    suspend fun playAddonTitle(title: AddonMedia, resume: HistoryItem? = null): PlaybackLaunch? {
        val (media, episodes) = addons.describe(title)
        val item = media.item.copy(episodes = episodes.map(AddonEpisode::toMediaEpisode))
        val episode = when {
            item.kind == MediaKind.movie || item.kind == MediaKind.livestream -> null
            resume != null -> resume.resumeEpisode(item.episodes) ?: return null
            else -> item.firstPlayableEpisode()
        }
        val initialToken = episode?.url ?: media.id
        val completed = mutableSetOf<String>()
        var continuous: ContinuousProviderScan? = null
        val launch = resolveDirectPlayback(item, media.id, episode, downloads, preferredQuality, settings.qualityFilter,
            chooseSource = true, allowOffline = resume == null,
            refreshSources = { token, ep, expired -> addons.refreshSources(media, token, ep?.season, ep?.episode, expired) },
        ) { token, ep ->
            if (token != initialToken) addons.allSources(media, token, ep?.season, ep?.episode)
            else {
                val run = startProviderScan { emit ->
                    addons.allSources(media, token, ep?.season, ep?.episode,
                        onProgress = { _, _, streams -> emit(streams) })
                }
                continuous = run
                run?.first() ?: addons.firstSources(media, token, ep?.season, ep?.episode, completed)
            }
        }
        return if (launch == null || launch.stream.appLocalMedia) launch
        else if (continuous != null) launch.copy(autoLoadAdditionalSources = true, streamAdditionalSources = continuous?.let { it::updates })
        else launch.copy(
            streamAdditionalSources = { emit ->
                addons.allSources(media, initialToken, episode?.season, episode?.episode,
                    excludedOrigins = completed, onProgress = { _, _, streams -> emit(streams) })
            },
            autoLoadAdditionalSources = true,
        )
    }
    val addonHero = HeroActions<AddonMedia>(
        open = { addonTitle = it },
        play = { title -> quickPlayFrom(title.item, { launch ->
            addonTitle = title
            rememberPlayedSeason(launch, title.key)
        }, chooseSource = true) { playAddonTitle(title) } },
        isSaved = { title -> bookmarks.any { it.url == title.item.url } },
        toggleSaved = { title -> library.setBookmarked(title.item, bookmarks.none { it.url == title.item.url }) },
    )

    LaunchedEffect(openingSync, page, canReadSync) {
        val remote = openingSync ?: return@LaunchedEffect
        if (!canReadSync || page != Destination.Home) {
            openingSync = null
            return@LaunchedEffect
        }
        try {
            val target = catalog.syncedTitle(remote, settings.nuvioTmdbKey.ifBlank { settings.tmdbKey })
            if (target == null) {
                notices.show("No TMDB match for this Trakt title.")
                return@LaunchedEffect
            }
            if (settings.nuvioTmdbKey.isNotBlank() && nuvioRepos.sourceScrapers(target.kind).isNotEmpty()) {
                nuvioTitle = target to remote.selection()
            } else {
                openCatalogDetails(target)
            }
            pendingSyncedProgress = remote
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLogger.warn("Could not open a synced title", failure)
            notices.show("Could not open this Trakt title.")
        } finally {
            if (openingSync == remote) openingSync = null
        }
    }

    fun resumeHistory(entry: HistoryItem) {
        if (playing != null || pendingPlayback != null) return
        val parent = entry.parentItem()
        val source = parent.syncData["nuvoraDiscovery"] ?: parent.source
        val season = entry.season ?: entry.item.playbackSeason
        when (source) {
            "stremio" -> {
                val title = addons.bookmarkedMedia(parent)
                if (title != null) {
                    addonTitle = title
                    season?.let { detailSeasons[title.key] = it }
                    resumeFromDetail(entry, chooseSource = true) { playAddonTitle(title, entry) }
                    return
                }
                notices.show("This Stremio add-on is unavailable.")
                return
            }
            "nuvio" -> {
                val title = parent.toTmdbTitle()
                if (title != null) {
                    openCatalogDetails(title, nuvioOnly = true)
                    season?.let { detailSeasons[title.key] = it }
                    resumeFromDetail(entry, title.key, chooseSource = true) {
                        val episode = entry.catalogEpisodeSelection()
                        if (title.kind == "tv" && episode == null) null
                        else playTmdbTitle(title, episode, nuvioOnly = true, allowOffline = false)
                    }
                    return
                }
                notices.show("Could not open this Nuvio title.")
                return
            }
        }
        val cached = quickHistoryPlayback(entry, providers, providerCatalog, addons, nuvio, nuvioRuntime, catalog, settings.nuvioTmdbKey)
        if (cached != null) {
            launchPlayback(cached)
            playbackReturnItem = entry.parentItem().takeIf { playing != null }
        } else checkingResume = entry
    }
    LaunchedEffect(checkingResume) {
        val entry = checkingResume ?: return@LaunchedEffect
        val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        val preference = if (metered) settings.mobileQuality else settings.wifiQuality
        val parent = entry.parentItem()
        val launch = resolveHistoryPlayback(entry, providers, providerCatalog, addons, downloads, preference, settings.qualityFilter)
            ?: if (entry.savedStream()?.appLocalMedia == true && parent.source !in setOf("cloudstream", "stremio")) {
                val episode = entry.catalogEpisodeSelection()
                parent.toTmdbTitle()?.takeIf { entry.item.playbackEpisode == null || episode != null }?.let { title ->
                    playTmdbTitle(title, episode, nuvioOnly = parent.syncData["nuvoraDiscovery"] == "nuvio")
                        ?.copy(startPositionMs = entry.position, explicitResume = true)
                }
            } else null
        if (checkingResume != entry) return@LaunchedEffect
        checkingResume = null
        if (launch != null) {
            launchPlayback(launch)
            playbackReturnItem = parent.takeIf { playing != null }
            return@LaunchedEffect
        }
        if (entry.resumeEpisodeToken.isNullOrBlank()) {
            Toast.makeText(context, "No playback source found for this title", Toast.LENGTH_SHORT).show()
            return@LaunchedEffect
        }
        resumeEntry = null
        when (parent.source) {
            "cloudstream" -> scope.launch {
                try {
                    providers.restore()
                    val registered = providers.registeredProviders()
                    val provider = registered.firstOrNull { it.key == parent.syncData["providerKey"] }
                        ?: registered.firstOrNull { it.name == parent.provider }
                        ?: error("This provider is unavailable")
                    resumeEntry = entry
                    providerTitle = ProviderTitle(provider, parent.title, parent.url,
                        parent.posterUrl.takeIf(String::isNotBlank), parent.kind, parent.year)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Toast.makeText(context, error.message ?: "Could not open saved episode", Toast.LENGTH_SHORT).show()
                }
            }
            "stremio" -> {
                val media = addons.bookmarkedMedia(parent)
                if (media == null) Toast.makeText(context, "This add-on is unavailable", Toast.LENGTH_SHORT).show()
                else {
                    resumeEntry = entry
                    addonTitle = media
                }
            }
            else -> {
                val seasonNumber = entry.season
                val episodeNumber = entry.episode
                val title = parent.toTmdbTitle()
                if (seasonNumber == null || episodeNumber == null || title == null) {
                    Toast.makeText(context, "Could not open saved episode", Toast.LENGTH_SHORT).show()
                    return@LaunchedEffect
                }
                val season = TmdbSeason(seasonNumber, "Season $seasonNumber")
                val episode = TmdbEpisode(episodeNumber, entry.episodeTitle ?: "Episode $episodeNumber",
                    null, entry.episodePosterUrl, null, null)
                nuvioTitle = title to TmdbEpisodeSelection(season, episode)
            }
        }
    }

    val openLocal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
            val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?: "Local video"
            val item = MediaItem(name, uri.toString(), posterUrl = "")
            launchPlayback(PlaybackLaunch(item, StreamResult(item.url, "Local video", appLocalMedia = true)))
        }
    }
    LaunchedEffect(downloadRequest) {
        if (downloadRequest == 0L) return@LaunchedEffect
        checkingResume = null
        pendingPlayback?.stopScan()
        pendingPlayback = null
        playing = null
        playbackReturnItem = null
        playbackReturnToDetail = null
        openCatalogDetails(null)
        providerTitle = null
        addonTitle = null
        nuvioTitle = null
        pendingDownload = null
        downloadSourceRequest = null
        resumeEntry = null
        page = Destination.Downloads
    }
    LaunchedEffect(extensionUpdateRequest) {
        if (extensionUpdateRequest != 0L) page = Destination.Settings
    }
    fun openSaved(item: MediaItem) {
        when (item.source) {
            "stremio" -> {
                addonTitle = addons.bookmarkedMedia(item)
                if (addonTitle == null) android.widget.Toast.makeText(
                    context, "This add-on is unavailable", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            "cloudstream" -> scope.launch {
                try {
                    providers.restore()
                    val registered = providers.registeredProviders()
                    val provider = registered.firstOrNull { it.key == item.syncData["providerKey"] }
                        ?: registered.firstOrNull { it.name == item.provider }
                        ?: error("This provider is unavailable")
                    providerTitle = ProviderTitle(provider, item.title, item.url,
                        item.posterUrl.takeIf(String::isNotBlank), item.kind, item.year,
                        contentType = item.syncData["providerContentType"], posterHeaders = item.headers)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.widget.Toast.makeText(context, failure.message ?: "Couldn't open the watchlist title",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            else -> openCatalogDetails(item.toTmdbTitle())
        }
    }
    var playbackInstance by remember { mutableIntStateOf(0) }
    var liveFocusReturnTick by remember { mutableIntStateOf(0) }
    val currentVideo = playing
    val playerOpening = currentVideo != null || pendingPlayback?.chooseSource == false || checkingResume != null
    SideEffect { setPlaybackActive(playerOpening) }
    val owner = LocalContext.current.findActivity() as? androidx.lifecycle.LifecycleOwner
    val lifecycleState = owner?.lifecycle?.currentStateFlow?.collectAsState()?.value
    val inPip by pip.inPip.collectAsState()
    val started = lifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) != false
    val resumed = lifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) != false
    var pauseGrace by remember { mutableStateOf(true) }
    LaunchedEffect(started, resumed, inPip) {
        if (resumed || inPip) {
            pauseGrace = true
        } else {
            if (started) delay(400L)
            pauseGrace = false
        }
    }
    val visible = inPip || started && (resumed || pauseGrace)
    LaunchedEffect(tracking, visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            try { tracking.syncPending() } catch (_: java.io.IOException) { delay(30_000) }
        }
    }
    val television = usesTelevisionLayout()
    ActivityImmersiveMode(wantsImmersiveMode(playerOpening, television, settings.televisionFullscreen))
    val handingOffSource = currentVideo != null
    val landscapeReady = PlaybackLandscapeReady(playerOpening, isTelevision(context))
    var playerLaidOut by remember(handingOffSource) { mutableStateOf(false) }
    var showSourceCover by remember(handingOffSource) { mutableStateOf(true) }
    LaunchedEffect(handingOffSource, playerLaidOut) {
        if (handingOffSource && playerLaidOut) {
            withFrameNanos { }
            showSourceCover = false
        }
    }
    val sourcePage: @Composable (PendingPlayback) -> Unit = { request ->
        ResolvingPlayback(request, catalog, scope, providerIcon = { stream ->
            if (stream.addonOrigin?.startsWith("nuvio:") == true) {
                nuvioRepos.asSequence().flatMap { it.scrapers.asSequence() }
                    .firstOrNull { "nuvio:${it.id}" == stream.addonOrigin }?.iconUrl
            } else installedAddons.firstOrNull { it.streamOrigin == stream.addonOrigin }?.manifest?.text("logo")
        }, close = {
            if (request.chooseSource) linkPageKey?.let { linkSessions.save(it, request) }
            request.stopScan()
            pendingPlayback = null
        }, handingOff = handingOffSource, landscapeReady = landscapeReady) { launch ->
            if (playing != null) return@ResolvingPlayback
            if (!request.chooseSource || request.prepared == null) pendingPlayback = null
            if (resumeEntry != null) {
                playbackReturnItem = resumeEntry?.parentItem()
                resumeEntry = null
            }
            playbackReturnToDetail = request.returnToDetail
            playing = launch
            launch.item.syncData["providerKey"]?.let(providers::recordProviderUse)
        }
    }
    val latestSourcePage by rememberUpdatedState(sourcePage)
    val linksOverlay = remember {
        movableContentOf<PendingPlayback> { request -> latestSourcePage(request) }
    }
    val links = pendingPlayback?.takeIf { it.chooseSource && showSourceCover && !inPip }
    val rotating = !landscapeReady && !inPip
    val rotatingFromDetail = rotating && links == null &&
        (selected != null || providerTitle != null || addonTitle != null || nuvioTitle != null)
    if (rotating && !rotatingFromDetail) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black))
        BackHandler {
            if (pendingPlayback?.chooseSource != true) pendingPlayback = null
            playing = null
            playbackReturnItem = null
            playbackReturnToDetail = null
        }
        links?.let { linksOverlay(it) }
        return
    }
    if (!started && !inPip && playerOpening) return
    checkingResume?.takeUnless { rotating }?.let { entry ->
        BackHandler { checkingResume = null }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp))
            TextButton(onClick = { checkingResume = null },
                modifier = Modifier.align(Alignment.TopStart).tvFocusHighlight()) {
                Text(appStringResource(R.string.setup_previous))
            }
            Text(playbackDisplayTitle(entry.item), Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                color = Color.White, maxLines = 1)
        }
        return
    }
    pendingPlayback?.takeUnless(PendingPlayback::chooseSource)?.takeIf { currentVideo == null && !rotating }?.let {
        sourcePage(it)
        return
    }
    if (currentVideo != null && !rotating) {
        key(playbackInstance) {
            Box(Modifier.fillMaxSize().background(Color.Black).onGloballyPositioned {
                playerLaidOut = it.size.width > 0 && it.size.height > 0
            }) {
                PlaybackScreen(currentVideo, history, catalog, settings, repository, subtitleSearch, pip, tracking.debrid,
                    onSourcePlayed = { source ->
                        source.addonOrigin?.let { origin ->
                            if (origin.startsWith("nuvio:")) nuvio.recordSourceUse(origin.removePrefix("nuvio:"))
                            else addons.recordSourceUse(origin)
                        }
                    },
                    retain = { next ->
                        if (playing === currentVideo) {
                            playing = next
                            playbackInstance++
                        }
                    },
                    sync = { item, action, progress, session ->
                        if (action == "watched") scope.launch { tracking.anime.markWatched(item) }
                        scope.launch {
                            try {
                                tracking.trackPlayback(item, action, progress, session)
                            }
                            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { }
                        }
                    },
                    onSwitchChannel = { next ->
                        playbackInstance++
                        switchChannel(next)
                    }) { lastItem, lastEpisode ->
                    val finished = currentVideo.copy(item = lastItem, initialEpisode = lastEpisode)
                    val returnToDetail = playbackReturnToDetail
                    if (returnToDetail != null) returnToDetail(finished)
                    else playbackReturnItem?.let { item ->
                        when (item.source) {
                            "cloudstream" -> {
                                val registered = providers.registeredProviders(includeStartupCache = true)
                                val provider = registered.firstOrNull { it.key == item.syncData["providerKey"] }
                                    ?: registered.firstOrNull { it.name == item.provider }
                                if (provider != null) {
                                    providerTitle = ProviderTitle(provider, item.title, item.url,
                                        item.posterUrl.takeIf(String::isNotBlank), item.kind, item.year).also { restored ->
                                            (lastEpisode?.season ?: lastItem.playbackSeason)?.let {
                                                detailSeasons[restored.key] = it
                                            }
                                        }
                                } else openCatalogDetails(item.toTmdbTitle())
                            }
                            "stremio" -> addonTitle = addons.bookmarkedMedia(item)?.also { restored ->
                                (lastEpisode?.season ?: lastItem.playbackSeason)?.let {
                                    detailSeasons[restored.key] = it
                                }
                            }
                            else -> openCatalogDetails(item.toTmdbTitle())
                        }
                    }
                    playbackReturnItem = null
                    playbackReturnToDetail = null
                    if (page == Destination.LiveTv) liveFocusReturnTick++
                    playing = null
                }
            }
        }
        links?.let { linksOverlay(it) }
        return
    }
    val subpages = setOf(Destination.CloudStream, Destination.Stremio, Destination.Nuvio, Destination.Accounts, Destination.Player)
    val subpage = page in subpages
    val catalogPreview = BuildConfig.CATALOG_PREVIEW
    val previewEnabled = catalogPreview.isNotEmpty()
    val navigationPage = if (previewEnabled && page == Destination.Explore) Destination.Home else page
    val primary = listOf(Destination.Launcher, Destination.Search, Destination.Settings)
    val fullScreen = page == Destination.Launcher
    val showSeries = false
    var searchFromHome by rememberSaveable { mutableStateOf(false) }
    var searchFocusRequest by remember { mutableIntStateOf(0) }
    var focusHomeSearchButton by remember { mutableStateOf(false) }
    val homeSearchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    fun returnToHomeFromSearch() {
        searchFromHome = false
        focusHomeSearchButton = true
        page = Destination.Home
    }
    BackHandler(subpage) { page = Destination.Settings }
    BackHandler(page == Destination.Search && searchFromHome, onBack = ::returnToHomeFromSearch)
    BackHandler(page != Destination.LiveTv && !subpage && !(page == Destination.Search && searchFromHome)) {
        page = Destination.LiveTv
    }
    val tvDetailsOpen = television &&
        (selected != null || providerTitle != null || addonTitle != null)
    BoxWithConstraints(Modifier.fillMaxSize().drawWithContent {
        if (tvDetailsOpen) drawRect(Color.Black) else drawContent()
    }.then(if (television) Modifier.padding(LocalTvOverscan.current) else Modifier)) {
        val wide = television || maxWidth >= tabletLayoutWidth
        val pick: (Destination) -> Unit = {
            if (television && it == Destination.Search) searchFocusRequest++
            searchFromHome = false
            focusHomeSearchButton = false
            sourcePickerOpen = false
            page = if (it == Destination.Home) homePage else it
        }
        val sourcePicker = if (pickerPreview && page in setOf(Destination.Home, Destination.Explore)) {
            val sheetState = key(sourcePickerSession) {
                rememberModalBottomSheetState(skipPartiallyExpanded = true)
            }
            HomeSourcePicker(sourcePickerOpen, { open ->
                if (open && !sourcePickerOpen) sourcePickerSession++
                sourcePickerOpen = open
            }, sheetState) { mode ->
                sourcePickerOpen = false
                repository.setCatalogPreviewHome(mode)
                catalogHome = mode != null
                page = if (catalogHome) Destination.Explore else Destination.Home
            }
        } else null
        val openPreviewCatalog: (ExploreMode) -> Unit = { mode ->
            repository.setExploreMode(mode)
            pick(Destination.Explore)
        }
        val returnToProviders: () -> Unit = { pick(Destination.Home) }
        val contentFocus = remember { FocusRequester() }
        val railFocus = remember { FocusRequester() }
        val bannerFocus = remember { FocusRequester() }
        Box(Modifier.fillMaxSize()) {
            AtlasBackdrop()
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.statusBars),
                snackbarHost = { AppNoticeOverlay(notices, wide) },
            ) { insets ->
                val showAtlasBar = !subpage && page != Destination.Launcher
                Column(Modifier.fillMaxSize().padding(insets)) {
                    if (showAtlasBar) {
                        AtlasTopBar(
                            current = page,
                            onSelect = pick,
                            onSwitchPin = { VinodhamAccess.signOut(startupContext) },
                        )
                    }
                    StartupRecoveryBanner(StartupJob.Providers, providerRecovery)
                    StartupRecoveryBanner(StartupJob.Downloads, downloadRecovery)
                    val route = if (page == Destination.Search && searchFromHome) "provider-search" else page.name
                    val ownHeader = page in setOf(Destination.Home, Destination.Explore)
                    val showTitle = !showAtlasBar && page !in setOf(Destination.Home, Destination.Explore, Destination.Search,
                        Destination.CloudStream, Destination.Stremio, Destination.Nuvio, Destination.Launcher, Destination.LiveTv)
                    val inset = if (!showAtlasBar && !ownHeader && !showTitle) Modifier.statusBarsPadding() else Modifier
                    val continueWatching: (@Composable () -> Unit)? =
                        if (pickerPreview && page == Destination.Explore && settings.recordHistory && watching.isNotEmpty()) {
                            {
                                CatalogContinueWatchingShelf(watching.take(30), catalog, ::resumeHistory,
                                    remove = { history.remove(it.item.url) },
                                    info = { openSaved(it.parentItem()) },
                                    clear = history::clearProgress)
                            }
                        } else null
                    CompositionLocalProvider(
                        LocalTelevisionBannerFocus provides bannerFocus.takeIf { television && ownHeader },
                        LocalTelevisionRailFocus provides railFocus.takeIf { television },
                        LocalPreviewCatalogPicker provides openPreviewCatalog.takeIf { previewEnabled },
                        LocalPreviewProviderHome provides returnToProviders.takeIf { previewEnabled },
                        LocalHomeSourcePicker provides sourcePicker,
                        LocalCatalogContinueWatching provides continueWatching,
                    ) {
                        val entrance = if (pickerPreview && ownHeader) Modifier else Modifier.pageEntrance(route)
                        Column(Modifier.weight(1f).fillMaxWidth().then(entrance).then(inset)) {
                            if (showTitle) TopAppBar(
                                title = { Text(appStringResource(page.label)) },
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                            )
                            if (catalogPreview == "tabs" && page in setOf(Destination.Home, Destination.Explore)) {
                                PreviewCatalogChips(settings.exploreMode.takeIf { page == Destination.Explore },
                                    returnToProviders, openPreviewCatalog)
                            }
                            if (catalogPreview == "search" && page == Destination.Search && !searchFromHome) {
                                PreviewCatalogChips(pick = openPreviewCatalog)
                            }
                            when (page) {
                                Destination.Home -> routeState.SaveableStateProvider(if (showSeries) "series" else "movies") {
                                    val area = if (showSeries) ContentArea.Series else ContentArea.Movies
                                    val recent = if (!settings.recordHistory) emptyList() else watching.filter {
                                        it.item.source == "cloudstream" &&
                                            ContentArea.of(it.item.kind, it.item.syncData["providerContentType"]) == area
                                    }.take(30)
                                    VinodhamBrowseScreen(area, providers, providerCatalog, catalog, settings.tmdbKey,
                                        heroActions = providerHero,
                                        continueWatching = {
                                            if (recent.isNotEmpty()) CatalogContinueWatchingShelf(recent, catalog, ::resumeHistory,
                                                remove = { history.remove(it.item.url) },
                                                info = { openSaved(it.parentItem()) },
                                                clear = history::clearProgress)
                                        }) { title -> providerTitle = title }
                                }
                                Destination.Search -> routeState.SaveableStateProvider(route) {
                                    ProviderBrowseScreen(providers, providerCatalog, artwork = catalog, tmdbKey = settings.tmdbKey,
                                        search = page == Destination.Search,
                                        remote = television, searchHistory = searchHistory,
                                        foreground = selected == null && providerTitle == null && addonTitle == null && nuvioTitle == null,
                                        focusSearchOnEntry = page == Destination.Search && (searchFromHome || television),
                                        searchFocusRequest = searchFocusRequest,
                                        homeSearchOnly = searchFromHome,
                                        heroActions = providerHero,
                                        homeSearchAction = {
                                            HomeSearchAction(homeSearchFocus, focusHomeSearchButton, onFocused = {
                                                focusHomeSearchButton = false
                                            }) {
                                                searchFromHome = true
                                                page = Destination.Search
                                            }
                                        },
                                        watchHistory = if (settings.recordHistory) watching.take(30) else emptyList(),
                                        syncedProgress = remoteShelf, syncFailed = syncFailed,
                                        reloadSync = { syncRevision++ }, openSync = { openingSync = it },
                                        onResume = ::resumeHistory,
                                        onRemove = { history.remove(it.item.url) },
                                        onClearHistory = history::clearProgress,
                                        preferredLanguages = settings.providerLanguages,
                                        preferredMediaFilters = settings.setupMediaFilters,
                                        onWatchInfo = { openSaved(it.parentItem()) },
                                        openProviders = {},
                                        openDownloads = {},
                                        addons = addons.takeIf { installedAddons.any { it.enabled } },
                                        nuvioKey = settings.nuvioTmdbKey.takeIf { key ->
                                            hasTmdbCatalog(key) && nuvioRepos.any { repo -> repo.scrapers.any { it.android && it.enabled } }
                                        },
                                        nuvioBadge = nuvioRepos.flatMap { it.scrapers }
                                            .filter { it.enabled && it.android }.maxByOrNull { nuvio.sourceUsage(it.id) }
                                            ?.let { it.name to it.iconUrl },
                                        openAddon = {
                                            openCatalogDetails(null)
                                            providerTitle = null
                                            addonTitle = it
                                        },
                                        openNuvio = { title ->
                                            providerTitle = null
                                            addonTitle = null
                                            openCatalogDetails(title, nuvioOnly = true)
                                        },
                                        playChannel = ::playChannel,
                                    ) { title ->
                                        if (page == Destination.Search) {
                                            openCatalogDetails(null)
                                            addonTitle = null
                                        }
                                        providerTitle = title
                                    }
                                }
                                Destination.Explore -> routeState.SaveableStateProvider(page.name) {
                                    routeState.SaveableStateProvider(settings.exploreMode.name) {
                                        when (settings.exploreMode) {
                                            ExploreMode.movies, ExploreMode.nuvio -> {
                                                val nuvioOnly = settings.exploreMode == ExploreMode.nuvio
                                                ExploreScreen(settings, catalog, searchHistory,
                                                repository::setExploreLanguage, openSettings = {
                                                    openTmdbKeyOnEntry = true
                                                    pick(Destination.Accounts)
                                                },
                                                pickMode = repository::setExploreMode, heroActions = if (nuvioOnly) nuvioHero else tmdbHero,
                                                mode = settings.exploreMode) { openCatalogDetails(it, nuvioOnly) }
                                            }
                                            ExploreMode.anime -> AnimeExploreScreen(anime, catalog, settings, searchHistory,
                                                repository::setAnimeTitleLanguage, repository::setExploreMode, tmdbHero) { openCatalogDetails(it) }
                                            ExploreMode.stremio -> AddonExploreScreen(addons, catalog, searchHistory, settings.tmdbKey,
                                                pickMode = repository::setExploreMode, heroActions = addonHero) { addonTitle = it }
                                        }
                                    }
                                }
                                Destination.Launcher -> VinodhamLauncher(openLive = { page = Destination.LiveTv }, openMovies = { page = Destination.Home }, openSettings = { page = Destination.Settings })
                                Destination.LiveTv -> routeState.SaveableStateProvider(page.name) {
                                    LiveTvScreen(providers, providerCatalog, liveFocusReturnTick, ::playChannel)
                                }
                                Destination.Downloads -> routeState.SaveableStateProvider(page.name) {
                                    DownloadsPanel(downloads, catalog) { item, stream -> launchPlayback(PlaybackLaunch(item, stream, skipFindingScreen = true)) }
                                }
                                Destination.Watchlist -> routeState.SaveableStateProvider(page.name) {
                                    WatchlistScreen(bookmarks, catalog, settings.titlePosition == CatalogTitlePlacement.Inside,
                                        detailsVisible = selected != null || providerTitle != null || addonTitle != null,
                                        open = ::openSaved)
                                }
                                Destination.Settings, Destination.Player, Destination.Accounts, Destination.CloudStream,
                                Destination.Stremio, Destination.Nuvio -> routeState.SaveableStateProvider(page.name) {
                                    when (page) {
                                        Destination.CloudStream -> ProviderScreen(providers, catalog, providerCatalog,
                                            checkingUpdates = checkingExtensionUpdates, checkUpdates = ::checkExtensionUpdates)
                                        Destination.Stremio -> AddonsScreen(addons, catalog, downloads, history, open = ::launchPlayback,
                                            download = enqueue, bookmarked = { item -> bookmarks.any { it.url == item.url } },
                                            bookmark = library::setBookmarked, debrid = tracking.debrid,
                                            requestPlayback = ::quickPlay, requestResume = { resumeFromDetail(it) }, preference = preferredQuality, filter = settings.qualityFilter)
                                        Destination.Nuvio -> NuvioSettings(nuvio, nuvioRuntime, settings, catalog, repository::setTmdbKey)
                                        else -> SettingsScreen(settings, repository, catalog, clearHistory = history::clear,
                                            openVideo = { openLocal.launch(arrayOf("video/*")) },
                                            openCloudStream = { pick(Destination.CloudStream) },
                                            openStremio = { pick(Destination.Stremio) },
                                            openNuvio = { pick(Destination.Nuvio) },
                                            openAccounts = { pick(Destination.Accounts) },
                                            openPlayer = { pick(Destination.Player) },
                                            page = when (page) {
                                                Destination.Player -> SettingsPage.Player
                                                Destination.Accounts -> SettingsPage.Accounts
                                                else -> SettingsPage.General
                                            },
                                            openTmdbKeyOnEntry = openTmdbKeyOnEntry,
                                            consumeTmdbKeyRequest = { openTmdbKeyOnEntry = false },
                                            accountsContent = if (page == Destination.Accounts) accountSettingsContent(tracking) else ({}),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    selected?.let { title -> routeState.SaveableStateProvider("detail:catalog:${title.key}") {
        TmdbDetailDialog(title, settings, catalog, anime, history,
            downloads = downloads,
            selectedSeason = detailSeasons[title.key],
            selectSeason = { detailSeasons[title.key] = it },
            bookmarked = bookmarks.any { it.url == title.key },
            bookmark = { details, value -> library.setBookmarked(details.toMediaItem(), value) },
            requestResume = { display, entry ->
                val episode = entry.catalogEpisodeSelection()
                resumeFromDetail(entry, display.key, chooseSource = catalogNuvioOnly) {
                    if ((entry.episode != null || entry.item.playbackEpisode != null) && episode == null) null
                    else playTmdbTitle(display, episode, nuvioOnly = catalogNuvioOnly, allowOffline = !catalogNuvioOnly)
                }
            },
            requestPlayback = { display, episode, logo ->
                val linkKey = LinkPageKey(display.key, episode?.season?.number, episode?.episode?.number)
                quickPlayFrom(display.toMediaItem().copy(logoUrl = logo), detailReturnAction(),
                    chooseSource = catalogNuvioOnly, linkKey = linkKey) {
                    playTmdbTitle(display, episode, nuvioOnly = catalogNuvioOnly)
                }
            },
            requestDownload = { display, episode ->
                val name = episode?.let { "${display.title} · S${it.season.number} E${it.episode.number}" } ?: display.title
                downloadSourceRequest = DownloadSourceRequest(name) { publish ->
                    playTmdbTitle(display, episode, downloadOnly = true, nuvioOnly = catalogNuvioOnly)?.let { publish(it.item, it.candidates) }
                }
            },
            providers = if (catalogNuvioOnly) emptyList() else providerRefs,
            providerCatalog = providerCatalog,
            nuvioOnly = catalogNuvioOnly,
            openProvider = { providerTitle = it },
            foreground = providerTitle == null && addonTitle == null && nuvioTitle == null,
            openRecommendation = {
                detailBackStack.add(title)
                selected = it
            },
            play = { item, stream ->
                launchPlayback(PlaybackLaunch(item, stream))
            },
            close = {
                routeState.removeState("detail:catalog:${title.key}")
                selected = detailBackStack.removeLastOrNull()
                if (selected == null) pendingSyncedProgress = null
            },
        )
    } }
    providerTitle?.let { title -> routeState.SaveableStateProvider("detail:provider:${title.key}") {
        val metered = context.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
        val quality = if (metered) settings.mobileQuality else settings.wifiQuality
        ProviderDetailDialog(
            title, providerCatalog, catalog, downloads, history,
            tmdbKey = settings.tmdbKey, tmdbLanguage = settings.exploreLanguage,
            preferredSeason = detailSeasons[title.key],
            selectSeason = { detailSeasons[title.key] = it },
            close = {
                routeState.removeState("detail:provider:${title.key}")
                providerTitle = null
                resumeEntry = null
            },
            initialEpisodeToken = resumeEntry?.resumeEpisodeToken,
            preference = quality, filter = settings.qualityFilter, download = enqueue,
            requestPlayback = ::quickPlay, requestResume = { resumeFromDetail(it) }, bookmarked = bookmarks.any { it.url == title.url },
            bookmark = library::setBookmarked, refreshBookmarkCategory = library::refreshBookmarkCategory) { launch ->
            resumeEntry = null
            launchPlayback(launch)
        }
    } }
    addonTitle?.let { title -> routeState.SaveableStateProvider("detail:addon:${title.key}") {
        AddonExploreDetails(
            title, addons, catalog, downloads, history,
            preferredSeason = detailSeasons[title.key],
            selectSeason = { detailSeasons[title.key] = it },
            close = {
                routeState.removeState("detail:addon:${title.key}")
                addonTitle = null
                resumeEntry = null
            },
            initialEpisodeToken = resumeEntry?.resumeEpisodeToken,
            requestPlayback = { item, resolve -> quickPlayFrom(item, detailReturnAction(), chooseSource = true, resolve = resolve) },
            requestResume = { entry ->
                resumeFromDetail(entry, chooseSource = true) { playAddonTitle(title, entry) }
            }, preference = preferredQuality, filter = settings.qualityFilter,
            play = { launch ->
                resumeEntry = null
                launchPlayback(launch)
            }, download = enqueue, bookmarked = bookmarks.any { it.url == title.item.url },
            bookmark = library::setBookmarked)
    } }
    nuvioTitle?.let { (title, initialEpisode) -> routeState.SaveableStateProvider("detail:nuvio:${title.key}") {
        NuvioSourcesDialog(title, nuvio, nuvioRuntime, catalog, settings, downloads, history,
            initialEpisode, close = {
                routeState.removeState("detail:nuvio:${title.key}")
                nuvioTitle = null
                pendingSyncedProgress = null
            }, download = enqueue,
            requestResume = { entry ->
                resumeFromDetail(entry, title.key, chooseSource = true) {
                    resolveNuvioQuickPlay(title, nuvio, nuvioRuntime, catalog, settings, downloads, preferredQuality,
                        entry.catalogEpisodeSelection(), allowOffline = false)
                }
            }) { launch ->
            launchPlayback(launch)
            if (!television) nuvioTitle = null
        }
    } }

    downloadSourceRequest?.let { request ->
        DownloadSourcePickerDialog(request, close = { downloadSourceRequest = null }) { item, stream ->
            downloadSourceRequest = null
            enqueue(item, stream)
        }
    }

    pendingDownload?.let { (item, stream) ->
        DownloadConfirmation(downloads, item, stream, close = { pendingDownload = null }, queued = {
            pendingDownload = null
            notices.show("Added to downloads")
        })
    }

    links?.let { linksOverlay(it) }
}

@Composable
private fun CompactNavigation(destinations: List<Destination>, page: Destination, pick: (Destination) -> Unit) {
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val shape = RoundedCornerShape(32.dp)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = maxOf(12.dp, inset - 6.dp)),
        contentAlignment = Alignment.Center) {
        Surface(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().height(64.dp),
            shape = shape,
            color = VinodhamColors.SurfaceCard.copy(alpha = 0.94f),
            border = androidx.compose.foundation.BorderStroke(1.dp, VinodhamColors.Border),
            shadowElevation = 12.dp,
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                destinations.forEach { destination ->
                    val selected = destination == page
                    var focused by remember { mutableStateOf(false) }
                    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
                    val cell = RoundedCornerShape(26.dp)
                    val label = appStringResource(destination.label)
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clip(cell)
                            .background(if (selected) colors.primary.copy(alpha = 0.18f) else Color.Transparent)
                            .onFocusChanged { focused = it.isFocused }
                            .border(2.dp, if (focused && keyboard) VinodhamColors.AmberSoft else Color.Transparent, cell)
                            .selectable(selected, role = Role.Tab, onClick = { pick(destination) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            DestinationIcon(destination, label, if (selected) Color.White else colors.onSurfaceVariant)
                            if (selected) {
                                Box(Modifier.size(width = 16.dp, height = 3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(colors.primary))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChoiceDialog(title: String, choices: List<Pair<String, String>>, selected: String, close: () -> Unit, pick: (String) -> Unit) {
    val remote = usesTelevisionLayout()
    val initial = choices.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = if (remote) initial else 0)
    val currentFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp), state = listState) {
            items(choices.size, key = { choices[it].first }) { index ->
                val (id, label) = choices[index]
                val focus = if (remote && index == initial) Modifier.focusRequester(currentFocus) else Modifier
                if (remote && index == initial) LaunchedEffect(currentFocus) { currentFocus.requestFocus() }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(focus).tvFocusHighlight(RoundedCornerShape(8.dp))
                    .selectable(id == selected, role = Role.RadioButton) { pick(id); close() },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = id == selected, onClick = null)
                    Spacer(Modifier.width(14.dp))
                    Text(label)
                }
            }
        }
    }, confirmButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_cancel)) } },
        shape = RoundedCornerShape(24.dp))
}
