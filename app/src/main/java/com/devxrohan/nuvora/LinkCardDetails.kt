package com.devxrohan.nuvora

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

private val sourceUrl = Regex("""(?i)https?://[^\s]+""")
private val audioLabel = Regex("""(?i)\b(?:dual|multi)[ ._-]?audio\b""")
private val taggedAudio = Regex("""(?im)^(?:audio|languages?)\s*[:=]\s*([^\r\n]{1,120})""")

private fun linkText(value: Any?): String? = when (value) {
    is String -> value
    is Number -> value.toString()
    is JSONArray -> (0 until value.length()).mapNotNull { index ->
        when (val item = value.opt(index)) {
            is String -> item
            is Number -> item.toString()
            else -> null
        }
    }.joinToString(", ")
    else -> null
}?.replace(sourceUrl, "")?.trim()?.take(600)?.takeIf(String::isNotBlank)

internal fun sourceLinkDetails(row: JSONObject, provider: String? = null): Map<String, String> {
    val hints = row.optJSONObject("behaviorHints")
    fun field(vararg names: String): String? = names.firstNotNullOfOrNull { name ->
        linkText(row.opt(name)) ?: linkText(hints?.opt(name))
    }
    return buildMap {
        field("title", "name")?.let { put("title", it) }
        field("description", "streamSubtitle")?.let { put("description", it) }
        field("size", "fileSize")?.let { put("size", it) }
        hints?.optLong("videoSize")?.takeIf { it > 0 }?.let { put("size", formatFileSize(it, 1)) }
        field("filename", "fileName")?.let { put("filename", it) }
        field("source", "server", "host")?.let { put("source", it) }
        field("audio", "audioLanguage", "audioLanguages", "languages", "language", "lang")?.let { put("audio", it) }
        field("audioCodec")?.let { put("audioCodec", it) }
        field("videoCodec", "codec")?.let { put("videoCodec", it) }
        field("quality", "resolution")?.let { put("quality", it) }
        field("seeders", "seeds")?.let { put("seeders", it) }
        field("bitrate")?.let { put("bitrate", it) }
        provider?.let { put("addon", it) }
    }
}

private fun distinctLinkText(values: List<String?>): List<String> =
    values.mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }
        .distinctBy { it.lowercase().replace(Regex("""\s+"""), " ") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkCardDetails(
    stream: StreamResult, item: MediaItem, episode: MediaEpisode?, artwork: TmdbService,
) {
    val metadata = stream.linkDetails
    val label = remember(stream) { playerSourceLabel(stream) }
    val raw = remember(stream) {
        distinctLinkText(listOf(metadata["title"], metadata["description"], metadata["filename"], linkText(stream.formatHint), linkText(stream.source)))
    }
    val heading = metadata["filename"] ?: metadata["title"] ?: label.title
    val season = episode?.season ?: item.playbackSeason
    val number = episode?.episode ?: item.playbackEpisode
    val episodeLabel = number?.takeIf { it > 0 }?.let {
        if (season != null && season > 0) "S${season.toString().padStart(2, '0')} E${it.toString().padStart(2, '0')}"
        else "Episode $it"
    }
    val audio = metadata["audio"] ?: raw.firstNotNullOfOrNull {
        taggedAudio.find(it)?.groupValues?.getOrNull(1) ?: audioLabel.find(it)?.value
    }
    val resolution = stream.quality?.takeIf { it > 0 }?.let { "${it}p" }
        ?: metadata["quality"]?.takeUnless { it.equals("Auto", true) } ?: label.quality
    val provider = distinctLinkText(listOf(metadata["addon"], stream.providerName, metadata["source"]))
        .joinToString(" · ")
    val size = metadata["size"] ?: label.size
    val facts = distinctLinkText(listOf(episodeLabel, resolution, size,
        audio?.let { "Audio: $it" }, metadata["audioCodec"], metadata["videoCodec"],
        metadata["seeders"]?.let { "Seeders: $it" }, metadata["bitrate"]?.let { "Bitrate: $it" }))
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (provider.isNotBlank() && !provider.equals(heading, true)) {
            Text(provider, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (facts.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            for (fact in facts) Text(fact, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val description = metadata["description"]?.takeUnless { it.equals(heading, true) }
            ?: raw.firstOrNull { it != heading && it.length > 20 && it != stream.source }
        description?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        StreamFormatBadges(stream, artwork)
    }
}
