package com.devxrohan.nuvora

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class Tracker(val label: String) { Trakt("Trakt"), Simkl("SIMKL") }
internal data class TrackerCredentials(val clientId: String, val secret: String = "")
internal data class DeviceCode(val verificationUrl: String, val userCode: String, val tokenCode: String,
                               val intervalSeconds: Long, val expiresAtElapsed: Long)

internal class TrackingAccounts(context: Context) {
    private data class Reply(val status: Int, val json: JSONObject)
    private val secure = TrackerTokenStore(context)
    val anime = AnimeTrackingAccounts(secure)
    val debrid = DebridService({ secure.read("debrid_account") }, { secure.write("debrid_account", it) })
    private val outbox = TrackingOutbox(context)
    private val client = AppNetwork.builder().callTimeout(15, TimeUnit.SECONDS).build()
    private val simklUserAgent = "Nuvora/${BuildConfig.VERSION_NAME}"
    private val progressClient by lazy {
        AppNetwork.builder().followRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()
    }
    private val refresh = Mutex()
    private val sessionWrites = Mutex()
    private val traktRevision = MutableStateFlow(0L)
    val traktSessionRevision = traktRevision.asStateFlow()
    private val delivery = Mutex()
    private val simklWatchingSessions = LinkedHashSet<String>()
    private val connected = MutableStateFlow(Tracker.entries.filter { token(it) != null }.toSet())
    val sessions = connected.asStateFlow()

    fun credentials(service: Tracker): TrackerCredentials {
        val value = secure.read("client_${service.name}")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val clientId = when (service) {
            Tracker.Trakt -> SyncClientDefaults.traktClientId
            Tracker.Simkl -> SyncClientDefaults.simklClientId
        }
        return TrackerCredentials(savedClientId(value?.text("id"), clientId), value?.text("secret").orEmpty())
    }

    suspend fun saveCredentials(service: Tracker, credentials: TrackerCredentials) = withContext(Dispatchers.IO) {
        secure.write("client_${service.name}", JSONObject().put("id", credentials.clientId.trim())
            .put("secret", credentials.secret.trim()).toString())
    }

    suspend fun disconnect(service: Tracker) {
        disconnectIfCurrent(service, expectedAccess = null)
    }

    private suspend fun disconnectIfCurrent(service: Tracker, expectedAccess: String?) {
        val removed = withContext(Dispatchers.IO) {
            sessionWrites.withLock {
                if (expectedAccess != null && token(service)?.text("access_token") != expectedAccess) return@withLock false
                secure.write("token_${service.name}", null)
                if (service == Tracker.Trakt) traktRevision.value++
                connected.value = connected.value - service
                true
            }
        }
        if (removed) outbox.drop(service)
    }

    suspend fun verify(service: Tracker) {
        val credentials = credentials(service)
        suspend fun fetch(access: String): Reply {
            val request = when (service) {
                Tracker.Trakt -> Request.Builder().url("https://api.trakt.tv/users/settings")
                    .header("trakt-api-version", "2").header("trakt-api-key", credentials.clientId)
                Tracker.Simkl -> Request.Builder().url("https://api.simkl.com/users/settings")
                    .header("User-Agent", simklUserAgent)
                    .header("simkl-api-key", credentials.clientId)
            }
            return execute(request.header("Authorization", "Bearer $access").build())
        }
        val access = if (service == Tracker.Trakt) activeTraktToken(credentials)
            else token(service)?.text("access_token")
        if (access == null) throw IOException("Sign in again to verify this account.")
        var reply = fetch(access)
        if (service == Tracker.Trakt && reply.status == 401) {
            val renewed = activeTraktToken(credentials, invalidToken = access)
                ?: throw IOException("Trakt authorization expired. Sign in again.")
            reply = fetch(renewed)
        }
        if (reply.status !in 200..299 || reply.json.optJSONObject("user") == null) {
            throw IOException("${service.label} account check failed (HTTP ${reply.status}).")
        }
    }

    suspend fun requestCode(service: Tracker, credentials: TrackerCredentials): DeviceCode {
        require(credentials.clientId.isNotBlank()) { "A client ID is required" }
        if (service == Tracker.Trakt) require(credentials.secret.isNotBlank()) { "A client secret is required" }
        val reply = when (service) {
            Tracker.Trakt -> post("https://auth.trakt.tv/oauth/device/code", JSONObject().put("client_id", credentials.clientId))
            Tracker.Simkl -> simklPin(credentials.clientId)
        }
        if (reply.status !in 200..299) throw IOException("${service.label} returned HTTP ${reply.status}")
        val userCode = reply.json.getString("user_code")
        val web = trackerVerificationUrl(service, reply.json.optString("verification_url"))
            ?: throw IOException("Invalid verification URL")
        return DeviceCode(web, userCode, reply.json.optString("device_code", userCode),
            reply.json.optLong("interval", 5).coerceIn(1, 30),
            SystemClock.elapsedRealtime() + reply.json.optLong("expires_in", 300).coerceIn(30, 900) * 1000)
    }

