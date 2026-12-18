package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class NuvioScraper(val id: String, val name: String, val filename: String, val version: String,
                                 val enabled: Boolean, val android: Boolean, val supportedTypes: Set<String>, val hasSettings: Boolean,
                                 val iconUrl: String? = null)

internal data class NuvioManifest(val url: String, val json: JSONObject, val disabled: Set<String>, val enabled: Set<String> = emptySet()) {
    val name get() = json.optString("name")
    val scrapers get() = json.objects("scrapers").mapNotNull { row ->
        val id = row.text("id") ?: return@mapNotNull null
        val filename = row.text("filename") ?: return@mapNotNull null
        val compatible = row.supportsNuvioPlatform("android")
        NuvioScraper(id, row.optString("name", id), filename, row.optString("version", "0.0.0"),
            id in enabled || (row.optBoolean("enabled", true) && id !in disabled), compatible,
            row.strings("supportedTypes").ifEmpty { setOf("movie", "tv") }, row.optBoolean("hasSettings"),
            row.text("icon") ?: row.text("logo") ?: row.text("iconUrl") ?: json.text("logo") ?: json.text("icon"))
    }
    fun encoded() = JSONObject().put("url", url).put("manifest", json).put("disabled", JSONArray(disabled)).put("enabled", JSONArray(enabled))
}

internal data class NuvioRefresh(
    val repo: NuvioManifest,
    val added: List<NuvioScraper>,
    val updated: List<NuvioScraper>,
    val removed: Set<String>,
) {
    val count get() = added.size + updated.size + removed.size
}

internal class NuvioRepository(context: Context) {
    private val preferences = context.getSharedPreferences("nuvio", Context.MODE_PRIVATE)
    private val settings = ExtensionDataStore(context.getSharedPreferences("nuvio_scraper_settings", Context.MODE_PRIVATE))
    private val state = MutableStateFlow(read())
    private val commands = Mutex()
    private val refreshes = Mutex()
    private val autoUpdateState = MutableStateFlow(preferences.getBoolean("nuvio_auto_update_v1", true))
    val autoUpdateEnabled = autoUpdateState.asStateFlow()
    private val scripts = NuvioCodeStore(appTempDirectory(context, AppTempBucket.NuvioScripts))
    private val autoBackoff = AutomaticRepositoryBackoff()
    private val client = AppNetwork.repositoryClient(context, 20)
    val repositories = state.asStateFlow()

    suspend fun install(input: String): NuvioManifest = refreshes.withLock {
        val address = manifestUrl(input)
        val json = fetchManifest(address)
        commands.withLock {
            val previous = state.value.firstOrNull { it.url == address.toString() }
            val next = NuvioManifest(address.toString(), json, previous?.disabled.orEmpty(), previous?.enabled.orEmpty())
            set(if (previous == null) state.value + next else state.value.map { if (it.url == next.url) next else it })
            next
        }
    }

    fun setAutoUpdate(enabled: Boolean) {
        preferences.edit().putBoolean("nuvio_auto_update_v1", enabled).apply()
        autoUpdateState.value = enabled
    }

