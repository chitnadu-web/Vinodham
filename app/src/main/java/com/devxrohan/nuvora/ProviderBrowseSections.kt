package com.devxrohan.nuvora

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun ProviderBrowseSection(
    title: String,
    source: String? = null,
    expand: (() -> Unit)? = null,
    searchResults: Boolean = false,
    shelfState: LazyListState? = null,
    viewAllFocus: FocusRequester? = null,
    cards: @Composable () -> Unit,
) {
    val remote = usesTelevisionLayout()
    val horizontalPad = if (remote) 24.dp else 16.dp
    Column(verticalArrangement = Arrangement.spacedBy(if (remote) 10.dp else 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = horizontalPad),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val heading = Modifier.weight(1f)
            Box(
                Modifier
                    .width(3.5.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(50))
                    .background(VinodhamColors.Crimson),
            )
            Text(
                title,
                if (searchResults) heading.searchLabelStamp() else heading,
                style = if (remote) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                color = VinodhamColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (source == "CloudStream") CloudStreamBadge()
            else if (source != null) {
                Text(source, style = MaterialTheme.typography.labelMedium, color = VinodhamColors.TextMuted)
            }
            if (shelfState != null) ShelfScrollControls(shelfState)
            if (expand != null) ShelfViewAll(expand, viewAllFocus)
        }
        cards()
    }
}

@Composable
internal fun ShelfViewAll(open: () -> Unit) = ShelfViewAll(open, null)

@Composable
private fun ShelfViewAll(open: () -> Unit, requester: FocusRequester?) {
    if (usesTelevisionLayout()) {
        TvPlayerAction(R.drawable.ic_action_next, appStringResource(R.string.ui_view_all),
            modifier = requester?.let { Modifier.focusRequester(it) } ?: Modifier, onClick = open)
    } else TextButton(onClick = open) { Text(appStringResource(R.string.ui_view_all)) }
}

