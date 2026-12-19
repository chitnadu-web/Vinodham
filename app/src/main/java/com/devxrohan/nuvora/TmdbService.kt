package com.devxrohan.nuvora

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit

internal fun TmdbTitle.toMediaItem() = MediaItem(
    title = title,
    url = key,
    posterUrl = poster.orEmpty(),
    bannerUrl = backdrop,
    description = overview,
    kind = MediaKind.from(kind),
    year = year.toIntOrNull(),
    tmdbId = playbackTmdbId,
    imdbId = imdbId,
    syncData = buildMap {
        if (anilist) put("anilist", id.toString())
        malId?.takeIf { it > 0 }?.let { put("mal", it.toString()) }
        searchContentType?.let { put("providerContentType", it) }
    },
    source = if (anilist) "anilist" else "tmdb",
)

internal fun MediaItem.toTmdbTitle(): TmdbTitle? {
    val fromAnime = source == "anilist" && url.startsWith("anilist:")
    val id = (if (fromAnime) url.substringAfter(':').toIntOrNull() else tmdbId)?.takeIf { it > 0 } ?: return null
    val type = when (kind) {
        MediaKind.movie -> "movie"
        MediaKind.series, MediaKind.anime -> "tv"
        else -> return null
    }
    return TmdbTitle(id, type, title, posterUrl.takeIf(String::isNotBlank),
        bannerUrl, year?.toString().orEmpty(), description.orEmpty(), imdbId, fromAnime, tmdbId.takeIf { fromAnime },
        syncData["mal"]?.toIntOrNull())
}

internal data class TmdbSeason(val number: Int, val name: String)
internal data class TmdbEpisode(
    val number: Int,
    val name: String,
    val overview: String?,
    val still: String?,
    val airDate: String?,
    val runtime: Int?,
)

internal data class TmdbCredit(val id: Int, val name: String, val role: String?, val image: String?)
internal data class TmdbCompany(val id: Int, val name: String, val logo: String?)
internal data class TmdbTrailer(val key: String, val name: String)

internal data class TmdbDetails(
    val title: TmdbTitle,
    val releaseDate: String?,
    val rating: Double?,
    val duration: Int?,
    val certification: String?,
    val director: String?,
    val genres: List<String>,
    val seasons: List<TmdbSeason>,
    val cast: List<TmdbCredit>,
    val companies: List<TmdbCompany>,
    val trailers: List<TmdbTrailer>,
    val status: String?,
    val originalLanguage: String?,
    val tagline: String?,
    val logo: String?,
    val inlineEpisodes: List<TmdbEpisode>? = null,
    val recommendations: List<TmdbTitle> = emptyList(),
)

private val searchYear = Regex("""\b(19|20)\d{2}\b""")
private val searchSpaces = Regex("""\s+""")
private val searchLanguages = mapOf(
    "kannada" to "kn", "tamil" to "ta", "telugu" to "te", "hindi" to "hi",
    "malayalam" to "ml", "english" to "en", "korean" to "ko", "japanese" to "ja",
)

internal fun hasTmdbCatalog(apiKey: String): Boolean =
    apiKey.isNotBlank() || BuildConfig.TMDB_FALLBACK_URL.isNotBlank()

