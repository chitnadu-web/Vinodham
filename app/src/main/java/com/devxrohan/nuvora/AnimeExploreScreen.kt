package com.devxrohan.nuvora


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.time.Year

@Composable
internal fun AnimeExploreScreen(
    catalog: AniListCatalog,
    artwork: TmdbService,
    settings: SettingsState,
    history: SearchHistory,
    titleLanguage: (AnimeTitleLanguage) -> Unit,
    pickMode: (ExploreMode) -> Unit,
    heroActions: HeroActions<TmdbTitle>,
    open: (TmdbTitle) -> Unit,
) {
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var rating by rememberSaveable { mutableStateOf<Int?>(null) }
    var choice by rememberSaveable { mutableStateOf("Genre") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val active = expanded?.let { AnimeShelf.valueOf(it) }
    val language = settings.animeTitleLanguage
    val loadShelf: suspend (AnimeShelf, Int) -> ExplorePage<TmdbTitle> = { shelf, page ->
        catalog.shelf(shelf, page, language, genre, year, rating)
    }

    if (active != null) {
        BackHandler { expanded = null }
        key(active, language, genre, year, rating) {
            ExploreGrid(active.title, null, TmdbTitle::key, load = { page -> loadShelf(active, page) }, close = { expanded = null }) { item, _ ->
                PosterCard(item, artwork, false, Modifier.fillMaxWidth(), catalogCard = true) { open(item) }
            }
        }
        return
    }

    ExploreCatalogSearch("Search anime", language, history, artwork,
        tmdbKey = settings.tmdbKey,
        scopedProvider = SearchProviderOption("anilist", "AniList", null),
        supportedTypes = setOf(CatalogSearchFilter.Anime, CatalogSearchFilter.AnimeMovies, CatalogSearchFilter.Ova), itemKey = TmdbTitle::key, titleOf = { it },
        search = { term, page -> catalog.search(term, page, language) }, open = open) { _, openSearch ->
        val state = rememberLazyListState()
        val continueWatching = LocalCatalogContinueWatching.current
        CatalogBrowseFrame(state, heroAtTop = true, actions = {
            ExploreCatalogSelector(ExploreMode.anime, pickMode) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { CatalogChoiceChip(choice == "Genre", { choice = "Genre" }, label = { Text(genre ?: "Genre") }) }
                        item { CatalogChoiceChip(choice == "Year", { choice = "Year" }, label = { Text(year?.toString() ?: "Year") }) }
                        item { CatalogChoiceChip(choice == "Rating", { choice = "Rating" }, label = { Text(rating?.let { "$it+" } ?: "Rating") }) }
                        item { CatalogChoiceChip(choice == "Title language", { choice = "Title language" }, label = { Text(appStringResource(R.string.app_text_title_language)) }) }
                    }
                val filter = choice
                val choices = when (filter) {
                    "Genre" -> (listOf("") + animeGenres).map { it to it.ifEmpty { "All genres" } }
                    "Year" -> listOf("" to "All years") + List(50) { (Year.now().value - it).toString().let { year -> year to year } }
                    "Rating" -> listOf("" to "Any rating") + (5..9).map { it.toString() to "$it+ stars" }
                    else -> listOf("english" to "English", "romaji" to "Romaji", "native" to "Japanese")
                }
                val selected = when (filter) {
                    "Genre" -> genre.orEmpty()
                    "Year" -> year?.toString().orEmpty()
                    "Rating" -> rating?.toString().orEmpty()
                    else -> language.name
                }
                val choose: (String) -> Unit = { value ->
                    when (filter) {
                        "Genre" -> genre = value.ifBlank { null }
                        "Year" -> year = value.toIntOrNull()
                        "Rating" -> rating = value.toIntOrNull()
                        else -> titleLanguage(AnimeTitleLanguage.valueOf(value))
                    }
                }
                key(filter) {
                    if (filter == "Year") YearChoices(choices, selected, choose)
                    else ExploreInlineChoices(choices, selected, choose)
                }
            }
            CatalogSearchIcon(openSearch)
        }) { topPadding ->
            LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = topPadding, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = AnimeShelf.Trending.name) {
                    key(language, genre, year, rating) {
                    AnimeShelfRow(AnimeShelf.Trending, catalog, artwork, loadShelf, open, heroActions) {
                            expanded = AnimeShelf.Trending.name
                        }
                    }
                }
                if (continueWatching != null) item(key = "continue-watching") { continueWatching() }
                items(AnimeShelf.entries.filter { it != AnimeShelf.Trending }, key = AnimeShelf::name) { shelf ->
                    key(language, genre, year, rating) {
                    AnimeShelfRow(shelf, catalog, artwork, loadShelf, open, heroActions) { expanded = shelf.name }
                    }
                }
            }
        }
    }

}

@Composable
private fun AnimeShelfRow(
    shelf: AnimeShelf,
    anime: AniListCatalog,
    artwork: TmdbService,
    load: suspend (AnimeShelf, Int) -> ExplorePage<TmdbTitle>,
    open: (TmdbTitle) -> Unit,
    heroActions: HeroActions<TmdbTitle>,
    expand: () -> Unit,
) {
    var retry by remember { mutableIntStateOf(0) }
    val page by produceState<Result<ExplorePage<TmdbTitle>>?>(null, shelf, retry) {
        value = null
        value = fetchExplorePage { load(shelf, 1) }
    }
    val result = page
    val titles = result?.getOrNull()?.titles.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (shelf == AnimeShelf.Trending) {
            when {
                result == null -> HomeHeroPlaceholder(usesTelevisionLayout())
                titles.isEmpty() -> MissingCatalogHero()
                else -> {
                    val featured = remember(titles) { titles.take(5) }
                    val images by produceState<List<CatalogHeroSlide>?>(null, featured) {
                        value = coroutineScope { featured.map { title -> async { anime.hero(title) } }.map { it.await() } }
                    }
                    CatalogHero(images ?: featured.map { it.heroSlide() }, artwork, usesTelevisionLayout(),
                        heroActions.forItems { index: Int -> featured[index] })
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(shelf.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (titles.isNotEmpty()) ShelfViewAll(expand)
        }
        when {
            result == null -> CatalogShelfPlaceholder()
            result.isFailure -> TextButton(onClick = { retry++ }, Modifier.padding(horizontal = 16.dp)) { Text(appStringResource(R.string.app_text_couldn_t_load_anime_retry)) }
            titles.isEmpty() -> Text(appStringResource(R.string.app_text_no_titles_found), Modifier.padding(horizontal = 16.dp))
            else -> MediaHorizontalList(titles, TmdbTitle::key) { item ->
                PosterCard(item, artwork, false, catalogCard = true) { open(item) }
            }
        }
    }
}

private val animeGenres = listOf(
    "Action", "Adventure", "Comedy", "Drama", "Ecchi", "Fantasy", "Horror", "Mahou Shoujo", "Mecha", "Music",
    "Mystery", "Psychological", "Romance", "Sci-Fi", "Slice of Life", "Sports", "Supernatural", "Thriller",
)
