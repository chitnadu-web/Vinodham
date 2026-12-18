package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal enum class SkipType(val label: String) {
    Intro("Skip intro"), Outro("Skip credits"), Recap("Skip recap"), Unknown("Skip"),
}
internal data class SkipSegment(val start: Double, val end: Double, val type: SkipType)

internal fun sanitizeSegments(raw: List<SkipSegment>, duration: Double?): List<SkipSegment> =
    raw.mapNotNull { segment ->
        if (!segment.start.isFinite() || !segment.end.isFinite() || segment.type == SkipType.Unknown) return@mapNotNull null
        val start = minOf(segment.start, segment.end).coerceAtLeast(0.0)
        val limit = duration?.takeIf { it > 0 } ?: Double.POSITIVE_INFINITY
        val end = maxOf(segment.start, segment.end).coerceAtMost(limit)
        if (end - start < 1.0) null else SkipSegment(start, end, segment.type)
    }.sortedBy(SkipSegment::start)

internal fun segmentAt(segments: List<SkipSegment>, positionMs: Long): SkipSegment? {
    val seconds = positionMs / 1000.0
    return segments.firstOrNull { seconds >= it.start && seconds < it.end }
}

internal data class SkipMedia(
    val isMovie: Boolean, val season: Int?, val episode: Int?, val imdbId: String?,
    val tmdbId: Int?, val syncData: Map<String, String>, val duration: Int?,
)

internal fun shouldOfferNextEpisode(position: Long, duration: Long, segments: List<SkipSegment>): Boolean {
    val remaining = duration - position
    return duration > 0 && remaining >= 0 && (remaining <= minOf(30_000L, duration / 5) ||
        remaining <= minOf(120_000L, duration / 5) &&
        segments.any { it.type == SkipType.Outro && position >= it.start * 1000 })
}

private class SkipCache<K, V>(private val limit: Int) {
    private val entries = LinkedHashMap<K, V>(16, 0.75f, true)
    @Synchronized fun get(key: K): V? = entries[key]
    @Synchronized fun put(key: K, value: V) {
        entries[key] = value
        if (entries.size > limit) entries.remove(entries.keys.first())
    }
}

internal object SkipServices {
    private data class Cached(val expires: Long, val segments: List<SkipSegment>)
    private val cache = SkipCache<String, Cached>(500)
    private val animeEpisodeIds = SkipCache<Pair<String, Int>, Map<Int, String>>(64)
    private val animeIdRequests = RequestCoalescer<Pair<String, Int>, Map<Int, String>>()
    private val client = NetworkResolver.builder().callTimeout(8, TimeUnit.SECONDS).build()
    @Volatile private var introRateUntil = 0L

    suspend fun forEpisode(item: SkipMedia, introDbEnabled: Boolean, animeSkipClient: String): List<SkipSegment> {
        val episode = item.episode?.takeIf { it > 0 }
        if (episode == null && !item.isMovie) return emptyList()
        val season = item.season?.takeIf { it >= 0 } ?: 1
        val anilist = sequenceOf("anilist", "anilistId", "anilist_id")
            .mapNotNull { item.syncData[it]?.toIntOrNull()?.takeIf { id -> id > 0 } }.firstOrNull()
        val primary = if (introDbEnabled) introDb(item.imdbId, season, episode) else emptyList()
        val fallback = if (introDbEnabled && primary.map(SkipSegment::type).toSet().size < 3) {
            theIntroDb(item, season, episode, version = 4)
                .ifEmpty { theIntroDb(item, season, episode, version = 2) }
        } else emptyList()
        val known = primary + fallback.filter { segment -> primary.none { it.type == segment.type } }
        if (episode == null || known.map(SkipSegment::type).toSet().size >= 3) return known
        return known + animeSkip(animeSkipClient, anilist, episode, item.duration?.times(60.0))
            .filter { segment -> known.none { it.type == segment.type } }
    }

