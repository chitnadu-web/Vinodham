package com.devxrohan.nuvora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
) {
    val key get() = "$category|$source|$url"
}

/** The language a plugin declares for itself, spelled out. */
internal fun ProviderRef.languageName(): String? = language?.takeIf { it.isNotBlank() }
    ?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { it } }

private fun cloudChannel(category: String, title: ProviderTitle, sports: Boolean) = LiveChannel(
    title.name.ifBlank { "Live channel" }, title.poster.orEmpty(), category, title.provider.languageName() ?: "Other",
    title.provider.key, title.url, title.posterHeaders, title, sports)

private const val SPORTS = "Sports"
// Always offered: most of their channels only turn up when the plugins are searched.
internal val MAIN_LANGUAGES = listOf("Telugu", "Tamil", "Malayalam", "Kannada", "Hindi")

// Lists tag names with a region, as in "IN| " or "ASIA-IN| "; channels are ordered by what follows.
private val REGION_PREFIX = Regex("""^\s*\|?\s*[A-Za-z]{2,5}(?:[- ][A-Za-z]{2,3})?\s*[|:]\s*""")

private val BY_NAME = compareBy<LiveChannel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.replaceFirst(REGION_PREFIX, "") }

private fun LiveChannel.inCategory(selected: String): Boolean =
    if (selected == SPORTS) sports || category.contains("sport", true)
    else language.equals(selected, true) || name.contains(selected, true) || category.contains(selected, true)

internal data class LiveLoad(val channels: List<LiveChannel>, val failedPlaylists: List<String>)

/** Every typed word has to appear in the channel's name, category or language. */
internal fun List<LiveChannel>.matching(query: String): List<LiveChannel> {
    val words = query.split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return this
    return filter { channel ->
        words.all { word ->
            channel.name.contains(word, true) || channel.category.contains(word, true) || channel.language.contains(word, true)
        }
    }
}

internal object LiveTv {
    private const val MAX_PLAYLIST_BYTES = 24 * 1024 * 1024
        private const val CACHE_MS = 10 * 60 * 1000L

    /** Parses an M3U playlist. Category and language come from the admin's tags on the playlist, never from the file. */
    fun parse(text: String, playlist: VinodhamAccess.Playlist): List<LiveChannel> {
        val channels = ArrayList<LiveChannel>()
        var name: String? = null
        var logo = ""
        val headers = LinkedHashMap<String, String>()
        val attribute = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = attribute.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    logo = attrs["tvg-logo"].orEmpty()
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
                        channels += LiveChannel(name, logo, playlist.category, playlist.language, playlist.name, line, headers.toMap())
                    }
                    name = null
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
    var load by remember { mutableStateOf(LiveTv.cachedLoad(playlists)) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(playlists) { load = LiveTv.load(playlists) }

    val cloud = rememberContentRows(store, catalog, ContentArea.Live)
    val sports = rememberContentRows(store, catalog, ContentArea.Sports)
    val cloudChannels = remember(cloud.rows, sports.rows) {
        // Sports first, so a channel in both keeps its sports mark.
        (sports.rows.flatMap { row -> row.titles.map { cloudChannel(row.name, it, true) } } +
            cloud.rows.flatMap { row -> row.titles.map { cloudChannel(row.name, it, false) } })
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
    val categories = remember(channels, only) {
        (listOf(SPORTS) + only.ifEmpty { MAIN_LANGUAGES + channels.map { it.language }.filter { it != "Other" }.sorted() })
            .distinctBy { it.lowercase() }
    }
    // A plugin's home page only carries some of its channels, so a search or a language asks the plugins as well.
    val providers = remember(cloud.providers, sports.providers) { (cloud.providers + sports.providers).distinctBy { it.key } }
    var searching by remember { mutableStateOf(false) }
    val found by produceState(emptyList<LiveChannel>(), search, category, providers, only) {
        value = emptyList()
        val typed = search.trim().takeIf { it.length >= 2 }
        val languages = when {
            typed != null || category == SPORTS -> emptyList()
            else -> category?.let(::listOf) ?: only
        }
        val terms = typed?.let(::listOf) ?: languages
        searching = terms.isNotEmpty() && providers.isNotEmpty()
        if (!searching) return@produceState
        delay(600)
        for (term in terms) catalog.searchAll(providers, term) { _, section ->
            value = value + section.titles.filter { cloud.belongs(it) || sports.belongs(it) }.map {
                val channel = cloudChannel(if (typed == null) term else "Search results", it, sports.belongs(it))
                if (typed == null) channel.copy(language = term) else channel
            }
        }
        searching = false
    }
    val visible = remember(channels, found, category, search, only) {
        (channels.matching(search) + found)
            .filter { channel -> category?.let { channel.inCategory(it) } ?: true }
            // Sports channels the admin ticked stay, whatever their language.
            .filter { channel -> only.isEmpty() || channel.inCategory(SPORTS) || only.any { channel.inCategory(it) } }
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Live TV", style = MaterialTheme.typography.headlineMedium)
            Box(Modifier.weight(1f)) {
                CatalogSearchBox(
                    query = search, label = "Search channels", requester = searchFocus, autoFocus = false,
                    change = { search = it }, submit = { search = it.trim(); focus.clearFocus() }, options = null,
                    filtered = false, recents = emptyList(), suggestions = emptyList(), clearHistory = {},
                )
            }
        }
        FilterRow("Category", categories, category) { category = it }
        if (failed.isNotEmpty()) {
            val reasons = failed.map { it.substringAfterLast(" (").removeSuffix(")") }.distinct().joinToString()
            Text("${failed.size} channel list(s) could not be loaded ($reasons)", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(when {
                    searching -> "Searching…"
                    cloud.loading || sports.loading -> "Loading channels…"
                    channels.isEmpty() && failed.isNotEmpty() -> "Could not load the channels. Check your connection and try again."
                    channels.isEmpty() -> "No live channels are available for your PIN yet."
                    search.isNotBlank() -> "No channels match \"${search.trim()}\"."
                    category == SPORTS -> "No sports channels yet. Tick Sports for a plugin in the dashboard."
                    else -> "No channels match this filter."
                }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(190.dp), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visible, key = { it.key }) { channel ->
                    ChannelCard(channel) { onPlay(channel) }
                }
            }
        }
    }
}

@Composable
internal fun FilterRow(label: String, options: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        item { Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 4.dp)) }
        item {
            FilterChip(selected == null, { onSelect(null) }, { Text("All") }, Modifier.tvFocusHighlight(RoundedCornerShape(8.dp)))
        }
        items(options) { option ->
            FilterChip(selected == option, { onSelect(option) }, { Text(option) }, Modifier.tvFocusHighlight(RoundedCornerShape(8.dp)))
        }
    }
}

@Composable
internal fun ChannelCard(channel: LiveChannel, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val logo by produceState<Bitmap?>(null, channel.logo) { value = LiveTv.logo(channel.logo, channel.headers) }
    Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().tvFocusHighlight(shape)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                logo?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            Column(Modifier.weight(1f)) {
                Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(channel.category, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
