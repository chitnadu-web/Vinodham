package com.devxrohan.nuvora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

@Immutable
internal data class LiveChannel(
    val name: String,
    val logo: String,
    val category: String,
    val language: String,
    val source: String,
    val url: String,
    val headers: Map<String, String>,
    /** Set for CloudStream channels, whose stream address is only resolved when played. */
    val title: ProviderTitle? = null,
    /** From a dedicated Sports plugin or Sports-category M3U playlist (shown in Browse → Sports). */
    val sports: Boolean = false,
    /** Explicit country from Supabase playlist/repo tag or M3U tvg-country. */
    val country: String = "",
    /** Raw M3U group-title or CloudStream section name, used for country detection. */
    val group: String = "",
    /** Duplicate streams merged into this channel so the user can switch servers from the player Source button. */
    val alternates: List<LiveChannel> = emptyList(),
    /** True for Sports-only plugins (e.g. Cricify) or global Sports M3Us without a country, so they stay out of India/Countries. */
    val sportsOnlySource: Boolean = false,
) {
    val key get() = "$category|$source|$url"
}

/** Reference-equality wrapper so Compose never runs O(N) deep List<LiveChannel>.equals() on the Main Thread. */
@Immutable
private class ChannelListRef(val items: List<LiveChannel>) {
    companion object {
        val EMPTY = ChannelListRef(emptyList())
    }
}

/** The language a plugin declares for itself, spelled out. */
internal fun ProviderRef.languageName(): String? = language?.takeIf { it.isNotBlank() }
    ?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { it } }

private fun cloudChannel(
    category: String,
    title: ProviderTitle,
    sports: Boolean,
    defaultCountry: String = "",
    sportsOnlySource: Boolean = false,
) = LiveChannel(
    title.name.ifBlank { "Live channel" }, title.poster.orEmpty(), category, title.provider.languageName() ?: "Other",
    title.provider.key, title.url, title.posterHeaders, title, sports, defaultCountry, category,
    sportsOnlySource = sportsOnlySource,
)

private const val SPORTS = "Sports"
// Always offered: most of their channels only turn up when the plugins are searched.
internal val MAIN_LANGUAGES = listOf("Telugu", "Tamil", "Malayalam", "Kannada", "Hindi")

// Lists tag names with a region, as in "IN| " or "ASIA-IN| "; channels are ordered by what follows.
private val REGION_PREFIX = Regex("""^\s*\|?\s*([A-Za-z]{2,5}(?:[- ][A-Za-z]{2,3})?)\s*[|:]\s*""")
private val BRACKET_TAG = Regex("""\s*[\(\[][^\)\]]*[\)\]]\s*""")
private val QUALITY_WORD = Regex("""(?i)\b(?:4k|uhd|fhd|hd|sd|hevc|h265|2160p|1080p|720p|576p|480p|396p|360p|240p)\b""")
private val NON_ALNUM = Regex("""[^a-z0-9]+""")
private val MULTI_SPACE = Regex("""\s{2,}""")
private val M3U_ATTR = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

internal fun channelMergeKey(rawName: String): String {
    val stripped = rawName
        .replaceFirst(REGION_PREFIX, "")
        .replace(BRACKET_TAG, " ")
        .replace(QUALITY_WORD, " ")
        .lowercase()
        .replace(NON_ALNUM, "")
    return stripped.ifBlank { rawName.trim().lowercase() }
}

private fun cleanChannelDisplayName(rawName: String): String {
    val cleaned = rawName
        .replaceFirst(REGION_PREFIX, "")
        .replace(BRACKET_TAG, " ")
        .replace(MULTI_SPACE, " ")
        .trim()
    return cleaned.ifBlank { rawName.trim() }
}

/** Zero-allocation case-insensitive whole-word check (replaces per-call Regex compilation that caused ANRs). */
private fun containsWord(haystack: String, word: String): Boolean {
    if (haystack.isEmpty() || word.isEmpty() || word.length > haystack.length) return false
    var from = 0
    while (from <= haystack.length - word.length) {
        val idx = haystack.indexOf(word, from, ignoreCase = true)
        if (idx < 0) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val end = idx + word.length
        val afterOk = end == haystack.length || !haystack[end].isLetterOrDigit()
        if (beforeOk && afterOk) return true
        from = idx + 1
    }
    return false
}