    suspend fun authorize(service: Tracker, credentials: TrackerCredentials, code: DeviceCode) {
        var interval = code.intervalSeconds
        while (SystemClock.elapsedRealtime() < code.expiresAtElapsed) {
            delay(interval * 1000)
            val reply = when (service) {
                Tracker.Trakt -> post("https://auth.trakt.tv/oauth/device/token",
                    JSONObject().put("code", code.tokenCode).put("client_id", credentials.clientId).put("client_secret", credentials.secret))
                Tracker.Simkl -> simklPin(credentials.clientId, code.userCode)
            }
            if (reply.status in 200..299 && reply.json.text("access_token") != null) {
                store(service, reply.json, expectedAccess = null)
                return
            }
            if (reply.status == 429) interval = (interval + 5).coerceAtMost(45)
            if (reply.status in setOf(404, 409, 410, 418)) throw IOException("${service.label} ended this sign-in request")
        }
        throw IOException("This sign-in code expired")
    }

    suspend fun trackPlayback(item: MediaItem, action: String, progress: Double, session: String) {
        if (!item.standardTrackingTargetValid() || !progress.isFinite()) return
        val traktTarget = item.trackingIds().length() > 0
        if (action == "start" || action == "pause") {
            delivery.withLock {
                if (traktTarget && Tracker.Trakt in connected.value) {
                    try { traktScrobble(action, item, progress) } catch (_: IOException) { }
                }
                if (action == "start" && Tracker.Simkl in connected.value && session !in simklWatchingSessions &&
                    sendSimkl(item, watching = true)
                ) {
                    simklWatchingSessions += session
                    if (simklWatchingSessions.size > 100) simklWatchingSessions.remove(simklWatchingSessions.first())
                }
            }
            return
        }
        val operation = when (action) {
            "stop" -> TrackingOperation.Stop
            "watched" -> TrackingOperation.Watched
            else -> return
        }
        val services = connected.value.filter {
            when (it) {
                Tracker.Trakt -> traktTarget
                Tracker.Simkl -> operation == TrackingOperation.Watched
            }
        }.toSet()
        if (services.isEmpty()) return
        outbox.enqueue(TrackingWrite(
            "${operation.name}:$session:${item.playbackSeason}:${item.playbackEpisode}:${item.url}", operation, item,
            progress.coerceIn(0.0, 1.0), services, System.currentTimeMillis(),
        ))
    }

    suspend fun syncPending() = outbox.run { event, service ->
        delivery.withLock {
            if (service !in connected.value) true
            else when (service) {
                Tracker.Trakt -> traktScrobble("stop", event.item,
                    if (event.operation == TrackingOperation.Watched) 1.0 else event.progress)
                Tracker.Simkl -> sendSimkl(event.item, watching = false)
            }
        }
    }

    suspend fun playbackProgress(): List<SyncProgressItem> {
        if (Tracker.Trakt !in connected.value) return emptyList()
        val revision = traktRevision.value
        val credentials = credentials(Tracker.Trakt)
        if (credentials.clientId.isBlank()) return emptyList()
        val endpoint = "https://api.trakt.tv/sync/playback".toHttpUrl().newBuilder()
            .addQueryParameter("limit", "50").addQueryParameter("extended", "full").build()
        suspend fun request(token: String): Pair<Int, List<SyncProgressItem>> {
            val query = Request.Builder().url(endpoint).header("Authorization", "Bearer $token")
                .header("trakt-api-key", credentials.clientId).header("trakt-api-version", "2").build()
            return progressClient.read(query) { response ->
                if (response.code != 200) return@read response.code to emptyList()
                val bytes = response.body.source()
                if (bytes.request(512L * 1024 + 1)) throw IOException("Playback progress response is too large")
                val rows = JSONArray(bytes.readUtf8())
                response.code to (0 until minOf(rows.length(), 50)).mapNotNull { index ->
                    rows.optJSONObject(index)?.let(::parseTraktProgress)
                }
            }
        }

        val first = activeTraktToken(credentials) ?: return emptyList()
        val reply = request(first)
        val result = if (reply.first != 401) reply else {
            val refreshed = activeTraktToken(credentials, invalidToken = first) ?: return emptyList()
            request(refreshed)
        }
        if (result.first != 200) throw IOException("Trakt playback sync returned HTTP ${result.first}")
        return if (Tracker.Trakt in connected.value && revision == traktRevision.value) result.second else emptyList()
    }

