package com.devxrohan.nuvora

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

internal enum class ContentArea(val label: String) {
    Movies("Movies"), Series("Series"), Live("Live TV"), Sports("Sports");

    companion object {
        fun of(kind: MediaKind, type: String?): ContentArea = when {
            kind == MediaKind.livestream -> Live
            else -> Movies
        }
    }
}

private fun ProviderRef.areas(): Set<ContentArea> =
    contentTypes.map { ContentArea.of(MediaKind.from(it), it) }.toSet()

// Untyped cards are read as movies, so a source that only offers one area decides for them.
private fun ProviderTitle.area(): ContentArea =
    provider.areas().singleOrNull()?.takeIf { contentType == null } ?: ContentArea.of(kind, contentType)

/**
 * The section a title is listed in, limited to those the admin ticked for its plugin. A plugin whose declared types
 * match none of the ticks is placed where the admin put it.
 */
private fun ProviderTitle.areaWithin(allowed: Set<ContentArea>): ContentArea? {
    val detected = area()
    if (detected in allowed) return detected
    return allowed.firstOrNull()?.takeIf { provider.areas().none { it in allowed } }
}

// Sports is never detected, only ticked by the admin. A plugin that declares live channels keeps its films out of it.
private fun ProviderTitle.listedIn(area: ContentArea, allowed: Set<ContentArea>): Boolean =
    if (area != ContentArea.Sports) areaWithin(allowed - ContentArea.Sports) == area
    else area in allowed && (area() == ContentArea.Live || ContentArea.Live !in provider.areas())

internal data class ContentRows(
    val rows: List<ProviderSection>,
    val loading: Boolean,
    val providers: List<ProviderRef>,
    val repoLanguages: Map<File, String> = emptyMap(),
    /** Whether a title from these providers is listed in this section. */
    val belongs: (ProviderTitle) -> Boolean,
) {
    val hasSources get() = providers.isNotEmpty()
}

private data class MergedSectionBucket(
    val displayName: String,
    val titles: MutableList<ProviderTitle> = mutableListOf(),
    val sources: MutableList<SectionPageSource> = mutableListOf(),
)

/** One catalogue merged from every installed source, preserving per-provider pagination sources. */
private fun mergeRows(
    providers: List<ProviderRef>,
    results: Map<String, List<ProviderSection>>,
    area: ContentArea,
    ticked: Map<File, Set<ContentArea>>,
): List<ProviderSection> {
    val merged = LinkedHashMap<String, MergedSectionBucket>()
    for (provider in providers) for (section in results[provider.key].orEmpty()) {
        val titles = section.titles.filter { it.listedIn(area, ticked[provider.file].orEmpty()) }
        if (titles.isEmpty()) continue
        val name = section.name.replace(provider.name, "", ignoreCase = true)
            .trim(' ', '-', '|', ':', '•').ifBlank { area.label }
        val bucket = merged.getOrPut(name.lowercase()) { MergedSectionBucket(name) }
        bucket.titles.addAll(titles)
        val sectionSources = section.pageSources.ifEmpty {
            listOf(SectionPageSource(provider, section.requestSection, section.name, section.hasNext))
        }
        bucket.sources.addAll(sectionSources)
    }
    return merged.map { (id, bucket) ->
        val distinctSources = bucket.sources.distinctBy(SectionPageSource::key)
        ProviderSection(
            name = bucket.displayName,
            titles = bucket.titles.distinctBy(ProviderTitle::key),
            id = id,
            hasNext = distinctSources.any(SectionPageSource::hasNext),
            pageSources = distinctSources,
        )
    }
}

