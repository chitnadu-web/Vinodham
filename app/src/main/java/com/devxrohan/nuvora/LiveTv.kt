package com.devxrohan.nuvora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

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
    /** From a plugin the admin ticked for Sports. */
    val sports: Boolean = false,
    /** Explicit country from Supabase playlist/repo tag or M3U tvg-country. */
    val country: String = "",
    /** Raw M3U group-title or CloudStream section name, used for country detection. */
    val group: String = "",
) {
    val key get() = "$category|$source|$url"
}

/** The language a plugin declares for itself, spelled out. */
internal fun ProviderRef.languageName(): String? = language?.takeIf { it.isNotBlank() }
    ?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { it } }

private fun cloudChannel(category: String, title: ProviderTitle, sports: Boolean, defaultCountry: String = "") = LiveChannel(
    title.name.ifBlank { "Live channel" }, title.poster.orEmpty(), category, title.provider.languageName() ?: "Other",
    title.provider.key, title.url, title.posterHeaders, title, sports, defaultCountry, category)

private const val SPORTS = "Sports"
// Always offered: most of their channels only turn up when the plugins are searched.
internal val MAIN_LANGUAGES = listOf("Telugu", "Tamil", "Malayalam", "Kannada", "Hindi")
private val LIVE_CATEGORY_DEFAULTS = listOf("Telugu", "Hindi", "English", "Sports", "Tamil", "Malayalam", "Kannada")

// Lists tag names with a region, as in "IN| " or "ASIA-IN| "; channels are ordered by what follows.
private val REGION_PREFIX = Regex("""^\s*\|?\s*([A-Za-z]{2,5}(?:[- ][A-Za-z]{2,3})?)\s*[|:]\s*""")

private val BY_NAME = compareBy<LiveChannel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.replaceFirst(REGION_PREFIX, "") }

private fun LiveChannel.inCategory(selected: String): Boolean =
    if (selected == SPORTS) sports || category.contains("sport", true)
    else language.equals(selected, true) || name.contains(selected, true) || category.contains(selected, true)

private fun containsWord(haystack: String, word: String): Boolean {
    if (haystack.isBlank() || word.isBlank()) return false
    return Regex("""(?i)(?<![A-Za-z0-9])${Regex.escape(word)}(?![A-Za-z0-9])""").containsMatchIn(haystack)
}

internal fun LiveChannel.matchesCountry(target: VinodhamAccess.Country): Boolean {
    val tokens = (listOf(target.name) + target.keywords).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (tokens.isEmpty()) return false
    // 1. Explicit country tag from Supabase playlist/repo or M3U tvg-country.
    if (country.isNotBlank()) {
        if (country.equals(target.name, true) || tokens.any { country.equals(it, true) || containsWord(country, it) }) return true
        return false
    }
    // 2. Leading region prefix in channel name, e.g. "IN| Star Plus", "AU: ABC News", "ASIA-IN| ...".
    val prefixParts = REGION_PREFIX.find(name)?.groupValues?.getOrNull(1)
        ?.split('-', ' ')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    if (prefixParts.isNotEmpty() && prefixParts.any { part -> tokens.any { part.equals(it, true) } }) return true
    // 3. M3U group-title, CloudStream section/category, language, or channel name.
    for (token in tokens) {
        if (token.length <= 3) {
            if (group.equals(token, true) || category.equals(token, true) || containsWord(group, token)) return true
        } else {
            if (containsWord(group, token) || containsWord(category, token) ||
                containsWord(language, token) || containsWord(name, token)) return true
        }
    }
    return false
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
        val attribute = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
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
                        channels += LiveChannel(
                            name, logo, playlist.category, playlist.language, playlist.name, line, headers.toMap(),
                            country = playlist.country.ifBlank { tvgCountry },
                            group = groupTitle,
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

    private val logos = object : LruCache<String, Bitmap>(80) {}

    suspend fun logo(address: String, headers: Map<String, String> = emptyMap()): Bitmap? {
        if (address.isBlank()) return null
        logos.get(address)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    headers.forEach { (name, value) -> setRequestProperty(name, value) }
                }
                try {
                    val bytes = connection.inputStream.use { readUpTo(it, 2 * 1024 * 1024) }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val options = BitmapFactory.Options().apply { inSampleSize = (bounds.outWidth / 256).coerceAtLeast(1) }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { logos.put(address, it) }
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }
    }
}