internal class TmdbService(
    context: android.content.Context,
    private val addons: AddonRepository,
    private val television: Boolean = false,
) {
    private companion object {
        @Volatile private var sharedArtworkCache: okhttp3.Cache? = null
        private fun artworkCache(context: android.content.Context): okhttp3.Cache =
            sharedArtworkCache ?: synchronized(this) {
                sharedArtworkCache ?: okhttp3.Cache(java.io.File(context.cacheDir, "catalog-artwork"), 64L * 1024 * 1024)
                    .also { sharedArtworkCache = it }
            }
    }
    private val catalogRequests = RequestCoalescer<String, String>()
    private data class HomePageKey(val shelf: ExploreShelf, val apiKey: String, val language: String, val filters: ExploreFilters)
    private data class HomePage(val page: ExplorePage<TmdbTitle>, val loadedAt: Long)
    private val homePages = LruCache<HomePageKey, HomePage>(24)

    fun cachedHomePage(shelf: ExploreShelf, apiKey: String, language: String, filters: ExploreFilters): ExplorePage<TmdbTitle>? =
        homePages.get(HomePageKey(shelf, apiKey, language, filters))
            ?.takeIf { android.os.SystemClock.elapsedRealtime() - it.loadedAt < 120_000L }?.page

    suspend fun homePage(shelf: ExploreShelf, apiKey: String, language: String, filters: ExploreFilters): ExplorePage<TmdbTitle> {
        if (BuildConfig.CATALOG_PREVIEW != "picker") return shelf.load(this, apiKey, language, filters, 1)
        return cachedHomePage(shelf, apiKey, language, filters)
            ?: shelf.load(this, apiKey, language, filters, 1).also {
                homePages.put(HomePageKey(shelf, apiKey, language, filters), HomePage(it, android.os.SystemClock.elapsedRealtime()))
            }
    }
    private val client = AppNetwork.builder().callTimeout(15, TimeUnit.SECONDS).build()
    private val diskArtwork = artworkCache(context)
    private val artworkClient = client.newBuilder().cache(diskArtwork).addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isSuccessful && response.header("Cache-Control") == null && response.header("Expires") == null &&
            response.header("Set-Cookie") == null && response.header("Content-Type")?.startsWith("image/") == true) {
            response.newBuilder().header("Cache-Control", "max-age=86400").build()
        } else response
    }.build()
    private class ArtworkOrigin(val url: okhttp3.HttpUrl, val headerNames: Set<String>)
    private val headerArtworkClient = client.newBuilder().cache(null).addNetworkInterceptor { chain ->
        val request = chain.request()
        val origin = request.tag(ArtworkOrigin::class.java)
        if (origin != null && (request.url.host != origin.url.host || request.url.port != origin.url.port ||
                request.url.scheme != origin.url.scheme)) {
            val redirected = request.newBuilder()
            origin.headerNames.forEach { redirected.removeHeader(it) }
            chain.proceed(redirected.build())
        } else chain.proceed(request)
    }.build()
    private data class ArtworkKey(val url: String, val size: Int, val target: ArtworkTarget?, val headers: okhttp3.Headers)
    private val imageSlots = Semaphore(4)
    private val imageRequests = RequestCoalescer<ArtworkKey, Bitmap?>()
    private val images = object : LruCache<ArtworkKey, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: ArtworkKey, value: Bitmap) = value.allocationByteCount
    }
    private val imageCacheLock = Any()
    private var imageCacheGeneration = 0

    private data class SuggestionKey(val apiKey: String, val query: String)
    private data class RecentSuggestions(val loadedAt: Long, val titles: List<String>)
    private val suggestionCache = LruCache<SuggestionKey, RecentSuggestions>(80)
    private val suggestionRequests = RequestCoalescer<SuggestionKey, List<String>>()
    private val successfulSuggestionKeys = LruCache<String, String>(4)
    private val browsedTitles = LruCache<String, String>(600)
    private val suggestionsClient = client.newBuilder().callTimeout(1_800, TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private data class CatalogResponse(val until: Long, val json: String)
    private val catalogResponses = LruCache<String, CatalogResponse>(32)
    private data class ImdbLookup(val key: String, val imdb: String, val kind: String)
    private val imdbMappings = LruCache<ImdbLookup, Int>(100)

    suspend fun imdbRating(item: MediaItem): Double? {
        return try { withTimeoutOrNull(4_000) { addons.imdbRating(item) } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    suspend fun resolveNuvioTitle(title: TmdbTitle, apiKey: String): TmdbTitle? {
        if (title.playbackTmdbId != null) return title
        val imdb = title.imdbId?.trim()?.takeIf { it.matches(Regex("tt[0-9]+")) } ?: return null
        if (!hasTmdbCatalog(apiKey) || title.kind !in setOf("movie", "tv")) return null
        return tmdbIdForImdb(imdb, title.kind, apiKey)?.let { title.copy(mappedTmdbId = it) }
    }

    suspend fun syncedTitle(entry: SyncProgressItem, apiKey: String): TmdbTitle? {
        val kind = if (entry.kind == MediaKind.movie) "movie" else "tv"
        val id = entry.tmdbId ?: entry.imdbId?.takeIf { hasTmdbCatalog(apiKey) }
            ?.let { tmdbIdForImdb(it, kind, apiKey) } ?: return null
        return TmdbTitle(id, kind, entry.title, null, null, "", "", entry.imdbId)
    }

    private suspend fun tmdbIdForImdb(imdb: String, kind: String, apiKey: String): Int? {
        val lookup = ImdbLookup(apiKey, imdb, kind)
        return imdbMappings.get(lookup) ?: get("find/$imdb", apiKey, "en-US", extra = mapOf("external_source" to "imdb_id"))
            .objects("${kind}_results").firstNotNullOfOrNull { it.number("id")?.takeIf { id -> id > 0 } }
            ?.also { imdbMappings.put(lookup, it) }
    }

    suspend fun providerBackdrop(item: MediaItem, apiKey: String, language: String): String? =
        providerCatalogArtwork(item, apiKey, language, poster = false)

    private val posterLookupSlots = Semaphore(3)

    suspend fun providerPoster(item: MediaItem, apiKey: String): String? =
        posterLookupSlots.withPermit {
            withTimeoutOrNull(4_000) { providerCatalogArtwork(item, apiKey, "en-US", poster = true) }
        }

    private suspend fun providerCatalogArtwork(item: MediaItem, apiKey: String, language: String, poster: Boolean): String? {
        if (!hasTmdbCatalog(apiKey) || item.title.isBlank()) return null
        val kind = when (item.kind) {
            MediaKind.movie -> "movie"
            MediaKind.series -> "tv"
            MediaKind.anime -> if (item.episodes.isEmpty()) "movie" else "tv"
            else -> return null
        }
        val id = item.tmdbId?.takeIf { it > 0 } ?: item.imdbId
            ?.takeIf { it.matches(Regex("tt[0-9]+")) }
            ?.let { tmdbIdForImdb(it, kind, apiKey) }
        if (id != null) {
            val title = TmdbTitle(id, kind, item.title, null, null, "", item.year?.toString().orEmpty())
            val cached = cachedDetails(title, apiKey, language)?.title
            return (if (poster) cached?.poster else cached?.backdrop)
                ?: get("$kind/$id", apiKey, language).text(if (poster) "poster_path" else "backdrop_path")
        }
        val query = if (poster) item.title.trim() else metadataTitleWords(item.title).joinToString(" ")
        if (query.isBlank() || poster && item.year == null) return null
        val results = get("search/$kind", apiKey, language, query).objects("results")
        if (!poster) return selectMetadataMatch(item.title, item.year, results.mapNotNull { toTitle(it, kind) })?.backdrop
        val expected = foldForSearch(item.title)
        val originalTitleKey = if (kind == "movie") "original_title" else "original_name"
        return results.mapNotNull { row ->
            val candidate = toTitle(row, kind) ?: return@mapNotNull null
            val exactTitle = foldForSearch(candidate.title) == expected ||
                row.text(originalTitleKey)?.let(::foldForSearch) == expected
            candidate.takeIf { exactTitle && it.year.toIntOrNull() == item.year }
        }.distinctBy(TmdbTitle::key).singleOrNull()?.poster
    }

    suspend fun resolveProviderIdentity(item: MediaItem, apiKey: String, language: String): MediaItem {
        if (!hasTmdbCatalog(apiKey) || item.title.isBlank()) return item
        val validImdb = Regex("tt[0-9]+")
        val imdb = item.imdbId?.trim()?.takeIf { it.matches(validImdb) }
        val id = item.tmdbId?.takeIf { it > 0 }
        if (imdb != null && id != null) return item
        val kind = when (item.kind) {
            MediaKind.movie -> "movie"
            MediaKind.series -> "tv"
            MediaKind.anime -> if (item.episodes.isNotEmpty()) "tv" else return item
            else -> return item
        }
        if (imdb != null) {
            return tmdbIdForImdb(imdb, kind, apiKey)?.let { item.copy(tmdbId = it) } ?: item
        }
        val resolved = id ?: run {
            val query = metadataTitleWords(item.title).joinToString(" ")
            if (query.isEmpty()) return item
            val candidates = get("search/$kind", apiKey, language, query).objects("results").mapNotNull { toTitle(it, kind) }
            selectMetadataMatch(item.title, item.year, candidates)?.id ?: return item
        }
        val resolvedImdb = try {
            get("$kind/$resolved/external_ids", apiKey, language).text("imdb_id")?.takeIf { it.matches(validImdb) }
        } catch (_: IOException) {
            null
        }
        return item.copy(tmdbId = resolved, imdbId = resolvedImdb ?: item.imdbId)
    }

    suspend fun playbackAdvisoryMetadata(item: MediaItem, language: String, apiKey: String): Pair<String?, String?> {
        val imdb = item.imdbId
        val rating = item.contentRating
        val known = item.toTmdbTitle()
        val cached = known?.let { cachedDetails(it, apiKey, language) }
        val knownImdb = imdb ?: cached?.title?.imdbId
        val knownRating = rating ?: cached?.certification
        if (!hasTmdbCatalog(apiKey) || (knownImdb != null && knownRating != null)) return knownImdb to knownRating

        val kind = when (item.kind) {
            MediaKind.movie -> "movie"
            MediaKind.series, MediaKind.anime -> "tv"
            else -> return knownImdb to knownRating
        }
        val id = known?.playbackTmdbId ?: if (knownImdb != null) {
            tmdbIdForImdb(knownImdb, kind, apiKey)
        } else {
            val title = item.title.substringBeforeLast(" · ")
            val words = metadataTitleWords(title)
            val candidates = if (words.isEmpty()) emptyList() else
                get("search/$kind", apiKey, language, words.joinToString(" ")).objects("results")
            val englishName = if (kind == "movie") "original_title" else "original_name"
            candidates.mapNotNull { row ->
                val candidate = toTitle(row, kind) ?: return@mapNotNull null
                candidate.takeIf {
                    val names = listOfNotNull(it.title, row.text(englishName))
                    names.any { name -> metadataTitleWords(name) == words } &&
                        (item.year == null || it.year.toIntOrNull() == item.year)
                }
            }.distinctBy(TmdbTitle::id).singleOrNull()?.id
        } ?: return knownImdb to knownRating

        val movie = kind == "movie"
        val path = if (movie) "release_dates" else "content_ratings"
        val data = get("$kind/$id", apiKey, language, extra = mapOf("append_to_response" to "external_ids,$path"))
        val country = language.substringAfter('-', "").uppercase(java.util.Locale.ROOT)
        val regions = data.optJSONObject(path)?.objects("results").orEmpty()
        val certification = sequenceOf(country, "US").distinct().filter(String::isNotEmpty).firstNotNullOfOrNull { region ->
            val entry = regions.firstOrNull { it.text("iso_3166_1") == region }
            if (movie) entry?.objects("release_dates")?.firstNotNullOfOrNull { it.text("certification") }
            else entry?.text("rating")
        }
        val foundImdb = data.text("imdb_id") ?: data.optJSONObject("external_ids")?.text("imdb_id")
        return (knownImdb ?: foundImdb) to (knownRating ?: certification)
    }

    fun cachedTitleSuggestions(query: String, apiKey: String): List<String>? =
        suggestionCache.get(SuggestionKey(apiKey, query.trim().lowercase(java.util.Locale.ROOT)))
            ?.takeIf { android.os.SystemClock.elapsedRealtime() - it.loadedAt < 86_400_000L }?.titles

    fun browsedTitleSuggestions(query: String): List<String> {
        val order = SearchTitleOrder(query)
        return browsedTitles.snapshot().values.map { title -> title to order.score(title) }
            .filter { (_, score) -> score > 0 }
            .sortedByDescending { (_, score) -> score }
            .take(10).map { (title, _) -> title }
    }

    suspend fun titleSuggestions(query: String, apiKey: String): List<String> {
        val term = query.trim()
        if (term.length < 2) return emptyList()
        val key = SuggestionKey(apiKey, term.lowercase(java.util.Locale.ROOT))
        return suggestionRequests.await(key) {
            val tmdb = cachedTitleSuggestions(term, apiKey) ?: loadTmdbTitleSuggestions(term, apiKey).also { names ->
                if (names.isNotEmpty()) {
                    suggestionCache.put(key, RecentSuggestions(android.os.SystemClock.elapsedRealtime(), names))
                }
            }
            tmdb.ifEmpty { addons.publicCatalogSuggestions(term) }
        }
    }

    private suspend fun loadTmdbTitleSuggestions(term: String, apiKey: String): List<String> {
        val direct = withTimeoutOrNull(2_200) { directTitleSuggestions(term, apiKey) }.orEmpty()
        if (direct.isNotEmpty()) return direct

        val fallback = BuildConfig.TMDB_FALLBACK_URL
        if (fallback.isNotBlank()) {
            try {
                val names = readTitleSuggestions(fallback.toHttpUrl(), term, null)
                if (names.isNotEmpty()) return names
            } catch (_: IOException) {
            } catch (_: JSONException) {
            }
        }
        return emptyList()
    }

    private suspend fun directTitleSuggestions(term: String, apiKey: String): List<String> {
        val direct = "https://api.themoviedb.org/3".toHttpUrl()
        val keys = buildList {
            successfulSuggestionKeys.get(apiKey)?.let(::add)
            add(apiKey)
        }.filter(String::isNotBlank).distinct()
        for (key in keys) {
            try {
                // An empty response is shared catalog data, so use the alternate catalog next.
                return readTitleSuggestions(direct, term, key).also { titles ->
                    if (titles.isNotEmpty()) successfulSuggestionKeys.put(apiKey, key)
                }
            } catch (failure: CatalogHttpException) {
                if (failure.status !in setOf(401, 403, 429)) break
            } catch (_: IOException) {
                break
            } catch (_: JSONException) {
                break
            }
        }
        return emptyList()
    }

    private suspend fun readTitleSuggestions(base: okhttp3.HttpUrl, term: String, key: String?): List<String> {
        val url = base.newBuilder().addPathSegments("search/multi")
            .addQueryParameter("query", term)
            .addQueryParameter("language", "en-US")
            .addQueryParameter("include_adult", "false")
            .apply { if (key != null) addQueryParameter("api_key", key) }
            .build()
        return suggestionsClient.read(Request.Builder().url(url).build()) { response ->
            if (!response.isSuccessful) throw CatalogHttpException(response.code)
            val data = JSONObject(response.body.string())
            if (data.optJSONArray("results") == null) {
                throw JSONException("Missing search results")
            }
            data.objects("results").asSequence()
                .filterNot { it.optBoolean("adult") }
                .mapNotNull { result ->
                    when (result.text("media_type")) {
                        "movie" -> result.text("title") ?: result.text("original_title")
                        "tv" -> result.text("name") ?: result.text("original_name")
                        else -> null
                    }
                }.distinctBy(::foldForSearch).toList().rankSearchTitles(term) { it }.take(10)
        }
    }

    suspend fun titles(
        path: String,
        apiKey: String,
        language: String,
        page: Int = 1,
        extra: Map<String, String> = emptyMap(),
    ): ExplorePage<TmdbTitle> {
        val data = get(path, apiKey, language, extra = extra + ("page" to page.toString()))
        val titles = data.objects("results").mapNotNull { item ->
            val kind = when {
                path.startsWith("movie/") || path.endsWith("/movie") || path.endsWith("/movie/week") -> "movie"
                path.startsWith("tv/") || path.endsWith("/tv") || path.endsWith("/tv/week") -> "tv"
                else -> item.text("media_type").orEmpty()
            }
            toTitle(item, kind)
        }.distinctBy(TmdbTitle::key)
        titles.forEach { browsedTitles.put(foldForSearch(it.title), it.title) }
        return ExplorePage(titles, page < data.optInt("total_pages", page).coerceAtMost(500))
    }

    suspend fun search(query: String, apiKey: String, page: Int): ExplorePage<TmdbTitle> {
        val yearText = searchYear.find(query)?.value
        val withoutYear = if (yearText == null) query else query.replace(yearText, "").replace("()", "").trim()
        val originalLanguage = searchLanguages.entries.firstOrNull { (name, _) -> withoutYear.contains(name, ignoreCase = true) }
        val clean = originalLanguage?.let { withoutYear.replace(it.key, "", ignoreCase = true) } ?: withoutYear
        val term = clean.trim().ifEmpty { query }.replace(searchSpaces, " ")
        val data = get("search/multi", apiKey, "en-US", term, mapOf("page" to page.toString()))
        val now = LocalDate.now()
        val titles = data.objects("results").asSequence().flatMap { item ->
            if (item.text("media_type") == "person") {
                item.objects("known_for").asSequence().map { it to (it.text("media_type") ?: "movie") }
            } else sequenceOf(item to item.text("media_type").orEmpty())
        }.mapNotNull { (item, kind) ->
            if (kind != "movie" && kind != "tv") return@mapNotNull null
            if (originalLanguage != null && item.text("original_language") != originalLanguage.value) return@mapNotNull null
            val rawDate = item.text(if (kind == "movie") "release_date" else "first_air_date") ?: return@mapNotNull null
            val date = try { LocalDate.parse(rawDate) } catch (_: DateTimeParseException) { return@mapNotNull null }
            if (date.isAfter(now) || (yearText != null && date.year.toString() != yearText)) return@mapNotNull null
            toTitle(item, kind)
        }.distinctBy(TmdbTitle::key).toList().rankSearchTitles(term, TmdbTitle::title)
        return ExplorePage(titles, titles.isNotEmpty() && page < data.optInt("total_pages", page).coerceAtMost(500))
    }

    suspend fun genres(kind: String, apiKey: String, language: String): List<TmdbGenre> {
        val path = "genre/$kind/list"
        val localized = get(path, apiKey, language).objects("genres")
        val english = if (language == "en-US" || localized.all { it.text("name") != null }) emptyMap()
            else get(path, apiKey, "en-US").objects("genres").associate { it.number("id") to it.text("name") }
        return localized.mapNotNull { genre ->
            val id = genre.number("id") ?: return@mapNotNull null
            val name = genre.text("name") ?: english[id] ?: return@mapNotNull null
            TmdbGenre(id, name)
        }.distinctBy(TmdbGenre::id).sortedBy(TmdbGenre::name)
    }

    private val detailSnapshots = LruCache<Triple<String, String, String>, TmdbDetails>(48)

    suspend fun catalogImdbId(title: TmdbTitle, apiKey: String, language: String): String? {
        title.imdbId?.let { return it }
        val id = title.playbackTmdbId ?: return null
        if (!hasTmdbCatalog(apiKey)) return null
        return get("${title.kind}/$id/external_ids", apiKey, language).text("imdb_id")
    }

    fun cachedDetails(title: TmdbTitle, apiKey: String, language: String): TmdbDetails? =
        detailSnapshots.get(Triple(title.key, apiKey, language))

    suspend fun detailsForEpisodes(title: TmdbTitle, apiKey: String, language: String): TmdbDetails {
        cachedDetails(title, apiKey, language)?.takeIf { it.seasons.isNotEmpty() }?.let { return it }
        return parseDetails(title, get("tv/${title.id}", apiKey, language), language).also {
            detailSnapshots.put(Triple(title.key, apiKey, language), it)
        }
    }

    suspend fun recommendations(title: TmdbTitle, apiKey: String, language: String): List<TmdbTitle> =
        get("${title.kind}/${title.id}/recommendations", apiKey, language).objects("results")
            .mapNotNull { toTitle(it, it.text("media_type") ?: title.kind) }
            .filterNot { it.key == title.key }.distinctBy(TmdbTitle::key).take(24)

    private fun parseDetails(title: TmdbTitle, data: JSONObject, language: String): TmdbDetails {
        val movie = title.kind == "movie"
        val ratings = if (movie) "release_dates" else "content_ratings"
        val credits = data.optJSONObject("credits")
        val usRating = data.optJSONObject(ratings)?.objects("results")
            ?.firstOrNull { it.text("iso_3166_1") == "US" }
        val parsed = toTitle(data, title.kind) ?: title
        val english = data.optJSONObject("translations")?.objects("translations")
            ?.firstOrNull { it.text("iso_639_1") == "en" && it.text("iso_3166_1") == "US" }
            ?.optJSONObject("data")
        val localizedTitle = parsed.copy(
            title = data.text(if (movie) "title" else "name")
                ?: english?.text(if (movie) "title" else "name") ?: title.title,
            overview = data.text("overview") ?: english?.text("overview") ?: title.overview,
            imdbId = data.text("imdb_id") ?: data.optJSONObject("external_ids")?.text("imdb_id") ?: title.imdbId,
        )
        return TmdbDetails(
            title = localizedTitle,
            releaseDate = data.text(if (movie) "release_date" else "first_air_date"),
            rating = data.optDouble("vote_average").takeIf { it > 0.0 },
            duration = (if (movie) data.number("runtime") else data.optJSONArray("episode_run_time")?.optInt(0))
                ?.takeIf { it > 0 },
            certification = if (movie) usRating?.objects("release_dates")?.firstNotNullOfOrNull { it.text("certification") }
                else usRating?.text("rating"),
            director = if (movie) credits?.objects("crew")?.firstOrNull { it.text("job") == "Director" }?.text("name")
                else data.objects("created_by").mapNotNull { it.text("name") }.joinToString(", ").takeIf(String::isNotBlank),
            genres = data.objects("genres").mapNotNull { it.text("name") },
            seasons = data.seasonList(),
            cast = credits?.objects("cast").orEmpty().mapNotNull {
                TmdbCredit(it.number("id") ?: return@mapNotNull null, it.text("name") ?: return@mapNotNull null,
                    it.text("character"), it.text("profile_path"))
            }.distinctBy(TmdbCredit::id),
            companies = data.objects("production_companies").mapNotNull {
                TmdbCompany(it.number("id") ?: return@mapNotNull null, it.text("name") ?: return@mapNotNull null, it.text("logo_path"))
            }.distinctBy(TmdbCompany::id),
            trailers = data.optJSONObject("videos")?.objects("results").orEmpty().mapNotNull {
                if (it.text("site") != "YouTube" || it.text("type") !in listOf("Trailer", "Teaser")) return@mapNotNull null
                val key = it.text("key")?.takeIf { key -> key.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return@mapNotNull null
                TmdbTrailer(key, it.text("name") ?: "Trailer")
            }.distinctBy(TmdbTrailer::key),
            status = data.text("status"),
            originalLanguage = data.text("original_language")?.uppercase(java.util.Locale.ROOT),
            tagline = data.text("tagline"),
            logo = pickLogo(data, language),
            recommendations = data.optJSONObject("recommendations")?.objects("results").orEmpty()
                .mapNotNull { toTitle(it, it.text("media_type") ?: title.kind) }
                .filterNot { it.key == title.key }.distinctBy(TmdbTitle::key).take(24),
        )
    }

    private fun pickLogo(data: JSONObject, language: String): String? {
        val logos = (data.optJSONObject("images") ?: data).objects("logos")
            .filter { it.text("file_path")?.endsWith(".png") == true }
        return listOf(language.substringBefore('-'), "en", null).firstNotNullOfOrNull { code ->
            logos.firstOrNull { it.text("iso_639_1") == code }?.text("file_path")
        } ?: logos.firstOrNull()?.text("file_path")
    }

    suspend fun seasons(title: TmdbTitle, apiKey: String, language: String): List<TmdbSeason> =
        get("tv/${title.id}", apiKey, language).seasonList()

    private fun JSONObject.seasonList() = objects("seasons").mapNotNull { row ->
        val number = row.number("season_number") ?: return@mapNotNull null
        TmdbSeason(number, row.text("name") ?: "Season $number")
    }.distinctBy(TmdbSeason::number).sortedBy(TmdbSeason::number)

    private data class EpisodeKey(val titleId: Int, val season: Int, val apiKey: String, val language: String)
    private data class EpisodeResponse(val until: Long, val episodes: List<TmdbEpisode>)
    private val episodeRequests = RequestCoalescer<EpisodeKey, List<TmdbEpisode>>()
    private val seasonEpisodes = object : LruCache<EpisodeKey, EpisodeResponse>(8_000) {
        override fun sizeOf(key: EpisodeKey, value: EpisodeResponse): Int = value.episodes.size.coerceAtLeast(100)
    }

    fun cachedEpisodes(title: TmdbTitle, season: Int, apiKey: String, language: String): List<TmdbEpisode>? =
        seasonEpisodes.get(EpisodeKey(title.id, season, apiKey, language))
            ?.takeIf { android.os.SystemClock.elapsedRealtime() < it.until }?.episodes

    suspend fun episodes(title: TmdbTitle, season: Int, apiKey: String, language: String): List<TmdbEpisode> =
        episodeRequests.await(EpisodeKey(title.id, season, apiKey, language)) {
            cachedEpisodes(title, season, apiKey, language) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val rows = get("tv/${title.id}/season/$season", apiKey, language).optJSONArray("episodes")
                val episodes = buildList {
                    for (index in 0 until (rows?.length() ?: 0)) {
                        if (index % 128 == 0) coroutineContext.ensureActive()
                        val row = rows?.optJSONObject(index) ?: continue
                        if (row.number("season_number")?.let { it != season } == true) continue
                        val number = row.number("episode_number") ?: continue
                        add(TmdbEpisode(number, row.text("name") ?: "Episode $number", row.text("overview"),
                            row.text("still_path"), row.text("air_date"), row.number("runtime")))
                    }
                }.distinctBy(TmdbEpisode::number).sortedBy(TmdbEpisode::number)
                seasonEpisodes.put(EpisodeKey(title.id, season, apiKey, language),
                    EpisodeResponse(android.os.SystemClock.elapsedRealtime() + 120_000L, episodes))
                episodes
            }
        }

    private suspend fun get(
        path: String,
        apiKey: String,
        language: String,
        query: String = "",
        extra: Map<String, String> = emptyMap(),
    ): JSONObject {
        val fallback = BuildConfig.TMDB_FALLBACK_URL
        if (!hasTmdbCatalog(apiKey)) throw IOException("TMDB is not configured")
        fun requestUrl(base: String) = "$base/".toHttpUrl().newBuilder().addPathSegments(path)
            .addQueryParameter("language", language)
            .addQueryParameter("include_adult", "false").apply {
                if (query.isNotBlank()) addQueryParameter("query", query)
                extra.forEach { (name, value) -> addQueryParameter(name, value) }
            }
        val keys = listOf(apiKey).filter(String::isNotBlank)
        val keyed = keys.map { key ->
            requestUrl("https://api.themoviedb.org/3").addQueryParameter("api_key", key).build()
        }
        val secondary = fallback.takeIf(String::isNotBlank)?.let { requestUrl(it).build() }
        val key = (keyed.firstOrNull() ?: checkNotNull(secondary)).toString()

        suspend fun readCatalog(url: okhttp3.HttpUrl): String =
            client.read(Request.Builder().url(url).build()) { response ->
                if (!response.isSuccessful) throw CatalogHttpException(response.code)
                response.body.string()
            }

        val json = catalogRequests.await(key) {
            catalogResponses.get(key)?.takeIf { android.os.SystemClock.elapsedRealtime() < it.until }?.json
                ?: run {
                    var json: String? = null
                    var lastFailure: IOException? = null
                    for (url in keyed) {
                        try {
                            json = readCatalog(url)
                            break
                        } catch (failure: IOException) {
                            lastFailure = failure
                            if ((failure as? CatalogHttpException)?.status !in setOf(401, 403, 429)) break
                        }
                    }
                    val status = (lastFailure as? CatalogHttpException)?.status
                    val response = json ?: when {
                        secondary != null && (status == null || status in setOf(401, 403, 408, 429) || status in 500..599) ->
                            readCatalog(secondary)
                        else -> throw checkNotNull(lastFailure)
                    }
                    response.also {
                        if (it.length <= 300_000) catalogResponses.put(key, CatalogResponse(android.os.SystemClock.elapsedRealtime() + 120_000, it))
                    }
                }
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { JSONObject(json) }
    }

    fun artworkCacheBytes(): Int = images.size() + runCatching { diskArtwork.size().toInt() }.getOrDefault(0)
    fun clearArtworkCache() = synchronized(imageCacheLock) {
        imageCacheGeneration++
        images.evictAll()
        runCatching { diskArtwork.evictAll() }
    }

    suspend fun validateApiKey(key: String): String? {
        val url = "https://api.themoviedb.org/3/authentication".toHttpUrl().newBuilder()
            .addQueryParameter("api_key", key).build()
        return try {
            client.read(Request.Builder().url(url).build()) { response ->
                when (response.code) {
                    200 -> if (runCatching { JSONObject(response.body.string()).optBoolean("success") }.getOrDefault(false))
                        null else "TMDB returned an unexpected response. Check your connection and try again."
                    401 -> "TMDB rejected this key. Check the v3 API key and try again."
                    else -> "TMDB could not check the key (HTTP ${response.code}). Try again in a moment."
                }
            }
        } catch (_: IOException) {
            "Could not reach TMDB. Check your connection and try again."
        }
    }

    suspend fun artwork(
        path: String, wide: Boolean, hero: Boolean = false, profile: Boolean = false,
        target: ArtworkTarget? = null, providerIcon: Boolean = false,
        headers: Map<String, String> = emptyMap(),
    ): Bitmap? {
        val size = when {
            profile -> if (television) "h632" else "w185"
            hero -> if (target != null && target.width <= 780) "w780" else "w1280"
            wide -> "w780"
            else -> if (television) "w780" else "w500"
        }
        val resolved = if (providerIcon) path.replace("%size%", "160").replace("%25size%25", "160", ignoreCase = true) else path
        val url = artworkUrl(resolved, size) ?: return null
        val maxDimension = when {
            providerIcon -> 160
            hero && television -> 1920
            wide -> 1280
            television -> 780
            else -> 700
        }
        val requestHeaders = okhttp3.Headers.Builder().apply {
            headers.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (name, value) ->
                if (!name.equals("Host", true)) runCatching { set(name, value) }
            }
        }.build()
        val hasHeaders = requestHeaders.size > 0
        val cacheKey = ArtworkKey(url, maxDimension, target, requestHeaders)
        images.get(cacheKey)?.let { return it }
        return imageRequests.await(cacheKey) {
            imageSlots.withPermit {
                images.get(cacheKey)?.let { return@withPermit it }
                val generation = synchronized(imageCacheLock) { imageCacheGeneration }
                try {
                    val builder = Request.Builder().url(url).headers(requestHeaders)
                    if (hasHeaders) builder.tag(ArtworkOrigin::class.java,
                        ArtworkOrigin(url.toHttpUrl(), requestHeaders.names()))
                    val request = builder.build()
                    val cached = if (providerIcon && !hasHeaders) {
                        val cacheOnly = okhttp3.CacheControl.Builder().onlyIfCached().maxStale(2, TimeUnit.DAYS).build()
                        readBitmap(request.newBuilder().cacheControl(cacheOnly).build(), target, maxDimension)
                    } else null
                    (cached ?: readBitmap(request, target, maxDimension,
                        if (hasHeaders) headerArtworkClient else artworkClient))?.also { bitmap ->
                        synchronized(imageCacheLock) {
                            if (generation == imageCacheGeneration) images.put(cacheKey, bitmap)
                        }
                    }
                } catch (_: IOException) { null }
            }
        }
    }

    private suspend fun readBitmap(
        request: Request, target: ArtworkTarget?, maxDimension: Int, loader: OkHttpClient = artworkClient,
    ): Bitmap? = loader.read(request) { response ->
            if (!response.isSuccessful) null
            else {
                val input = response.body.source()
                val limit = if (maxDimension == 160) 2L * 1024 * 1024 else 5L * 1024 * 1024
                if (input.request(limit + 1)) return@read null
                val bytes = input.readByteArray()
                val mime = response.body.contentType()?.toString()
                val lead = String(bytes, 0, minOf(bytes.size, 1024), Charsets.UTF_8).trimStart('\uFEFF').trimStart()
                if (mime?.startsWith("image/svg+xml") == true ||
                    (lead.startsWith("<svg") || lead.startsWith("<?xml") && "<svg" in lead)) {
                    return@read runCatching {
                        val svg = com.caverock.androidsvg.SVG.getFromInputStream(bytes.inputStream())
                        val bounds = svg.documentViewBox
                        val width = svg.documentWidth.takeIf { it.isFinite() && it > 0f }
                            ?: bounds?.width()?.takeIf { it > 0f } ?: 150f
                        val height = svg.documentHeight.takeIf { it.isFinite() && it > 0f }
                            ?: bounds?.height()?.takeIf { it > 0f } ?: 225f
                        val scale = maxDimension.toFloat() / maxOf(width, height)
                        val w = (width * scale).toInt().coerceAtLeast(1)
                        val h = (height * scale).toInt().coerceAtLeast(1)
                        if (bounds == null) svg.setDocumentViewBox(0f, 0f, width, height)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                            val canvas = android.graphics.Canvas(it)
                            canvas.scale(w / width, h / height)
                            svg.renderToCanvas(canvas, android.graphics.RectF(0f, 0f, width, height))
                        }
                    }.getOrNull()
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth > 0 && options.outHeight > 0) {
                    options.inJustDecodeBounds = false
                    options.inSampleSize = artworkSampleSize(options.outWidth, options.outHeight, target, maxDimension)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { return@read it }
                }
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) return@read null
                runCatching {
                    val source = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
                    android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSampleSize(artworkSampleSize(info.size.width, info.size.height, target, maxDimension))
                    }
                }.getOrNull()
            }
        }

    private fun toTitle(json: JSONObject, kind: String): TmdbTitle? = parseTmdbTitle(json, kind)
}


internal fun TmdbTitle.heroSlide(logo: String? = null, genres: List<String> = emptyList()) =
    CatalogHeroSlide(title, backdrop ?: poster, mediaPresentationLabels(toMediaItem().copy(score = rating, tags = genres)), logo)