@Composable
internal fun rememberContentRows(store: ProviderRepository, catalog: ProviderCatalog, area: ContentArea, retry: Int = 0): ContentRows {
    val installed by store.installed.collectAsState()
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        try { store.restore() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        restored = true
    }
    val repos = VinodhamAccess.catalog.repos
    val onlyProviders = VinodhamAccess.catalog.onlyProviders
    val allowedProviderSet = remember(onlyProviders) { onlyProviders.map { it.lowercase() }.toSet() }
    val isMovieArea = area == ContentArea.Movies || area == ContentArea.Series
    // Keep Live TV plugin grants and Movie plugin grants completely independent of each other.
    val areaGrants = remember(repos, allowedProviderSet, isMovieArea) {
        if (allowedProviderSet.isEmpty()) emptySet()
        else allowedProviderSet.filter { granted ->
            repos.any { repo ->
                repo.plugins.entries.any { (name, areas) ->
                    name.lowercase() == granted &&
                        if (isMovieArea) (ContentArea.Movies in areas || ContentArea.Series in areas)
                        else (ContentArea.Live in areas || ContentArea.Sports in areas)
                }
            }
        }.toSet()
    }
    val ticked = remember(installed, repos, areaGrants) {
        installed.associate { plugin ->
            val internal = plugin.metadata.internalName
            val allowed = areaGrants.isEmpty() || internal.lowercase() in areaGrants
            val areas = if (allowed) repos.flatMap { it.plugins[internal].orEmpty() }.map { if (it == ContentArea.Series) ContentArea.Movies else it }.toSet() else emptySet()
            plugin.file to areas
        }
    }
    val repoLanguages = remember(installed, repos) {
        installed.mapNotNull { plugin ->
            val internal = plugin.metadata.internalName
            val lang = repos.firstOrNull { repo ->
                repo.plugins.keys.any { it.equals(internal, ignoreCase = true) } &&
                    MovieLanguageFilter.normalizeLanguageTag(repo.language) != null
            }?.let { MovieLanguageFilter.normalizeLanguageTag(it.language) }
            lang?.let { plugin.file to it }
        }.toMap()
    }
    val providers = remember(ticked, restored, area) {
        store.registeredProviders(includeStartupCache = true)
            .filter { it.hasHome && area in ticked[it.file].orEmpty() }
    }
    var rows by remember(area) { mutableStateOf(emptyList<ProviderSection>()) }
    var loading by remember(area) { mutableStateOf(true) }
    LaunchedEffect(providers, ticked, area, retry) {
        loading = true
        val results = HashMap<String, List<ProviderSection>>()
        fun publish(provider: ProviderRef, sections: List<ProviderSection>) {
            results[provider.key] = sections
            rows = mergeRows(providers, results, area, ticked)
        }
        if (providers.isEmpty()) rows = emptyList()
        val slots = Semaphore(4)
        coroutineScope {
            providers.forEach { provider ->
                launch {
                    slots.withPermit {
                        try {
                            catalog.cachedHome(provider)?.let { publish(provider, it) }
                            publish(provider, catalog.home(provider, refresh = retry > 0))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // One broken source must not hide the others.
                        }
                    }
                }
            }
        }
        loading = false
    }
    return ContentRows(rows, loading || !restored, providers, repoLanguages) {
        it.listedIn(area, ticked[it.provider.file].orEmpty())
    }
}

/**
 * Direct, in-memory Movies language filter (no network search).
 * Checks shelf name, movie title, movie URL slug, Supabase repo language tag, plugin language, and plugin name.
 */
internal object MovieLanguageFilter {
    private val IGNORED_TAGS = setOf(
        "all", "any", "multi", "multilingual", "mul", "und", "undetermined", "other", "none", "unknown",
    )

    private val LANGUAGE_ALIASES: Map<String, List<String>> = mapOf(
        "telugu" to listOf("telugu", "tollywood"),
        "tamil" to listOf("tamil", "kollywood"),
        "hindi" to listOf("hindi", "bollywood"),
        "malayalam" to listOf("malayalam", "mollywood"),
        "kannada" to listOf("kannada", "sandalwood"),
        "english" to listOf("english", "hollywood"),
        "punjabi" to listOf("punjabi", "pollywood"),
        "bengali" to listOf("bengali", "bangla"),
        "marathi" to listOf("marathi"),
        "gujarati" to listOf("gujarati"),
    )