    private suspend fun theIntroDb(item: SkipMedia, season: Int, episode: Int?, version: Int): List<SkipSegment> {
        val identifier = item.tmdbId?.takeIf { it > 0 }?.let { "tmdb_id" to it.toString() }
            ?: item.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }?.let { "imdb_id" to it }
            ?: return emptyList()
        return cached("theintrodb:$version:${identifier.first}:${identifier.second}:$season:$episode") {
            val url = "https://api.theintrodb.org/v$version/media".toHttpUrl().newBuilder()
                .addQueryParameter(identifier.first, identifier.second)
                .apply {
                    if (episode != null) {
                        addQueryParameter("season", season.toString())
                        addQueryParameter("episode", episode.toString())
                    }
                }.build()
            client.read(Request.Builder().url(url).build()) { response ->
                if (!response.isSuccessful) return@read emptyList()
                val json = JSONObject(response.body.string())
                listOf("intro" to SkipType.Intro, "recap" to SkipType.Recap, "credits" to SkipType.Outro)
                    .flatMap { (key, type) -> json.skipObjects(key).mapNotNull { it.toSkipSegment(type) } }
            }
        }
    }

    private suspend fun introDb(imdb: String?, season: Int, episode: Int?): List<SkipSegment> {
        if (imdb == null || !imdb.matches(Regex("tt[0-9]+"))) return emptyList()
        if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) < introRateUntil) return emptyList()
        return cached("intro:$imdb:$season:$episode") {
            val url = "https://api.introdb.app/segments".toHttpUrl().newBuilder()
                .addQueryParameter("imdb_id", imdb)
                .apply {
                    if (episode == null) addQueryParameter("is_movie", "true")
                    else {
                        addQueryParameter("season", season.toString())
                        addQueryParameter("episode", episode.toString())
                    }
                }.build()
            client.read(Request.Builder().url(url).build()) { response ->
                if (response.code == 429) {
                    val seconds = response.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: 60
                    introRateUntil = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) + seconds.coerceAtMost(300) * 1000
                }
                if (!response.isSuccessful) return@read emptyList()
                val json = JSONObject(response.body.string())
                listOf("intro" to SkipType.Intro, "recap" to SkipType.Recap, "outro" to SkipType.Outro).mapNotNull { (key, type) ->
                    if (json.optBoolean("no_$key") || (type == SkipType.Outro && json.optJSONObject("post_credits") != null)) null
                    else json.optJSONObject(key)?.toSkipSegment(type)
                }
            }
        }
    }

    private fun JSONObject.toSkipSegment(type: SkipType): SkipSegment? {
        val end = optDouble("end_ms").takeIf(Double::isFinite)?.div(1000.0) ?: optDouble("end_sec")
        val start = optDouble("start_ms").takeIf(Double::isFinite)?.div(1000.0)
            ?: optDouble("start_sec").takeIf(Double::isFinite)
            ?: if (has("start_ms") && isNull("start_ms") && end.isFinite()) 0.0 else return null
        if (!start.isFinite()) return null
        if (end.isFinite()) return SkipSegment(start, end, type)
        // The credits timestamp can be open-ended. The player caps it to the actual runtime.
        return if (type == SkipType.Outro) SkipSegment(start, Double.MAX_VALUE, type) else null
    }

    private suspend fun animeSkip(clientId: String, anilist: Int?, episode: Int, duration: Double?): List<SkipSegment> {
        if (clientId.isBlank() || anilist == null || anilist <= 0) return emptyList()
        return cached("anime:$clientId:$anilist:$episode:$duration") {
            val key = clientId to anilist
            val IDs = animeIdRequests.await(key) {
                animeEpisodeIds.get(key) ?: run {
                    val show = query(clientId, """query { findShowsByExternalId(service: ANILIST, serviceId: "$anilist") { id } }""")
                        ?.skipObjects("findShowsByExternalId")?.firstOrNull()?.skipText("id") ?: return@await emptyMap()
                    val mapped = query(clientId, """query { findEpisodesByShowId(showId: ${JSONObject.quote(show)}) { id number } }""")
                        ?.skipObjects("findEpisodesByShowId").orEmpty().mapNotNull { row ->
                            val number = row.optString("number").toDoubleOrNull()?.takeIf { it > 0 && it == it.toInt().toDouble() }
                            val id = row.skipText("id")
                            if (number != null && id != null) number.toInt() to id else null
                        }.toMap()
                    if (mapped.isNotEmpty()) animeEpisodeIds.put(key, mapped)
                    mapped
                }
            }
            val episodeId = IDs[episode] ?: return@cached emptyList()
            val timestamps = query(clientId, """query { findTimestampsByEpisodeId(episodeId: ${JSONObject.quote(episodeId)}) { at type { name } } }""")
                ?.skipObjects("findTimestampsByEpisodeId").orEmpty().filter { it.optDouble("at").isFinite() }.sortedBy { it.optDouble("at") }
            timestamps.mapIndexedNotNull { index, point ->
                val type = when (point.optJSONObject("type")?.skipText("name")?.lowercase()) {
                    "intro", "new intro", "mixed intro" -> SkipType.Intro
                    "credits", "ending", "new credits", "mixed credits" -> SkipType.Outro
                    "preview", "recap" -> SkipType.Recap
                    else -> return@mapIndexedNotNull null
                }
                val start = point.optDouble("at")
                val end = timestamps.getOrNull(index + 1)?.optDouble("at") ?: duration ?: (start + 85.0)
                SkipSegment(start, end, type)
            }
        }
    }

    private suspend fun cached(key: String, work: suspend () -> List<SkipSegment>): List<SkipSegment> {
        val now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        cache.get(key)?.takeIf { it.expires > now }?.let { return it.segments }
        val data = try { sanitizeSegments(work(), null) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
        cache.put(key, Cached(now + if (data.isEmpty()) 300_000L else 3_600_000L, data))
        return data
    }

    private suspend fun query(clientId: String, graph: String): JSONObject? {
        val payload = JSONObject().put("query", graph).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("https://api.anime-skip.com/graphql").header("X-Client-ID", clientId).post(payload).build()
        return client.read(request) { response ->
            if (!response.isSuccessful) null else JSONObject(response.body.string()).optJSONObject("data")
        }
    }
}

private fun JSONObject.skipObjects(key: String): List<JSONObject> {
    val rows = optJSONArray(key) ?: return emptyList()
    return (0 until rows.length()).mapNotNull(rows::optJSONObject)
}

private fun JSONObject.skipText(key: String): String? =
    optString(key).takeIf { it.isNotBlank() && !isNull(key) }
