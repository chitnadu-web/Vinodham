package com.devxrohan.nuvora

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

private val explicitHeight = Regex("""\b(\d{3,4})\s*[pi]\b""", RegexOption.IGNORE_CASE)
private val bareHeight = Regex("""(?<![.\d])(2160|1440|1080|720|576|540|480|360|240)(?!\d)""")
private val hdr = Regex("""\b(hdr10\+?|hdr|dolby\s*vision|dovi|dv)\b""", RegexOption.IGNORE_CASE)
private val fourK = Regex("""\b(4k|uhd)\b""", RegexOption.IGNORE_CASE)
private val twoK = Regex("""\b2k\b""", RegexOption.IGNORE_CASE)
private val cam = Regex("""\b(cam|camrip|hdcam|telesync|hdts|screener)\b""", RegexOption.IGNORE_CASE)
private val sizeInLabel = Regex("""\b\d+(?:[.,]\d+)?\s*(?:gb|mb|gib|mib)\b""", RegexOption.IGNORE_CASE)
private val providerPrefix = Regex("""^\[([^\]]+)]""")
private val providerSeparator = Regex("""[\n|·•]""")
private val qualityTail = Regex("""[\s·•|/–—-]+(?:\d{3,4}\s*[pi]?\b|4k\b|uhd\b|2k\b|auto\b|cam(?:rip)?\b).*$""", RegexOption.IGNORE_CASE)
private val onlyQuality = Regex("""^(?:\[?[a-z]{2}\+\]?\s*)?(?:\d{3,4}\s*[pi]?|[24]k|uhd|hdr(?:10\+?)?|auto|cam(?:rip)?)$""", RegexOption.IGNORE_CASE)
private val titleWords = Regex("""[\p{L}\p{M}\p{N}]+""")
private val genericTitleWords = setOf("the", "and", "for", "with", "from", "part", "movie", "film", "full",
    "hindi", "dubbed", "season", "episode", "series", "complete", "dual", "audio")

internal fun parseDirectAddonStream(row: JSONObject, addonName: String): StreamResult? {
    val direct = row.text("url")
    val http = direct?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    val magnet = direct?.takeIf { TorrentSelection.fromMagnet(it) != null } ?: run {
        val hash = row.text("infoHash")?.let(::normalizeTorrentInfoHash) ?: return@run null
        val suppliedFile = row.text("fileIdx")
        val index = suppliedFile?.toIntOrNull()?.takeIf { it >= 0 }
        if (suppliedFile != null && index == null) return@run null
        "magnet:?xt=urn:btih:" + hash + (index?.let { "&so=" + it } ?: "")
    }
    val url = http?.toString() ?: magnet ?: return null
    val torrent = isTorrentAddress(url)
    val hints = row.optJSONObject("behaviorHints")
    val name = row.text("name")
    val filename = hints?.text("filename")
    val text = listOfNotNull(name, row.text("title"), row.text("description"), filename).joinToString(" ")
    val height = when {
        fourK.containsMatchIn(text) -> 2160
        twoK.containsMatchIn(text) -> 1440
        else -> explicitHeight.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: bareHeight.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: parseStreamQuality(row.opt("quality"))?.takeIf { it > 0 }
    }
    val head = name?.split(providerSeparator, limit = 2)?.first()?.trim().orEmpty()
    val peeled = head.replace(qualityTail, "").trim()
    val provider = (name?.let { providerPrefix.find(it)?.groupValues?.get(1)?.trim() }
        ?: peeled.takeIf { it != head }
        ?: head.takeIf { name?.contains(providerSeparator) == true || (it.length in 2..32 && it.none(Char::isWhitespace)) })
        ?.takeIf { it.isNotBlank() && it.length <= 40 && !onlyQuality.matches(it) && !it.equals(addonName, true) }
    val size = hints?.optLong("videoSize")?.takeIf { it > 0 }?.let { formatFileSize(it, 1) }
        ?: sizeInLabel.find(text)?.value
    val qualityLabel = when {
        height == null -> if (cam.containsMatchIn(text)) "CAM" else "Auto"
        height >= 2160 -> "4K"
        height >= 1440 -> "2K"
        else -> "${height}p"
    }
    val subtitles = row.objects("subtitles").mapNotNull { caption ->
        val address = caption.text("url")?.toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() } ?: return@mapNotNull null
        val language = caption.text("lang") ?: "en"
        val label = caption.text("label") ?: caption.text("movieReleaseName") ?: language
        SubtitleFile(address.toString(), label, language)
    }.distinctBy { it.url to it.language }
    return StreamResult(
        url,
        listOfNotNull(addonName.takeIf { provider != null }, "Torrent".takeIf { torrent }, qualityLabel, "HDR".takeIf { hdr.containsMatchIn(text) }, size)
            .joinToString(" · "),
        provider ?: addonName, height ?: parseStreamQuality(row.opt("quality")),
        hints?.optJSONObject("proxyHeaders")?.stringMap("request").orEmpty(), subtitles,
        row.text("drmKid"), row.text("drmKey"), row.text("licenseUrl"),
        streamType = row.text("streamType") ?: row.text("type"), drmScheme = row.text("drmScheme"),
        drmKeyType = row.text("drmKeyType"), drmKeyRequestParameters = row.stringMap("drmKeyRequestParameters"),
        formatHint = text.take(512),
        linkDetails = sourceLinkDetails(row, addonName),
        stremioSubtitleHints = buildMap {
            hints?.text("videoHash")?.takeIf { it.matches(Regex("[0-9a-fA-F]{16}")) }?.let { put("videoHash", it) }
            hints?.optLong("videoSize")?.takeIf { it > 0 }?.let { put("videoSize", it.toString()) }
            filename?.takeIf { it.length in 1..300 && it.none { c -> c.isISOControl() || c in "/\\:?" } }
                ?.let { put("filename", it) }
        },
    )
}