    fun normalizeLanguageTag(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.lowercase() in IGNORED_TAGS) return null
        val resolved = if (trimmed.length in 2..3 && trimmed.all(Char::isLetter)) {
            java.util.Locale.forLanguageTag(trimmed)
                .getDisplayLanguage(java.util.Locale.ENGLISH)
                .ifBlank { trimmed }
        } else {
            trimmed
        }
        if (resolved.lowercase() in IGNORED_TAGS) return null
        return resolved.replaceFirstChar(Char::uppercase)
    }

    fun aliasesFor(language: String): List<String> {
        val key = language.trim().lowercase()
        return LANGUAGE_ALIASES[key] ?: listOf(key)
    }

    fun textMatchesLanguage(text: String, language: String): Boolean {
        if (text.isBlank()) return false
        val aliases = aliasesFor(language)
        return aliases.any { alias ->
            if (alias.isEmpty()) false
            else if (alias.length >= 4) text.contains(alias, ignoreCase = true)
            else Regex("""(?i)(?:^|[^a-z0-9])${Regex.escape(alias)}(?:$|[^a-z0-9])""").containsMatchIn(text)
        }
    }

    fun availableLanguages(
        configuredMovieLanguages: List<String>,
        declaredLanguages: List<String>,
    ): List<String> {
        val configured = configuredMovieLanguages.mapNotNull(::normalizeLanguageTag)
        if (configured.isNotEmpty()) return configured.distinctBy { it.lowercase() }
        val declared = declaredLanguages.mapNotNull(::normalizeLanguageTag).sorted()
        return (MAIN_LANGUAGES + listOf("English") + declared).distinctBy { it.lowercase() }
    }

    fun matches(
        selectedLanguage: String,
        titleName: String,
        titleUrl: String,
        rowName: String,
        providerName: String,
        providerLanguage: String?,
        repoLanguage: String?,
    ): Boolean {
        val target = normalizeLanguageTag(selectedLanguage) ?: return true
        // 1. Direct match on row name, movie title, or URL slug wins immediately (also supports dual-audio titles).
        if (textMatchesLanguage(rowName, target) ||
            textMatchesLanguage(titleName, target) ||
            textMatchesLanguage(titleUrl, target)
        ) {
            return true
        }
        // 2. If the row, title, or URL explicitly names a *different* known language, exclude it.
        val knownOtherLanguage = LANGUAGE_ALIASES.keys.any { other ->
            !other.equals(target, ignoreCase = true) && (
                textMatchesLanguage(rowName, other) ||
                    textMatchesLanguage(titleName, other) ||
                    textMatchesLanguage(titleUrl, other)
                )
        }
        if (knownOtherLanguage) return false
        // 3. Fall back to Supabase repo language, plugin declared language, or plugin name.
        val normalizedRepo = normalizeLanguageTag(repoLanguage)
        if (normalizedRepo != null && normalizedRepo.equals(target, ignoreCase = true)) return true
        val normalizedProvider = normalizeLanguageTag(providerLanguage)
        if (normalizedProvider != null && normalizedProvider.equals(target, ignoreCase = true)) return true
        return textMatchesLanguage(providerName, target)
    }
}

