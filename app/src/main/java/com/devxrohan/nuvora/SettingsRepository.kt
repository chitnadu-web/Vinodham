package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class StartScreen(val route: String, val label: Int) {
    Home("/home", R.string.nuvora_home),
    Explore("/explore", R.string.nuvora_explore),
    Search("/search", R.string.nuvora_search),
    Library("/library", R.string.nuvora_watchlist);

    companion object {
        val choices get() = entries.filterNot { BuildConfig.CATALOG_PREVIEW == "picker" && it == Explore }
    }
}

internal enum class CatalogTitlePlacement(val id: String, val label: Int) {
    Below("below", R.string.nuvora_title_below),
    Inside("overlay", R.string.nuvora_title_overlay),
    Hidden("hidden", R.string.ui_catalog_titles_hidden),
}

internal enum class ExploreMode { movies, anime, stremio, nuvio }
internal enum class AnimeTitleLanguage { english, romaji, native }

internal enum class PlayerGesture { brightness, volume, none }

internal enum class ResizeMode(val label: String, val vlcFit: String) {
    Fit("Fit", "contain"),
    Zoom("Zoom", "cover"),
    Stretch("Stretch", "fill"),
}

internal enum class DecoderMode(val label: String) {
    Automatic("Automatic"),
    Hardware("Hardware decoding"),
    SoftwareThenHardware("Prefer software over hardware"),
    HardwareThenSoftware("Prefer Hardware over Software"),
}

internal data class SettingsState(
    val language: String? = null,
    val setupComplete: Boolean = false,
    val browseLayout: BrowseLayout = BrowseLayout.Auto,
    val providerLanguages: Set<String> = emptySet(),
    val setupMediaFilters: Set<CatalogSearchFilter> = emptySet(),
    val titlePosition: CatalogTitlePlacement = CatalogTitlePlacement.Below,
    val recordHistory: Boolean = true,
    val episodesOldestFirst: Boolean = true,
    val playbackDiagnostics: Boolean = false,
    val televisionFullscreen: Boolean = false,
    val tvOverscanDp: Int = 0,
    val dns: AppDnsSettings = AppDnsSettings(),
    val startScreen: StartScreen = StartScreen.Home,
    val wifiQuality: QualityPreference = QualityPreference.q1080,
    val mobileQuality: QualityPreference = QualityPreference.q1080,
    val qualityFilter: QualityFilterMode = QualityFilterMode.any,
    val audioLanguage: String = "",
    val subtitlesOff: Boolean = false,
    val resizeMode: ResizeMode = ResizeMode.Fit,
    val videoDecoding: DecoderMode = DecoderMode.Automatic,
    val audioDecoding: DecoderMode = DecoderMode.Automatic,
    val preferredPlayerId: String? = null,
    val bufferOverrideMb: Int? = null,
    val showRemainingTime: Boolean = false,
    val maxVolumePercent: Int = 200,
    val leftGesture: PlayerGesture = PlayerGesture.brightness,
    val rightGesture: PlayerGesture = PlayerGesture.volume,
    val doubleTap: Boolean = true,
    val swipeSeek: Boolean = false,
    val seekSeconds: Int = 10,
    val introDb: Boolean = true,
    val animeSkipClient: String = "",
    val openSubtitlesKey: String = "",
    val subdlKey: String = "",
    val subsourceKey: String = "",
    val subtitleSize: Int = 22,
    val subtitleColor: Int = 0xFFFFFFFF.toInt(),
    val subtitleFont: SubtitleFont = SubtitleFont.Standard,
    val subtitleBold: Boolean = false,
    val subtitleTextOpacity: Float = 1f,
    val subtitleEncoding: String = "",
    val subtitleOutline: Int = 2,
    val subtitleRaise: Float = 0.0f,
    val subtitleLanguage: String = "en",
    val tmdbKeyOverride: String = "",
    val nuvioTmdbKeyOverride: String = "",
    val downloadConcurrency: Int = 3,
    val downloadsUnmeteredOnly: Boolean = false,
    val autoUpdateExtensions: Boolean = true,
    val notifyAppUpdates: Boolean = true,
    val downloadChunks: Int = DEFAULT_DOWNLOAD_CONNECTIONS,
    val downloadDirectory: String? = null,
    val exploreLanguage: String = "en-US",
    val exploreMode: ExploreMode = ExploreMode.movies,
    val animeTitleLanguage: AnimeTitleLanguage = AnimeTitleLanguage.english,
) {
    val tmdbKey: String
        get() = tmdbKeyOverride.ifBlank { nuvioTmdbKeyOverride }
    val nuvioTmdbKey: String
        get() = tmdbKey
    val effectiveOpenSubtitlesKey: String
        get() = openSubtitlesKey.ifBlank { BuildConfig.OPENSUBTITLES_API_KEY }
}

