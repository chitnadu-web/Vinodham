package com.devxrohan.nuvora

import okio.ByteString.Companion.encodeUtf8

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class AddonCatalog(
    val type: String,
    val id: String,
    val name: String,
    val requiresExtra: Boolean,
    val searchable: Boolean,
    val pageable: Boolean,
    val requiredOptions: Set<String>,
    val genres: List<String>,
    val years: List<String>,
    val genreYears: Set<String>,
)
internal data class InstalledAddon(val address: String, val manifest: JSONObject, val enabled: Boolean, val error: String? = null) {
    val name get() = manifest.optString("name", manifest.optString("id"))
    val description get() = manifest.optString("description")
    val streamOrigin get() = address.encodeUtf8().sha256().hex()
    val catalogs get() = manifest.objects("catalogs").mapNotNull { row ->
        val type = row.text("type") ?: return@mapNotNull null
        val id = row.text("id") ?: return@mapNotNull null
        val extras = row.objects("extra")
        val supported = row.stringList("extraSupported") + extras.mapNotNull { it.text("name") }
        val required = (row.stringList("extraRequired") + extras.filter { it.optBoolean("isRequired") }
            .mapNotNull { it.text("name") }).toSet() - "skip"
        val genres = (extras.firstOrNull { it.text("name") == "genre" }?.stringList("options").orEmpty()
            + row.stringList("genres")).distinct()
        val genreYears = genres.filter { (it.toIntOrNull() ?: 0) in 1870..2200 }.toSet()
        val nativeYears = extras.firstOrNull { it.text("name") == "year" }?.stringList("options").orEmpty()
        AddonCatalog(type, id, row.text("name") ?: id, required.isNotEmpty(),
            "search" in supported || "search" in required, "skip" in supported, required,
            genres.filterNot { it in genreYears }, (nativeYears + genreYears).distinct(), genreYears - nativeYears.toSet())
    }.distinctBy { it.type to it.id }

    fun hasResource(name: String): Boolean {
        val resources = manifest.optJSONArray("resources") ?: return false
        return (0 until resources.length()).any { index ->
            val raw = resources.opt(index)
            raw == name || (raw as? JSONObject)?.text("name") == name
        }
    }

    fun requestTypes(resource: String, type: String, id: String): List<String> = manifest.stremioRequestTypes(resource, type, id)

    fun json() = JSONObject().put("address", address).put("manifest", manifest).put("enabled", enabled).put("error", error)
}

internal fun InstalledAddon.catalogKey(catalog: AddonCatalog): String = "$streamOrigin|${catalog.type}|${catalog.id}"

internal fun InstalledAddon.matchesMainCatalog(key: String?): Boolean =
    key != null && (key == streamOrigin || key.substringBefore('|') == streamOrigin)

internal data class AddonMedia(
    val owner: InstalledAddon,
    val type: String,
    val id: String,
    val item: MediaItem,
    val describingAddon: InstalledAddon? = null,
    val catalogEpisodes: List<AddonEpisode> = emptyList(),
) {
    val key get() = "${owner.address}|$type|$id"
}
internal data class CommunityAddon(
    val id: String,
    val name: String,
    val address: String,
    val description: String,
    val logo: String?,
    val setup: String?,
)

