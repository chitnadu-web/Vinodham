package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun MediaItem.animeProgress(tracker: AnimeTracker): AnimeProgress? =
    if (kind in setOf(MediaKind.movie, MediaKind.anime, MediaKind.series)) {
        animeProgress(syncData, kind == MediaKind.movie, playbackSeason, playbackEpisode, tracker)
    } else null

internal class AnimeTrackingAccounts(private val secure: TrackerTokenStore) {
    private val client = AppNetwork.builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(9, TimeUnit.SECONDS).build()
    private val accountChanges = Mutex()
    private val writes = Mutex()
    private val watch = AnimeWatchSync({ credentials(it) }, { tracker, expected, value ->
        accountChanges.withLock {
            if (credentials(tracker)?.text("access_token") != expected) false
            else { storeLocked(tracker, value); true }
        }
    })
    private val connected = MutableStateFlow(AnimeTracker.entries.filter { credentials(it) != null }.toSet())
    val sessions = connected.asStateFlow()

    fun clientId(tracker: AnimeTracker): String = savedClientId(credentials(tracker)?.text("client_id"), when (tracker) {
        AnimeTracker.AniList -> BuildConfig.ANILIST_CLIENT_ID
        AnimeTracker.Mal -> BuildConfig.MAL_CLIENT_ID
    })

    suspend fun connectAniList(clientId: String, pin: String) {
        val token = pin.trim().takeIf { it.length in 20..4096 && it.none(Char::isWhitespace) }
            ?: throw IOException("Enter the access token shown by AniList")
        val viewer = aniList(token, "query { Viewer { id } }")?.optJSONObject("Viewer")
        if ((viewer?.optInt("id") ?: 0) <= 0) throw IOException("AniList could not validate this token")
        store(AnimeTracker.AniList, JSONObject().put("access_token", token).put("client_id", clientId))
    }

    suspend fun connectMal(attempt: MalAuthorization, address: String, secret: String) {
        val code = attempt.code(address) ?: throw IOException("MyAnimeList returned an invalid sign-in response")
        val body = FormBody.Builder().add("grant_type", "authorization_code").add("client_id", attempt.clientId)
            .add("code", code).add("code_verifier", attempt.verifier).add("redirect_uri", malRedirect)
        if (secret.isNotBlank()) body.add("client_secret", secret)
        val token = malToken(body.build()) ?: throw IOException("MyAnimeList declined the token exchange")
        store(AnimeTracker.Mal, token.put("client_id", attempt.clientId).put("client_secret", secret))
    }

    suspend fun verify(tracker: AnimeTracker) {
        val valid = when (tracker) {
            AnimeTracker.AniList -> credentials(tracker)?.text("access_token")?.let {
                (aniList(it, "query { Viewer { id } }")?.optJSONObject("Viewer")?.optInt("id") ?: 0) > 0
            } == true
            AnimeTracker.Mal -> watch.verifyMal()
        }
        if (!valid) throw IOException("${tracker.label} could not verify this account.")
    }

    suspend fun disconnect(tracker: AnimeTracker) = accountChanges.withLock { storeLocked(tracker, null) }

    suspend fun markWatched(item: MediaItem) {
        writes.withLock {
            for (tracker in connected.value) {
                val progress = item.animeProgress(tracker) ?: continue
                try {
                    watch.update(tracker, progress)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: IOException) { /* The device's playback history remains available. */ }
            }
        }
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
        return reply?.takeIf { code in 200..299 && tokenLooksUsable(it.text("access_token")) }
    }

    private suspend fun read(request: Request): Pair<Int, JSONObject?> = client.read(request) { response ->
        if (!response.isSuccessful) return@read response.code to null
        val source = response.body.source()
        source.request(262145)
        if (source.buffer.size > 262144) throw IOException("Tracking response was too large")
        response.code to runCatching { JSONObject(source.readUtf8()) }.getOrNull()
    }

    private fun credentials(tracker: AnimeTracker): JSONObject? =
        secure.read("anime_token_" + tracker.name)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private suspend fun store(tracker: AnimeTracker, value: JSONObject) = accountChanges.withLock { storeLocked(tracker, value) }

    private suspend fun storeLocked(tracker: AnimeTracker, value: JSONObject?) = withContext(Dispatchers.IO) {
        secure.write("anime_token_" + tracker.name, value?.toString())
        connected.value = if (value == null) connected.value - tracker else connected.value + tracker
    }
}

private fun tokenLooksUsable(value: String?): Boolean =
    value != null && value.length in 1..4096 && value.none(Char::isWhitespace)