@Composable
internal fun <T> SearchResultShelf(
    title: String,
    source: String?,
    results: List<T>,
    itemKey: (T) -> String,
    state: LazyListState,
    firstFocus: androidx.compose.ui.focus.FocusRequester? = null,
    hasMore: Boolean = false,
    loadingMore: Boolean = false,
    error: String? = null,
    onLoadMore: (() -> Unit)? = null,
    card: @Composable (T, Modifier) -> Unit,
) {
    ProviderBrowseSection(title, source, searchResults = true) {
        if (usesTelevisionLayout()) {
            val posterWidth = televisionBrowseMetrics().posterWidth
            val gridState = rememberLazyGridState()
            if (onLoadMore != null) {
                LaunchedEffect(gridState, results.size, hasMore, loadingMore, error) {
                    snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                        .distinctUntilChanged()
                        .collect { lastVisible ->
                            if (CloudStreamPagination.shouldPrefetchNextPage(
                                    lastVisibleIndex = lastVisible,
                                    totalItemsCount = results.size,
                                    threshold = 8,
                                    hasMore = hasMore,
                                    loadingMore = loadingMore,
                                    hasError = error != null,
                                )
                            ) {
                                onLoadMore()
                            }
                        }
                }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(posterWidth),
                modifier = Modifier.fillMaxWidth().heightIn(max = 390.dp).focusRestorer(),
                state = gridState,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(results, key = { _, item -> itemKey(item) }, contentType = { _, _ -> "search-poster" }) { index, item ->
                    val first = if (index == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
                    card(item, first)
                }
                if (loadingMore) {
                    item(key = "search-grid-loading", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = VinodhamColors.Amber, strokeWidth = 2.5.dp)
                        }
                    }
                } else if (error != null && hasMore && onLoadMore != null) {
                    item(key = "search-grid-retry", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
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
        } else {
            if (onLoadMore != null) {
                LaunchedEffect(state, results.size, hasMore, loadingMore, error) {
                    snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                        .distinctUntilChanged()
                        .collect { lastVisible ->
                            if (CloudStreamPagination.shouldPrefetchNextPage(
                                    lastVisibleIndex = lastVisible,
                                    totalItemsCount = results.size,
                                    threshold = 4,
                                    hasMore = hasMore,
                                    loadingMore = loadingMore,
                                    hasError = error != null,
                                )
                            ) {
                                onLoadMore()
                            }
                        }
                }
            }
            LazyRow(Modifier.focusGroup(), state = state, contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(results, key = { _, item -> itemKey(item) }, contentType = { _, _ -> "search-poster" }) { index, item ->
                    card(item, Modifier.searchEntry(index))
                }
                if (loadingMore) {
                    item(key = "search-row-loading") {
                        Box(Modifier.width(72.dp).height(190.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = VinodhamColors.Amber, strokeWidth = 2.5.dp)
                        }
                    }
                } else if (error != null && hasMore && onLoadMore != null) {
                    item(key = "search-row-retry") {
                        Surface(
                            onClick = onLoadMore,
                            shape = RoundedCornerShape(12.dp),
                            color = VinodhamColors.SurfaceCard,
                            border = BorderStroke(1.dp, VinodhamColors.Border),
                            modifier = Modifier.width(110.dp).height(190.dp),
                        ) {
                            Column(
                                Modifier.fillMaxSize().padding(8.dp),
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
}

@Composable
internal fun AdditionalCatalogSection(
    section: CatalogSearchSection,
    artwork: TmdbService,
    openAddon: (AddonMedia) -> Unit,
    openNuvio: (TmdbTitle) -> Unit,
    firstFocus: androidx.compose.ui.focus.FocusRequester? = null,
    nuvioBadge: Pair<String, String?>? = null,
) {
    val remote = usesTelevisionLayout()
    fun posterModifier(first: Boolean): Modifier {
        val focus = if (first && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier
        return focus.width(if (remote) 152.dp else 138.dp)
    }
    ProviderBrowseSection(section.label, searchResults = true) {
        LazyRow(Modifier.focusGroup(), contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (section) {
                is CatalogSearchSection.Stremio -> itemsIndexed(section.titles, key = { _, title -> title.key }) { index, item ->
                    val media = item.item
                    val title = TmdbTitle(0, item.type, media.title, media.posterUrl, media.bannerUrl,
                        media.year?.toString().orEmpty(), media.description.orEmpty())
                    Box {
                        PosterCard(title, artwork, false, posterModifier(index == 0), catalogCard = true) { openAddon(item) }
                        ProviderBadge(item.owner.name, item.owner.manifest.text("logo"), artwork,
                            Modifier.align(Alignment.TopEnd).padding(5.dp).size(27.dp))
                    }
                }
                is CatalogSearchSection.Nuvio -> itemsIndexed(section.titles, key = { _, title -> title.key }) { index, title ->
                    Box {
                        PosterCard(title, artwork, false, posterModifier(index == 0), catalogCard = true) { openNuvio(title) }
                        nuvioBadge?.let { (name, icon) ->
                            ProviderBadge(name, icon, artwork, Modifier.align(Alignment.TopEnd).padding(5.dp).size(27.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeHeroPlaceholder(remote: Boolean) {
    val phase = rememberShimmerPhase()
    val frame = if (remote) Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(18.dp)) else Modifier
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().then(frame).height(catalogHeroHeight(remote)).shimmerPlaceholder(phase)) {
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, background))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 42.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(164.dp).height(26.dp).clip(RoundedCornerShape(5.dp)).shimmerPlaceholder(phase))
            Box(Modifier.width(103.dp).height(13.dp).clip(RoundedCornerShape(4.dp)).shimmerPlaceholder(phase))
            Box(Modifier.width(84.dp).height(40.dp).clip(RoundedCornerShape(24.dp)).shimmerPlaceholder(phase))
        }
    }
}

@Composable
internal fun CatalogShelfPlaceholder(
    showHeading: Boolean = false,
    posterWidth: androidx.compose.ui.unit.Dp = if (usesTelevisionLayout()) televisionBrowseMetrics().posterWidth else 122.dp,
) {
    val phase = rememberShimmerPhase()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeading) Box(Modifier.padding(start = 16.dp).width(154.dp).height(24.dp)
            .clip(RoundedCornerShape(4.dp)).shimmerPlaceholder(phase))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            userScrollEnabled = false) {
            items(7) {
                Column(Modifier.width(posterWidth)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(PosterAspectRatio).clip(RoundedCornerShape(12.dp)).shimmerPlaceholder(phase))
                    if (LocalCatalogTitlePlacement.current == CatalogTitlePlacement.Below) {
                        Box(Modifier.fillMaxWidth().height(posterTitleSlotHeight(lines = 1)).padding(6.dp)) {
                            Box(Modifier.fillMaxWidth(.72f).height(12.dp).clip(RoundedCornerShape(4.dp)).shimmerPlaceholder(phase))
                        }
                    }
                }
            }
        }
    }
}