internal class AddonRepository(context: Context) {
    private data class Cached(val expires: Long, val data: String)
    private val preferences = context.getSharedPreferences("stremio_addons", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    private val mutations = Mutex()
    private val refreshes = Mutex()
    private val cache = LruCache<String, Cached>(120)
    private data class SourceCacheKey(
        val manifest: String, val address: String, val type: String, val candidates: List<String>,
    )
    private data class CachedAddonSources(val expires: Long, val streams: List<StreamResult>)
    private val parsedSources = LruCache<SourceCacheKey, CachedAddonSources>(120)
    private val sourceRequests = RequestCoalescer<Pair<SourceCacheKey, Boolean>, List<StreamResult>>()
    private var directory: Pair<Long, List<CommunityAddon>>? = null
    private val autoBackoff = AutomaticRepositoryBackoff()
    private val metadataClient = AppNetwork.repositoryClient(context, 20)
    private val jsonRequests = RequestCoalescer<String, JSONObject?>()
    private val client = AppNetwork.builder().callTimeout(45, TimeUnit.SECONDS).build()
    val installed = state.asStateFlow()
    private val mainCatalog = MutableStateFlow(preferences.getString("main_catalog", null))
    val preferredCatalog = mainCatalog.asStateFlow()

    fun setMainCatalog(key: String?) {
        preferences.edit().putString("main_catalog", key).apply()
        mainCatalog.value = key
    }

    suspend fun community(refresh: Boolean): List<CommunityAddon> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!refresh) directory?.takeIf { now - it.first < 10_800_000 }?.let { return it.second }
        val request = Request.Builder().url("https://api.strem.io/addonscollection.json")
            .header("Accept", "application/json").build()
        val payload = client.read(request) {
            if (!it.isSuccessful) throw IOException("The add-on directory returned HTTP ${it.code}")
            val body = it.body.source()
            if (body.request(4L * 1024 * 1024 + 1)) throw IOException("The add-on directory is too large")
            JSONArray(body.readUtf8())
        }
        val entries = (0 until payload.length()).mapNotNull { index ->
            val row = payload.optJSONObject(index) ?: return@mapNotNull null
            val manifest = row.optJSONObject("manifest") ?: return@mapNotNull null
            val id = manifest.text("id") ?: return@mapNotNull null
            val name = manifest.text("name") ?: return@mapNotNull null
            val description = manifest.text("description").orEmpty()
            val hints = manifest.optJSONObject("behaviorHints")
            if (hints?.optBoolean("p2p") == true || directoryRisk.containsMatchIn("$id $name $description")) {
                return@mapNotNull null
            }
            val address = row.text("transportUrl")?.let { raw ->
                try { manifestUrl(raw) } catch (_: IOException) { null }
            } ?: return@mapNotNull null
            val setup = if (hints?.optBoolean("configurationRequired") == true)
                address.newBuilder().setPathSegment(address.pathSize - 1, "configure").query(null).build().toString()
                else null
            CommunityAddon(id, name, address.toString(), description, manifest.text("logo"), setup)
        }.distinctBy(CommunityAddon::id)
        if (entries.isEmpty()) throw IOException("The add-on directory returned nothing")
        directory = android.os.SystemClock.elapsedRealtime() to entries
        return entries
    }

    suspend fun install(rawUrl: String) = refreshes.withLock {
        val url = manifestUrl(rawUrl)
        val manifest = fetchManifest(url)
        mutations.withLock {
            val id = manifest.text("id")
            val addons = state.value.toMutableList()
            val index = addons.indexOfFirst { it.address == url.toString() || it.manifest.text("id") == id }
            val old = addons.getOrNull(index)
            val entry = InstalledAddon(url.toString(), manifest, old?.enabled ?: true)
            if (index == -1) addons.add(entry) else addons[index] = entry
            old?.let { invalidate(manifestUrl(it.address)) }
            save(addons)
        }
    }

    suspend fun refreshAll(onFailure: (String) -> Unit): List<String> = refreshes.withLock {
        val updated = mutableListOf<String>()
        for (addon in state.value.filter(InstalledAddon::enabled)) {
            if (!autoBackoff.ready(addon.address)) continue
            val result = try { fetchManifest(manifestUrl(addon.address)) to null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { null to (failure.message ?: "Couldn't refresh add-on") }
            val (manifest, issue) = result
            autoBackoff.result(addon.address, manifest != null)
            mutations.withLock patch@ {
                val current = state.value.firstOrNull { it.address == addon.address } ?: return@patch
                if (issue != null) onFailure("${current.name}: $issue")
                if (manifest != null) {
                    if (manifest.toString() != current.manifest.toString()) invalidate(manifestUrl(current.address))
                    val before = current.manifest.text("version")
                    if (before != null && before != manifest.text("version")) {
                        updated += manifest.text("name") ?: current.name
                    }
                }
                if ((manifest != null && manifest.toString() != current.manifest.toString()) || current.error != issue) {
                    val next = current.copy(manifest = manifest ?: current.manifest, error = issue)
                    save(state.value.map { if (it.address == current.address) next else it })
                }
            }
        }
        updated
    }

    private suspend fun fetchManifest(url: HttpUrl): JSONObject {
        val value = request(url, ttl = 0, metadata = true) ?: throw IOException("Manifest not found")
        if (value.text("id") == null) throw IOException("Invalid add-on manifest")
        return value
    }

    private fun invalidate(manifest: HttpUrl) {
        val path = manifest.pathSegments.dropLast(1)
        cache.snapshot().keys.forEach { key ->
            val url = key.toHttpUrlOrNull() ?: return@forEach
            if (url.host == manifest.host && url.port == manifest.port && url.scheme == manifest.scheme &&
                url.encodedQuery == manifest.encodedQuery && url.pathSegments.take(path.size) == path &&
                url.pathSegments.getOrNull(path.size) in setOf("catalog", "meta", "stream", "subtitles")) {
                cache.remove(key)
            }
        }
    }

    suspend fun setEnabled(addon: InstalledAddon, enabled: Boolean) = mutations.withLock {
        save(state.value.map { if (it.address == addon.address) it.copy(enabled = enabled) else it })
    }

    suspend fun remove(addon: InstalledAddon) = mutations.withLock {
        save(state.value.filterNot { it.address == addon.address })
    }

    suspend fun move(addon: InstalledAddon, by: Int) = mutations.withLock {
        val entries = state.value.toMutableList()
        val before = entries.indexOfFirst { it.address == addon.address }
        if (before < 0) return@withLock
        val after = (before + by).coerceIn(entries.indices)
        if (after == before) return@withLock
        entries.add(after, entries.removeAt(before))
        save(entries)
    }

    fun bookmarkedMedia(item: MediaItem): AddonMedia? {
        val type = item.addonType ?: return null
        val candidates = state.value.filter(InstalledAddon::enabled) + cinemeta
        fun prefixFor(addon: InstalledAddon) = "addon:${addon.manifest.optString("id")}:$type:"
        val matching = candidates.filter { item.url.startsWith(prefixFor(it)) }
        val addon = matching.firstOrNull { it.address == item.addonUrl } ?: matching.firstOrNull() ?: return null
        val prefix = prefixFor(addon)
        val id = item.url.removePrefix(prefix).takeIf(String::isNotBlank) ?: return null
        return AddonMedia(addon, type, id, item)
    }

    suspend fun catalogAddons(installed: List<InstalledAddon>): List<InstalledAddon> {
        val active = installed.filter { it.enabled && it.hasResource("catalog") }
        if (active.any { it.manifest.text("id") == cinemeta.manifest.text("id") } ||
            installed.any { !it.enabled && it.manifest.text("id") == cinemeta.manifest.text("id") }) return active
        val manifest = try { request(manifestUrl(cinemeta.address), ttl = 86_400_000, metadata = true) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        val fallback = manifest?.let { cinemeta.copy(manifest = it) } ?: cinemeta
        return active + fallback
    }

    suspend fun presetLogo(address: String): String? =
        request(manifestUrl(address), ttl = 86_400_000, metadata = true)?.text("logo")

    suspend fun browse(addon: InstalledAddon, catalog: AddonCatalog, skip: Int = 0, term: String = "", genre: String? = null, year: String? = null): List<AddonMedia> {
        val extra = buildMap {
            if (catalog.searchable && term.isNotBlank()) put("search", term.trim())
            if (catalog.pageable && skip > 0) put("skip", skip.toString())
            if (genre != null && genre in catalog.genres) put("genre", genre)
            if (year != null && year in catalog.years) put(if (year in catalog.genreYears) "genre" else "year", year)
        }
        val url = endpoint(addon, "catalog", catalog.type, catalog.id, extra)
        return request(url, ttl = 900_000)?.objects("metas")
            ?.mapNotNull { row -> media(addon, catalog.type, row) }.orEmpty().distinctBy { it.type to it.id }
    }

    suspend fun imdbRating(item: MediaItem): Double? {
        item.imdbRating?.let { return it }
        val type = if (item.kind == MediaKind.movie) "movie" else if (item.kind in setOf(MediaKind.series, MediaKind.anime)) "series" else return null
        val imdb = item.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }
        val id = imdb ?: run {
            val catalog = cinemeta.catalogs.firstOrNull { it.type == type && it.searchable } ?: return null
            val matches = browse(cinemeta, catalog, term = item.title).filter {
                foldForSearch(it.item.title) == foldForSearch(item.title) &&
                    (item.year == null || it.item.year == item.year)
            }.distinctBy { it.id }
            val match = matches.singleOrNull() ?: return null
            match.item.imdbRating?.let { return it }
            match.id.takeIf { it.matches(Regex("tt[0-9]+")) } ?: return null
        }
        return request(endpoint(cinemeta, "meta", type, id), ttl = 86_400_000, metadata = true)
            ?.optJSONObject("meta")?.text("imdbRating")?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..10.0 }
    }

    suspend fun publicCatalogSuggestions(term: String): List<String> = coroutineScope {
        cinemeta.catalogs.map { catalog -> async {
            val url = endpoint(cinemeta, "catalog", catalog.type, catalog.id, mapOf("search" to term))
            try {
                withTimeoutOrNull(1_800) {
                    request(url, ttl = 0, metadata = true)?.objects("metas").orEmpty()
                        .filterNot { it.optBoolean("adult") }
                        .mapNotNull { it.text("name") }
                }.orEmpty()
            } catch (_: IOException) {
                emptyList()
            } catch (_: org.json.JSONException) {
                emptyList()
            }
        } }.flatMap { it.await() }.distinctBy(::foldForSearch).rankSearchTitles(term) { it }.take(10)
    }

    fun recordSourceUse(origin: String) {
        preferences.edit().putInt("played:$origin", (sourceUsage(origin) + 1).coerceAtMost(10_000)).apply()
    }

    private fun sourceUsage(origin: String): Int = preferences.getInt("played:$origin", 0)

    suspend fun search(
        term: String, selected: Set<String>? = null, providerOrder: List<String> = emptyList(),
        onResults: ((List<AddonMedia>) -> Unit)? = null,
    ): List<AddonMedia> = coroutineScope {
        val installed = state.value
        val preferredKey = mainCatalog.value
        val active = if (preferredKey == null) installed else catalogAddons(installed)
        val preferred = active.firstOrNull { it.enabled && it.hasResource("catalog") && it.matchesMainCatalog(preferredKey) }
        val targets = if (preferred != null) {
            preferred.catalogs.filter { catalog ->
                (selected == null || preferred.address in selected) && catalog.searchable &&
                    catalog.requiredOptions.all { it == "search" }
            }.map { preferred to it }
        } else installed.filter {
            it.enabled && it.hasResource("catalog") && (selected == null || it.address in selected)
        }.flatMap { addon ->
            addon.catalogs.filter { it.searchable && it.requiredOptions.all { option -> option == "search" } }
                .map { addon to it }
        }.ifEmpty {
            val disabled = installed.any { !it.enabled && it.manifest.text("id") == cinemeta.manifest.text("id") }
            if (!disabled && (selected == null || cinemeta.address in selected)) cinemeta.catalogs.map { cinemeta to it }
            else emptyList()
        }
        val slots = Semaphore(4)
        val arrivals = kotlinx.coroutines.channels.Channel<List<AddonMedia>>(capacity = 4)
        val results = linkedMapOf<Pair<String, String>, AddonMedia>()
        targets.sortedBy { providerOrder.searchOrder(it.first.address) }.forEach { (addon, catalog) ->
            launch {
                val found = slots.withPermit {
                    try { withTimeoutOrNull(8_000) { browse(addon, catalog, term = term) }.orEmpty() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                }
                arrivals.send(found)
            }
        }
        repeat(targets.size) {
            val batch = rankAddonResults(arrivals.receive(), term)
            var changed = false
            batch.forEach { item ->
                val id = item.type to item.id
                val previous = results[id]
                if (previous == null || providerOrder.searchOrder(item.owner.address) < providerOrder.searchOrder(previous.owner.address)) {
                    results[id] = item
                    changed = true
                }
            }
            if (changed) onResults?.invoke(results.values.sortedBy { providerOrder.searchOrder(it.owner.address) })
        }
        val ranked = if (onResults == null) rankAddonResults(results.values.toList(), term) else results.values.toList()
        ranked.sortedBy { providerOrder.searchOrder(it.owner.address) }
    }

    suspend fun describe(media: AddonMedia): Pair<AddonMedia, List<AddonEpisode>> {
        if (media.catalogEpisodes.isNotEmpty()) return media to media.catalogEpisodes
        val candidates = (listOf(media.owner) + state.value.filter(InstalledAddon::enabled)
            + if (media.id.startsWith("tt")) listOf(cinemeta) else emptyList()).distinctBy(InstalledAddon::address)
        suspend fun metadata(addon: InstalledAddon) = withTimeoutOrNull(8_000) {
            addon.requestTypes("meta", media.type, media.id).firstSuccessful { type ->
                request(endpoint(addon, "meta", type, media.id), ttl = 2_700_000)?.optJSONObject("meta")
            }
        }
        val matched = coroutineScope {
            val owner = async { metadata(media.owner) }
            val fallback = async {
                if (media.item.kind in setOf(MediaKind.movie, MediaKind.livestream)) return@async null
                kotlinx.coroutines.delay(500)
                val alternatives = candidates.drop(1).filter { it.requestTypes("meta", media.type, media.id).isNotEmpty() }
                val pending = kotlinx.coroutines.channels.Channel<Pair<InstalledAddon, JSONObject>?>(capacity = 3)
                val slots = Semaphore(3)
                coroutineScope {
                    val tasks = alternatives.map { addon ->
                        launch {
                            pending.send(slots.withPermit {
                                metadata(addon)?.takeIf { it.objects("videos").isNotEmpty() }?.let { addon to it }
                            })
                        }
                    }
                    try {
                        repeat(tasks.size) { pending.receive()?.let { return@coroutineScope it } }
                        null
                    } finally { tasks.forEach { it.cancel() } }
                }
            }
            val main = withTimeoutOrNull(1_500) { owner.await() }
            if (main != null && (main.objects("videos").isNotEmpty() ||
                    media.item.kind in setOf(MediaKind.movie, MediaKind.livestream))) {
                fallback.cancel()
                media.owner to main
            } else {
                val alternative = withTimeoutOrNull(8_000) { fallback.await() }
                if (alternative != null) {
                    val ownerInfo = if (owner.isCompleted) owner.await() else main
                    owner.cancel()
                    if (ownerInfo != null && ownerInfo.objects("videos").isNotEmpty()) media.owner to ownerInfo
                    else alternative
                } else {
                    fallback.cancel()
                    owner.await()?.let { media.owner to it }
                }
            }
        }
        if (matched != null) {
            val (addon, info) = matched
            val isOwner = addon.address == media.owner.address
            val type = info.text("type") ?: media.type
            val episodes = info.objects("videos").mapNotNull(AddonEpisode::from)
                .filter { type !in listOf("movie", "film") || it.episode != null }
                .distinctBy(AddonEpisode::id).sortedWith(compareBy({ it.season }, { it.episode }))
            val metadata = if (isOwner) addonMetadata(media.item, info, media.id) else media.item
            val item = metadata.let {
                val kind = MediaKind.from(type)
                when {
                    kind != MediaKind.other -> it.copy(kind = kind)
                    episodes.any { video -> video.episode != null } -> it.copy(kind = MediaKind.series)
                    else -> it
                }
            }
            return media.copy(type = type, item = item, describingAddon = addon) to episodes
        }
        return media to emptyList()
    }

    fun ownStreamAddon(media: AddonMedia): InstalledAddon? {
        val describer = media.describingAddon ?: media.owner
        return state.value.filter { it.enabled && it.requestTypes("stream", media.type, media.id).isNotEmpty() }
            .maxWithOrNull(compareBy<InstalledAddon> { sourceUsage(it.streamOrigin) }.thenBy { it.address == describer.address })
    }

    suspend fun ownSources(media: AddonMedia, video: String, season: Int?, episode: Int?): List<StreamResult> {
        val addon = ownStreamAddon(media) ?: return emptyList()
        return withTimeoutOrNull(12_000) { resolveAddonSources(addon, media, video, season, episode) }.orEmpty()
    }

    suspend fun refreshSources(
        media: AddonMedia, video: String, season: Int?, episode: Int?, expired: StreamResult,
    ): List<StreamResult> = originSources(media, video, season, episode, expired, refresh = true)

    suspend fun originSources(media: AddonMedia, video: String, season: Int?, episode: Int?,
        saved: StreamResult, refresh: Boolean): List<StreamResult> {
        val origin = saved.addonOrigin ?: return emptyList()
        val addon = state.value.firstOrNull { it.enabled && it.streamOrigin == origin } ?: return emptyList()
        return withTimeoutOrNull(12_000) { resolveAddonSources(addon, media, video, season, episode, refresh) }.orEmpty()
    }

    private fun eligibleStreamAddons(media: AddonMedia, video: String, season: Int?, episode: Int?): List<InstalledAddon> {
        val ids = addonSourceIds(media.id, video, media.item, season, episode)
        return state.value.filter { addon ->
            addon.enabled && ids.any { addon.requestTypes("stream", media.type, it).isNotEmpty() }
        }.sortedWith(compareByDescending<InstalledAddon> { sourceUsage(it.streamOrigin) }
            .thenByDescending { it.address == (media.describingAddon ?: media.owner).address })
    }

    suspend fun firstSources(
        media: AddonMedia, video: String, season: Int?, episode: Int?, completedOrigins: MutableSet<String>,
    ): List<StreamResult> {
        val finished = mutableSetOf<InstalledAddon>()
        return firstPlayableProviderBatch(eligibleStreamAddons(media, video, season, episode), finished, workers = 4) { addon ->
            withTimeoutOrNull(10_000) { resolveAddonSources(addon, media, video, season, episode) }.orEmpty()
        }.also { completedOrigins += finished.map(InstalledAddon::streamOrigin) }
    }

    suspend fun allSources(
        media: AddonMedia, video: String, season: Int? = null, episode: Int? = null,
        onProgress: ((finished: Int, total: Int, streams: List<StreamResult>) -> Unit)? = null,
        skipOwner: Boolean = false,
        excludedOrigins: Set<String> = emptySet(),
    ): List<StreamResult> = coroutineScope {
        val ownerAddress = if (skipOwner) ownStreamAddon(media)?.address else null
        val candidates = eligibleStreamAddons(media, video, season, episode).filter {
            it.address != ownerAddress && it.streamOrigin !in excludedOrigins
        }
        val results = arrayOfNulls<List<StreamResult>>(candidates.size)
        val slots = Semaphore(4)
        val updates = Mutex()
        fun snapshot() = results.filterNotNull().flatten().distinctBy(StreamResult::sourceChoiceKey)
        candidates.mapIndexed { index, addon ->
            async {
                val found = slots.withPermit {
                    withTimeoutOrNull(18_000) { resolveAddonSources(addon, media, video, season, episode) }.orEmpty()
                }
                updates.withLock {
                    results[index] = found
                    onProgress?.invoke(results.count { it != null }, candidates.size, snapshot())
                }
            }
        }.forEach { it.await() }
        snapshot()
    }

    private suspend fun resolveAddonSources(
        addon: InstalledAddon, media: AddonMedia, video: String, season: Int?, episode: Int?,
        refresh: Boolean = false,
    ): List<StreamResult> {
        val ids = addonSourceIds(media.id, video, media.item, season, episode)
        val key = SourceCacheKey(addon.manifest.optString("version"), addon.address, media.type, ids)
        val force = refresh || kotlinx.coroutines.currentCoroutineContext()[ProviderScanSession]?.forceRefresh == true
        return sourceRequests.await(key to force) {
            if (force) parsedSources.remove(key)
            val cached = parsedSources.get(key)?.takeIf { it.expires > android.os.SystemClock.elapsedRealtime() }
            cached?.streams ?: ids.firstSuccessful { id ->
                addon.requestTypes("stream", media.type, id).firstSuccessful { type ->
                    sources(media.copy(owner = addon, type = type), id, force).takeIf { it.isNotEmpty() }
                }
            }.orEmpty().also { streams ->
                val ttl = if (streams.isEmpty()) 30_000L else 120_000L
                parsedSources.put(key, CachedAddonSources(android.os.SystemClock.elapsedRealtime() + ttl, streams))
            }
        }
    }

    private suspend fun <T, R : Any> List<T>.firstSuccessful(load: suspend (T) -> R?): R? {
        for (candidate in this) {
            try { load(candidate)?.let { return it } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { continue }
        }
        return null
    }

    private suspend fun <T, R> acrossAddons(values: List<T>, run: suspend (T) -> List<R>): List<List<R>> = coroutineScope {
        val slots = Semaphore(4)
        values.map { value ->
            async {
                slots.withPermit {
                    try { withTimeoutOrNull(12_000) { run(value) }.orEmpty() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                }
            }
        }.map { it.await() }
    }

    suspend fun sources(media: AddonMedia, videoId: String = media.id, refresh: Boolean = false): List<StreamResult> {
        val json = request(endpoint(media.owner, "stream", media.type, videoId), ttl = 300_000, refresh = refresh)
        val origin = media.owner.streamOrigin
        return orderedAddonStreams(json?.objects("streams").orEmpty(), media.owner.name, media.item)
            .map { it.copy(addonOrigin = origin) }
    }

    suspend fun subtitleTracks(target: SubtitleSearchTarget): List<Triple<String, String, SubtitleFile>> {
        val isSeries = target.stremioType == "series" || target.season != null
        val type = if (isSeries) "series" else "movie"
        val imdb = target.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }
        val imdbVideo = when {
            !isSeries -> imdb
            imdb != null && target.season != null && target.episode != null -> "$imdb:${target.season}:${target.episode}"
            else -> null
        }
        val ids = listOfNotNull(target.stremioVideoId, imdbVideo).distinct()
        if (ids.isEmpty()) return emptyList()
        val installed = state.value.filter { it.hasResource("subtitles") }
        fun isOpenSubtitles(addon: InstalledAddon): Boolean =
            addon.address == openSubtitlesAddon.address || addon.manifest.text("id") == openSubtitlesAddon.manifest.text("id")
        val targets = installed.filter { it.enabled && (target.includeOtherStremioAddons || isOpenSubtitles(it)) } +
            listOfNotNull(openSubtitlesAddon.takeUnless { installed.any(::isOpenSubtitles) })
        return acrossAddons(targets) { addon ->
            withTimeoutOrNull(9_000L) {
                for (id in ids) {
                    for (requestType in addon.requestTypes("subtitles", type, id)) {
                        for (extra in listOf(target.stremioHints, emptyMap()).distinct()) {
                            val url = endpoint(addon, "subtitles", requestType, id, extra)
                            val rows = request(url, ttl = 300_000)?.objects("subtitles").orEmpty()
                            val tracks = rows.mapNotNull { row ->
                                val subUrl = publicExtensionPage(row.text("url"))?.toString() ?: return@mapNotNull null
                                val lang = row.text("lang") ?: return@mapNotNull null
                                val label = row.text("movieReleaseName") ?: row.text("subtitleFileName")
                                    ?: row.text("release") ?: row.text("title") ?: lang
                                Triple(addon.name, row.text("id") ?: subUrl, SubtitleFile(subUrl, label, lang))
                            }.distinctBy { it.third.url to it.third.language }
                            if (tracks.isNotEmpty()) {
                                val release = target.stremioHints["filename"]?.let(::subtitleReleaseTokens).orEmpty()
                                return@withTimeoutOrNull if (release.isEmpty()) tracks else tracks.sortedByDescending {
                                    subtitleReleaseTokens(it.third.label).count(release::contains)
                                }
                            }
                        }
                    }
                }
                emptyList()
            }.orEmpty()
        }.flatten().distinctBy { it.third.url to it.third.language }
    }

    private fun media(addon: InstalledAddon, type: String, value: JSONObject): AddonMedia? {
        val id = value.text("id") ?: return null
        val mediaType = value.text("type") ?: type
        val name = value.text("name") ?: return null
        val base = MediaItem(
            title = name,
            url = "addon:${addon.manifest.optString("id")}:$mediaType:$id",
            posterUrl = "",
            kind = MediaKind.from(mediaType),
            provider = addon.name,
            source = "stremio",
            addonUrl = addon.address,
            addonType = mediaType,
        )
        val videos = value.objects("videos").mapNotNull(AddonEpisode::from)
            .distinctBy(AddonEpisode::id).sortedWith(compareBy({ it.season }, { it.episode }))
        return AddonMedia(addon, mediaType, id, addonMetadata(base, value, id), catalogEpisodes = videos)
    }

    private fun endpoint(
        addon: InstalledAddon,
        resource: String,
        type: String,
        id: String,
        extra: Map<String, String> = emptyMap(),
    ): HttpUrl {
        val manifest = manifestUrl(addon.address)
        val path = manifest.newBuilder().removePathSegment(manifest.pathSize - 1)
            .addPathSegment(resource).addPathSegment(type)
        if (extra.isEmpty()) return path.addPathSegment("$id.json").build()
        val parameters = extra.entries.joinToString("&") { (name, value) -> "$name=${android.net.Uri.encode(value)}" }
        return path.addPathSegment(id).addEncodedPathSegment("$parameters.json").build()
    }

    private fun manifestUrl(value: String): HttpUrl {
        val normalized = value.trim().let { if (it.startsWith("stremio://")) "https://" + it.substringAfter("://") else it }
        val address = normalized.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: throw IOException("Enter a valid HTTPS manifest URL")
        return if (address.pathSegments.lastOrNull() == "manifest.json") address
            else address.newBuilder().addPathSegment("manifest.json").build()
    }

    private suspend fun request(url: HttpUrl, ttl: Long, metadata: Boolean = false, refresh: Boolean = false): JSONObject? =
        jsonRequests.await(if (metadata) "manifest:$url" else url.toString()) {
            if (refresh) cache.remove(url.toString())
            fetchJson(url, ttl, metadata)
        }

    private suspend fun fetchJson(url: HttpUrl, ttl: Long, metadata: Boolean): JSONObject? {
        val key = url.toString()
        val now = android.os.SystemClock.elapsedRealtime()
        if (ttl > 0) cache.get(key)?.takeIf { it.expires > now }?.let { return JSONObject(it.data) }
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        return (if (metadata) metadataClient else client).read(request) {
            if (it.code == 404) return@read null
            if (!it.isSuccessful) throw IOException("${url.host} returned HTTP ${it.code}")
            val source = it.body.source()
            if (source.request(8L * 1024 * 1024 + 1)) throw IOException("Add-on response is too large")
            val parsed = JSONObject(source.readUtf8())
            if (ttl > 0) cache.put(key, Cached(now + ttl, parsed.toString()))
            parsed
        }
    }

    private fun read(): List<InstalledAddon> = runCatching {
        val array = JSONArray(preferences.getString("installed", "[]"))
        (0 until array.length()).mapNotNull { i ->
            val row = array.optJSONObject(i) ?: return@mapNotNull null
            val address = row.text("address") ?: return@mapNotNull null
            val manifest = row.optJSONObject("manifest") ?: return@mapNotNull null
            InstalledAddon(address, manifest, row.optBoolean("enabled", true), row.text("error"))
        }
    }.getOrDefault(emptyList())

    private fun save(addons: List<InstalledAddon>) {
        preferences.edit().putString("installed", JSONArray(addons.map(InstalledAddon::json)).toString()).apply()
        state.value = addons
    }
}


private fun JSONObject.stringList(name: String): List<String> {
    val values = optJSONArray(name) ?: return emptyList()
    return (0 until values.length()).mapNotNull { (values.opt(it) as? String)?.takeIf(String::isNotBlank) }
}

private val openSubtitlesAddon = InstalledAddon(
    "https://opensubtitles-v3.strem.io/manifest.json",
    JSONObject("""{
        "id":"org.stremio.opensubtitlesv3",
        "name":"OpenSubtitles v3",
        "types":["movie","series"],
        "idPrefixes":["tt"],
        "resources":["subtitles"]
    }"""),
    true,
)

private val cinemeta = InstalledAddon(
    "https://v3-cinemeta.strem.io/manifest.json",
    JSONObject("""{
        "id":"com.linvo.cinemeta",
        "name":"Cinemeta",
        "types":["movie","series"],
        "idPrefixes":["tt"],
        "resources":["catalog","meta"],
        "catalogs":[
            {"type":"movie","id":"top","name":"Popular movies","extraSupported":["genre","search","skip"]},
            {"type":"series","id":"top","name":"Popular series","extraSupported":["genre","search","skip"]}
        ]
    }"""),
    true,
)

private val addonWordSeparators = Regex("""[^\p{L}\p{M}\p{N}]+""")

private fun rankAddonResults(items: List<AddonMedia>, term: String): List<AddonMedia> {
    fun words(text: String) = foldForSearch(text).split(addonWordSeparators).filter(String::isNotEmpty)
    val wanted = words(term)
    if (wanted.isEmpty()) return items
    val phrase = wanted.joinToString(" ")
    data class Ranked(val item: AddonMedia, val tier: Int, val matches: Int, val letters: Int)
    return items.map { item ->
        val tokens = words(item.item.title)
        val text = tokens.joinToString(" ")
        val hits = wanted.filterIndexed { index, word ->
            tokens.any { it == word || index == wanted.lastIndex && it.startsWith(word) }
        }
        val tier = when {
            text == phrase -> 0
            " $text ".contains(" $phrase ") -> 1
            " $text".contains(" $phrase") -> 2
            hits.size == wanted.size -> 3
            hits.isNotEmpty() -> 4
            else -> 5
        }
        Ranked(item, tier, hits.size, hits.sumOf(String::length))
    }.sortedWith(compareBy<Ranked> { it.tier }.thenByDescending { it.matches }.thenByDescending { it.letters })
        .map(Ranked::item)
}

private val directoryRisk = Regex(
    "(?:torrent|magnet|p2p|pirate(?:bay)?|yify|rarbg|1337x|1377x|kickass|eztv|limetorrent|h33t|iptv)",
    RegexOption.IGNORE_CASE,
)
