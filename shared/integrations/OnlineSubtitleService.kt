package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class OnlineSubtitle(
    val id: String,
    val name: String,
    val language: String,
    val source: String,
    val downloadUrl: String,
    val hearingImpaired: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val mode: String = "direct",
    val metaLink: String? = null,
    val fileId: Long? = null,
)

internal enum class SubtitleSearchMode { ById, ByTitle, ByTitleAfterIdMiss, BySeasonAfterEpisodeMiss }

internal data class SubtitleSearchOutcome(
    val results: List<OnlineSubtitle>,
    val mode: SubtitleSearchMode,
)

internal data class SubtitleSearchKeys(
    val effectiveOpenSubtitlesKey: String = "",
    val subdlKey: String = "",
    val subsourceKey: String = "",
)

internal class OnlineSubtitleService(
    private val directory: () -> File,
    private val searchAddons: suspend (SubtitleSearchTarget, String) -> List<OnlineSubtitle>,
) {
    private val client = NetworkResolver.builder().followSslRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()

    suspend fun search(
        target: SubtitleSearchTarget,
        language: String,
        settings: SubtitleSearchKeys,
    ): SubtitleSearchOutcome = withContext(Dispatchers.IO) {
        val (cleanTitle, imdbId, tmdbId, season, episode) = target
        val hasId = target.hasId

        suspend fun queryAll(
            q: String,
            imdb: String?,
            tmdb: Int?,
            s: Int?,
            e: Int?,
            includeAddons: Boolean = false,
        ): List<OnlineSubtitle> = supervisorScope {
            val tasks = listOf(
                async { searchOpenSubtitles(q, imdb, tmdb, s, e, language, settings.effectiveOpenSubtitlesKey) },
                async { searchSubDl(q, imdb, tmdb, s, e, language, settings.subdlKey) },
                async { searchSubSource(q, imdb, s, e, language, settings.subsourceKey) },
                async { if (includeAddons) searchAddons(target, language) else emptyList() },
            )
            tasks.flatMap { task ->
                try { task.await() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
            }.distinctBy { "${it.source}|${it.id}" }
        }

        val first = queryAll(cleanTitle, imdbId, tmdbId, season, episode, includeAddons = true)
        if (first.isNotEmpty()) {
            return@withContext SubtitleSearchOutcome(first, if (hasId) SubtitleSearchMode.ById else SubtitleSearchMode.ByTitle)
        }
        if (hasId && cleanTitle.isNotEmpty()) {
            val byTitle = queryAll(cleanTitle, null, null, season, episode)
            if (byTitle.isNotEmpty()) {
                return@withContext SubtitleSearchOutcome(byTitle, SubtitleSearchMode.ByTitleAfterIdMiss)
            }
        }
        if (season != null && season > 0 && episode != null && episode > 0) {
            val seasonPack = queryAll(cleanTitle, imdbId, tmdbId, season, null)
            if (seasonPack.isNotEmpty()) {
                return@withContext SubtitleSearchOutcome(seasonPack, SubtitleSearchMode.BySeasonAfterEpisodeMiss)
            }
        }
        SubtitleSearchOutcome(emptyList(), if (hasId) SubtitleSearchMode.ById else SubtitleSearchMode.ByTitle)
    }

    suspend fun downloadAndPrepare(
        subtitle: OnlineSubtitle,
        season: Int?,
        episode: Int?,
        settings: SubtitleSearchKeys,
    ): File? = withContext(Dispatchers.IO) {
        val targetUrl = resolveDownloadUrl(subtitle, settings)?.toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty()
        } ?: return@withContext null
        val req = Request.Builder().url(targetUrl).apply {
            subtitle.headers.validMediaRequestHeaders().forEach { (k, v) -> header(k, v) }
            header("User-Agent", USER_AGENT)
        }.build()

        val bytes = client.read(req) { response ->
            if (!response.isSuccessful || response.body.contentLength() > MaxSubtitleBytes) return@read null
            val input = response.body.source()
            if (input.request(MaxSubtitleBytes + 1L)) return@read null
            input.readByteArray()
        } ?: return@withContext null
        val payload = unpackSubtitlePayload(bytes, season, episode, subtitle.language) { ensureActive() }
            ?: return@withContext null
        if (mediaPrefix(payload.bytes.copyOf(minOf(1024, payload.bytes.size))).blocksDirectDownload()) {
            return@withContext null
        }
        val folder = directory()
        check(folder.isDirectory || folder.mkdirs()) { "Couldn't create the subtitle directory" }
        val extension = guessExtension(payload.entryName ?: targetUrl.encodedPath, payload.bytes)
        val file = File.createTempFile("subtitle-", ".$extension", folder)
        try {
            file.writeBytes(payload.bytes)
            file
        } catch (failure: java.io.IOException) {
            file.delete()
            throw failure
        }
    }

    private suspend fun resolveDownloadUrl(subtitle: OnlineSubtitle, settings: SubtitleSearchKeys): String? {
        return when (subtitle.mode) {
            "opensubtitles" -> {
                val fileId = subtitle.fileId ?: return null
                val key = settings.effectiveOpenSubtitlesKey
                if (key.isBlank()) return null
                val body = JSONObject().put("file_id", fileId).toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url("https://api.opensubtitles.com/api/v1/download")
                    .header("User-Agent", "Nuvora")
                    .header("Api-Key", key)
                    .header("Content-Type", "application/json")
                    .post(body)
                    .build()
                client.read(req) { response ->
                    if (!response.isSuccessful) null
                    else JSONObject(response.body.string()).subtitleText("link")
                }
            }
            "subsource-keyless" -> {
                val link = subtitle.metaLink ?: return null
                val url = "https://api.subsource.net/v1/subtitle".toHttpUrl().newBuilder().apply {
                    link.split('/').filter(String::isNotBlank).forEach { addPathSegment(it) }
                }.build()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", BROWSER_AGENT)
                    .header("Accept", "application/json")
                    .header("Referer", "https://subsource.net/")
                    .header("Origin", "https://subsource.net/")
                    .build()
                client.read(req) { response ->
                    if (!response.isSuccessful) return@read null
                    val token = JSONObject(response.body.string()).optJSONObject("subtitle")?.subtitleText("download_token")
                    token?.let { "https://api.subsource.net/v1/subtitle/download/$it" }
                }
            }
            else -> subtitle.downloadUrl.takeIf(String::isNotBlank)
        }
    }

    private suspend fun searchOpenSubtitles(
        query: String,
        imdbId: String?,
        tmdbId: Int?,
        season: Int?,
        episode: Int?,
        language: String,
        apiKey: String,
    ): List<OnlineSubtitle> {
        if (apiKey.isBlank()) return emptyList()
        val langParam = when (language.lowercase()) {
            "zh" -> "ze,zh-cn,zh-tw"
            "pt" -> "pt-br,pt-pt"
            "fil" -> "tl"
            else -> language
        }
        val episodic = (season != null && season > 0) || (episode != null && episode > 0)
        val imdbDigits = imdbId?.replace("tt", "")?.toIntOrNull()
        val url = "https://api.opensubtitles.com/api/v1/subtitles".toHttpUrl().newBuilder().apply {
            if (episode != null && episode > 0) addQueryParameter("episode_number", episode.toString())
            if (imdbDigits != null) addQueryParameter(if (episodic) "parent_imdb_id" else "imdb_id", imdbDigits.toString())
            else if (tmdbId != null) addQueryParameter(if (episodic) "parent_tmdb_id" else "tmdb_id", tmdbId.toString())
            else if (query.isNotBlank()) addQueryParameter("query", query.lowercase(Locale.ROOT))
            addQueryParameter("languages", langParam)
            if (season != null && season > 0) addQueryParameter("season_number", season.toString())
        }.build()
        val req = Request.Builder().url(url)
            .header("User-Agent", "Nuvora")
            .header("Api-Key", apiKey)
            .build()
        return client.read(req) { response ->
            if (!response.isSuccessful) return@read emptyList()
            val data = JSONObject(response.body.string()).subtitleObjects("data")
            data.mapNotNull { row ->
                val attr = row.optJSONObject("attributes") ?: return@mapNotNull null
                val file = attr.subtitleObjects("files").firstOrNull()
                val fileId = file?.optLong("file_id")?.takeIf { it > 0 } ?: return@mapNotNull null
                val feature = attr.optJSONObject("feature_details")
                val name = attr.subtitleText("release") ?: feature?.subtitleText("title") ?: feature?.subtitleText("movie_name") ?: query
                OnlineSubtitle(
                    id = fileId.toString(),
                    name = name,
                    language = attr.subtitleText("language") ?: language,
                    source = "OpenSubtitles",
                    downloadUrl = "",
                    hearingImpaired = attr.optBoolean("hearing_impaired"),
                    mode = "opensubtitles",
                    fileId = fileId,
                )
            }
        }
    }

    private suspend fun searchSubDl(
        query: String,
        imdbId: String?,
        tmdbId: Int?,
        season: Int?,
        episode: Int?,
        language: String,
        apiKey: String,
    ): List<OnlineSubtitle> {
        if (apiKey.isBlank()) return emptyList()
        val langParam = when (language.lowercase()) {
            "pt" -> "br_pt,pt"
            "zh" -> "zh,zh_bg"
            "fil" -> "tl"
            else -> language
        }
        val url = "https://api.subdl.com/api/v1/subtitles".toHttpUrl().newBuilder().apply {
            addQueryParameter("api_key", apiKey)
            addQueryParameter("languages", langParam)
            addQueryParameter("subs_per_page", "30")
            if (!imdbId.isNullOrBlank()) addQueryParameter("imdb_id", if (imdbId.startsWith("tt")) imdbId else "tt$imdbId")
            else if (tmdbId != null) addQueryParameter("tmdb_id", tmdbId.toString())
            else addQueryParameter("film_name", query)
            if (season != null && season > 0) addQueryParameter("season_number", season.toString())
            if (episode != null && episode > 0) addQueryParameter("episode_number", episode.toString())
        }.build()
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        return client.read(req) { response ->
            if (!response.isSuccessful) return@read emptyList()
            val json = JSONObject(response.body.string())
            if (!json.optBoolean("status")) return@read emptyList()
            json.subtitleObjects("subtitles").mapNotNull { row ->
                val rawUrl = row.subtitleText("url") ?: return@mapNotNull null
                if (episode != null && episode > 0) {
                    val own = row.optInt("episode", -1)
                    if (own > 0 && own != episode) return@mapNotNull null
                    val from = row.optInt("episode_from", -1)
                    val to = row.optInt("episode_end", -1)
                    if (from > 0 && to >= from && episode !in from..to) return@mapNotNull null
                }
                val fullUrl = "https://dl.subdl.com${if (rawUrl.startsWith("/")) rawUrl else "/$rawUrl"}"
                val name = row.subtitleText("release_name") ?: row.subtitleText("fileName") ?: query
                OnlineSubtitle(
                    id = rawUrl,
                    name = name,
                    language = row.subtitleText("language") ?: language,
                    source = "SubDL",
                    downloadUrl = fullUrl,
                    hearingImpaired = row.optBoolean("hi") || row.optInt("hi") == 1,
                )
            }
        }
    }

    private suspend fun searchSubSource(
        query: String,
        imdbId: String?,
        season: Int?,
        episode: Int?,
        language: String,
        apiKey: String,
    ): List<OnlineSubtitle> {
        if (apiKey.isNotBlank()) {
            val url = "https://api.subsource.net/api/v1/movies/search".toHttpUrl().newBuilder().apply {
                if (!imdbId.isNullOrBlank()) {
                    addQueryParameter("searchType", "imdb")
                    addQueryParameter("imdb", if (imdbId.startsWith("tt")) imdbId else "tt$imdbId")
                } else {
                    addQueryParameter("searchType", "text")
                    addQueryParameter("q", query)
                }
            }.build()
            val movies = client.read(Request.Builder().url(url).header("X-API-Key", apiKey).build()) { resp ->
                if (!resp.isSuccessful) emptyList() else JSONObject(resp.body.string()).subtitleObjects("data")
            }
            if (movies.isEmpty()) return emptyList()
            val first = movies.first()
            val movieId = first.opt("movieId") ?: first.opt("id") ?: return emptyList()
            val subUrl = "https://api.subsource.net/api/v1/subtitles".toHttpUrl().newBuilder()
                .addQueryParameter("movieId", movieId.toString())
                .addQueryParameter("language", subSourceLanguage(language))
                .addQueryParameter("limit", "100")
                .build()
            return client.read(Request.Builder().url(subUrl).header("X-API-Key", apiKey).build()) { resp ->
                if (!resp.isSuccessful) return@read emptyList()
                val raw = JSONObject(resp.body.string()).opt("data")
                val arr = (raw as? JSONObject)?.optJSONArray("results") ?: (raw as? JSONArray) ?: return@read emptyList()
                (0 until arr.length()).mapNotNull { i ->
                    val s = arr.optJSONObject(i) ?: return@mapNotNull null
                    val rel = s.subtitleText("releaseInfo") ?: s.subtitleText("release_name") ?: s.subtitleText("file_name") ?: query
                    if (!matchesSeasonEpisode(rel, season, episode)) return@mapNotNull null
                    val subId = s.opt("subtitleId")?.toString() ?: s.opt("id")?.toString() ?: return@mapNotNull null
                    OnlineSubtitle(
                        id = subId,
                        name = rel,
                        language = language,
                        source = "SubSource",
                        downloadUrl = "https://api.subsource.net/api/v1/subtitles/$subId/download",
                        hearingImpaired = s.optBoolean("hearingImpaired") || s.optInt("hi") == 1,
                        headers = mapOf("X-API-Key" to apiKey),
                    )
                }
            }
        }

        val searchStr = imdbId?.takeIf(String::isNotBlank)?.let { if (it.startsWith("tt")) it else "tt$it" } ?: query
        if (searchStr.isBlank()) return emptyList()
        val payload = JSONObject().put("query", searchStr).put("includeSeasons", true).put("limit", 15)
            .toString().toRequestBody("application/json".toMediaType())
        val searchReq = Request.Builder()
            .url("https://api.subsource.net/v1/movie/search")
            .header("User-Agent", BROWSER_AGENT)
            .header("Accept", "application/json")
            .header("Referer", "https://subsource.net/")
            .header("Origin", "https://subsource.net/")
            .post(payload)
            .build()
        val found = client.read(searchReq) { resp ->
            if (!resp.isSuccessful) return@read emptyList()
            val obj = JSONObject(resp.body.string())
            if (!obj.optBoolean("success")) emptyList() else obj.subtitleObjects("results")
        }
        if (found.isEmpty()) return emptyList()
        val wantedTitle = if (imdbId.isNullOrBlank()) query.trim().lowercase(Locale.ROOT) else null
        val entry = found.firstOrNull { wantedTitle != null && it.subtitleText("title")?.trim()?.lowercase(Locale.ROOT) == wantedTitle }
            ?: found.first()
        val slug = entry.subtitleText("link")?.split('/')?.lastOrNull { it.isNotBlank() } ?: return emptyList()
        val listUrl = "https://api.subsource.net/v1/subtitles".toHttpUrl().newBuilder()
            .addPathSegment(slug)
            .apply {
                if (entry.subtitleText("type") == "tvseries" && season != null && season > 0) addPathSegment("season-$season")
            }
            .addQueryParameter("language", subSourceLanguage(language))
            .addQueryParameter("sort_by_date", "false")
            .build()
        val listReq = Request.Builder().url(listUrl)
            .header("User-Agent", BROWSER_AGENT)
            .header("Accept", "application/json")
            .header("Referer", "https://subsource.net/")
            .header("Origin", "https://subsource.net/")
            .build()
        return client.read(listReq) { resp ->
            if (!resp.isSuccessful) return@read emptyList()
            JSONObject(resp.body.string()).subtitleObjects("subtitles").mapNotNull { s ->
                val link = s.subtitleText("link") ?: return@mapNotNull null
                val release = s.subtitleText("release_info") ?: query
                if (episode != null && episode > 0) {
                    val tag = "E${episode.toString().padLeft(2, '0')}"
                    if (!release.contains(tag, ignoreCase = true)) return@mapNotNull null
                }
                OnlineSubtitle(
                    id = s.opt("id")?.toString() ?: link,
                    name = release,
                    language = language,
                    source = "SubSource",
                    downloadUrl = "",
                    hearingImpaired = s.optBoolean("hearing_impaired") || s.optInt("hearing_impaired") == 1,
                    headers = mapOf(
                        "User-Agent" to BROWSER_AGENT,
                        "Referer" to "https://subsource.net/",
                        "Origin" to "https://subsource.net/",
                    ),
                    mode = "subsource-keyless",
                    metaLink = link,
                )
            }
        }
    }

    private fun guessExtension(url: String, bytes: ByteArray): String {
        val path = url.substringBefore('?').lowercase(Locale.ROOT)
        for (ext in listOf("srt", "vtt", "ass", "ssa", "sub")) {
            if (path.endsWith(".$ext")) return ext
        }
        val head = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8)
        return when {
            head.contains("WEBVTT") -> "vtt"
            head.contains("[Script Info]") -> "ass"
            else -> "srt"
        }
    }

    private fun subSourceLanguage(tag: String): String = when (tag.lowercase(Locale.ROOT)) {
        "zh" -> "chinese_bg_code"
        "fa" -> "farsi_persian"
        "fil" -> "tagalog"
        else -> playerLanguages.firstOrNull { it.first == tag.lowercase(Locale.ROOT) }?.second?.lowercase(Locale.ROOT) ?: tag
    }

    private fun matchesSeasonEpisode(release: String, season: Int?, episode: Int?): Boolean {
        if (episode != null && episode > 0) {
            val epTag = "E${episode.toString().padLeft(2, '0')}"
            if (!release.contains(epTag, ignoreCase = true)) return false
        }
        if (season != null && season > 0) {
            val match = Regex("""\bs(\d{1,2})[\s._-]*e\d{1,3}\b""", RegexOption.IGNORE_CASE).find(release)
            if (match != null && match.groupValues[1].toIntOrNull() != season) return false
        }
        return true
    }

    companion object {
        private const val USER_AGENT = "Nuvora/2.9.0"
        private const val BROWSER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0.0.0 Safari/537.36"
    }
}