@Composable
internal fun LiveTvScreen(store: ProviderRepository, catalog: ProviderCatalog, onPlay: (LiveChannel) -> Unit) {
    val playlists = VinodhamAccess.catalog.playlists
    val repos = VinodhamAccess.catalog.repos
    val countries = VinodhamAccess.catalog.countries
    val installed by store.installed.collectAsState()
    var load by remember { mutableStateOf(LiveTv.cachedLoad(playlists)) }
    var countryPicked by rememberSaveable { mutableStateOf(false) }
    var selectedCountryName by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(playlists) { load = LiveTv.load(playlists) }

    val countryNames = remember(countries) { countries.map { it.name } }
    LaunchedEffect(countryNames) {
        if (countryNames.isEmpty()) {
            selectedCountryName = null
        } else if (!countryPicked && selectedCountryName == null) {
            selectedCountryName = countryNames.first()
        } else if (selectedCountryName != null && selectedCountryName !in countryNames) {
            selectedCountryName = countryNames.first()
        }
    }
    val selectedCountry = remember(countries, selectedCountryName) {
        selectedCountryName?.let { name -> countries.firstOrNull { it.name.equals(name, true) } }
    }
    val showLanguageBar = countries.isEmpty() || selectedCountry?.hasLanguages == true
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
    val cloudChannels = remember(cloud.rows, sports.rows, pluginCountry) {
        // Sports first, so a channel in both keeps its sports mark.
        (sports.rows.flatMap { row -> row.titles.map { cloudChannel(row.name, it, true, pluginCountry[it.provider.file].orEmpty()) } } +
            cloud.rows.flatMap { row -> row.titles.map { cloudChannel(row.name, it, false, pluginCountry[it.provider.file].orEmpty()) } })
            .distinctBy { "${it.source}|${it.url}" }
    }
    val data = load
    val channels = remember(data, cloudChannels) { data?.channels.orEmpty() + cloudChannels }
    if (data == null && channels.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val failed = data?.failedPlaylists.orEmpty()
    val only = VinodhamAccess.catalog.onlyLanguages
    val onlyCategories = VinodhamAccess.catalog.onlyCategories
    val categories = remember(onlyCategories) {
        onlyCategories.ifEmpty { LIVE_CATEGORY_DEFAULTS }
    }
    LaunchedEffect(categories) {
        if (category != null && category !in categories) category = null
    }
    // A plugin's home page only carries some of its channels, so a search, country, or language asks the plugins as well.
    val providers = remember(cloud.providers, sports.providers) { (cloud.providers + sports.providers).distinctBy { it.key } }
    var searching by remember { mutableStateOf(false) }
    val found by produceState(emptyList<LiveChannel>(), search, category, selectedCountry, showLanguageBar, providers, only, categories) {
        value = emptyList()
        val typed = search.trim().takeIf { it.length >= 2 }
        val terms = when {
            typed != null -> listOf(typed)
            selectedCountry != null && !selectedCountry.hasLanguages -> listOf(selectedCountry.name)
            category == SPORTS -> emptyList()
            showLanguageBar -> category?.let(::listOf) ?: only.ifEmpty { categories.filter { it != SPORTS } }
            else -> emptyList()
        }
        searching = terms.isNotEmpty() && providers.isNotEmpty()
        if (!searching) return@produceState
        delay(600)
        for (term in terms) catalog.searchAll(providers, term) { _, section ->
            value = value + section.titles.filter { cloud.belongs(it) || sports.belongs(it) }.map {
                val defaultCountry = pluginCountry[it.provider.file].orEmpty()
                val channel = cloudChannel(if (typed == null) term else "Search results", it, sports.belongs(it), defaultCountry)
                when {
                    typed != null -> channel
                    selectedCountry != null && !selectedCountry.hasLanguages -> channel.copy(country = channel.country.ifBlank { selectedCountry.name })
                    else -> channel.copy(language = term)
                }
            }
        }
        searching = false
    }
    val visible = remember(channels, found, selectedCountry, showLanguageBar, category, search, only, onlyCategories, countries) {
        (channels.matching(search) + found)
            .filter { channel ->
                when {
                    selectedCountry != null -> channel.matchesCountry(selectedCountry)
                    countries.isNotEmpty() -> true
                    else -> true
                }
            }
            .filter { channel ->
                if (!showLanguageBar) true
                else category?.let { channel.inCategory(it) } ?: true
            }
            .filter { channel ->
                if (!showLanguageBar) true
                else onlyCategories.isEmpty() || onlyCategories.any { channel.inCategory(it) }
            }
            // Sports channels the admin ticked stay, whatever their language; non-India countries ignore Indian language filter.
            .filter { channel ->
                if (!showLanguageBar) true
                else only.isEmpty() || channel.inCategory(SPORTS) || only.any { channel.inCategory(it) }
            }
            .distinctBy { "${it.source}|${it.url}" }
            .sortedWith(BY_NAME)
    }
    val grid = rememberLazyGridState()
    // The grid follows its first item when the list changes; at the top it must stay at the top instead.
    remember(visible) {
        Snapshot.withoutReadObservation {
            if (grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) grid.requestScrollToItem(0)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(VinodhamColors.Background)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Live TV",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = VinodhamColors.TextPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = VinodhamColors.Crimson.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, VinodhamColors.Crimson.copy(alpha = 0.55f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(Modifier.size(6.dp).background(VinodhamColors.CrimsonBright, CircleShape))
                            Text(
                                "${visible.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                CatalogSearchBox(
                    query = search, label = "Search channels", requester = searchFocus, autoFocus = false,
                    change = { search = it }, submit = { search = it.trim(); focus.clearFocus() }, options = null,
                    filtered = false, recents = emptyList(), suggestions = emptyList(), clearHistory = {},
                )
            }
        }
        if (countryNames.isNotEmpty()) {
            FilterRow("Country", countryNames, selectedCountryName) {
                countryPicked = true
                selectedCountryName = it
            }
        }
        if (showLanguageBar) {
            FilterRow("Category", categories, category) { category = it }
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
                                channels.isEmpty() && failed.isNotEmpty() -> "Could not load the channels. Check your connection and try again."
                                channels.isEmpty() -> "No live channels are available for your PIN yet."
                                search.isNotBlank() -> "No channels match \"${search.trim()}\"."
                                category == SPORTS -> "No sports channels yet."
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
                GridCells.Adaptive(if (usesTelevisionLayout()) 216.dp else 164.dp),
                Modifier.fillMaxSize(),
                state = grid,
                contentPadding = PaddingValues(top = 6.dp, bottom = if (usesTelevisionLayout()) 24.dp else 96.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(visible, key = { it.key }) { channel ->
                    ChannelCard(channel) { onPlay(channel) }
                }
            }
        }
    }
}

