package com.devxrohan.nuvora

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal enum class DebridProvider(val label: String, val base: String) {
    Real("Real-Debrid", "https://api.real-debrid.com/rest/1.0"),
    All("AllDebrid", "https://api.alldebrid.com"),
}

internal data class DebridAccount(val provider: DebridProvider, val username: String)
private data class DebridCredentials(val account: DebridAccount, val key: String)
internal data class DebridFile(val file: TorrentMediaFile, val remoteId: Int? = null, val link: String? = null)

internal class DebridService(private val readAccount: () -> String?, private val writeAccount: (String?) -> Unit) {
    private val client = NetworkResolver.builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()
    private val changes = Mutex()
    private val resolving = Mutex()
    private val stored = MutableStateFlow(load())
    private val summary = MutableStateFlow(stored.value?.account)
    val account = summary.asStateFlow()

    suspend fun connect(provider: DebridProvider, apiKey: String) = changes.withLock {
        val key = apiKey.trim()
        if (key.length !in 8..512 || key.any { it !in '!'..'~' }) throw IOException("Enter a valid API key")
        val credentials = DebridCredentials(DebridAccount(provider, provider.label), key)
        val name = verifiedUsername(credentials)
        val verified = credentials.copy(account = DebridAccount(provider, name))
        withContext(Dispatchers.IO) {
            writeAccount(JSONObject().put("provider", provider.name).put("name", name).put("key", key).toString())
        }
        stored.value = verified
        summary.value = verified.account
    }

    suspend fun verify() {
        val session = stored.value ?: throw IOException("Connect a debrid account first.")
        verifiedUsername(session)
    }

    private suspend fun verifiedUsername(credentials: DebridCredentials): String {
        val real = credentials.account.provider == DebridProvider.Real
        val response = api(credentials, if (real) "/user" else "/v4/user")
            ?: throw IOException("Account verification failed.")
        val user = if (real) response else response.optJSONObject("user")
        return user?.debridText("username")?.take(80) ?: throw IOException("The service could not verify this account.")
    }

    suspend fun disconnect() = changes.withLock {
        withContext(Dispatchers.IO) { writeAccount(null) }
        stored.value = null
        summary.value = null
    }

    suspend fun resolve(magnet: String, season: Int?, episode: Int?): String? {
        val selection = TorrentSelection.fromMagnet(magnet) ?: return null
        val session = stored.value ?: return null
        return withTimeoutOrNull(12_000L) {
            resolving.withLock {
                if (stored.value !== session) return@withLock null
                val link = when (session.account.provider) {
                    DebridProvider.Real -> resolveReal(session, magnet, selection, season, episode)
                    DebridProvider.All -> resolveAll(session, magnet, selection, season, episode)
                }
                if (stored.value === session) safeDebridUrl(link) else null
            }
        }
    }

    private suspend fun resolveReal(
        session: DebridCredentials, magnet: String, selection: TorrentSelection, season: Int?, episode: Int?,
    ): String? {
        val id = api(session, "/torrents/addMagnet", form("magnet", magnet))?.debridText("id")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: return null
        var selectedFile = false
        repeat(6) {
            val info = api(session, "/torrents/info/$id") ?: return null
            if (normalizeTorrentInfoHash(info.optString("hash")) != selection.infoHash) return null
            when (info.debridText("status")) {
                "magnet_error", "error", "virus", "dead" -> return null
                "downloaded" -> if (selectedFile) {
                    val hosted = safeDebridUrl(info.optJSONArray("links")?.takeIf { it.length() == 1 }?.optString(0))
                        ?: return null
                    return api(session, "/unrestrict/link", form("link", hosted))?.debridText("download")
                }
                "waiting_files_selection" -> if (!selectedFile) {
                    val files = info.debridObjects("files").mapIndexedNotNull { index, row ->
                        val remoteId = row.optInt("id", -1).takeIf { it > 0 } ?: return@mapIndexedNotNull null
                        val name = row.debridText("path")?.substringAfterLast('/') ?: return@mapIndexedNotNull null
                        DebridFile(TorrentMediaFile(index, name, row.optLong("bytes", 0)), remoteId = remoteId)
                    }
                    val choice = chooseDebridFile(files, selection.fileIndex, season, episode)?.remoteId ?: return null
                    if (api(session, "/torrents/selectFiles/$id", form("files", choice.toString())) == null) return null
                    selectedFile = true
                }
            }
            delay(1_350)
        }
        return null
    }

