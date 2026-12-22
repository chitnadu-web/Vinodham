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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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
)

internal data class LiveLoad(val channels: List<LiveChannel>, val failedPlaylists: List<String>)

internal object LiveTv {
    private const val MAX_PLAYLIST_BYTES = 24 * 1024 * 1024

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
            val bytes = connection.inputStream.use { it.readNBytes(MAX_PLAYLIST_BYTES + 1) }
            if (bytes.size > MAX_PLAYLIST_BYTES) error("Playlist too large")
            String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    /** Loads every playlist the signed-in PIN may use and merges them into one list. A failed playlist doesn't stop the others. */
    suspend fun load(playlists: List<VinodhamAccess.Playlist>): LiveLoad = coroutineScope {
        val results = playlists.map { playlist ->
            async { playlist to runCatching { parse(download(playlist.url), playlist) } }
        }.awaitAll()
        LiveLoad(
            results.flatMap { it.second.getOrDefault(emptyList()) }.distinctBy { listOf(it.category, it.name.lowercase(), it.url) },
            results.filter { it.second.isFailure }.map { it.first.name },
        )
    }

    private val logos = object : LruCache<String, Bitmap>(80) {}

    suspend fun logo(address: String): Bitmap? {
        if (address.isBlank()) return null
        logos.get(address)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                try {
                    val bytes = connection.inputStream.use { it.readNBytes(2 * 1024 * 1024) }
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
internal fun LiveTvScreen(onPlay: (LiveChannel) -> Unit) {
    val playlists = VinodhamAccess.catalog.playlists
    var load by remember { mutableStateOf<LiveLoad?>(null) }
    var category by remember { mutableStateOf<String?>(null) }
    var language by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(playlists) { load = LiveTv.load(playlists) }

    val data = load
    if (data == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    // Only categories and languages that really have channels are offered.
    val categories = data.channels.map { it.category }.distinct().sorted()
    val languages = data.channels.map { it.language }.distinct().sorted()
    val visible = data.channels.filter { (category == null || it.category == category) && (language == null || it.language == language) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Live TV", style = MaterialTheme.typography.headlineMedium)
        if (categories.size > 1) FilterRow("Category", categories, category) { category = it }
        if (languages.size > 1) FilterRow("Language", languages, language) { language = it }
        if (data.failedPlaylists.isNotEmpty()) {
            Text("Could not load: ${data.failedPlaylists.joinToString()}", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (data.channels.isEmpty()) "No channels are assigned to your PIN yet." else "No channels match this filter.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(190.dp), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visible, key = { it.category + "|" + it.source + "|" + it.url }) { channel ->
                    ChannelCard(channel) { onPlay(channel) }
                }
            }
        }
    }
}

@Composable
private fun FilterRow(label: String, options: List<String>, selected: String?, onSelect: (String?) -> Unit) {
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
private fun ChannelCard(channel: LiveChannel, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val logo by produceState<Bitmap?>(null, channel.logo) { value = LiveTv.logo(channel.logo) }
    Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().tvFocusHighlight(shape)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                logo?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            Column(Modifier.weight(1f)) {
                Text(channel.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text("${channel.category} · ${channel.source}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
