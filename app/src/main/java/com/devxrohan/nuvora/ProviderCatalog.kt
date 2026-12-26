package com.devxrohan.nuvora

import dev.devxrohan.cs3engine.android.ProviderEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal data class ProviderRef(
    val name: String,
    val file: File,
    val hasHome: Boolean = true,
    val kinds: Set<MediaKind> = emptySet(),
    val homeSections: List<String> = emptyList(),
    val iconUrl: String? = null,
    val contentTypes: Set<String> = emptySet(),
    val sequentialHomeDelayMs: Long? = null,
    val language: String? = null,
) {
    val key get() = "${file.name}:$name"
    fun params() = JSONObject().put("provider", name).put("plugin", file.absolutePath)
}

internal data class ProviderTitle(val provider: ProviderRef, val name: String, val url: String, val poster: String?, val kind: MediaKind, val year: Int? = null, val contentType: String? = null, val posterHeaders: Map<String, String> = emptyMap()) {
    val key get() = "${provider.key}:$url"
    fun watchlistItem() = MediaItem(name.ifBlank { provider.name }, url, poster.orEmpty(), kind = kind, provider = provider.name,
        year = year, source = "cloudstream", headers = posterHeaders, syncData = mapOf("providerKey" to provider.key) + contentTypeMetadata())
    fun contentTypeMetadata() = contentType?.let { mapOf("providerContentType" to it) }.orEmpty()
}

private fun providerImageAddress(raw: String?, page: String): String? {
    val image = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (image.startsWith("//") || image.toHttpUrlOrNull() != null) return image
    if (image.contains(':')) return null
    return page.toHttpUrlOrNull()?.resolve(image)?.toString()
}

private val releaseYearPattern = Regex("""\b(?:18|19|20|21)\d{2}\b""")

private fun JSONObject.providerReleaseYear(): Int? =
    sequenceOf("year", "releaseYear", "releaseDate", "firstAirDate")
        .mapNotNull { key -> text(key)?.let { releaseYearPattern.find(it)?.value?.toInt() } }
        .firstOrNull()

internal data class SectionPageSource(
    val provider: ProviderRef,
    val requestSection: String?,
    val displayName: String,
    val hasNext: Boolean = false,
) {
    val key: String get() = "${provider.key}|${requestSection.orEmpty()}|$displayName"
}

internal data class ProviderSection(
    val name: String,
    val titles: List<ProviderTitle>,
    val id: String = name,
    val requestSection: String? = null,
    val hasNext: Boolean = false,
    val pageSources: List<SectionPageSource> = emptyList(),
)

internal data class ProviderPageResult(
    val titles: List<ProviderTitle>,
    val hasNext: Boolean,
)

internal data class ProviderTitleDetail(val title: ProviderTitle, val item: MediaItem, val movieData: String?)