@Composable
internal fun VinodhamBrowseScreen(
    area: ContentArea,
    store: ProviderRepository,
    catalog: ProviderCatalog,
    artwork: TmdbService,
    tmdbKey: String,
    heroActions: HeroActions<ProviderTitle>? = null,
    continueWatching: @Composable () -> Unit,
    open: (ProviderTitle) -> Unit,
) {
    val remote = usesTelevisionLayout()
    val focus = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    var searchOpen by rememberSaveable(area) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(area) { mutableStateOf("") }
    val activeQuery = searchQuery.trim()
    val isTypedSearch = activeQuery.isNotEmpty()
    val showSearchBar = searchOpen || isTypedSearch
    val content = rememberContentRows(store, catalog, area, retry)
    var picked by rememberSaveable(area) { mutableStateOf<String?>(null) }
    // Movies are controlled by Movie plugin selection and optional Supabase movieLanguages config.
    val configuredMovieLanguages = VinodhamAccess.catalog.movieLanguages
    val languages = remember(content.rows, content.repoLanguages, configuredMovieLanguages) {
        val declared = content.rows.flatMap { row ->
            row.titles.mapNotNull { it.provider.languageName() }
        } + content.repoLanguages.values
        MovieLanguageFilter.availableLanguages(configuredMovieLanguages, declared)
    }
    val language = picked?.takeIf { sel -> languages.any { it.equals(sel, ignoreCase = true) } }
    // Empty means no language filter.
    val wanted = language?.let(::listOf) ?: emptyList()
    // Language pills also trigger movie-only search across assigned movie plugins (same as typing that language).
    val effectiveSearchTerm = if (isTypedSearch) activeQuery else language.orEmpty()
    val scope = rememberCoroutineScope()
    val sectionPages = remember(area, retry) { mutableStateMapOf<String, CloudStreamPagination.SectionState>() }
    LaunchedEffect(content.rows) {
        content.rows.forEach { row ->
            sectionPages[row.id] = CloudStreamPagination.syncCursors(sectionPages[row.id], row)
        }
    }

    // Inline movie-only search (searches only movie plugins assigned to this PIN, never Live TV).
    var searchLoading by remember { mutableStateOf(false) }
    var searchBaseSections by remember { mutableStateOf(emptyList<ProviderSection>()) }
    var searchSession by remember { mutableIntStateOf(0) }
    val searchPages = remember(area, effectiveSearchTerm, retry) {
        mutableStateMapOf<String, CloudStreamPagination.SectionState>()
    }
    LaunchedEffect(effectiveSearchTerm, content.providers, area, retry) {
        val session = ++searchSession
        searchBaseSections = emptyList()
        searchPages.clear()
        if (effectiveSearchTerm.length < 2 || content.providers.isEmpty()) {
            searchLoading = false
            return@LaunchedEffect
        }
        if (isTypedSearch) delay(280)
        if (searchSession != session) return@LaunchedEffect
        searchLoading = true
        val foundByProvider = LinkedHashMap<String, ProviderSection>()
        try {
            catalog.searchAll(content.providers, effectiveSearchTerm) { index, section ->
                if (searchSession != session) return@searchAll
                val moviesOnly = section.titles.filter(content.belongs).distinctBy(ProviderTitle::key)
                if (moviesOnly.isEmpty()) return@searchAll
                val provider = content.providers.getOrNull(index) ?: moviesOnly.first().provider
                val sectionId = "movie-search:${provider.key}"
                val sources = section.pageSources.ifEmpty {
                    listOf(SectionPageSource(provider, effectiveSearchTerm, provider.name, section.hasNext))
                }
                val entry = ProviderSection(
                    name = if (isTypedSearch) provider.name else "${provider.name} · $effectiveSearchTerm",
                    titles = moviesOnly,
                    id = sectionId,
                    hasNext = sources.any(SectionPageSource::hasNext),
                    pageSources = sources,
                )
                foundByProvider[provider.key] = entry
                searchPages[sectionId] = CloudStreamPagination.syncCursors(searchPages[sectionId], entry)
                searchBaseSections = content.providers.mapNotNull { foundByProvider[it.key] }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // One broken provider must not cancel search across the others.
        }
        if (searchSession == session) {
            searchLoading = false
        }
    }

    fun loadMoreMovieSearch(section: ProviderSection) {
        val current = CloudStreamPagination.syncCursors(searchPages[section.id], section)
        if (current.loadingMore || !current.hasMore) return
        val activeCursors = current.cursors.filter(CloudStreamPagination.SourceCursor::canLoadMore)
        if (activeCursors.isEmpty()) return

        val expectedSession = searchSession
        val queryTerm = effectiveSearchTerm
        searchPages[section.id] = current.copy(loadingMore = true, error = null)
        val baseKeys = section.titles.mapTo(HashSet()) { it.key }
        scope.launch {
            var nextState = searchPages[section.id] ?: current.copy(loadingMore = true, error = null)
            var lastError: String? = null
            var anySucceeded = false
            for (cursor in activeCursors) {
                try {
                    val reply = catalog.searchPage(
                        provider = cursor.source.provider,
                        query = queryTerm,
                        page = cursor.nextPage,
                    )
                    if (searchSession != expectedSession) return@launch
                    val matchingTitles = reply.titles.filter(content.belongs)
                    val (updated, _) = CloudStreamPagination.applyPageResult(
                        state = nextState,
                        sourceKey = cursor.source.key,
                        existingKeys = baseKeys,
                        fetched = matchingTitles,
                        reportedHasNext = reply.hasNext,
                    )
                    nextState = updated
                    anySucceeded = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    lastError = providerFailureMessage(failure)
                }
            }
            if (searchSession != expectedSession) return@launch
            searchPages[section.id] = nextState.copy(
                loadingMore = false,
                error = if (anySucceeded) null else (lastError ?: "Couldn't load more results"),
            )
        }
    }

    fun loadNextPage(section: ProviderSection) {
        val current = CloudStreamPagination.syncCursors(sectionPages[section.id], section)
        if (current.loadingMore || !current.hasMore) return
        val activeCursors = current.cursors.filter(CloudStreamPagination.SourceCursor::canLoadMore)
        if (activeCursors.isEmpty()) return

        sectionPages[section.id] = current.copy(loadingMore = true, error = null)
        val baseKeys = section.titles.mapTo(HashSet()) { it.key }
        scope.launch {
            var nextState = sectionPages[section.id] ?: current.copy(loadingMore = true, error = null)
            var lastError: String? = null
            var anySucceeded = false
            for (cursor in activeCursors) {
                try {
                    val reply = catalog.homePage(
                        provider = cursor.source.provider,
                        requestSection = cursor.source.requestSection,
                        sectionName = cursor.source.displayName,
                        page = cursor.nextPage,
                    )
                    val matchingTitles = reply.titles.filter(content.belongs)
                    val (updated, _) = CloudStreamPagination.applyPageResult(
                        state = nextState,
                        sourceKey = cursor.source.key,
                        existingKeys = baseKeys,
                        fetched = matchingTitles,
                        reportedHasNext = reply.hasNext,
                    )
                    nextState = updated
                    anySucceeded = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    lastError = providerFailureMessage(failure)
                }
            }
            sectionPages[section.id] = nextState.copy(
                loadingMore = false,
                error = if (anySucceeded) null else (lastError ?: "Couldn't load more titles"),
            )
        }
    }

    val browseSections = remember(content.rows, content.repoLanguages, wanted, sectionPages.toMap()) {
        val filteredRows = content.rows.mapNotNull { row ->
            val extra = sectionPages[row.id]?.extraTitles.orEmpty()
            val combined = if (extra.isEmpty()) row.titles else (row.titles + extra).distinctBy(ProviderTitle::key)
            val filtered = if (wanted.isEmpty()) {
                combined
            } else {
                combined.filter { title ->
                    wanted.any { lang ->
                        MovieLanguageFilter.matches(
                            selectedLanguage = lang,
                            titleName = title.name,
                            titleUrl = title.url,
                            rowName = row.name,
                            providerName = title.provider.name,
                            providerLanguage = title.provider.languageName(),
                            repoLanguage = content.repoLanguages[title.provider.file],
                        )
                    }
                }
            }
            if (filtered.isEmpty()) null else row.copy(titles = filtered)
        }
        val selectedLang = wanted.singleOrNull()
        if (selectedLang == null) {
            filteredRows
        } else {
            // Shelves explicitly named after the selected language (e.g. "Telugu Movies", "Tollywood") come first.
            filteredRows.sortedByDescending { row ->
                MovieLanguageFilter.textMatchesLanguage(row.name, selectedLang)
            }
        }
    }
    val searchSections = remember(searchBaseSections, searchPages.toMap()) {
        searchBaseSections.map { section ->
            val extra = searchPages[section.id]?.extraTitles.orEmpty()
            if (extra.isEmpty()) section
            else section.copy(titles = (section.titles + extra).distinctBy(ProviderTitle::key))
        }
    }
    val sections = remember(isTypedSearch, language, browseSections, searchSections) {
        when {
            isTypedSearch -> searchSections
            language != null -> {
                val shownKeys = browseSections.flatMapTo(HashSet()) { row -> row.titles.map(ProviderTitle::key) }
                val extraSearch = searchSections.mapNotNull { row ->
                    val unique = row.titles.filter { it.key !in shownKeys }
                    if (unique.isEmpty()) null else row.copy(titles = unique)
                }
                browseSections + extraSearch
            }
            else -> browseSections
        }
    }
    val loading = when {
        isTypedSearch -> searchLoading
        language != null -> content.loading || searchLoading
        else -> content.loading
    }
    val heroTitles = remember(browseSections, sections, language) {
        val pool = if (language != null) sections else browseSections
        pool.flatMap { it.titles }.distinctBy(ProviderTitle::key).take(6)
    }
    val showHero = !isTypedSearch && heroActions != null && heroTitles.isNotEmpty()
    var expandedSectionId by rememberSaveable(area) { mutableStateOf<String?>(null) }
    val expandedSection = expandedSectionId?.let { id -> sections.firstOrNull { it.id == id } }

    val horizontalPad = if (remote) 24.dp else 16.dp

    if (expandedSection != null) {
        val isSearchSection = expandedSection.id.startsWith("movie-search:")
        val pager = if (isSearchSection) {
            searchPages[expandedSection.id] ?: CloudStreamPagination.SectionState(expandedSection.id)
        } else {
            sectionPages[expandedSection.id] ?: CloudStreamPagination.SectionState(expandedSection.id)
        }
        BackHandler { expandedSectionId = null }
        ExpandedCategoryGrid(
            section = expandedSection,
            pager = pager,
            artwork = artwork,
            catalog = catalog,
            tmdbKey = tmdbKey,
            remote = remote,
            horizontalPad = horizontalPad,
            onBack = { expandedSectionId = null },
            onLoadMore = {
                if (isSearchSection) loadMoreMovieSearch(expandedSection) else loadNextPage(expandedSection)
            },
            onOpen = open,
        )
        return
    }

    if (showSearchBar) {
        BackHandler {
            searchQuery = ""
            searchOpen = false
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Color.Transparent),
        contentPadding = PaddingValues(top = if (remote) 4.dp else 8.dp, bottom = if (remote) 28.dp else 96.dp),
        verticalArrangement = Arrangement.spacedBy(if (remote) 12.dp else 14.dp),
    ) {
        // Compact Language row with Search pill first (matching Live TV Browse row).
        item(key = "languages") {
            Box(Modifier.fillMaxWidth().padding(horizontal = horizontalPad)) {
                FilterRow(
                    label = "Language",
                    options = languages,
                    selected = language,
                    leading = {
                        InlineSearchPill(active = showSearchBar) {
                            if (showSearchBar) {
                                searchQuery = ""
                                searchOpen = false
                            } else {
                                searchOpen = true
                            }
                        }
                    },
                ) { picked = it }
            }
        }

        if (showSearchBar) {
            item(key = "search-box") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPad)
                        .widthIn(max = if (remote) 420.dp else 600.dp),
                ) {
                    CatalogSearchBox(
                        query = searchQuery,
                        label = "Search ${area.label.lowercase()}",
                        requester = searchFocus,
                        autoFocus = searchOpen,
                        change = { searchQuery = it },
                        submit = { searchQuery = it.trim(); focus.clearFocus() },
                        options = null,
                        filtered = false,
                        recents = emptyList(),
                        suggestions = emptyList(),
                        clearHistory = {},
                    )
                }
            }
        }

        if (showHero && heroActions != null) {
            item(key = "hero") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPad)
                        .clip(RoundedCornerShape(if (remote) 20.dp else 16.dp))
                        .border(1.dp, VinodhamColors.Border, RoundedCornerShape(if (remote) 20.dp else 16.dp)),
                ) {
                    ProviderHero(heroTitles, artwork, catalog, remote, heroActions)
                }
            }
        }

        if (!isTypedSearch) {
            item(key = "continue") { continueWatching() }
        }

        items(sections, key = { "row:${it.id}" }) { section ->
            val isSearchSection = section.id.startsWith("movie-search:")
            val pager = if (isSearchSection) {
                searchPages[section.id] ?: CloudStreamPagination.SectionState(section.id)
            } else {
                sectionPages[section.id] ?: CloudStreamPagination.SectionState(section.id)
            }
            val rowState = rememberLazyListState()
            LaunchedEffect(rowState, section.titles.size, pager.hasMore, pager.loadingMore, pager.error) {
                snapshotFlow { rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                    .distinctUntilChanged()
                    .collect { lastVisible ->
                        if (CloudStreamPagination.shouldPrefetchNextPage(
                                lastVisibleIndex = lastVisible,
                                totalItemsCount = section.titles.size,
                                threshold = 4,
                                hasMore = pager.hasMore,
                                loadingMore = pager.loadingMore,
                                hasError = pager.error != null,
                            )
                        ) {
                            if (isSearchSection) loadMoreMovieSearch(section) else loadNextPage(section)
                        }
                    }
            }
            ProviderBrowseSection(
                title = section.name,
                expand = if (section.pageSources.isNotEmpty() || section.titles.size > 6) {
                    { expandedSectionId = section.id }
                } else null,
            ) {
                LazyRow(
                    Modifier.focusGroup(),
                    state = rowState,
                    contentPadding = PaddingValues(horizontal = horizontalPad),
                    horizontalArrangement = Arrangement.spacedBy(if (remote) 14.dp else 12.dp),
                ) {
                    items(section.titles, key = ProviderTitle::key) { title ->
                        ProviderPoster(title, artwork, catalog, catalogCard = true, tmdbKey = tmdbKey) { open(title) }
                    }
                    if (pager.loadingMore) {
                        item(key = "loading-more:${section.id}") {
                            Box(
                                Modifier.width(88.dp).height(if (remote) 210.dp else 190.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    Modifier.size(26.dp),
                                    color = VinodhamColors.Amber,
                                    strokeWidth = 2.5.dp,
                                )
                            }
                        }
                    } else if (pager.error != null && pager.hasMore) {
                        item(key = "retry-more:${section.id}") {
                            Surface(
                                onClick = {
                                    if (isSearchSection) loadMoreMovieSearch(section) else loadNextPage(section)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = VinodhamColors.SurfaceCard,
                                border = BorderStroke(1.dp, VinodhamColors.Border),
                                modifier = Modifier.width(120.dp).height(if (remote) 210.dp else 190.dp).tvFocusHighlight(RoundedCornerShape(12.dp)),
                            ) {
                                Column(
                                    Modifier.fillMaxSize().padding(10.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text("Retry", color = VinodhamColors.TextPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text("Load more", color = VinodhamColors.TextMuted, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (loading && sections.isEmpty()) {
            items(2, key = { "skeleton-$it" }) {
                BrowseRowSkeleton(remote)
            }
        } else if (loading) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        Modifier.size(28.dp),
                        color = VinodhamColors.Amber,
                        strokeWidth = 2.5.dp,
                    )
                }
            }
        } else if (isTypedSearch && activeQuery.length < 2) {
            item(key = "search-hint") {
                BrowseEmptyState(
                    title = "Type at least 2 letters to search ${area.label.lowercase()}",
                    subtitle = "Searches only your assigned ${area.label.lowercase()} sources.",
                )
            }
        } else if (isTypedSearch && sections.isEmpty()) {
            item(key = "no-search-results") {
                BrowseEmptyState(
                    title = "No ${area.label.lowercase()} found for \"$activeQuery\"",
                    subtitle = "Try a different title or check the spelling.",
                )
            }
        } else if (wanted.isNotEmpty() && content.rows.isNotEmpty() && sections.isEmpty()) {
            item(key = "no-language") {
                BrowseEmptyState(
                    title = "No ${wanted.joinToString(" or ")} ${area.label.lowercase()}",
                    subtitle = "Try picking another language filter above.",
                )
            }
        } else if (content.rows.isEmpty()) {
            item(key = "empty") {
                BrowseEmptyState(
                    title = if (content.hasSources) "Couldn't load ${area.label.lowercase()}" else "Nothing here yet",
                    subtitle = VinodhamAccess.contentStatus.ifBlank {
                        if (content.hasSources) "Check your internet connection and try again."
                        else "No ${area.label.lowercase()} are assigned to your PIN yet."
                    },
                    retry = { retry++ },
                )
            }
        }
    }
}

@Composable
private fun ExpandedCategoryGrid(
    section: ProviderSection,
    pager: CloudStreamPagination.SectionState,
    artwork: TmdbService,
    catalog: ProviderCatalog,
    tmdbKey: String,
    remote: Boolean,
    horizontalPad: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (ProviderTitle) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val posterWidth = if (remote) televisionBrowseMetrics().posterWidth else 132.dp
    LaunchedEffect(gridState, section.titles.size, pager.hasMore, pager.loadingMore, pager.error) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (CloudStreamPagination.shouldPrefetchNextPage(
                        lastVisibleIndex = lastVisible,
                        totalItemsCount = section.titles.size,
                        threshold = 8,
                        hasMore = pager.hasMore,
                        loadingMore = pager.loadingMore,
                        hasError = pager.error != null,
                    )
                ) {
                    onLoadMore()
                }
            }
    }

    Column(Modifier.fillMaxSize().background(Color.Transparent)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = horizontalPad, vertical = if (remote) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(50),
                color = VinodhamColors.GlassBar,
                border = BorderStroke(1.dp, VinodhamColors.Border),
                modifier = Modifier.tvFocusHighlight(RoundedCornerShape(50)),
            ) {
                Text(
                    "← Back",
                    color = VinodhamColors.TextPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Text(
                section.name,
                style = if (remote) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = VinodhamColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${section.titles.size}${if (pager.hasMore) "+" else ""}",
                style = MaterialTheme.typography.labelMedium,
                color = VinodhamColors.TextMuted,
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(posterWidth),
            state = gridState,
            modifier = Modifier.fillMaxSize().focusGroup(),
            contentPadding = PaddingValues(start = horizontalPad, end = horizontalPad, top = 6.dp, bottom = if (remote) 28.dp else 96.dp),
            horizontalArrangement = Arrangement.spacedBy(if (remote) 14.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (remote) 16.dp else 14.dp),
        ) {
            items(section.titles, key = ProviderTitle::key) { title ->
                ProviderPoster(title, artwork, catalog, catalogCard = true, tmdbKey = tmdbKey) { onOpen(title) }
            }
            if (pager.loadingMore) {
                item(key = "grid-loading-more", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp), color = VinodhamColors.Amber, strokeWidth = 2.5.dp)
                    }
                }
            } else if (pager.error != null && pager.hasMore) {
                item(key = "grid-retry-more", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Button(
                            onClick = onLoadMore,
                            colors = ButtonDefaults.buttonColors(containerColor = VinodhamColors.Crimson, contentColor = Color.White),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.tvFocusHighlight(RoundedCornerShape(50)),
                        ) {
                            Text("Retry loading more", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseRowSkeleton(remote: Boolean) {
    val width = if (remote) televisionBrowseMetrics().posterWidth else 138.dp
    val height = width * 1.48f
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "skeletonPulse")
    val alpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.90f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(900),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier
                .padding(horizontal = 16.dp)
                .size(width = 148.dp, height = 18.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(VinodhamColors.SurfaceElevated.copy(alpha = alpha)),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = false,
        ) {
            items(6) {
                Box(
                    Modifier
                        .size(width, height)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    VinodhamColors.SurfaceElevated.copy(alpha = alpha),
                                    VinodhamColors.SurfaceCard.copy(alpha = alpha * 0.85f),
                                ),
                            ),
                        ),
                )
            }
        }
    }
}

@Composable
private fun BrowseEmptyState(title: String, subtitle: String, retry: (() -> Unit)? = null) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = VinodhamColors.SurfaceCard,
        border = BorderStroke(1.dp, VinodhamColors.Border),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            Modifier.padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(VinodhamColors.Crimson.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_launcher_movies),
                    contentDescription = null,
                    tint = VinodhamColors.AmberSoft,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = VinodhamColors.TextPrimary)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = VinodhamColors.TextMuted,
                textAlign = TextAlign.Center,
            )
            if (retry != null) {
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = retry,
                    colors = ButtonDefaults.buttonColors(containerColor = VinodhamColors.Crimson, contentColor = Color.White),
                    shape = RoundedCornerShape(50),
                ) {
                    Text("Retry", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
