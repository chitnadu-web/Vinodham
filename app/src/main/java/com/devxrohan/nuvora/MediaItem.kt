package com.devxrohan.nuvora


import android.text.Html
import org.json.JSONArray
import org.json.JSONObject

internal enum class MediaKind {
    movie, series, anime, livestream, other;

    companion object {
        fun from(value: String?) = when (value?.lowercase()) {
            null, "movie", "film" -> movie
            "series", "tvseries", "tv", "asiandrama", "cartoon", "reality" -> series
            "anime", "ova", "ona", "animemovie" -> anime
            "asianmovie" -> movie
            "livestream", "live", "iptv", "livetv" -> livestream
            else -> other
        }
    }
}

internal data class SubtitleFile(
    val url: String, val label: String, val language: String?, val headers: Map<String, String> = emptyMap(),
) {
    fun json() = JSONObject().put("url", url).put("label", label).put("lang", language).put("headers", JSONObject(headers))
    companion object {
        fun from(value: JSONObject) = SubtitleFile(value.optString("url"), value.optString("label", "Unknown"),
            value.text("lang"), value.stringMap("headers").validMediaRequestHeaders())
    }
}

internal data class StreamResult(
    val url: String,
    val source: String,
    val providerName: String = "Unknown",
    val quality: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleFile> = emptyList(),
    val drmKid: String? = null,
    val drmKey: String? = null,
    val licenseUrl: String? = null,
    val appLocalMedia: Boolean = false,
    val streamType: String? = null,
    val drmScheme: String? = null,
    val drmKeyType: String? = null,
    val drmKeyRequestParameters: Map<String, String> = emptyMap(),
    val addonOrigin: String? = null,
    val formatHint: String? = null,
    val stremioSubtitleHints: Map<String, String> = emptyMap(),
    val linkDetails: Map<String, String> = emptyMap(),
) {
    val displaySource: String
        get() = buildSourceDetail(providerName.takeUnless { it.trim().equals("Unknown", ignoreCase = true) }, source)
            .ifBlank { "Unknown source" }
    fun json() = JSONObject()
        .put("url", url).put("source", source).put("providerName", providerName).put("quality", quality)
        .put("headers", JSONObject(headers)).put("subtitles", JSONArray(subtitles.map(SubtitleFile::json)))
        .put("appLocalMedia", appLocalMedia).put("type", streamType).put("drmScheme", drmScheme)
        .put("drmKid", drmKid).put("drmKey", drmKey).put("licenseUrl", licenseUrl)
        .put("drmKeyType", drmKeyType).put("drmKeyRequestParameters", JSONObject(drmKeyRequestParameters))
        .put("addonOrigin", addonOrigin).put("formatHint", formatHint)
        .put("stremioSubtitleHints", JSONObject(stremioSubtitleHints)).put("linkDetails", JSONObject(linkDetails))

    companion object {
        fun from(value: JSONObject): StreamResult = StreamResult(
            url = value.optString("url"),
            source = value.optString("source", "Unknown"),
            providerName = value.optString("providerName", "Unknown"),
            quality = parseStreamQuality(value.opt("quality")),
            headers = value.stringMap("headers").validMediaRequestHeaders(),
            subtitles = value.objects("subtitles").map(SubtitleFile::from),
            drmKid = value.text("drmKid"),
            drmKey = value.text("drmKey"),
            licenseUrl = value.text("licenseUrl"),
            appLocalMedia = value.optBoolean("appLocalMedia"),
            streamType = value.text("type"),
            drmScheme = value.text("drmScheme"),
            drmKeyType = value.text("drmKeyType"),
            drmKeyRequestParameters = value.stringMap("drmKeyRequestParameters"),
            addonOrigin = value.text("addonOrigin"),
            formatHint = value.text("formatHint"),
            stremioSubtitleHints = value.stringMap("stremioSubtitleHints"),
            linkDetails = value.stringMap("linkDetails"),
        )
    }
}

internal enum class DubStatus {
    none, dubbed, subbed;

    companion object {
        fun from(value: String?) = when (value?.trim()?.lowercase()) {
            "dub", "dubbed" -> dubbed
            "sub", "subbed" -> subbed
            else -> none
        }
    }
}