internal class SettingsRepository(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val settings = state.asStateFlow()

    init {
        AppNetwork.configure(state.value.dns)
        dev.devxrohan.cs3engine.ProviderMetadataCredentials.configure(state.value.tmdbKey)
    }

    fun setLanguage(language: String?) = edit { putString("language", language) }
    fun completeSetup() = edit { putBoolean("setup_complete", true) }
    fun setBrowseLayout(layout: BrowseLayout) = edit { putString("browse_layout", layout.name) }
    fun setTvOverscanDp(value: Int) = edit { putInt("tv_overscan_dp", value.coerceIn(0, 100)) }
    fun setProviderLanguages(languages: Set<String>) = edit { putStringSet("provider_languages", languages) }
    fun setSetupMediaFilters(filters: Set<CatalogSearchFilter>) = edit {
        putStringSet("setup_media_filters", filters.map(CatalogSearchFilter::name).toSet())
    }
    fun setTitlePosition(position: CatalogTitlePlacement) = edit { putString("title_position", position.id) }
    fun setStartScreen(value: StartScreen) = edit { putString("default_home_screen", value.route) }
    fun setTelevisionFullscreen(enabled: Boolean) = edit { putBoolean("tv_fullscreen", enabled) }
    fun setEpisodesOldestFirst(value: Boolean) = edit { putBoolean("episodes_oldest_first", value) }
    fun setRecordHistory(enabled: Boolean) = edit { putBoolean("watch_history_enabled", enabled) }
    fun setPlaybackDiagnostics(enabled: Boolean) = edit { putBoolean("dev_playback_diagnostics", enabled) }
    fun setDns(value: AppDnsSettings) = edit {
        putBoolean("doh_enabled", value.enabled)
        putString("doh_provider", value.provider.name)
        putString("doh_custom_url", value.customUrl.trim())
    }
    fun setPlaybackQuality(value: QualityPreference) = edit {
        putString("wifi_quality", value.name)
        putString("mobile_quality", value.name)
    }
    fun setWifiQuality(value: QualityPreference) = edit { putString("wifi_quality", value.name) }
    fun setMobileQuality(value: QualityPreference) = edit { putString("mobile_quality", value.name) }
    fun setQualityFilter(value: QualityFilterMode) = edit { putString("quality_filter_mode", value.name) }
    fun setAudioLanguage(value: String) = edit { putString("preferred_audio_language", value) }
    fun setPreferredPlayer(player: ExternalPlayer?) = edit {
        if (player == null || player == ExternalPlayer.Vlc) remove("player_preferred")
        else putString("player_preferred", player.id)
    }
    fun setVideoDecoding(mode: DecoderMode) = edit { putString("player_video_decoder", mode.name) }
    fun setAudioDecoding(mode: DecoderMode) = edit { putString("player_audio_decoder", mode.name) }
    fun setBufferOverrideMb(value: Int?) = edit {
        if (value == null) remove("player_buffer_override_mb")
        else if (value in networkBufferChoicesMb) putInt("player_buffer_override_mb", value)
    }
    fun setMaxVolumePercent(value: Int) = edit { putInt("player_max_volume", value.coerceIn(100, 200)) }
    fun setShowRemainingTime(value: Boolean) = edit { putBoolean("player_show_remaining", value) }
    fun setResizeMode(value: ResizeMode) = edit { putString("player_default_resize", value.name) }
    fun setSubtitlesOff(value: Boolean) = edit { putBoolean("subtitle_default_off", value) }
    fun setGesture(left: Boolean, value: PlayerGesture) =
        edit { putString(if (left) "left_gesture" else "right_gesture", value.name) }
    fun setDoubleTap(enabled: Boolean) = edit { putBoolean("double_tap", enabled) }
    fun setSwipeSeek(enabled: Boolean) = edit { putBoolean("swipe_seek", enabled) }
    fun setSeekSeconds(value: Int) = edit { putInt("seek_seconds", value) }
    fun setIntroDb(enabled: Boolean) = edit { putBoolean("introdb_integration_enabled", enabled) }
    fun setAnimeSkipClient(value: String) = edit { putString("animeskip_client_id", value.trim()) }
    fun setOpenSubtitlesKey(value: String) = edit { putString("opensubtitles_api_key", value.trim()) }
    fun setSubdlKey(value: String) = edit { putString("subdl_api_key", value.trim()) }
    fun setSubsourceKey(value: String) = edit { putString("subsource_api_key", value.trim()) }
    fun setSubtitleSize(value: Int) = edit { putInt("subtitle_size", value.coerceIn(10, 80)) }
    fun setSubtitleColor(value: Int) = edit { putInt("subtitle_color", value) }
    fun setSubtitleFont(font: SubtitleFont) = edit { putString("player_sub_font", font.name.lowercase()) }
    fun setSubtitleBold(value: Boolean) = edit { putBoolean("player_sub_bold", value) }
    fun setSubtitleTextOpacity(value: Float) = edit { putFloat("player_sub_text_opacity", value.coerceIn(0f, 1f)) }
    fun setSubtitleEncoding(value: String) = edit {
        putString("player_sub_encoding", value.takeIf { it in subtitleEncodings }.orEmpty())
    }
    fun resetSubtitleAppearance() = edit {
        listOf(
            "subtitle_size", "subtitle_color", "player_sub_bg", "subtitle_bg_opacity",
            "subtitle_outline", "subtitle_raise", "player_sub_font", "player_sub_bold",
            "player_sub_text_opacity", "player_sub_encoding",
        ).forEach { remove(it) }
    }
    fun setSubtitleOutline(value: Int) = edit { putInt("subtitle_outline", value.takeIf { it in subtitleOutlines } ?: 2) }
    fun setSubtitleRaise(value: Float) = edit { putFloat("subtitle_raise", value.coerceIn(0f, 0.2f)) }
    fun setSubtitleLanguage(value: String) = edit { putString("subtitle_search_language", value.ifBlank { "en" }) }
    fun setExploreMode(value: ExploreMode) = edit { putString("explore_mode_type", value.name) }
    fun usesCatalogPreviewHome(): Boolean = preferences.getBoolean("catalog_preview_home", false)
    fun setCatalogPreviewHome(mode: ExploreMode?) = edit {
        putBoolean("catalog_preview_home", mode != null)
        if (mode != null) putString("explore_mode_type", mode.name)
    }
    fun setAnimeTitleLanguage(value: AnimeTitleLanguage) = edit { putString("anime_title_language", value.name) }
    fun setExploreLanguage(value: String) = edit { putString("explore_language", value) }
    fun setDownloadConcurrency(value: Int) {
        val max = value.coerceIn(1, 10)
        edit { putInt("download_concurrency", max) }
        DownloadQueue.get(app).setConcurrency(max)
    }
    fun setAutoUpdateExtensions(value: Boolean) = edit { putBoolean("auto_update_extensions", value) }
    fun setNotifyAppUpdates(value: Boolean) = edit { putBoolean("notify_app_updates", value) }
    fun setDownloadsUnmeteredOnly(value: Boolean) = edit { putBoolean("downloads_unmetered_only", value) }
    fun setDownloadChunks(value: Int) = edit { putInt("download_chunks", value.coerceIn(1, 8)) }
    fun setDownloadDirectory(uri: String?) {
        val cleaned = uri?.trim()?.takeIf(String::isNotEmpty)
        edit {
            if (cleaned == null) remove("download_directory")
            else putString("download_directory", cleaned)
        }
    }
    fun setTmdbKey(value: String) = edit {
        putString("tmdb_api_key", normalizedTmdbKey(value))
        remove("nuvio_tmdb_api_key")
    }

    private fun read() = SettingsState(
        televisionFullscreen = preferences.getBoolean("tv_fullscreen", false),
        tvOverscanDp = preferences.getInt("tv_overscan_dp", 0).coerceIn(0, 100),
        dns = AppDnsSettings(
            preferences.getBoolean("doh_enabled", false),
            DnsEndpoint.entries.firstOrNull { it.name.equals(preferences.getString("doh_provider", null), true) } ?: DnsEndpoint.Cloudflare,
            preferences.getString("doh_custom_url", "").orEmpty(),
        ),
        playbackDiagnostics = preferences.getBoolean("dev_playback_diagnostics", false),
        language = preferences.getString("language", "en"),
        setupComplete = preferences.getBoolean("setup_complete", false),
        browseLayout = BrowseLayout.entries.firstOrNull { it.name == preferences.getString("browse_layout", null) } ?: BrowseLayout.Auto,
        providerLanguages = preferences.getStringSet("provider_languages", null).orEmpty().toSet(),
        setupMediaFilters = preferences.getStringSet("setup_media_filters", null)?.let { saved ->
            CatalogSearchFilter.entries.filter { it.name in saved }.toSet()
        } ?: preferences.getStringSet("setup_media_kinds", null).orEmpty()
            .mapNotNull { name -> MediaKind.entries.firstOrNull { it.name == name } }
            .map { kind -> CatalogSearchFilter.entries.first { it != CatalogSearchFilter.All && it.accepts(kind) } }
            .toSet(),
        titlePosition = CatalogTitlePlacement.entries.firstOrNull { it.id == preferences.getString("title_position", null) }
            ?: CatalogTitlePlacement.Below,
        recordHistory = preferences.getBoolean("watch_history_enabled", true),
        startScreen = StartScreen.choices.firstOrNull { it.route == preferences.getString("default_home_screen", null) }
            ?: StartScreen.Home,
        wifiQuality = QualityPreference.entries.firstOrNull { it.name == preferences.getString("wifi_quality", null) }
            ?: QualityPreference.q1080,
        mobileQuality = QualityPreference.entries.firstOrNull { it.name == preferences.getString("mobile_quality", null) }
            ?: QualityPreference.q1080,
        qualityFilter = QualityFilterMode.entries.firstOrNull { it.name == preferences.getString("quality_filter_mode", null) }
            ?: QualityFilterMode.any,
        audioLanguage = preferences.getString("preferred_audio_language", "").orEmpty(),
        subtitlesOff = preferences.getBoolean("subtitle_default_off", false),
        resizeMode = ResizeMode.entries.firstOrNull { it.name == preferences.getString("player_default_resize", null) } ?: ResizeMode.Fit,
        videoDecoding = DecoderMode.entries.firstOrNull { it.name == preferences.getString("player_video_decoder", null) }
            ?: if (preferences.getBoolean("player_hw_dec", true)) DecoderMode.Automatic else DecoderMode.SoftwareThenHardware,
        audioDecoding = DecoderMode.entries.firstOrNull { it.name == preferences.getString("player_audio_decoder", null) }
            ?: DecoderMode.Automatic,
        preferredPlayerId = preferences.getString("player_preferred", null)
            ?.takeIf { it.isNotBlank() && it != ExternalPlayer.Vlc.id },
        showRemainingTime = preferences.getBoolean("player_show_remaining", false),
        maxVolumePercent = preferences.getInt("player_max_volume", 200).coerceIn(100, 200),
        bufferOverrideMb = preferences.getInt("player_buffer_override_mb", 0).takeIf { it in networkBufferChoicesMb },
        leftGesture = PlayerGesture.entries.firstOrNull { it.name == preferences.getString("left_gesture", null) }
            ?: PlayerGesture.brightness,
        rightGesture = PlayerGesture.entries.firstOrNull { it.name == preferences.getString("right_gesture", null) }
            ?: PlayerGesture.volume,
        doubleTap = preferences.getBoolean("double_tap", true),
        swipeSeek = preferences.getBoolean("swipe_seek", false),
        seekSeconds = preferences.getInt("seek_seconds", 10),
        introDb = preferences.getBoolean("introdb_integration_enabled", true),
        animeSkipClient = preferences.getString("animeskip_client_id", null) ?: SyncClientDefaults.animeSkipClientId,
        openSubtitlesKey = preferences.getString("opensubtitles_api_key", "").orEmpty(),
        subdlKey = preferences.getString("subdl_api_key", "").orEmpty(),
        subsourceKey = preferences.getString("subsource_api_key", "").orEmpty(),
        subtitleSize = preferences.getInt("subtitle_size", 22).coerceIn(10, 80),
        subtitleColor = preferences.getInt("subtitle_color", 0xFFFFFFFF.toInt()),
        subtitleFont = SubtitleFont.entries.firstOrNull { it.name.equals(preferences.getString("player_sub_font", null), true) }
            ?: SubtitleFont.Standard,
        subtitleBold = preferences.getBoolean("player_sub_bold", false),
        subtitleTextOpacity = preferences.getFloat("player_sub_text_opacity", 1f).coerceIn(0f, 1f),
        subtitleEncoding = preferences.getString("player_sub_encoding", "").orEmpty().takeIf { it in subtitleEncodings }.orEmpty(),
        subtitleOutline = preferences.getInt("subtitle_outline", 2).takeIf { it in subtitleOutlines } ?: 2,
        subtitleRaise = preferences.getFloat("subtitle_raise", 0.0f).coerceIn(0f, 0.2f),
        subtitleLanguage = preferences.getString("subtitle_search_language", "en") ?: "en",
        tmdbKeyOverride = preferences.getString("tmdb_api_key", "").orEmpty(),
        nuvioTmdbKeyOverride = preferences.getString("nuvio_tmdb_api_key", "").orEmpty(),
        autoUpdateExtensions = preferences.getBoolean("auto_update_extensions", true),
        notifyAppUpdates = preferences.getBoolean("notify_app_updates", true),
        episodesOldestFirst = preferences.getBoolean("episodes_oldest_first", true),
        downloadsUnmeteredOnly = preferences.getBoolean("downloads_unmetered_only", false),
        downloadConcurrency = preferences.getInt("download_concurrency", 3).coerceIn(1, 10),
        downloadChunks = preferences.getInt("download_chunks", DEFAULT_DOWNLOAD_CONNECTIONS).coerceIn(1, 8),
        downloadDirectory = preferences.getString("download_directory", null)?.takeIf(String::isNotBlank),
        exploreLanguage = preferences.getString("explore_language", "en-US") ?: "en-US",
        exploreMode = ExploreMode.entries.firstOrNull { it.name == preferences.getString("explore_mode_type", null) }
            ?: if (preferences.getBoolean("explore_mode_is_anime", false)) ExploreMode.anime else ExploreMode.movies,
        animeTitleLanguage = AnimeTitleLanguage.entries.firstOrNull { it.name == preferences.getString("anime_title_language", null) }
            ?: AnimeTitleLanguage.english,
    )

    private fun edit(change: android.content.SharedPreferences.Editor.() -> Unit) {
        preferences.edit().apply(change).apply()
        val updated = read()
        if (updated.dns != state.value.dns) AppNetwork.configure(updated.dns)
        if (updated.tmdbKey != state.value.tmdbKey) dev.devxrohan.cs3engine.ProviderMetadataCredentials.configure(updated.tmdbKey)
        state.value = updated
    }
}
