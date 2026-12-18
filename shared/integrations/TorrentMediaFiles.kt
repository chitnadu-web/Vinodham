package com.devxrohan.nuvora

import org.json.JSONArray
import java.util.Locale

internal data class TorrentMediaFile(val index: Int, val name: String, val sizeBytes: Long?)

private val torrentVideoFormats = setOf("mkv", "mp4", "avi", "m4v", "mov", "ts", "webm", "wmv", "flv", "mpg", "mpeg")

internal fun isTorrentVideoFile(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in torrentVideoFormats

internal fun torrentMediaFiles(rows: JSONArray?): List<TorrentMediaFile> = buildList {
    if (rows == null) return@buildList
    val indices = hashSetOf<Int>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        // TorrServer omits id for file zero. No other row may synthesize an index.
        val index = if (i == 0 && !row.has("id")) 0 else row.optString("id").toIntOrNull() ?: continue
        val name = row.optString("path").substringAfterLast('/').substringAfterLast('\\')
        if (index < 0 || !isTorrentVideoFile(name) || !indices.add(index)) continue
        add(TorrentMediaFile(index, name, row.optLong("length", -1L).takeIf { it >= 0 }))
    }
}

private val torrentEpisodePattern = Regex("(?i)(?:s0*(\\d{1,3})[ ._-]*e0*(\\d{1,4})|(?<![0-9])0*(\\d{1,3})x0*(\\d{1,4}))(?![0-9])")

internal fun selectTorrentFile(
    files: List<TorrentMediaFile>,
    requestedIndex: Int?,
    season: Int? = null,
    episode: Int? = null,
): TorrentMediaFile? {
    if (requestedIndex != null) return files.firstOrNull { it.index == requestedIndex }
    if (season != null && episode != null) {
        val labelled = files.mapNotNull { file ->
            val match = torrentEpisodePattern.find(file.name) ?: return@mapNotNull null
            val groups = match.groupValues
            val seasonNumber = (groups[1].ifEmpty { groups[3] }).toIntOrNull()
            val episodeNumber = (groups[2].ifEmpty { groups[4] }).toIntOrNull()
            Triple(file, seasonNumber, episodeNumber)
        }
        val exact = labelled.filter { (_, s, e) -> s == season && e == episode }
        return exact.singleOrNull()?.first ?: files.singleOrNull()?.takeIf { labelled.isEmpty() }
    }
    return files.minByOrNull(TorrentMediaFile::name)
}
