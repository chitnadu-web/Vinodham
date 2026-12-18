package com.devxrohan.nuvora

import java.util.Locale
import kotlin.math.abs

private val metadataWords = Regex("[\\p{L}\\p{M}\\p{N}]+")
private val releaseBrackets = Regex("[\\[(\\{][^\\])}]*[\\])}]")
private val episodeMarker =
    Regex("\\b(?:s\\d{1,2}\\s*e\\d{1,3}|(?:season|episode|ep)\\s*\\d{1,3})\\b", RegexOption.IGNORE_CASE)
private val yearOnly = Regex("(?:19|20)\\d{2}")
private val releaseWords = setOf(
    "360p", "480p", "540p", "720p", "1080p", "1440p", "2160p", "4k", "8k", "hd", "fhd", "uhd", "sd", "hdr",
    "hdr10", "sdr", "webrip", "webdl", "web", "dl", "bluray", "bdrip", "brrip", "dvdrip", "hdrip", "hdtv",
    "hdcam", "camrip", "cam", "predvd", "remux", "proper", "repack", "x264", "x265", "h264", "h265", "hevc",
    "avc", "aac", "ac3", "dts", "ddp", "eac3", "atmos", "truehd", "10bit", "8bit", "hindi", "english", "tamil",
    "telugu", "malayalam", "kannada", "bengali", "marathi", "punjabi", "urdu", "korean", "japanese", "chinese",
    "dubbed", "subbed", "dual", "audio",
)

internal fun metadataTitleWords(title: String): List<String> {
    val raw = title.lowercase(Locale.ROOT).replace("&", " and ")
    val stripped = episodeMarker.replace(releaseBrackets.replace(raw, " "), " ")
    return metadataWords.findAll(stripped).map { it.value }
        .filterNot { it in releaseWords || yearOnly.matches(it) }.toList()
        .ifEmpty { metadataWords.findAll(raw).map { it.value }.toList() }
}

internal fun selectMetadataMatch(
    sourceTitle: String,
    sourceYear: Int?,
    candidates: List<TmdbTitle>,
): TmdbTitle? {
    val source = metadataTitleWords(sourceTitle).toSet()
    if (source.isEmpty()) return null
    val ranked = candidates.distinctBy(TmdbTitle::key).mapNotNull { candidate ->
        val other = metadataTitleWords(candidate.title).toSet()
        val common = source.count { it in other }
        if (common == 0) return@mapNotNull null
        val overlap = 2.0 * common / (source.size + other.size)
        val candidateYear = candidate.year.toIntOrNull()
        val drift = if (sourceYear != null && candidateYear != null) abs(sourceYear - candidateYear) else null
        val boost = when (drift) {
            0 -> .15
            1 -> .05
            2, 3 -> -.15
            null -> 0.0
            else -> -.45
        }
        candidate to (overlap + boost)
    }.sortedByDescending { it.second }
    val best = ranked.firstOrNull() ?: return null
    val runnerUp = ranked.getOrNull(1)
    return best.first.takeIf { best.second >= .60 && (runnerUp == null || best.second - runnerUp.second >= .06) }
}