internal data class MediaEpisode(
    val name: String,
    val url: String,
    val season: Int,
    val episode: Int,
    val description: String?,
    val posterUrl: String?,
    val headers: Map<String, String>,
    val rating: Double?,
    val runtime: Int?,
    val airDate: String?,
    val airedAt: Long?,
    val dubStatus: DubStatus,
    val playbackPolicy: String?,
    val streams: List<StreamResult>,
) {
    fun json() = JSONObject()
        .put("name", name).put("url", url).put("season", season).put("episode", episode)
        .put("description", description).put("posterUrl", posterUrl).put("headers", JSONObject(headers))
        .put("rating", rating).put("runtime", runtime).put("airDate", airDate).put("airedAt", airedAt)
        .put("dubStatus", dubStatus.name).put("playbackPolicy", playbackPolicy)
        .put("streams", JSONArray(streams.map(StreamResult::json)))

    companion object {
        fun from(value: JSONObject) = MediaEpisode(
            name = value.text("name")?.decodeEntities().orEmpty(),
            url = value.optString("url"),
            season = value.optInt("season"),
            episode = value.optInt("episode"),
            description = value.text("description")?.decodeEntities(),
            posterUrl = value.text("posterUrl"),
            headers = value.stringMap("headers"),
            rating = value.optDouble("rating").takeIf { it.isFinite() },
            runtime = value.number("runtime") ?: value.number("duration"),
            airDate = value.text("airDate"),
            airedAt = value.text("airedAt")?.toLongOrNull(),
            dubStatus = DubStatus.from(value.text("dubStatus")),
            playbackPolicy = value.text("playbackPolicy") ?: value.text("vpnStatus"),
            streams = value.objects("streams").map(StreamResult::from),
        )
    }
}

