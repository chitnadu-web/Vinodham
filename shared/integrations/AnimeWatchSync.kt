package com.devxrohan.nuvora

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class AnimeTracker(val label: String) { AniList("AniList"), Mal("MyAnimeList") }

internal fun animeProgress(syncData: Map<String, String>, movie: Boolean, season: Int?, episode: Int?, tracker: AnimeTracker): AnimeProgress? {
    val keys = if (tracker == AnimeTracker.AniList) listOf("anilist", "anilistId", "anilist_id") else listOf("mal", "malId", "mal_id", "myanimelist")
    val id = syncData.entries.asSequence().filter { (key, _) -> keys.any { key.equals(it, true) } }
        .mapNotNull { (_, value) -> value.toIntOrNull()?.takeIf { it > 0 } }.distinct().toList().singleOrNull() ?: return null
    if (movie) return AnimeProgress(id, null, true)
    if (season != null && season != 1) return null
    return episode?.takeIf { it > 0 }?.let { AnimeProgress(id, it, false) }
}

internal class AnimeWatchSync(
    private val credentials: suspend (AnimeTracker) -> JSONObject?,
    private val replace: suspend (AnimeTracker, String, JSONObject) -> Boolean,
) {
    private val client = NetworkResolver.builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(9, TimeUnit.SECONDS).build()
    private val refreshLock = Mutex()

    suspend fun verifyMal(): Boolean {
        val initial = credentials(AnimeTracker.Mal) ?: return false
        val access = initial.animeText("access_token") ?: return false
        suspend fun user(token: String) = read(Request.Builder().url("https://api.myanimelist.net/v2/users/@me")
            .header("Authorization", "Bearer $token").build())
        var reply = user(access)
        if (reply.first == 401) {
            val refreshed = refreshMal(initial) ?: return false
            reply = user(refreshed)
        }
        return reply.first in 200..299 && (reply.second?.optInt("id") ?: 0) > 0
    }

    suspend fun update(tracker: AnimeTracker, target: AnimeProgress): Boolean = when (tracker) {
        AnimeTracker.AniList -> updateAniList(target)
        AnimeTracker.Mal -> updateMal(target)
    }

    private suspend fun updateAniList(progress: AnimeProgress): Boolean {
        val token = credentials(AnimeTracker.AniList)?.animeText("access_token") ?: return true
        val variables = JSONObject().put("id", progress.id)
        val media = aniList(token, "query (\$id: Int) { Media(id: \$id, type: ANIME) { episodes format mediaListEntry { progress status } } }", variables)
            ?.optJSONObject("Media") ?: return false
        if (progress.movie && media.animeText("format") != "MOVIE") return true
        val entry = media.optJSONObject("mediaListEntry")
        val watched = entry?.optInt("progress") ?: 0
        val limit = media.optInt("episodes")
        val episode = nextAnimeProgress(progress, watched, limit, entry?.animeText("status") == "COMPLETED") ?: return true
        variables.put("progress", episode)
        val status = if (progress.movie) "COMPLETED" else if (entry == null) "CURRENT" else null
        if (status != null) variables.put("status", status)
        if (credentials(AnimeTracker.AniList)?.animeText("access_token") != token) return true
        return aniList(token, "mutation (\$id: Int, \$progress: Int, \$status: MediaListStatus) { SaveMediaListEntry(mediaId: \$id, progress: \$progress, status: \$status) { id } }", variables) != null
    }

    private suspend fun updateMal(progress: AnimeProgress): Boolean {
        val initial = credentials(AnimeTracker.Mal) ?: return true
        var access = initial.animeText("access_token") ?: return true
        val url = "https://api.myanimelist.net/v2/anime/" + progress.id
        val info = Request.Builder().url(url + "?fields=media_type,num_episodes,my_list_status")
        var reply = read(info.header("Authorization", "Bearer " + access).build())
        if (reply.first == 401) {
            access = refreshMal(initial) ?: return false
            reply = read(info.header("Authorization", "Bearer " + access).build())
        }
        if (reply.first !in 200..299) return reply.first in 400..499 && reply.first !in setOf(408, 429)
        val body = reply.second ?: return true
        if (progress.movie && body.animeText("media_type") != "movie") return true
        val entry = body.optJSONObject("my_list_status")
        val limit = body.optInt("num_episodes")
        val watched = entry?.optInt("num_episodes_watched") ?: 0
        val episode = nextAnimeProgress(progress, watched, limit, entry?.animeText("status") == "completed") ?: return true
        val fields = FormBody.Builder().add("num_watched_episodes", episode.toString())
        if (progress.movie) fields.add("status", "completed") else if (entry == null) fields.add("status", "watching")
        if (credentials(AnimeTracker.Mal)?.animeText("access_token") != access) return true
        return read(Request.Builder().url(url + "/my_list_status").header("Authorization", "Bearer " + access)
            .patch(fields.build()).build()).first in 200..299
    }

    private suspend fun refreshMal(initial: JSONObject): String? = refreshLock.withLock {
        val active = credentials(AnimeTracker.Mal) ?: return@withLock null
        if (active.animeText("access_token") != initial.animeText("access_token")) return@withLock null
        val refresh = active.animeText("refresh_token") ?: return@withLock null
        val clientId = active.animeText("client_id") ?: return@withLock null
        val secret = active.animeText("client_secret").orEmpty()
        val body = FormBody.Builder().add("grant_type", "refresh_token").add("client_id", clientId)
            .add("refresh_token", refresh)
        if (secret.isNotBlank()) body.add("client_secret", secret)
        val token = malToken(body.build()) ?: return@withLock null
        if (token.animeText("refresh_token") == null) token.put("refresh_token", refresh)
        if (!replace(AnimeTracker.Mal, active.animeText("access_token").orEmpty(),
            token.put("client_id", clientId).put("client_secret", secret))) return@withLock null
        token.animeText("access_token")
    }

    private suspend fun aniList(token: String, query: String, arguments: JSONObject? = null): JSONObject? {
        val body = JSONObject().put("query", query).put("variables", arguments)
        val (code, reply) = read(Request.Builder().url("https://graphql.anilist.co")
            .header("Authorization", "Bearer " + token)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build())
        return reply?.takeIf { code in 200..299 && it.optJSONArray("errors")?.length().let { count -> count == null || count == 0 } }
            ?.optJSONObject("data")
    }

    private suspend fun malToken(body: FormBody): JSONObject? {
        val (code, reply) = read(Request.Builder().url("https://myanimelist.net/v1/oauth2/token").post(body).build())
        return reply?.takeIf { code in 200..299 && tokenLooksUsable(it.animeText("access_token")) }
    }

    private suspend fun read(request: Request): Pair<Int, JSONObject?> = client.read(request) { response ->
        if (!response.isSuccessful) return@read response.code to null
        val source = response.body.source()
        source.request(262145)
        if (source.buffer.size > 262144) throw IOException("Tracking response was too large")
        response.code to runCatching { JSONObject(source.readUtf8()) }.getOrNull()
    }

}

private fun tokenLooksUsable(value: String?): Boolean =
    value != null && value.length in 1..4096 && value.none(Char::isWhitespace)

private fun JSONObject.animeText(name: String): String? = optString(name).takeIf { !isNull(name) && it.isNotBlank() }