internal class ProviderCatalog(
    private val engine: ProviderEngine,
    private val heroCache: android.content.SharedPreferences,
    homeStorage: android.content.SharedPreferences,
    private val versionOf: (ProviderRef) -> Long = { it.file.lastModified() },
) {
    private val homeCache = ProviderHomeCache(System::currentTimeMillis, ttlMs = 15 * 60_000L,
        storage = homeStorage, versionOf = versionOf)
    private data class DetailCacheEntry(val until: Long, val modified: Long, val value: ProviderTitleDetail)
    private val detailsCache = android.util.LruCache<String, DetailCacheEntry>(20)
    private data class ProviderRequest(
        val provider: String, val version: Long, val value: String, val backgroundArtwork: Boolean = false,
    )
    private data class Timed<T>(val until: Long, val result: T)
    private val detailRequests = RequestCoalescer<ProviderRequest, ProviderTitleDetail>()
    private val posterRequests = RequestCoalescer<ProviderRequest, List<ArtworkCandidate>>()
    private val posterFallbacks = android.util.LruCache<ProviderRequest, Timed<List<ArtworkCandidate>>>(120)
    private val posterSlots = Semaphore(2)
    private val homePageRequests = RequestCoalescer<ProviderRequest, ProviderPageResult>()
    private val searches = RequestCoalescer<ProviderRequest, ProviderPageResult>()
    private val searchCache = android.util.LruCache<ProviderRequest, Timed<ProviderPageResult>>(120)
    private val linkRequests = RequestCoalescer<ProviderRequest, List<StreamResult>>()
    private val linkCache = android.util.LruCache<ProviderRequest, Timed<List<StreamResult>>>(65)
    private val emptySources = android.util.LruCache<ProviderRequest, Long>(65)
    private val heroLocks = List(8) { kotlinx.coroutines.sync.Mutex() }

    fun cachedHero(title: ProviderTitle): CatalogHeroSlide? {
        val record = heroCache.getString(title.key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (record.optInt("metadataVersion") != 2 || record.optLong("modified") != versionOf(title.provider) ||
            System.currentTimeMillis() - record.optLong("savedAt") !in 0..86_400_000L) return null
        val labels = record.optJSONArray("labels")
        val metadata = (0 until (labels?.length() ?: 0)).mapNotNull { labels?.optString(it)?.takeIf(String::isNotBlank) }
        return CatalogHeroSlide(record.optString("name", title.name), record.text("backdrop") ?: title.poster, metadata, record.text("logo"), record.stringMap("headers").ifEmpty { title.posterHeaders })
    }

    suspend fun hero(title: ProviderTitle, artwork: TmdbService? = null): CatalogHeroSlide =
        heroLocks[(title.key.hashCode() and Int.MAX_VALUE) % heroLocks.size].withLock {
            cachedHero(title)?.let { return@withLock it }
            val version = versionOf(title.provider)
            val item = details(title).item
            val year = item.year ?: title.year
            val imdb = item.imdbRating ?: artwork?.imdbRating(item)
            val tags = mediaPresentationLabels(item.copy(year = year), imdb)
            val name = item.title.ifBlank { title.name.ifBlank { title.provider.name } }
            val backdrop = item.bannerUrl ?: title.poster ?: item.posterUrl.takeIf(String::isNotBlank)
            val headers = if (backdrop == title.poster) title.posterHeaders.ifEmpty { item.headers } else item.headers
            val now = System.currentTimeMillis()
            val record = JSONObject().put("metadataVersion", 2).put("name", name).put("labels", JSONArray(tags)).put("backdrop", backdrop)
                .put("logo", item.logoUrl).put("headers", JSONObject(headers))
                .put("savedAt", now).put("modified", version)
            synchronized(heroCache) {
                val entries = heroCache.all
                val editor = heroCache.edit()
                if (entries.size >= 128 && title.key !in entries) {
                    entries.minByOrNull { (_, value) ->
                        runCatching { JSONObject(value as String).optLong("savedAt") }.getOrDefault(0L)
                    }?.let { editor.remove(it.key) }
                }
                editor.putString(title.key, record.toString()).apply()
            }
            CatalogHeroSlide(name, backdrop, tags, item.logoUrl, headers)
        }

    suspend fun cachedHome(provider: ProviderRef): List<ProviderSection>? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { homeCache.read(provider, allowStale = true) }

    suspend fun home(
        provider: ProviderRef,
        refresh: Boolean = false,
        onSections: (List<ProviderSection>) -> Unit = {},
    ): List<ProviderSection> {
        if (!provider.hasHome) return emptyList()
        if (!refresh) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { homeCache.read(provider) }?.let { return it }
        }
        val modifiedMs = versionOf(provider)
        val sections = collectProviderHome(provider.homeSections, onSections, provider.sequentialHomeDelayMs) { section ->
            val replies = objectCall("mainPage", provider.params().apply {
                put("page", 1)
                if (section != null) put("section", section)
                put("allowVerificationPage", refresh)
            })
                .objects("sections")
            val rows = replies.mapNotNull { row ->
                if (row.text("error") != null) return@mapNotNull null
                val name = row.text("name") ?: section ?: provider.name
                val reqSection = row.text("requestSection") ?: section
                val hasNext = row.optBoolean("hasNext", false)
                val titles = row.objects("items").mapNotNull { title(provider, it, allowMissingName = true) }
                if (titles.isEmpty()) null else ProviderSection(
                    name = name,
                    titles = titles,
                    id = name,
                    requestSection = reqSection,
                    hasNext = hasNext,
                    pageSources = listOf(SectionPageSource(provider, reqSection, name, hasNext)),
                )
            }
            val failures = replies.mapNotNull { row ->
                row.text("error")?.let { providerFailureMessage(it, row.text("errorType")) }
            }
            ProviderHomeReply(rows, failures.firstOrNull())
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { homeCache.write(provider, sections, modifiedMs) }
        return sections
    }

    /** Loads a subsequent page (page >= 2) for a single CloudStream mainPage section, coalescing duplicate requests. */
    suspend fun homePage(
        provider: ProviderRef,
        requestSection: String?,
        sectionName: String,
        page: Int,
    ): ProviderPageResult {
        if (!provider.hasHome || page < 1) return ProviderPageResult(emptyList(), hasNext = false)
        val reqKey = ProviderRequest(provider.key, versionOf(provider), "${requestSection.orEmpty()}|$sectionName|$page")
        return homePageRequests.await(reqKey) {
            val replies = objectCall("mainPage", provider.params().apply {
                put("page", page)
                if (requestSection != null) put("section", requestSection)
                put("allowVerificationPage", false)
            }).objects("sections")
            val okRows = replies.filter { it.text("error") == null }
            if (okRows.isEmpty()) {
                val err = replies.firstNotNullOfOrNull { row ->
                    row.text("error")?.let { providerFailureMessage(it, row.text("errorType")) }
                }
                if (err != null) throw IOException(err)
                return@await ProviderPageResult(emptyList(), hasNext = false)
            }
            val matching = okRows.filter { row ->
                val n = row.text("name")
                val r = row.text("requestSection")
                (sectionName.isNotBlank() && n.equals(sectionName, ignoreCase = true)) ||
                    (requestSection != null && r.equals(requestSection, ignoreCase = true))
            }.ifEmpty { okRows }
            val titles = matching.flatMap { row ->
                row.objects("items").mapNotNull { title(provider, it, allowMissingName = true) }
            }.distinctBy(ProviderTitle::key)
            val hasNext = matching.any { it.optBoolean("hasNext", false) } && titles.isNotEmpty()
            ProviderPageResult(titles, hasNext)
        }
    }

    suspend fun diagnosticHome(provider: ProviderRef): List<ProviderTitle> {
        if (!provider.hasHome) return emptyList()
        val params = provider.params().put("allowVerificationPage", false)
        provider.homeSections.firstOrNull()?.let { params.put("section", it) }
        return objectCall("mainPage", params).objects("sections")
            .filter { it.text("error") == null }
            .flatMap { it.objects("items") }
            .mapNotNull { title(provider, it, allowMissingName = true) }
            .distinctBy(ProviderTitle::key)
    }

    suspend fun searchPage(
        provider: ProviderRef,
        query: String,
        page: Int = 1,
        refresh: Boolean = false,
    ): ProviderPageResult {
        if (page < 1) return ProviderPageResult(emptyList(), hasNext = false)
        val cleanQuery = query.trim()
        val key = ProviderRequest(provider.key, versionOf(provider), "$cleanQuery|$page")
        return searches.await(key) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (refresh) searchCache.remove(key)
            searchCache.get(key)?.takeIf { it.until > now }?.result ?: run {
                val reply = objectCall("search", provider.params().put("query", cleanQuery).put("page", page))
                val rawItems = reply.objects("items").mapNotNull { title(provider, it) }.distinctBy(ProviderTitle::key)
                val items = if (page == 1) rawItems.rankSearchTitles(query, ProviderTitle::name) else rawItems
                val hasNext = reply.optBoolean("hasNext", false) && items.isNotEmpty()
                ProviderPageResult(items, hasNext).also { result ->
                    searchCache.put(key, Timed(now + if (result.titles.isEmpty()) 20_000 else 120_000, result))
                }
            }
        }
    }

    suspend fun search(provider: ProviderRef, query: String, refresh: Boolean = false): List<ProviderTitle> =
        searchPage(provider, query, page = 1, refresh = refresh).titles

    private val titleMatches = android.util.LruCache<ProviderMatchKey, List<ProviderTitle>>(32)

    data class ProviderMatchKey(val titleKey: String, val name: String, val year: String, val providers: List<Pair<String, Long>>)

    fun matchKey(title: TmdbTitle, providers: List<ProviderRef>) =
        ProviderMatchKey(title.key, title.title, title.year, providers.map { it.key to versionOf(it) }.sortedBy { it.first })

    fun cachedMatches(key: ProviderMatchKey): List<ProviderTitle>? = titleMatches.get(key)

    fun storeMatches(key: ProviderMatchKey, matches: List<ProviderTitle>) {
        titleMatches.put(key, matches)
    }

    suspend fun searchAll(
        providers: List<ProviderRef>,
        query: String,
        onFailure: (index: Int, provider: ProviderRef, issue: String) -> Unit = { _, _, _ -> },
        onResult: (index: Int, section: ProviderSection) -> Unit,
    ) {
        kotlinx.coroutines.withTimeoutOrNull(30_000L) {
            coroutineScope {
                val gate = Semaphore(6)
                providers.forEachIndexed { index, provider ->
                    launch {
                        gate.withPermit {
                            val found = try {
                                kotlinx.coroutines.withTimeoutOrNull(8_000L) { searchPage(provider, query, page = 1) }
                                    ?: throw java.io.IOException("Provider search timed out")
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                onFailure(index, provider, providerFailureMessage(error))
                                return@withPermit
                            }
                            onResult(
                                index,
                                ProviderSection(
                                    name = provider.name,
                                    titles = found.titles,
                                    id = provider.key,
                                    hasNext = found.hasNext,
                                    pageSources = listOf(SectionPageSource(provider, null, provider.name, found.hasNext)),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun posterAlternatives(title: ProviderTitle): List<ArtworkCandidate> {
        val key = ProviderRequest(title.provider.key, versionOf(title.provider), title.url, backgroundArtwork = true)
        return posterRequests.await(key) {
            val now = android.os.SystemClock.elapsedRealtime()
            posterFallbacks.get(key)?.takeIf { now < it.until }?.let { return@await it.result }
            val item = try {
                posterSlots.withPermit {
                    kotlinx.coroutines.withTimeoutOrNull(4_500L) { details(title, backgroundArtwork = true).item }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            val candidates = listOfNotNull(
                item?.posterUrl?.takeIf(String::isNotBlank)?.let { ArtworkCandidate(it, item.headers) },
            )
            val ttl = if (candidates.isEmpty()) 60_000L else 600_000L
            posterFallbacks.put(key, Timed(android.os.SystemClock.elapsedRealtime() + ttl, candidates))
            candidates
        }
    }

    suspend fun details(title: ProviderTitle, backgroundArtwork: Boolean = false, refresh: Boolean = false): ProviderTitleDetail {
        val modified = versionOf(title.provider)
        return detailRequests.await(ProviderRequest(title.provider.key, modified, title.url, backgroundArtwork)) {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            if (refresh) detailsCache.remove(title.key)
            detailsCache.get(title.key)?.takeIf { it.modified == modified && elapsed < it.until }?.let { return@await it.value }
            val data = objectCall("load", title.provider.params().put("url", title.url)
                .put("backgroundArtwork", backgroundArtwork))
            val detailType = data.text("type") ?: data.text("contentType")
            val episodeItems = data.objects("episodes").map { episode ->
                MediaEpisode.from(JSONObject(episode.toString())
                    .put("url", episode.text("data"))
                    .put("runtime", episode.number("runTime"))
                    .put("rating", episode.opt("score"))
                    .put("airedAt", episode.opt("date"))
                    .put("dubStatus", episode.text("dub")))
            }
            val item = MediaItem.from(JSONObject(data.toString())
                .put("type", detailType ?: title.contentType ?: title.kind.name)
                .put("title", data.text("name") ?: title.name)
                .put("posterUrl", providerImageAddress(data.text("posterUrl"), title.url) ?: title.poster)
                .put("backgroundPosterUrl", providerImageAddress(data.text("backgroundPosterUrl") ?: data.text("bannerUrl"), title.url))
                .put("year", data.providerReleaseYear() ?: title.year)
                .put("description", data.text("plot"))
                .put("provider", title.provider.name)
                .put("source", "cloudstream")
                .put("syncData", data.optJSONObject("syncIds"))
                .put("headers", JSONObject(data.stringMap("posterHeaders").ifEmpty { title.posterHeaders }))
                .put("episodes", JSONArray(numberProviderEpisodes(episodeItems).map(MediaEpisode::json))))
            val typeMetadata = detailType?.let { mapOf("providerContentType" to it) } ?: title.contentTypeMetadata()
            ProviderTitleDetail(
                title, item.copy(syncData = item.syncData + ("providerKey" to title.provider.key) + typeMetadata), data.text("dataUrl"),
            ).also {
                if (!backgroundArtwork) {
                    detailsCache.put(title.key, DetailCacheEntry(android.os.SystemClock.elapsedRealtime() + 600_000L, modified, it))
                }
            }
        }
    }

    suspend fun sources(title: ProviderTitle, token: String, refresh: Boolean = false): List<StreamResult> {
        val key = ProviderRequest(title.provider.key, versionOf(title.provider), token)
        return linkRequests.await(key) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (refresh) linkCache.remove(key)
            linkCache.get(key)?.takeIf { it.until > now }?.result ?: resolveSources(title, token).also { results ->
                if (results.isNotEmpty()) {
                    val ttl = if (results.any(StreamResult::mayExpireQuickly)) 90_000L else 20 * 60_000L
                    linkCache.put(key, Timed(android.os.SystemClock.elapsedRealtime() + ttl, results))
                }
            }
        }
    }

    fun hasNoPublishedSources(title: ProviderTitle, token: String): Boolean {
        val key = ProviderRequest(title.provider.key, versionOf(title.provider), token)
        return (emptySources.get(key) ?: 0L) > android.os.SystemClock.elapsedRealtime()
    }

    private suspend fun resolveSources(title: ProviderTitle, token: String): List<StreamResult> {
        val key = ProviderRequest(title.provider.key, versionOf(title.provider), token)
        val result = objectCall("loadLinks", title.provider.params().put("data", token))
        val links = result.objects("links")
        if (links.isEmpty() && !result.optBoolean("fullScreen") && !result.optBoolean("completed", true)) {
            throw ProviderIssueException(ProviderIssue.Timeout)
        }
        if (links.isEmpty() && !result.optBoolean("fullScreen") && result.optBoolean("completed") && result.text("error") == null) {
            emptySources.put(key, android.os.SystemClock.elapsedRealtime() + 60_000L)
        } else {
            emptySources.remove(key)
        }
        val captions = result.objects("subtitles").mapNotNull { row ->
            val url = row.text("url") ?: return@mapNotNull null
            SubtitleFile(url, row.optString("lang", "Unknown"), row.text("lang"))
        }
        return links.mapNotNull { link ->
            val address = link.text("url") ?: return@mapNotNull null
            val headers = link.optJSONObject("headers") ?: JSONObject()
            val referer = link.text("referer")
            if (referer != null && !headers.keys().asSequence().any { it.equals("Referer", true) }) {
                headers.put("Referer", referer)
            }
            val drm = link.optJSONObject("drm")
            StreamResult.from(JSONObject(link.toString())
                .put("url", address)
                // Source names are never shown to users.
                .put("source", (link.text("name") ?: link.text("source") ?: "Server")
                    .replace(title.provider.name, "Server", ignoreCase = true))
                .put("providerName", "Server")
                .put("headers", headers)
                .put("subtitles", JSONArray(captions.map(SubtitleFile::json)))
                .put("drmKid", drm?.text("kid"))
                .put("drmKey", drm?.text("key"))
                .put("licenseUrl", drm?.text("licenseUrl"))
                .put("drmScheme", drm?.text("uuid"))
                .put("drmKeyType", drm?.text("kty"))
                .put("drmKeyRequestParameters", drm?.optJSONObject("keyRequestParameters")))
        }.distinctBy { Triple(it.url, it.headers, it.licenseUrl) }
    }

    private suspend fun objectCall(method: String, values: JSONObject): JSONObject =
        engine.call(method, values) as? JSONObject ?: throw IOException("Invalid provider response")

    private fun title(provider: ProviderRef, data: JSONObject, allowMissingName: Boolean = false): ProviderTitle? {
        val address = data.text("url") ?: return null
        // Some providers return poster-only catalog cards and supply the title on the details call.
        val name = data.text("name") ?: data.text("title") ?: if (allowMissingName) "" else return null
        val type = data.text("type") ?: data.text("contentType")
        return ProviderTitle(provider, name, address, providerImageAddress(data.text("posterUrl"), address), MediaKind.from(type), data.providerReleaseYear(), type,
            data.stringMap("posterHeaders"))
    }
}
