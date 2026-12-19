package com.devxrohan.nuvora

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import okhttp3.Request
import org.json.JSONObject

private data class FusionBadge(
    val label: String,
    val group: String?,
    val match: Regex,
    val imageUrl: String,
)

internal const val WHITE_PLAYBACK_BADGE_ASSETS =
    "https://raw.githubusercontent.com/sweatycab/nuvio-minimalist-badges/8be5abd1660cc1a1e7c1a85ca3c646c5f15dbf8d/"

private object PlaybackBadgePack {
    private const val manifest = WHITE_PLAYBACK_BADGE_ASSETS + "badges-white.json"
    private const val manifestImagePath = "/gh/sweatycab/nuvio-minimalist-badges@main/badges/"
    private val requests = RequestCoalescer<String, List<FusionBadge>>()
    @Volatile private var loaded: List<FusionBadge>? = null
    @Volatile private var retryAt = 0L
    private val images = android.util.LruCache<String, android.graphics.Bitmap>(48)
    fun cachedImage(url: String): android.graphics.Bitmap? = images.get(url)

    suspend fun image(url: String, artwork: TmdbService): android.graphics.Bitmap? =
        images.get(url) ?: artwork.artwork(url, wide = false, providerIcon = true)?.also { images.put(url, it) }

    suspend fun rules(context: Context): List<FusionBadge> = loaded ?: requests.await(manifest) {
        loaded ?: if (android.os.SystemClock.elapsedRealtime() < retryAt) emptyList() else try {
            val rules = AppNetwork.repositoryClient(context, 5).read(Request.Builder().url(manifest).build()) { response ->
                if (!response.isSuccessful) return@read emptyList()
                val body = response.body.source()
                if (body.request(262_145)) return@read emptyList()
                JSONObject(body.readUtf8()).objects("filters").take(100).mapNotNull { row ->
                    if (!row.optBoolean("isEnabled", true)) return@mapNotNull null
                    val label = row.text("name") ?: return@mapNotNull null
                    val image = row.text("imageURL")?.let(::publicExtensionPage) ?: return@mapNotNull null
                    val file = image.encodedPath.removePrefix(manifestImagePath)
                    if (image.host != "cdn.jsdelivr.net" || !image.encodedPath.startsWith(manifestImagePath) ||
                        !file.matches(Regex("""white-[A-Za-z0-9_.-]+\.svg""", RegexOption.IGNORE_CASE))) return@mapNotNull null
                    val pattern = row.text("pattern")?.takeIf { it.length <= 900 }
                        ?.let { runCatching { Regex(it) }.getOrNull() } ?: return@mapNotNull null
                    FusionBadge(label, row.text("groupId"), pattern, WHITE_PLAYBACK_BADGE_ASSETS + "badges/" + file)
                }
            }
            if (rules.isEmpty()) retryAt = android.os.SystemClock.elapsedRealtime() + 60_000
            else loaded = rules
            rules
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            retryAt = android.os.SystemClock.elapsedRealtime() + 60_000
            emptyList()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamFormatBadges(
    stream: StreamResult,
    artwork: TmdbService,
    size: String? = null,
    playerHeader: Boolean = false,
    decodedHeight: Int? = null,
) {
    val context = LocalContext.current.applicationContext
    val rules by produceState(emptyList<FusionBadge>(), context) {
        value = PlaybackBadgePack.rules(context)
    }
    val badges = remember(rules, stream.source, stream.formatHint, stream.quality, decodedHeight) {
        val height = (decodedHeight ?: stream.quality)?.takeIf { it > 0 }
        val label = listOfNotNull(stream.source, stream.formatHint)
            .joinToString(" ").take(1024).replace(Regex("""\s+"""), " ")
        val resolution = height?.let { if (it >= 2160) "4K" else "${it}p" }
        rules.filter { badge ->
            val input = if (badge.group == "gr") resolution ?: label else label
            val affirmative = when (badge.label) {
                "SDR" -> Regex("""(?i)\bsdr\b""").containsMatchIn(label)
                "TrueHD" -> Regex("""(?i)\btrue[ ._-]?hd\b""").containsMatchIn(label)
                "WebDL" -> Regex("""(?i)\bweb[ ._-]?dl\b""").containsMatchIn(label)
                "WebRip" -> Regex("""(?i)\bweb[ ._-]?rip\b""").containsMatchIn(label)
                else -> true
            }
            affirmative && badge.match.containsMatchIn(input)
        }.distinctBy { badge ->
            if (badge.group in setOf("gr", "gq", "gco", "ga", "gc")) badge.group else badge.label
        }
    }
    val fallback = if (badges.isEmpty()) remember(stream.source, stream.formatHint, stream.quality, decodedHeight) {
        playbackFormatBadges(listOfNotNull(stream.source, stream.formatHint).joinToString(" "), decodedHeight ?: stream.quality)
    } else emptyList()
    if (badges.isEmpty() && fallback.isEmpty() && size == null) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        size?.let { PlaybackBadgeLabel(it) }
        for (label in fallback) {
            PlaybackBadgeLabel(label)
        }
        for (badge in badges) key(badge.imageUrl) {
            val bitmap by produceState(PlaybackBadgePack.cachedImage(badge.imageUrl), badge.imageUrl, artwork) {
                if (value == null) value = PlaybackBadgePack.image(badge.imageUrl, artwork)
            }
            val image = bitmap
            if (image == null) {
                PlaybackBadgeLabel(badge.label)
            } else {
                Box(Modifier.height(if (playerHeader) 19.dp else 23.dp)
                    .padding(horizontal = 3.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
                    val imageHeight = if (playerHeader) 15.dp else 19.dp
                    val aspect = image.width.toFloat() / image.height.coerceAtLeast(1)
                    Image(image.asImageBitmap(), badge.label, Modifier.height(imageHeight)
                        .width((imageHeight * aspect).coerceIn(16.dp, if (playerHeader) 78.dp else 92.dp)),
                        contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

@Composable
private fun PlaybackBadgeLabel(label: String) {
    Text(
        label,
        Modifier.background(Color.Black.copy(alpha = .78f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
    )
}