private fun channelQualityScore(ch: LiveChannel): Int {
    val n = ch.name
    val res = when {
        n.contains("2160", true) || n.contains("4k", true) || n.contains("uhd", true) -> 400
        n.contains("1080", true) || n.contains("fhd", true) -> 300
        n.contains("720", true) || containsWord(n, "hd") -> 200
        n.contains("480", true) || n.contains("396", true) || n.contains("360", true) || containsWord(n, "sd") -> 60
        else -> 120
    }
    val logoBonus = if (ch.logo.isNotBlank()) 20 else 0
    val directBonus = if (ch.title == null) 15 else 0
    return res + logoBonus + directBonus
}

/** Merges duplicate live channels across playlists/languages/plugins into one card with switchable alternate sources. */
internal fun mergeDuplicateChannels(channels: List<LiveChannel>): List<LiveChannel> {
    if (channels.size <= 1) return channels
    val groups = LinkedHashMap<String, MutableList<LiveChannel>>(channels.size)
    for (ch in channels) {
        groups.getOrPut(channelMergeKey(ch.name)) { ArrayList(2) }.add(ch)
    }
    return groups.values.map { list ->
        val unique = if (list.size == 1) list else list.distinctBy { "${it.source}|${it.url}" }
        if (unique.size == 1) {
            unique.first()
        } else {
            val ranked = unique.sortedByDescending(::channelQualityScore)
            val best = ranked.first()
            val bestLogo = ranked.firstNotNullOfOrNull { it.logo.takeIf(String::isNotBlank) }.orEmpty()
            best.copy(
                name = cleanChannelDisplayName(best.name),
                logo = bestLogo,
                sports = ranked.any { it.sports },
                alternates = ranked.drop(1).take(12),
            )
        }
    }
}

private fun List<LiveChannel>.sortedByDisplayName(): List<LiveChannel> =
    map { it to it.name.replaceFirst(REGION_PREFIX, "").lowercase() }
        .sortedBy { it.second }
        .map { it.first }

private fun LiveChannel.inCategory(selected: String): Boolean =
    if (selected == SPORTS) sports || category.contains("sport", true) || group.contains("sport", true) ||
        name.contains("sport", true) || name.contains("sony ten", true) ||
        containsWord(name, "cricket") || containsWord(name, "espn") || containsWord(name, "willow")
    else language.equals(selected, true) || name.contains(selected, true) || category.contains(selected, true)

internal fun LiveChannel.matchesCountry(target: VinodhamAccess.Country): Boolean {
    val tokens = target.keywords
    // 1. Leading region prefix in channel name, e.g. "IN| Star Plus", "RU| 3ABN", "AU: ABC News", "ASIA-IN| ...".
    // When a channel has an explicit region prefix, trust it and reject non-matching foreign prefixes immediately.
    val prefix = REGION_PREFIX.find(name)?.groupValues?.getOrNull(1)
    if (prefix != null) {
        val parts = prefix.split('-', ' ')
        for (part in parts) {
            if (part.isBlank()) continue
            if (part.equals(target.name, true)) return true
            for (t in tokens) if (part.equals(t, true)) return true
        }
        return false
    }
    // 2. Explicit country tag from Supabase playlist/repo or M3U tvg-country.
    if (country.isNotBlank()) {
        if (country.equals(target.name, true) || containsWord(country, target.name)) return true
        for (t in tokens) {
            if (country.equals(t, true) || containsWord(country, t)) return true
        }
        return false
    }
    // 3. M3U group-title, CloudStream section/category, language, or channel name.
    if (matchesToken(target.name)) return true
    for (t in tokens) if (matchesToken(t)) return true
    return false
}

private fun LiveChannel.matchesToken(token: String): Boolean {
    if (token.isEmpty()) return false
    return if (token.length <= 3) {
        // Exact match only for 2-3 letter codes (e.g. "IN", "US", "UK") so "IN" never matches the English word "in".
        group.equals(token, true) || category.equals(token, true)
    } else {
        containsWord(group, token) || containsWord(category, token) ||
            containsWord(language, token) || containsWord(name, token)
    }
}

internal data class LiveLoad(val channels: List<LiveChannel>, val failedPlaylists: List<String>)

/** Every typed word has to appear in the channel's name, category, language, or country. */
internal fun List<LiveChannel>.matching(query: String): List<LiveChannel> {
    val words = query.split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return this
    return filter { channel ->
        words.all { word ->
            channel.name.contains(word, true) || channel.category.contains(word, true) ||
                channel.language.contains(word, true) || channel.country.contains(word, true) ||
                channel.group.contains(word, true)
        }
    }
}