    suspend fun refreshAll(automatic: Boolean = false, onFailure: (String) -> Unit): List<NuvioRefresh> {
        if (automatic && !autoUpdateState.value) return emptyList()
        return state.value.mapNotNull { repo ->
            if (automatic && !autoBackoff.ready(repo.url)) return@mapNotNull null
            try {
                refresh(repo.url).also { report ->
                    if (automatic) {
                        autoBackoff.result(repo.url, true)
                        if (report != null) android.util.Log.d("NuvoraScraper", "Auto-update checked ${report.repo.scrapers.size} scrapers, ${report.count} changes")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (automatic) autoBackoff.result(repo.url, false)
                onFailure("${repo.name}: ${error.message ?: "Couldn't refresh the repository"}")
                null
            }
        }
    }

    suspend fun refresh(url: String): NuvioRefresh? = refreshes.withLock {
        val json = fetchManifest(manifestUrl(url), revalidate = true)
        val report = commands.withLock update@ {
            val previous = state.value.firstOrNull { it.url == url } ?: return@update null
            val next = previous.copy(json = json)
            val before = previous.scrapers.associateBy(NuvioScraper::id)
            val after = next.scrapers.associateBy(NuvioScraper::id)
            val added = after.values.filter { it.id !in before }
            val updated = after.values.filter { scraper ->
                before[scraper.id]?.let { compareNuvioVersions(scraper.version, it.version) != 0 || scraper.filename != it.filename } == true
            }
            val removed = before.keys - after.keys
            val changed = (added + updated).map(NuvioScraper::id).toSet() + removed
            if (changed.isNotEmpty()) scripts.invalidate(url, changed)
            if (previous.json.toString() != json.toString()) {
                set(state.value.map { if (it.url == url) next else it })
            }
            NuvioRefresh(next, added, updated, removed)
        } ?: return@withLock null
        val changed = (report.added + report.updated).map(NuvioScraper::id).toSet()
        report.repo.scrapers.filter { it.android && it.enabled && it.id in changed }.forEach { scraper ->
            try { code(report.repo, scraper) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Playback can retry fetching this script. */ }
        }
        report
    }

    private suspend fun fetchManifest(address: HttpUrl, revalidate: Boolean = false): JSONObject {
        val json = parseNuvioManifest(load(address, 1024 * 1024, revalidate), address)
        require(json.text("name") != null && json.text("version") != null &&
            NuvioManifest(address.toString(), json, emptySet()).scrapers.isNotEmpty()) {
            "Not a valid Nuvio plugin manifest"
        }
        return json
    }

    suspend fun setEnabled(repo: NuvioManifest, scraper: NuvioScraper, enabled: Boolean) = commands.withLock {
        set(state.value.map { item ->
            if (item.url != repo.url) item else item.copy(
                disabled = if (enabled) item.disabled - scraper.id else item.disabled + scraper.id,
                enabled = if (enabled) item.enabled + scraper.id else item.enabled - scraper.id,
            )
        })
    }

    suspend fun remove(repo: NuvioManifest) = refreshes.withLock {
        commands.withLock {
            set(state.value.filterNot { it.url == repo.url })
            scripts.invalidate(repo.url)
        }
    }

    fun options(repo: NuvioManifest, scraper: NuvioScraper): JSONObject =
        settings.readOptions(repo.url, scraper.id)

    fun saveOptions(repo: NuvioManifest, scraper: NuvioScraper, values: JSONObject) {
        settings.saveOptions(repo.url, scraper.id, values)
    }

    private val scriptRequests = RequestCoalescer<NuvioCodeKey, String>()

    fun sourceUsage(id: String): Int = preferences.getInt("played:$id", 0)
    fun recordSourceUse(id: String) {
        preferences.edit().putInt("played:$id", (sourceUsage(id) + 1).coerceAtMost(10_000)).apply()
    }

    suspend fun code(repo: NuvioManifest, scraper: NuvioScraper): String {
        val manifest = manifestUrl(repo.url)
        val address = manifest.resolve(scraper.filename)
        require(address != null && address.isHttps && address.username.isEmpty() && address.password.isEmpty()) {
            "Invalid plugin script URL"
        }
        val key = NuvioCodeKey(repo.url, scraper.id, address.toString(), scraper.version)
        return scripts.read(key) ?: scriptRequests.await(key) {
            scripts.read(key) ?: load(address, NuvioScriptLimit).also { scripts.write(key, it) }
        }
    }

    private fun manifestUrl(input: String): HttpUrl = nuvioManifestAddress(input)
        ?: throw IOException("Enter a valid HTTPS manifest URL")

    private suspend fun load(url: HttpUrl, limit: Int, revalidate: Boolean = false): String {
        val request = Request.Builder().url(url).apply {
            if (revalidate) cacheControl(okhttp3.CacheControl.Builder().noCache().build())
        }.build()
        return client.read(request) { reply ->
            if (!reply.isSuccessful) throw IOException("${url.host} returned HTTP ${reply.code}")
            val source = reply.body.source()
            if (source.request(limit.toLong() + 1)) throw IOException("Plugin response is too large")
            source.readUtf8()
        }
    }

    private fun read(): List<NuvioManifest> = runCatching {
        val raw = JSONArray(preferences.getString("repositories", "[]"))
        (0 until raw.length()).mapNotNull { i ->
            val item = raw.optJSONObject(i) ?: return@mapNotNull null
            val url = item.text("url") ?: return@mapNotNull null
            val json = item.optJSONObject("manifest") ?: return@mapNotNull null
            NuvioManifest(url, json, item.strings("disabled"), item.strings("enabled"))
        }
    }.getOrDefault(emptyList())

    private fun set(repositories: List<NuvioManifest>) {
        preferences.edit().putString("repositories", JSONArray(repositories.map(NuvioManifest::encoded)).toString()).apply()
        state.value = repositories
    }
}

private fun JSONObject.strings(key: String): Set<String> =
    optJSONArray(key)?.let { values -> List(values.length()) { values.optString(it) }.filter(String::isNotBlank).toSet() }.orEmpty()

private val nuvioVersionSeparators = Regex("[.\\-+]")

internal fun compareNuvioVersions(a: String, b: String): Int {
    val left = a.trim().removePrefix("v").split(nuvioVersionSeparators)
    val right = b.trim().removePrefix("v").split(nuvioVersionSeparators)
    for (i in 0 until maxOf(left.size, right.size)) {
        val l = left.getOrElse(i) { "0" }
        val r = right.getOrElse(i) { "0" }
        val ln = l.toLongOrNull()
        val rn = r.toLongOrNull()
        val order = if (ln != null && rn != null) ln.compareTo(rn) else l.compareTo(r)
        if (order != 0) return order
    }
    return 0
}