internal data class MediaItem(
    val title: String,
    val url: String,
    val posterUrl: String,
    val bannerUrl: String? = null,
    val logoUrl: String? = null,
    val description: String? = null,
    val kind: MediaKind = MediaKind.movie,
    val episodes: List<MediaEpisode> = emptyList(),
    val provider: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val year: Int? = null,
    val score: Double? = null,
    val duration: Int? = null,
    val status: String? = null,
    val tags: List<String> = emptyList(),
    val contentRating: String? = null,
    val cast: List<JSONObject> = emptyList(),
    val trailers: List<JSONObject> = emptyList(),
    val recommendations: List<MediaItem> = emptyList(),
    val syncData: Map<String, String> = emptyMap(),
    val playbackPolicy: String? = null,
    val isAdult: Boolean = false,
    val nextAiring: JSONObject? = null,
    val comingSoon: Boolean = false,
    val seasonNames: List<JSONObject> = emptyList(),
    val streams: List<StreamResult> = emptyList(),
    val tmdbId: Int? = null,
    val imdbId: String? = null,
    val source: String? = null,
    val addonUrl: String? = null,
    val streamAddonUrl: String? = null,
    val addonType: String? = null,
    val playbackSeason: Int? = null,
    val playbackEpisode: Int? = null,
    val playbackParentUrl: String? = null,
    val imdbRating: Double? = null,
) {
    fun json(): JSONObject = JSONObject()
        .put("title", title).put("url", url).put("posterUrl", posterUrl)
        .put("bannerUrl", bannerUrl).put("logoUrl", logoUrl).put("description", description)
        .put("contentType", kind.name).put("episodes", JSONArray(episodes.map(MediaEpisode::json)))
        .put("provider", provider).put("headers", JSONObject(headers)).put("year", year).put("score", score)
        .put("duration", duration).put("status", status).put("tags", JSONArray(tags)).put("contentRating", contentRating)
        .put("cast", JSONArray(cast)).put("trailers", JSONArray(trailers))
        .put("recommendations", JSONArray(recommendations.map(MediaItem::json)))
        .put("syncData", JSONObject(syncData)).put("playbackPolicy", playbackPolicy).put("isAdult", isAdult)
        .put("nextAiring", nextAiring).put("comingSoon", comingSoon).put("seasonNames", JSONArray(seasonNames))
        .put("streams", JSONArray(streams.map(StreamResult::json))).put("tmdbId", tmdbId).put("imdbId", imdbId)
        .put("source", source).put("addonUrl", addonUrl).put("streamAddonUrl", streamAddonUrl).put("addonType", addonType)
        .put("playbackSeason", playbackSeason).put("playbackEpisode", playbackEpisode)
        .put("playbackParentUrl", playbackParentUrl).put("imdbRating", imdbRating)

    companion object {
        fun from(value: JSONObject): MediaItem {
            val ids = value.stringMap("syncData")
            val tmdb = value.number("tmdbId") ?: listOf("tmdb", "tmdbId", "tmdb_id", "themoviedb")
                .firstNotNullOfOrNull { ids[it]?.toIntOrNull()?.takeIf { number -> number > 0 } }
            val imdb = value.text("imdbId") ?: listOf("imdb", "imdbId", "imdb_id")
                .firstNotNullOfOrNull { ids[it]?.takeIf { id -> id.matches(Regex("tt[0-9]+")) } }
            return MediaItem(
                title = value.text("title")?.decodeEntities().orEmpty(),
                url = value.optString("url"),
                posterUrl = value.optString("posterUrl"),
                bannerUrl = value.text("backgroundPosterUrl") ?: value.text("bannerUrl"),
                logoUrl = value.text("logoUrl"),
                description = value.text("description")?.decodeEntities(),
                kind = MediaKind.from(value.text("type") ?: value.text("contentType")),
                episodes = value.objects("episodes").map(MediaEpisode::from)
                    .sortedWith(compareBy(MediaEpisode::season, MediaEpisode::episode)),
                provider = value.text("provider"),
                headers = value.stringMap("headers"),
                year = value.number("year"),
                score = value.optDouble("score").takeIf { it.isFinite() },
                duration = value.number("duration"),
                status = value.text("status") ?: value.text("showStatus"),
                tags = value.optJSONArray("tags")?.let { array ->
                    List(array.length()) { array.optString(it) }.filter(String::isNotBlank)
                }.orEmpty(),
                contentRating = value.text("contentRating"),
                cast = value.objects(if (value.has("cast")) "cast" else "actors"),
                trailers = value.objects("trailers"),
                recommendations = value.objects("recommendations").map(::from),
                syncData = ids,
                playbackPolicy = value.text("playbackPolicy") ?: value.text("vpnStatus"),
                isAdult = value.optBoolean("isAdult"),
                nextAiring = value.optJSONObject("nextAiring"),
                comingSoon = value.optBoolean("comingSoon"),
                seasonNames = value.objects("seasonNames"),
                streams = value.objects("streams").map(StreamResult::from),
                tmdbId = tmdb,
                imdbId = imdb,
                source = value.text("source"),
                addonUrl = value.text("addonUrl"),
                streamAddonUrl = value.text("streamAddonUrl"),
                addonType = value.text("addonType"),
                playbackSeason = value.number("playbackSeason"),
                playbackEpisode = value.number("playbackEpisode"),
                playbackParentUrl = value.text("playbackParentUrl"),
                imdbRating = value.optDouble("imdbRating").takeIf { it.isFinite() && it in 0.0..10.0 },
            )
        }
    }
}

internal val MediaItem.parentPlaybackUrl: String
    get() = playbackParentUrl?.takeIf(String::isNotBlank)
        ?: if (playbackEpisode != null) url.replace(legacyEpisodeSuffix, "") else url

private val legacyEpisodeSuffix = Regex(""":S\d+E\d+$""")

private fun String.decodeEntities() = Html.fromHtml(this, Html.FROM_HTML_MODE_LEGACY).toString()
internal fun JSONObject.text(key: String) = optString(key).takeIf { !isNull(key) && it.isNotBlank() }
internal fun JSONObject.number(key: String) = text(key)?.toIntOrNull()
internal fun JSONObject.objects(key: String): List<JSONObject> =
    optJSONArray(key)?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()
internal fun JSONObject.stringMap(key: String): Map<String, String> =
    optJSONObject(key)?.let { obj -> obj.keys().asSequence().mapNotNull { name -> obj.text(name)?.let { name to it } }.toMap() }.orEmpty()

internal fun StreamResult.mayExpireQuickly(): Boolean =
    mediaMayExpireQuickly(url, headers)