internal object LiveTv {
    private const val MAX_PLAYLIST_BYTES = 24 * 1024 * 1024
        private const val CACHE_MS = 10 * 60 * 1000L

    /** Parses an M3U playlist. Admin tags set category/language/country; tvg-country & group-title assist country sorting. */
    fun parse(text: String, playlist: VinodhamAccess.Playlist): List<LiveChannel> {
        val channels = ArrayList<LiveChannel>()
        var name: String? = null
        var logo = ""
        var tvgCountry = ""
        var groupTitle = ""
        val headers = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = M3U_ATTR.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    logo = attrs["tvg-logo"].orEmpty()
                    tvgCountry = attrs["tvg-country"].orEmpty()
                    groupTitle = attrs["group-title"].orEmpty()
                    name = line.substringAfterLast(',', "").trim().ifBlank { attrs["tvg-name"].orEmpty() }
                    headers.clear()
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val option = line.substringAfter(':')
                    val value = option.substringAfter('=', "")
                    when (option.substringBefore('=').lowercase()) {
                        "http-user-agent" -> headers["User-Agent"] = value
                        "http-referrer", "http-referer" -> headers["Referer"] = value
                    }
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                name != null -> {
                    if (line.startsWith("http://", true) || line.startsWith("https://", true) ||
                        line.startsWith("rtmp", true) || line.startsWith("rtsp", true)) {
                        val isSportsPlaylist = playlist.category.equals(SPORTS, ignoreCase = true)
                        channels += LiveChannel(
                            name, logo, playlist.category, playlist.language, playlist.name, line, headers.toMap(),
                            sports = isSportsPlaylist,
                            country = playlist.country.ifBlank { tvgCountry },
                            group = groupTitle,
                            sportsOnlySource = isSportsPlaylist && playlist.country.isBlank(),
                        )
                    }
                    name = null
                    logo = ""
                    tvgCountry = ""
                    groupTitle = ""
                    headers.clear()
                }
            }
        }
        return channels
    }

    private suspend fun download(address: String): String = withContext(Dispatchers.IO) {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("User-Agent", "Vinodham")
        }
        try {
            if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { readUpTo(it, MAX_PLAYLIST_BYTES + 1) }
            if (bytes.size > MAX_PLAYLIST_BYTES) error("Playlist too large")
            String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    // InputStream.readNBytes needs Android 13; this app runs on Android 8 and later.
    private fun readUpTo(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (output.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private var cached: Triple<List<VinodhamAccess.Playlist>, Long, LiveLoad>? = null

    fun cachedLoad(playlists: List<VinodhamAccess.Playlist>): LiveLoad? =
        cached?.takeIf { it.first == playlists && System.currentTimeMillis() - it.second < CACHE_MS }?.third

    /** Loads every playlist the signed-in PIN may use and merges them into one list. A failed playlist doesn't stop the others. */
    suspend fun load(playlists: List<VinodhamAccess.Playlist>): LiveLoad = cachedLoad(playlists) ?: coroutineScope {
        val results = playlists.map { playlist ->
            async(Dispatchers.Default) { playlist to runCatching { parse(download(playlist.url), playlist) } }
        }.awaitAll()
        val load = withContext(Dispatchers.Default) {
            LiveLoad(
                // Also the grid's item key, which must be unique.
                results.flatMap { it.second.getOrDefault(emptyList()) }.distinctBy { it.key },
                results.filter { it.second.isFailure }
                    .map { "${it.first.name} (${it.second.exceptionOrNull()?.message ?: "error"})" },
            )
        }
        if (load.failedPlaylists.isEmpty()) cached = Triple(playlists, System.currentTimeMillis(), load)
        load
    }

    private val logos = object : LruCache<String, ImageBitmap>(100) {}
    private val failedLogos = object : LruCache<String, Boolean>(500) {}
    private val logoGate = Semaphore(6)

    suspend fun logo(address: String, headers: Map<String, String> = emptyMap()): ImageBitmap? {
        if (address.isBlank()) return null
        logos.get(address)?.let { return it }
        if (failedLogos.get(address) == true) return null
        return logoGate.withPermit {
            logos.get(address)?.let { return@withPermit it }
            if (failedLogos.get(address) == true) return@withPermit null
            withContext(Dispatchers.IO) {
                val decoded = runCatching {
                    val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        headers.forEach { (name, value) -> setRequestProperty(name, value) }
                    }
                    try {
                        if (connection.responseCode !in 200..299) return@runCatching null
                        val bytes = connection.inputStream.use { readUpTo(it, 512 * 1024) }
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                        val options = BitmapFactory.Options().apply { inSampleSize = (bounds.outWidth / 256).coerceAtLeast(1) }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                    } finally {
                        connection.disconnect()
                    }
                }.getOrNull()
                if (decoded != null) logos.put(address, decoded) else failedLogos.put(address, true)
                decoded
            }
        }
    }
}

private const val TAB_FAVORITES = "★ Favorites"
private const val TAB_RECENT = "Recent"

@Composable
internal fun LiveTvScreen(
    store: ProviderRepository,
    catalog: ProviderCatalog,
    focusReturnTick: Int = 0,
    onPlay: (LiveChannel) -> Unit,
) {
    val context = LocalContext.current
    val remote = usesTelevisionLayout()
    LaunchedEffect(Unit) { LiveTvMemory.init(context) }
    val favIds = LiveTvMemory.favoriteIds
    val recentIds = LiveTvMemory.recentIds

    val playlists = VinodhamAccess.catalog.playlists
    val repos = VinodhamAccess.catalog.repos
    val countries = VinodhamAccess.catalog.countries
    val installed by store.installed.collectAsState()
    var load by remember { mutableStateOf(LiveTv.cachedLoad(playlists)) }
    var selectedCountryName by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var lastPlayedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var handledFocusTick by rememberSaveable { mutableIntStateOf(0) }
    val returnFocusRequester = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(playlists) { load = LiveTv.load(playlists) }

    val only = VinodhamAccess.catalog.onlyLanguages
    val onlyCategories = VinodhamAccess.catalog.onlyCategories
    val categories = onlyCategories

    val countryNames = remember(countries) { countries.map { it.name } }
    val topTabs = remember(countryNames) { listOf(TAB_FAVORITES, TAB_RECENT) + countryNames }
    val isLocalTab = selectedCountryName == TAB_FAVORITES || selectedCountryName == TAB_RECENT
    LaunchedEffect(countryNames) {
        if (!isLocalTab) {
            if (countryNames.isEmpty()) {
                selectedCountryName = TAB_FAVORITES
            } else if (selectedCountryName == null || selectedCountryName !in countryNames) {
                selectedCountryName = countryNames.first()
            }
        }
    }
    val isSportsBrowse = selectedCountryName.equals(SPORTS, ignoreCase = true)
    val selectedCountry = remember(countries, selectedCountryName, isLocalTab, isSportsBrowse) {
        if (isLocalTab || isSportsBrowse) null
        else selectedCountryName?.let { name -> countries.firstOrNull { it.name.equals(name, true) } }
    }
    val showLanguageBar = !isLocalTab && !isSportsBrowse && categories.isNotEmpty() &&
        (countries.isEmpty() || selectedCountry?.hasLanguages == true)
    LaunchedEffect(showLanguageBar) {
        if (!showLanguageBar) category = null
    }

    val pluginCountry = remember(installed, repos) {
        installed.associate { plugin ->
            val internal = plugin.metadata.internalName
            val c = repos.firstOrNull { it.country.isNotBlank() && internal in it.plugins }?.country.orEmpty()
            plugin.file to c
        }
    }

    val cloud = rememberContentRows(store, catalog, ContentArea.Live)
    val sports = rememberContentRows(store, catalog, ContentArea.Sports)
    val cloudRef by produceState(ChannelListRef.EMPTY, cloud.rows, sports.rows, pluginCountry) {
        value = withContext(Dispatchers.Default) {
            val liveProviderKeys = cloud.providers.map { it.key }.toHashSet()
            // Sports first, so a channel in both keeps its sports mark; Sports-only plugins stay out of India/Countries.
            val built = (sports.rows.flatMap { row ->
                row.titles.map {
                    cloudChannel(
                        row.name, it, sports = true,
                        defaultCountry = pluginCountry[it.provider.file].orEmpty(),
                        sportsOnlySource = it.provider.key !in liveProviderKeys,
                    )
                }
            } + cloud.rows.flatMap { row ->
                row.titles.map {
                    cloudChannel(row.name, it, sports = false, defaultCountry = pluginCountry[it.provider.file].orEmpty())
                }
            }).distinctBy { "${it.source}|${it.url}" }
            ChannelListRef(built)
        }
    }
    val data = load
    val dataRef = remember(data) { ChannelListRef(data?.channels.orEmpty()) }
    val hasAnyChannels = dataRef.items.isNotEmpty() || cloudRef.items.isNotEmpty()
    if (data == null && !hasAnyChannels) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val failed = data?.failedPlaylists.orEmpty()
    LaunchedEffect(categories) {
        if (category != null && category !in categories) category = null
    }
    // A plugin's home page only carries some of its channels, so a search, country, or language asks the plugins as well.
    val allProviders = remember(cloud.providers, sports.providers) { (cloud.providers + sports.providers).distinctBy { it.key } }
    val liveProviders = cloud.providers
    var searching by remember { mutableStateOf(false) }
    val foundRef by produceState(ChannelListRef.EMPTY, search, category, selectedCountry, showLanguageBar, isLocalTab, isSportsBrowse, allProviders, liveProviders, only, categories) {
        value = ChannelListRef.EMPTY
        val typed = search.trim().takeIf { it.length >= 2 }
        val terms = when {
            typed != null -> listOf(typed)
            isLocalTab || isSportsBrowse -> emptyList()
            selectedCountry != null && !selectedCountry.hasLanguages -> listOf(selectedCountry.name)
            category == SPORTS -> emptyList()
            showLanguageBar -> category?.let(::listOf) ?: only.ifEmpty { categories.filter { it != SPORTS } }
            else -> emptyList()
        }
        val activeProviders = when {
            typed != null && isSportsBrowse -> sports.providers
            typed != null -> allProviders
            else -> liveProviders
        }
        searching = terms.isNotEmpty() && activeProviders.isNotEmpty()
        if (!searching) return@produceState
        delay(600)
        val liveKeys = liveProviders.map { it.key }.toHashSet()
        val collected = ArrayList<LiveChannel>()
        for (term in terms) {
            val batch = ArrayList<LiveChannel>()
            catalog.searchAll(activeProviders, term) { _, section ->
                val mapped = section.titles.filter { cloud.belongs(it) || sports.belongs(it) }.map {
                    val defaultCountry = pluginCountry[it.provider.file].orEmpty()
                    val isSportsPlugin = sports.belongs(it)
                    val channel = cloudChannel(
                        if (typed == null) term else "Search results", it,
                        sports = isSportsPlugin,
                        defaultCountry = defaultCountry,
                        sportsOnlySource = isSportsPlugin && it.provider.key !in liveKeys,
                    )
                    when {
                        typed != null -> channel
                        selectedCountry != null && !selectedCountry.hasLanguages -> channel.copy(country = channel.country.ifBlank { selectedCountry.name })
                        else -> channel.copy(language = term)
                    }
                }
                if (mapped.isNotEmpty()) synchronized(batch) { batch.addAll(mapped) }
            }
            if (batch.isNotEmpty()) {
                collected.addAll(batch)
                value = ChannelListRef(collected.toList())
            }
        }
        searching = false
    }
    val mergedRef by produceState(ChannelListRef.EMPTY, dataRef, cloudRef, foundRef, isLocalTab, isSportsBrowse) {
        value = withContext(Dispatchers.Default) {
            val all = ArrayList<LiveChannel>(dataRef.items.size + cloudRef.items.size + foundRef.items.size)
            all.addAll(dataRef.items)
            all.addAll(cloudRef.items)
            all.addAll(foundRef.items)
            val scoped = when {
                isSportsBrowse -> all.filter { it.sports }
                !isLocalTab -> all.filter { !it.sportsOnlySource }
                else -> all
            }
            ChannelListRef(mergeDuplicateChannels(scoped.distinctBy { "${it.source}|${it.url}" }))
        }
    }
    val favKey: Any = if (selectedCountryName == TAB_FAVORITES) favIds else Unit
    val recentKey: Any = if (selectedCountryName == TAB_RECENT) recentIds else Unit
    val visibleRef by produceState(
        ChannelListRef.EMPTY,
        mergedRef, selectedCountryName, isSportsBrowse, selectedCountry, showLanguageBar, category, search, only, onlyCategories, favKey, recentKey,
    ) {
        value = withContext(Dispatchers.Default) {
            val base = mergedRef.items.matching(search)
            val filtered = when {
                selectedCountryName == TAB_FAVORITES -> base.filter { ch ->
                    LiveTvMemory.channelId(ch) in favIds || ch.alternates.any { LiveTvMemory.channelId(it) in favIds }
                }.sortedByDisplayName()
                selectedCountryName == TAB_RECENT -> {
                    val byId = HashMap<String, LiveChannel>(base.size * 2)
                    for (ch in base) {
                        byId[LiveTvMemory.channelId(ch)] = ch
                        for (alt in ch.alternates) byId[LiveTvMemory.channelId(alt)] = ch
                    }
                    recentIds.mapNotNull { byId[it] }.distinctBy { it.key }
                }
                isSportsBrowse -> base.sortedByDisplayName()
                else -> base
                    .filter { channel ->
                        if (selectedCountry != null) channel.matchesCountry(selectedCountry) || channel.alternates.any { it.matchesCountry(selectedCountry) }
                        else true
                    }
                    .filter { channel ->
                        if (!showLanguageBar) true
                        else category?.let { c -> channel.inCategory(c) || channel.alternates.any { it.inCategory(c) } } ?: true
                    }
                    .filter { channel ->
                        if (!showLanguageBar) true
                        else onlyCategories.isEmpty() || onlyCategories.any { c -> channel.inCategory(c) || channel.alternates.any { it.inCategory(c) } }
                    }
                    // Sports channels stay irrespective of language; non-India countries ignore Indian language filter.
                    .filter { channel ->
                        if (!showLanguageBar) true
                        else only.isEmpty() ||
                            channel.inCategory(SPORTS) || channel.alternates.any { it.inCategory(SPORTS) } ||
                            only.any { l -> channel.inCategory(l) || channel.alternates.any { it.inCategory(l) } }
                    }
                    .sortedByDisplayName()
            }
            ChannelListRef(filtered)
        }
    }
    val visible = visibleRef.items
    LaunchedEffect(visibleRef) {
        if (visibleRef.items.isNotEmpty()) LiveTvMemory.loadedChannels = visibleRef.items
    }
    val grid = rememberLazyGridState()
    // The grid follows its first item when the list changes; at the top it must stay at the top instead.
    remember(visibleRef) {
        Snapshot.withoutReadObservation {
            if (grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) grid.requestScrollToItem(0)
        }
    }

    val returnChannelKey = LiveTvMemory.currentChannel?.key ?: lastPlayedKey
    LaunchedEffect(focusReturnTick, visibleRef) {
        if (!remote || focusReturnTick <= handledFocusTick) return@LaunchedEffect
        val key = returnChannelKey ?: return@LaunchedEffect
        val idx = visible.indexOfFirst { it.key == key }
        if (idx < 0) return@LaunchedEffect
        handledFocusTick = focusReturnTick
        runCatching { grid.scrollToItem(idx) }
        withFrameNanos { }
        withFrameNanos { }
        runCatching { returnFocusRequester.requestFocus() }
    }

    val browseTotalCount = remember(
        mergedRef, selectedCountryName, selectedCountry, isSportsBrowse,
        showLanguageBar, onlyCategories, only, favKey, recentKey,
    ) {
        val base = mergedRef.items
        when {
            selectedCountryName == TAB_FAVORITES -> base.count { ch ->
                LiveTvMemory.channelId(ch) in favIds || ch.alternates.any { LiveTvMemory.channelId(it) in favIds }
            }
            selectedCountryName == TAB_RECENT -> {
                val byId = HashMap<String, LiveChannel>(base.size * 2)
                for (ch in base) {
                    byId[LiveTvMemory.channelId(ch)] = ch
                    for (alt in ch.alternates) byId[LiveTvMemory.channelId(alt)] = ch
                }
                recentIds.mapNotNull { byId[it] }.distinctBy { it.key }.size
            }
            isSportsBrowse -> base.size
            else -> base
                .filter { channel ->
                    if (selectedCountry != null) channel.matchesCountry(selectedCountry) || channel.alternates.any { it.matchesCountry(selectedCountry) }
                    else true
                }
                .filter { channel ->
                    if (!showLanguageBar) true
                    else onlyCategories.isEmpty() || onlyCategories.any { c -> channel.inCategory(c) || channel.alternates.any { it.inCategory(c) } }
                }
                .filter { channel ->
                    if (!showLanguageBar) true
                    else only.isEmpty() ||
                        channel.inCategory(SPORTS) || channel.alternates.any { it.inCategory(SPORTS) } ||
                        only.any { l -> channel.inCategory(l) || channel.alternates.any { it.inCategory(l) } }
                }
                .size
        }
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val showSearchBar = searchOpen || search.isNotEmpty()
    if (showSearchBar) {
        BackHandler {
            search = ""
            searchOpen = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (remote) 24.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (remote) 6.dp else 8.dp),
    ) {
        Spacer(Modifier.height(if (remote) 2.dp else 4.dp))
        FilterRow(
            label = "Browse",
            options = topTabs,
            selected = selectedCountryName,
            showAll = false,
            leading = {
                InlineSearchPill(active = showSearchBar) {
                    if (showSearchBar) {
                        search = ""
                        searchOpen = false
                    } else {
                        searchOpen = true
                    }
                }
            },
            labelFor = { tab ->
                if (tab == selectedCountryName) "$tab · $browseTotalCount" else tab
            },
        ) {
            if (it != null) selectedCountryName = it
        }
        if (showSearchBar) {
            Box(Modifier.fillMaxWidth().widthIn(max = if (remote) 420.dp else 600.dp)) {
                CatalogSearchBox(
                    query = search, label = "Search channels", requester = searchFocus, autoFocus = searchOpen,
                    change = { search = it }, submit = { search = it.trim(); focus.clearFocus() }, options = null,
                    filtered = false, recents = emptyList(), suggestions = emptyList(), clearHistory = {},
                )
            }
        }
        if (showLanguageBar) {
            FilterRow(
                label = "Category",
                options = categories,
                selected = category,
                allLabel = if (category == null) "All · ${visible.size}" else "All",
                labelFor = { cat ->
                    if (cat == category) "$cat · ${visible.size}" else cat
                },
            ) { category = it }
        }
        if (failed.isNotEmpty()) {
            val reasons = failed.map { it.substringAfterLast(" (").removeSuffix(")") }.distinct().joinToString()
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
            ) {
                Text(
                    "${failed.size} channel list(s) could not be loaded ($reasons)",
                    color = Color(0xFFFF8A8A),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = VinodhamColors.SurfaceCard,
                    border = BorderStroke(1.dp, VinodhamColors.Border),
                    modifier = Modifier.widthIn(max = 420.dp).padding(16.dp),
                ) {
                    Column(
                        Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (searching || cloud.loading || sports.loading) {
                            CircularProgressIndicator(
                                Modifier.size(28.dp),
                                color = VinodhamColors.Amber,
                                strokeWidth = 2.5.dp,
                            )
                        } else {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(VinodhamColors.Crimson.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_launcher_live),
                                    contentDescription = null,
                                    tint = VinodhamColors.AmberSoft,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        Text(
                            when {
                                searching -> "Searching channels…"
                                cloud.loading || sports.loading -> "Loading channels…"
                                selectedCountryName == TAB_FAVORITES -> "Tap ★ on any channel to save it to Favorites."
                                selectedCountryName == TAB_RECENT -> "Channels you watch will appear here."
                                !hasAnyChannels && failed.isNotEmpty() -> "Could not load the channels. Check your connection and try again."
                                !hasAnyChannels -> "No live channels are available for your PIN yet."
                                search.isNotBlank() -> "No channels match \"${search.trim()}\"."
                                isSportsBrowse || category == SPORTS -> "No sports channels yet."
                                else -> "No channels match this filter."
                            },
                            color = VinodhamColors.TextMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                GridCells.Adaptive(if (remote) 216.dp else 164.dp),
                Modifier.fillMaxSize(),
                state = grid,
                contentPadding = PaddingValues(top = if (remote) 2.dp else 6.dp, bottom = if (remote) 20.dp else 96.dp),
                horizontalArrangement = Arrangement.spacedBy(if (remote) 10.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (remote) 8.dp else 12.dp),
            ) {
                items(visible, key = { it.key }) { channel ->
                    ChannelCard(
                        channel = channel,
                        modifier = if (remote && channel.key == returnChannelKey) Modifier.focusRequester(returnFocusRequester) else Modifier,
                        favorite = LiveTvMemory.channelId(channel) in favIds,
                        onToggleFavorite = { LiveTvMemory.toggleFavorite(context, channel) },
                        onClick = {
                            lastPlayedKey = channel.key
                            onPlay(channel)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun FilterRow(
    label: String,
    options: List<String>,
    selected: String?,
    showAll: Boolean = true,
    allLabel: String = "All",
    leading: (@Composable () -> Unit)? = null,
    labelFor: (String) -> String = { it },
    onSelect: (String?) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            Text(
                label,
                color = VinodhamColors.TextMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        if (leading != null) {
            item(key = "leading-action") { leading() }
        }
        if (showAll) {
            item {
                VinodhamFilterPill(allLabel, selected == null) { onSelect(null) }
            }
        }
        items(options) { option ->
            VinodhamFilterPill(labelFor(option), selected == option) { onSelect(option) }
        }
    }
}

@Composable
internal fun InlineSearchPill(active: Boolean, onClick: () -> Unit) {
    val remote = usesTelevisionLayout()
    val shape = RoundedCornerShape(50)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (active) VinodhamColors.Crimson else VinodhamColors.GlassBar,
        contentColor = if (active) Color.White else VinodhamColors.TextPrimary,
        border = BorderStroke(
            1.dp,
            if (active) VinodhamColors.CrimsonBright else VinodhamColors.Border,
        ),
        modifier = Modifier.tvFocusHighlight(shape),
    ) {
        Row(
            Modifier.padding(
                horizontal = if (remote) 10.dp else 12.dp,
                vertical = if (remote) 4.dp else 7.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_nav_search),
                contentDescription = "Search",
                tint = if (active) Color.White else VinodhamColors.TextPrimary,
                modifier = Modifier.size(if (remote) 14.dp else 16.dp),
            )
            Text(
                "Search",
                style = if (remote) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun VinodhamFilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val remote = usesTelevisionLayout()
    val shape = RoundedCornerShape(50)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) VinodhamColors.Crimson else VinodhamColors.GlassBar,
        contentColor = if (selected) Color.White else VinodhamColors.TextPrimary,
        border = BorderStroke(
            1.dp,
            if (selected) VinodhamColors.CrimsonBright else VinodhamColors.Border,
        ),
        modifier = Modifier.tvFocusHighlight(shape),
    ) {
        Text(
            text,
            style = if (remote) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(
                horizontal = if (remote) 11.dp else 14.dp,
                vertical = if (remote) 4.dp else 7.dp,
            ),
        )
    }
}

@Composable
internal fun ChannelCard(
    channel: LiveChannel,
    modifier: Modifier = Modifier,
    favorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val remote = usesTelevisionLayout()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val logo by produceState<ImageBitmap?>(null, channel.logo) { value = LiveTv.logo(channel.logo, channel.headers) }
    val monogram = remember(channel.name) {
        channel.name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifBlank { "TV" }
    }

    Surface(
        onClick = onClick,
        shape = shape,
        color = if (focused) VinodhamColors.SurfaceElevated else VinodhamColors.SurfaceCard,
        border = BorderStroke(
            width = if (focused) 2.dp else 1.dp,
            color = if (focused) Color.White.copy(alpha = 0.92f) else VinodhamColors.Border,
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(if (remote) 74.dp else 78.dp)
            .onFocusChanged { focused = it.isFocused },
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = if (remote) 10.dp else 12.dp, vertical = if (remote) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(if (remote) 42.dp else 50.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(VinodhamColors.SurfaceElevated)
                    .border(1.dp, VinodhamColors.Border, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = logo
                if (bitmap != null) {
                    Image(
                        bitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().padding(6.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        monogram,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = VinodhamColors.TextPrimary,
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    channel.name,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = VinodhamColors.TextPrimary,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(6.dp).background(VinodhamColors.LiveDot, CircleShape))
                    val baseLabel = if (channel.sports) "Sports · ${channel.category}" else channel.category
                    val label = if (channel.alternates.isNotEmpty()) "$baseLabel · ${1 + channel.alternates.size} sources" else baseLabel
                    Text(
                        label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = VinodhamColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (onToggleFavorite != null) {
                val starShape = CircleShape
                Surface(
                    onClick = onToggleFavorite,
                    shape = starShape,
                    color = Color.Transparent,
                    modifier = Modifier.size(32.dp).tvFocusHighlight(starShape),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            if (favorite) "★" else "☆",
                            color = if (favorite) Color(0xFFF5C451) else VinodhamColors.TextMuted,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }
}