    private suspend fun resolveAll(
        session: DebridCredentials, magnet: String, selection: TorrentSelection, season: Int?, episode: Int?,
    ): String? {
        val upload = api(session, "/v4/magnet/upload", form("magnets[]", magnet))
            ?.debridObjects("magnets")?.singleOrNull() ?: return null
        if (normalizeTorrentInfoHash(upload.optString("hash")) != selection.infoHash) return null
        val id = upload.optLong("id").takeIf { it > 0 } ?: return null
        repeat(6) {
            val response = api(session, "/v4.1/magnet/status", form("id", id.toString())) ?: return null
            val status = response.debridObjects("magnets").firstOrNull { it.optLong("id") == id }
                ?: response.optJSONObject("magnets")?.takeIf { it.optLong("id") == id } ?: return null
            val code = status.optInt("statusCode", -1)
            if (code >= 5) return null
            if (code == 4) {
                val files = allDebridFiles(status.optJSONArray("files"))
                // File trees do not expose original magnet indices. Use peers for an ambiguous explicit index.
                if (selection.fileIndex != null && (selection.fileIndex != 0 || files.size != 1)) return null
                val choice = chooseDebridFile(files, null, season, episode)?.link ?: return null
                val hosted = safeDebridUrl(choice) ?: return null
                return api(session, "/v4/link/unlock", form("link", hosted))?.debridText("link")
            }
            delay(1_350)
        }
        return null
    }

    private suspend fun api(session: DebridCredentials, path: String, body: FormBody? = null): JSONObject? {
        if (stored.value !== session && path !in setOf("/user", "/v4/user")) return null
        val request = Request.Builder().url(session.account.provider.base + path)
            .header("Authorization", "Bearer " + session.key)
            .header("User-Agent", "Nuvora")
            .apply { if (body != null) post(body) }.build()
        return client.read(request) { reply ->
            if (!reply.isSuccessful) return@read null
            if (reply.code == 204) return@read JSONObject()
            val source = reply.body.source()
            source.request(1_048_577L)
            if (source.buffer.size > 1_048_576L) return@read null
            val payload = runCatching { JSONObject(source.readUtf8()) }.getOrNull() ?: return@read null
            if (session.account.provider == DebridProvider.Real) payload
            else payload.takeIf { it.debridText("status") == "success" }?.optJSONObject("data")
        }
    }

    private fun load(): DebridCredentials? = runCatching {
        val json = readAccount()?.let(::JSONObject) ?: return null
        val provider = DebridProvider.valueOf(json.getString("provider"))
        val key = json.debridText("key") ?: return null
        DebridCredentials(DebridAccount(provider, json.debridText("name") ?: provider.label), key)
    }.getOrNull()
}

private fun form(key: String, value: String): FormBody = FormBody.Builder().add(key, value).build()

internal fun safeDebridUrl(address: String?): String? = address?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.port == 443 &&
        it.host.contains('.') && it.host.any(Char::isLetter) &&
        !it.host.endsWith(".local", true) && !it.host.endsWith(".localhost", true)
}?.toString()

internal fun allDebridFiles(tree: JSONArray?): List<DebridFile> = buildList {
    fun walk(nodes: JSONArray?, depth: Int) {
        if (nodes == null || depth > 24) return
        for (index in 0 until nodes.length()) {
            if (size >= 5_000) return
            val node = nodes.optJSONObject(index) ?: continue
            val branch = node.optJSONArray("e")
            if (branch != null) walk(branch, depth + 1)
            else {
                val name = node.debridText("n") ?: continue
                val url = node.debridText("l") ?: continue
                add(DebridFile(TorrentMediaFile(size, name, node.optLong("s", 0)), link = url))
            }
        }
    }
    walk(tree, 0)
}

internal fun chooseDebridFile(files: List<DebridFile>, index: Int?, season: Int?, episode: Int?): DebridFile? {
    val videos = files.filter { isTorrentVideoFile(it.file.name) && !it.file.name.contains("sample", true) }
    if (index != null) return videos.singleOrNull { it.file.index == index }
    if (season != null && episode != null) {
        val target = selectTorrentFile(videos.map(DebridFile::file), null, season, episode) ?: return null
        return videos.singleOrNull { it.file == target }
    }
    return videos.maxByOrNull { it.file.sizeBytes ?: 0 }
}

private fun JSONObject.debridText(key: String): String? = optString(key).takeIf { !isNull(key) && it.isNotBlank() }
private fun JSONObject.debridObjects(key: String): List<JSONObject> =
    optJSONArray(key)?.let { rows -> (0 until rows.length()).mapNotNull(rows::optJSONObject) }.orEmpty()