internal fun pickSubtitleEntry(
    entries: List<Pair<String, Int>>,
    season: Int?,
    episode: Int?,
    language: String?,
): String? {
    val allowed = setOf("srt", "vtt", "ass", "ssa")
    val subtitles = entries.filter { (name, _) -> name.substringAfterLast('.', "").lowercase(Locale.ROOT) in allowed }
    if (subtitles.isEmpty()) return null

    var pool = subtitles.filter { it.second >= 1024 }.ifEmpty { subtitles }
    if (episode != null && episode > 0) {
        val tagged = pool.mapNotNull { entry ->
            val tag = episodeTagOf(entry.first.substringAfterLast('/').substringAfterLast('\\')) ?: return@mapNotNull null
            entry to tag
        }
        val matching = tagged.filter { (_, tag) ->
            tag.second == episode && (season == null || season <= 0 || tag.first == null || tag.first == season)
        }.map { it.first }
        if (matching.isNotEmpty()) pool = matching
        else if (tagged.isNotEmpty()) return null
    }
    val wanted = languageCodeOf(language)
    if (wanted != null) {
        val inLang = pool.filter { (name, _) -> languageCodeOfTrack(name) == wanted }
        if (inLang.isNotEmpty()) pool = inLang
    }
    return pool.maxByOrNull { it.second }?.first
}

