package com.devxrohan.nuvora

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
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
    /** Whether a title from these providers is listed in this section. */
    val belongs: (ProviderTitle) -> Boolean,
) {
    val hasSources get() = providers.isNotEmpty()
}

/** One catalogue merged from every installed source, so source names never appear. */
private fun mergeRows(
    providers: List<ProviderRef>,
    results: Map<String, List<ProviderSection>>,
    area: ContentArea,
    ticked: Map<File, Set<ContentArea>>,
): List<ProviderSection> {
    val merged = LinkedHashMap<String, Pair<String, MutableList<ProviderTitle>>>()
    for (provider in providers) for (section in results[provider.key].orEmpty()) {
        val titles = section.titles.filter { it.listedIn(area, ticked[provider.file].orEmpty()) }
        if (titles.isEmpty()) continue
        val name = section.name.replace(provider.name, "", ignoreCase = true)
            .trim(' ', '-', '|', ':', '•').ifBlank { area.label }
        merged.getOrPut(name.lowercase()) { name to mutableListOf() }.second.addAll(titles)
    }
    return merged.map { (id, row) -> ProviderSection(row.first, row.second.distinctBy(ProviderTitle::key), id) }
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
    return ContentRows(rows, loading || !restored, providers) {
        it.listedIn(area, ticked[it.provider.file].orEmpty())
    }
}

// A language written in the title or row name wins over the plugin's own, which may carry dubs of several.
private fun ProviderTitle.isIn(language: String, row: String = ""): Boolean {
    val named = MAIN_LANGUAGES.filter { name.contains(it, true) || row.contains(it, true) }
    return if (named.isEmpty()) provider.languageName().equals(language, true) else language in named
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
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val content = rememberContentRows(store, catalog, area, retry)
    var picked by rememberSaveable(area) { mutableStateOf<String?>(null) }
    // Movies are controlled strictly by Movie plugin selection, never by Live TV language/category filters.
    val languages = remember(content.rows) {
        val declared = content.rows.flatMap { row -> row.titles.mapNotNull { it.provider.languageName() } }
        (MAIN_LANGUAGES + declared.sorted()).distinctBy { it.lowercase() }
    }
    val language = picked
    // Empty means no language filter.
    val wanted = language?.let(::listOf) ?: emptyList()
    // Home pages only carry some titles, so a language filter asks the plugins for more.
    var searching by remember { mutableStateOf(false) }
    val found by produceState(emptyList<ProviderTitle>(), area, wanted, content.providers) {
        value = emptyList()
        // Searching for "English" would only match titles with that word in them.
        val terms = wanted.filter { it in MAIN_LANGUAGES }
        searching = terms.isNotEmpty() && content.providers.isNotEmpty()
        if (!searching) return@produceState
        for (term in terms) catalog.searchAll(content.providers, term) { _, section ->
            value = (value + section.titles.filter { content.belongs(it) && (it.isIn(term) || it.name.contains(term, true)) })
                .distinctBy(ProviderTitle::key)
        }
        searching = false
    }
    val rows = remember(content.rows, wanted) {
        if (wanted.isEmpty()) content.rows else content.rows.mapNotNull { row ->
            row.copy(titles = row.titles.filter { title -> wanted.any { title.isIn(it, row.name) } })
                .takeIf { it.titles.isNotEmpty() }
        }
    }
    val more = remember(rows, found) {
        val shown = rows.flatMapTo(HashSet()) { row -> row.titles.map { it.key } }
        found.filter { it.key !in shown }
    }
    val loading = content.loading || searching
    val heading = wanted.singleOrNull()?.let { "More in $it" } ?: "More"
    val sections = remember(rows, more, heading) {
        if (more.isEmpty()) rows else rows + ProviderSection(heading, more, "language-search")
    }
    val heroTitles = remember(sections) {
        sections.flatMap { it.titles }.distinctBy(ProviderTitle::key).take(6)
    }
    val showHero = heroActions != null && heroTitles.isNotEmpty()

    LazyColumn(
        Modifier.fillMaxSize().background(VinodhamColors.Background),
        contentPadding = PaddingValues(bottom = if (remote) 28.dp else 96.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (showHero && heroActions != null) {
            item(key = "hero") {
                ProviderHero(heroTitles, artwork, catalog, remote, heroActions)
            }
        } else {
            item(key = "heading") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(listOf(Color(0x28E50914), Color.Transparent)),
                        )
                        .padding(start = 16.dp, end = 16.dp, top = if (remote) 16.dp else 20.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        area.label.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp,
                        color = VinodhamColors.AmberSoft,
                    )
                    Text(
                        area.label,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = VinodhamColors.TextPrimary,
                    )
                }
            }
        }

        if (showHero) {
            item(key = "section-bar") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = VinodhamColors.Crimson.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, VinodhamColors.Crimson.copy(alpha = 0.5f)),
                    ) {
                        Text(
                            area.label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                    if (only.isNotEmpty()) {
                        Text(
                            only.joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = VinodhamColors.AmberSoft,
                        )
                    }
                }
            }
        }

        if (only.size != 1) item(key = "languages") {
            Box(Modifier.padding(horizontal = 16.dp)) { FilterRow("Language", languages, language) { picked = it } }
        }

        item(key = "continue") { continueWatching() }

        items(sections, key = { "row:${it.id}" }) { section ->
            ProviderBrowseSection(section.name) {
                LazyRow(
                    Modifier.focusGroup(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(section.titles, key = ProviderTitle::key) { title ->
                        ProviderPoster(title, artwork, catalog, catalogCard = true, tmdbKey = tmdbKey) { open(title) }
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