internal fun addonSourceIds(contentId: String, videoId: String, item: MediaItem, season: Int?, episode: Int?): List<String> {
    val bases = listOfNotNull(item.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) },
        item.tmdbId?.takeIf { it > 0 }?.let { "tmdb:$it" },
        item.syncData["anilist"]?.toIntOrNull()?.takeIf { it > 0 }?.let { "anilist:$it" })
    val alternate = when {
        season != null && season >= 0 && episode != null && episode > 0 -> bases.map { "$it:$season:$episode" }
        videoId == contentId && item.kind == MediaKind.movie -> bases
        else -> emptyList()
    }
    return (listOf(videoId) + alternate).filter(String::isNotBlank).distinct()
}

internal fun orderedAddonStreams(rows: List<JSONObject>, addonName: String, item: MediaItem): List<StreamResult> {
    fun words(text: String) = titleWords.findAll(foldForSearch(text)).map { it.value }
        .filter { it.length >= 3 && it !in genericTitleWords }.toSet()
    val rawTitle = item.title.substringBefore(" (").substringBefore(" [")
    val wanted = words(rawTitle)
    data class Candidate(val stream: StreamResult, val namesTitle: Boolean, val score: Int)
    val candidates = rows.mapNotNull { row ->
        val stream = parseDirectAddonStream(row, addonName) ?: return@mapNotNull null
        val hints = row.optJSONObject("behaviorHints")
        val release = listOfNotNull(row.text("title"), row.text("description"), hints?.text("filename")).joinToString(" ")
        val named = wanted.isNotEmpty() && words(release).containsAll(wanted)
        val score = when {
            (stream.quality ?: 0) >= 2160 -> 140
            (stream.quality ?: 0) >= 1440 -> 110
            (stream.quality ?: 0) >= 1080 -> 85
            (stream.quality ?: 0) >= 720 -> 45
            else -> 0
        }
        Candidate(stream, named, score - if (cam.containsMatchIn(release + " " + row.optString("name"))) 150 else 0)
    }
    return candidates.sortedWith(compareBy<Candidate> { isTorrentAddress(it.stream.url) }
        .thenByDescending { it.namesTitle }.thenByDescending { it.score })
        .map(Candidate::stream).distinctBy { it.url to it.headers }
}