private fun episodeTagOf(name: String): Pair<Int?, Int>? {
    val text = name.lowercase(Locale.ROOT)
    Regex("""s(\d{1,2})[ ._-]*e(?:p(?:isode)?)?[ ._-]*(\d{1,3})(?!\d)""").find(text)?.let {
        return it.groupValues[1].toIntOrNull() to (it.groupValues[2].toIntOrNull() ?: return@let)
    }
    Regex("""season[ ._-]*(\d{1,2})[ ._,-]*episode[ ._-]*(\d{1,3})(?!\d)""").find(text)?.let {
        return it.groupValues[1].toIntOrNull() to (it.groupValues[2].toIntOrNull() ?: return@let)
    }
    Regex("""(?<!\d)(\d{1,2})x(\d{1,3})(?!\d)""").find(text)?.let {
        return it.groupValues[1].toIntOrNull() to (it.groupValues[2].toIntOrNull() ?: return@let)
    }
    Regex("""(?:^|[^a-z0-9])e(?:p(?:isode)?)?[ ._-]*(\d{1,3})(?!\d)""").find(text)?.let {
        return null to (it.groupValues[1].toIntOrNull() ?: return@let)
    }
    return null
}

private fun String.padLeft(length: Int, padChar: Char): String = padStart(length, padChar)

private fun JSONObject.subtitleText(key: String): String? = optString(key).takeIf { !isNull(key) && it.isNotBlank() }
private fun JSONObject.subtitleObjects(key: String): List<JSONObject> =
    optJSONArray(key)?.let { rows -> (0 until rows.length()).mapNotNull(rows::optJSONObject) }.orEmpty()