    private suspend fun sendSimkl(item: MediaItem, watching: Boolean): Boolean {
        val access = token(Tracker.Simkl)?.text("access_token") ?: return false
        val clientId = credentials(Tracker.Simkl).clientId
        if (clientId.isBlank()) return false
        val endpoint = if (watching) "add-to-list" else "history"
        return post(
            "https://api.simkl.com/sync/$endpoint", item.simklPayload(watching),
            mapOf("Authorization" to "Bearer $access", "simkl-api-key" to clientId, "User-Agent" to simklUserAgent),
        ).status in 200..299
    }

    private suspend fun traktScrobble(action: String, item: MediaItem, progress: Double): Boolean {
        if (!item.trackingTargetValid()) return false
        val credentials = credentials(Tracker.Trakt)
        if (credentials.clientId.isBlank()) return false
        val ids = item.trackingIds()
        val fields = JSONObject().put("progress", (progress * 100).coerceIn(0.0, 100.0))
        if (item.kind in setOf(MediaKind.series, MediaKind.anime)) {
            val season = item.playbackSeason ?: return false
            val episode = item.playbackEpisode ?: return false
            fields.put("show", JSONObject().put("ids", ids))
                .put("episode", JSONObject().put("season", season).put("number", episode))
        } else if (item.kind == MediaKind.movie) fields.put("movie", JSONObject().put("ids", ids))
        else return false

        suspend fun send(token: String) = post("https://api.trakt.tv/scrobble/$action", fields,
            mapOf("Authorization" to "Bearer $token", "trakt-api-version" to "2", "trakt-api-key" to credentials.clientId))
        val first = activeTraktToken(credentials) ?: return false
        val reply = send(first)
        if (reply.status != 401) return reply.status in 200..299
        val renewed = activeTraktToken(credentials, invalidToken = first) ?: return false
        return send(renewed).status in 200..299
    }

    private suspend fun activeTraktToken(credentials: TrackerCredentials, invalidToken: String? = null): String? = refresh.withLock {
        val previous = token(Tracker.Trakt) ?: return@withLock null
        val access = previous.text("access_token") ?: return@withLock null
        val expiration = previous.optLong("expires_at")
        if ((expiration == 0L || expiration > System.currentTimeMillis() + 60_000) && invalidToken != access) return@withLock access
        val renewal = previous.text("refresh_token") ?: return@withLock null
        val answer = post("https://auth.trakt.tv/oauth/token", JSONObject().put("refresh_token", renewal)
            .put("client_id", credentials.clientId).put("client_secret", credentials.secret)
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token"))
        if (answer.status in 200..299 && answer.json.text("access_token") != null) {
            if (answer.json.text("refresh_token") == null) answer.json.put("refresh_token", renewal)
            if (store(Tracker.Trakt, answer.json, expectedAccess = access)) answer.json.text("access_token") else null
        } else {
            if (answer.status == 400 || answer.status == 401) disconnectIfCurrent(Tracker.Trakt, expectedAccess = access)
            null
        }
    }

    private fun token(service: Tracker): JSONObject? = secure.read("token_${service.name}")
        ?.let { runCatching { JSONObject(it) }.getOrNull() }

    private suspend fun store(service: Tracker, payload: JSONObject, expectedAccess: String?): Boolean =
        withContext(Dispatchers.IO) {
            sessionWrites.withLock {
                if (expectedAccess != null && token(service)?.text("access_token") != expectedAccess) return@withLock false
                val expires = payload.optLong("expires_in")
                if (expires > 0) {
                    val origin = payload.optLong("created_at").takeIf { it > 0 }?.times(1000) ?: System.currentTimeMillis()
                    payload.put("expires_at", origin + expires * 1000)
                }
                secure.write("token_${service.name}", payload.toString())
                if (service == Tracker.Trakt && expectedAccess == null) traktRevision.value++
                connected.value = connected.value + service
                true
            }
        }

    private suspend fun simklPin(clientId: String, code: String? = null): Reply {
        val url = "https://api.simkl.com/oauth/pin".toHttpUrl().newBuilder().apply {
            if (code != null) addPathSegment(code)
            addQueryParameter("client_id", clientId)
            addQueryParameter("app-name", "nuvora")
            addQueryParameter("app-version", BuildConfig.VERSION_NAME)
        }.build()
        return execute(Request.Builder().url(url).header("User-Agent", simklUserAgent).build())
    }

    private suspend fun post(url: String, data: JSONObject, headers: Map<String, String> = emptyMap()): Reply =
        execute(Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.post(data.toString().toRequestBody("application/json".toMediaType())).build())

    private suspend fun execute(request: Request): Reply = client.read(request) { response ->
        val body = response.body.string()
        Reply(response.code, runCatching { JSONObject(body) }.getOrDefault(JSONObject()))
    }
}
