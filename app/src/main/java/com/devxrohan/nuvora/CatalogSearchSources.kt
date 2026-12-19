package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class RankedProviderSearch(
    val sections: List<ProviderSection>,
    val bestMatches: List<ProviderTitle>,
)

internal fun rankProviderSearch(term: String, sections: Collection<ProviderSection>, usage: Map<String, Int> = emptyMap()): RankedProviderSearch {
    val order = SearchTitleOrder(term)
    val scored = sections.map { section ->
        section to section.titles.map { it to order.score(it.name) }
            .sortedByDescending { (_, score) -> score }
    }
    val relevant = scored.mapNotNull { (section, titles) ->
        val matches = titles.filter { (_, score) -> score > 0 }
        matches.takeIf { it.isNotEmpty() }?.let { section to it }
    }

    if (relevant.isEmpty()) {
        return RankedProviderSearch(emptyList(), emptyList())
    }

    val ranked = relevant.sortedByDescending { (section, _) -> usage[section.id] ?: 0 }.map { (section, matches) -> section.copy(titles = matches.map { it.first }) }
    if (ranked.size == 1) return RankedProviderSearch(ranked, emptyList())

    val best = relevant.flatMap { (_, matches) ->
        matches.mapIndexed { position, (title, score) -> Triple(title, score, position) }
    }.sortedWith(compareByDescending<Triple<ProviderTitle, Int, Int>> { it.second }.thenByDescending { usage[it.first.provider.key] ?: 0 })
        .map { it.first }
        .distinctBy { Triple(foldForSearch(it.name), it.kind, it.year) }
        .take(12)
    return RankedProviderSearch(ranked, best.takeIf { it.size > 1 }.orEmpty())
}

internal fun matchingProviderTitle(title: TmdbTitle, result: ProviderTitle): Boolean {
    val expected = metadataTitleWords(title.title)
    if (expected.isEmpty() || expected != metadataTitleWords(result.name).filterNot { it == "complete" }) return false
    val year = title.year.toIntOrNull()
    if (year != null && result.year != null && kotlin.math.abs(year - result.year) > 1) return false
    return when {
        title.anilist -> result.kind in setOf(MediaKind.anime, MediaKind.series, MediaKind.movie)
        title.kind == "movie" -> result.kind == MediaKind.movie
        else -> result.kind in setOf(MediaKind.series, MediaKind.anime)
    }
}

internal enum class CatalogSearchFilter(val label: String, private val labelResource: Int, private val types: Set<String> = emptySet()) {
    All("All", R.string.setup_all),
    Movies("Movies", R.string.filter_movies, setOf("movie", "asianmovie")),
    Shows("TV shows", R.string.filter_shows, setOf("tvseries", "series", "tv", "reality")),
    Anime("Anime", R.string.filter_anime, setOf("anime", "ona", "animemovie", "ova")),
    AnimeMovies("Anime movies", R.string.filter_anime_movies, setOf("animemovie")),
    Cartoons("Cartoons", R.string.filter_cartoons, setOf("cartoon")),
    Ova("OVA", R.string.filter_ova, setOf("ova")),
    Torrents("Torrents", R.string.filter_torrents, setOf("torrent")),
    Documentaries("Documentaries", R.string.filter_documentaries, setOf("documentary")),
    AsianDrama("Asian drama", R.string.filter_asian_drama, setOf("asiandrama")),
    Live("Live TV", R.string.filter_live, setOf("live", "livestream", "iptv", "livetv")),
    Adult("Adult", R.string.filter_adult, setOf("nsfw")),
    Music("Music", R.string.filter_music, setOf("music")),
    Audiobooks("Audiobooks", R.string.filter_audiobooks, setOf("audiobook")),
    Custom("Custom media", R.string.filter_custom, setOf("custommedia")),
    Audio("Audio", R.string.filter_audio, setOf("audio")),
    Podcasts("Podcasts", R.string.filter_podcasts, setOf("podcast")),
    Video("Video", R.string.filter_video, setOf("video")),
    Other("Other", R.string.filter_other, setOf("others", "other"));

    @androidx.compose.runtime.Composable
    fun displayLabel(): String = appStringResource(labelResource)

    fun accepts(kind: MediaKind, rawType: String? = null): Boolean {
        if (this == All) return true
        val type = rawType?.lowercase()?.filter(Char::isLetterOrDigit)
        if (type == "documentary" && ((this == Movies && kind == MediaKind.movie) ||
                (this == Shows && kind == MediaKind.series))) return true
        if (type != null && entries.any { type in it.types }) return type in types
        return when (kind) {
            MediaKind.movie -> this == Movies
            MediaKind.series -> this == Shows
            MediaKind.anime -> this == Anime
            MediaKind.livestream -> this == Live
            MediaKind.other -> this == Other
        }
    }

    fun accepts(provider: ProviderRef): Boolean = this == All ||
        if (provider.contentTypes.isNotEmpty()) {
            provider.contentTypes.any { accepts(MediaKind.from(it), it) }
        } else provider.kinds.any { accepts(it) }

    companion object {
        fun watchlistCategory(item: MediaItem): CatalogSearchFilter {
            val raw = item.syncData["providerContentType"] ?: item.addonType
            val type = raw?.lowercase()?.filter(Char::isLetterOrDigit)
            val classified = type?.let { normalized -> entries.lastOrNull { normalized in it.types } }
            val episodic = item.kind == MediaKind.series || item.episodes.isNotEmpty() || item.playbackEpisode != null
            if (classified != null && !(classified == Movies && episodic)) return classified
            if (item.source == "anilist" || item.kind == MediaKind.anime) return Anime
            if (episodic) return Shows
            return when (item.kind) {
                MediaKind.movie -> Movies
                MediaKind.livestream -> Live
                else -> Other
            }
        }
    }
}

internal sealed interface CatalogSearchSection {
    val label: String
    val key: String

    data class Stremio(val titles: List<AddonMedia>) : CatalogSearchSection {
        override val label = "Stremio"
        override val key = "stremio"
    }

    data class Nuvio(val titles: List<TmdbTitle>) : CatalogSearchSection {
        override val label = "Nuvio"
        override val key = "nuvio"
    }
}

internal suspend fun searchAdditionalCatalogs(
    term: String,
    addons: AddonRepository?,
    tmdb: TmdbService,
    nuvioKey: String?,
    onResult: (CatalogSearchSection?) -> Unit,
) = coroutineScope {
    if (addons != null) launch {
        val result = catalogSearchAttempt { addons.search(term, onResults = { onResult(CatalogSearchSection.Stremio(it)) }) }
        if (result?.isEmpty() == true) onResult(CatalogSearchSection.Stremio(emptyList()))
    }
    if (nuvioKey != null) launch {
        val results = catalogSearchAttempt { tmdb.search(term, nuvioKey, 1).titles }
        onResult(results?.let { CatalogSearchSection.Nuvio(it) })
    }
}

private suspend fun <T> catalogSearchAttempt(request: suspend () -> T): T? = try {
    withTimeoutOrNull(12_000) { request() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