@Composable
internal fun FilterRow(label: String, options: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            Text(
                label.uppercase(),
                color = VinodhamColors.TextMuted,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        item {
            VinodhamFilterPill("All", selected == null) { onSelect(null) }
        }
        items(options) { option ->
            VinodhamFilterPill(option, selected == option) { onSelect(option) }
        }
    }
}

@Composable
private fun VinodhamFilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) VinodhamColors.Crimson else VinodhamColors.SurfaceElevated,
        contentColor = if (selected) Color.White else VinodhamColors.TextPrimary,
        border = BorderStroke(
            1.dp,
            if (selected) VinodhamColors.CrimsonBright else VinodhamColors.Border,
        ),
        modifier = Modifier.tvFocusHighlight(shape),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 8.dp),
        )
    }
}

@Composable
internal fun ChannelCard(channel: LiveChannel, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val remote = usesTelevisionLayout()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (remote && focused) 1.035f else 1f,
        animationSpec = tween(140),
        label = "channelScale",
    )
    val shape = RoundedCornerShape(16.dp)
    val logo by produceState<Bitmap?>(null, channel.logo) { value = LiveTv.logo(channel.logo, channel.headers) }
    val accent = if (channel.sports) VinodhamColors.Amber else VinodhamColors.CrimsonBright
    val monogram = remember(channel.name) {
        channel.name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifBlank { "TV" }
    }

    Surface(
        onClick = onClick,
        shape = shape,
        color = if (focused) VinodhamColors.SurfaceElevated else VinodhamColors.SurfaceCard,
        border = BorderStroke(
            width = if (remote && focused) 2.dp else 1.dp,
            color = if (remote && focused) VinodhamColors.AmberSoft else VinodhamColors.Border,
        ),
        shadowElevation = if (focused) 12.dp else 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused },
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF232333), Color(0xFF161622)),
                        ),
                    )
                    .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = logo
                if (bitmap != null) {
                    Image(
                        bitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().padding(6.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        monogram,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = accent,
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    channel.name,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = VinodhamColors.TextPrimary,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(Modifier.size(6.dp).background(accent, CircleShape))
                    Text(
                        if (channel.sports) "Sports · ${channel.category}" else channel.category,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (channel.sports) VinodhamColors.AmberSoft else VinodhamColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}
