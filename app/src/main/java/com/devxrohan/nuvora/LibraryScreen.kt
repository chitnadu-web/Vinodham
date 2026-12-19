package com.devxrohan.nuvora



import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp

@Composable
internal fun WatchlistScreen(
    items: List<MediaItem>,
    catalog: TmdbService,
    overlay: Boolean,
    detailsVisible: Boolean,
    open: (MediaItem) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val remote = usesTelevisionLayout()
    var returnTarget by rememberSaveable { mutableStateOf<String?>(null) }

    var filter by rememberSaveable { mutableStateOf(CatalogSearchFilter.All) }
    var pickFilter by rememberSaveable { mutableStateOf(false) }
    val visible = remember(items, filter) {
        if (filter == CatalogSearchFilter.All) items
        else items.filter { CatalogSearchFilter.watchlistCategory(it) == filter }
    }
    Column(Modifier.fillMaxSize()) {
        if (remote) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvPlayerAction(R.drawable.ic_action_filter, filter.displayLabel()) { pickFilter = true }
            Text(appPluralStringResource(R.plurals.ui_title_count, visible.size, visible.size),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CatalogSearchFilter.entries, key = { it.name }) { kind ->
                CatalogChoiceChip(filter == kind, { filter = kind }, label = { Text(kind.displayLabel()) })
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(appStringResource(if (filter == CatalogSearchFilter.All) R.string.ui_app_watchlist_empty else R.string.ui_app_watchlist_empty_filter), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    if (filter == CatalogSearchFilter.All) Text(appStringResource(R.string.app_text_add_a_title_to_find_it_here), textAlign = TextAlign.Center)
                }
            }
        } else {

            LazyVerticalGrid(
                modifier = if (remote) Modifier.focusRestorer() else Modifier,
                columns = GridCells.Adaptive(minSize = if (remote) televisionBrowseMetrics().posterWidth else 142.dp),
                state = grid,
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(visible, key = MediaItem::url) { saved ->
                    val title = saved.toTmdbTitle() ?: TmdbTitle(
                        0, saved.kind.name, saved.title, saved.posterUrl.takeIf(String::isNotBlank),
                        saved.bannerUrl, saved.year?.toString().orEmpty(), saved.description.orEmpty(),
                    )
                    val restore = remote && !detailsVisible && returnTarget == saved.url
                    val card = Modifier.fillMaxWidth().then(if (restore) Modifier.focusRequester(focus) else Modifier)
                    PosterCard(title, catalog, overlay, card,
                        posterHeaders = saved.headers.takeIf { saved.source == "cloudstream" }.orEmpty()) {
                        if (remote) returnTarget = saved.url
                        open(saved)
                    }
                    if (restore) LaunchedEffect(saved.url) {
                        withFrameNanos { }
                        focus.requestFocus()
                        returnTarget = null
                    }
                }
            }
            LaunchedEffect(detailsVisible, returnTarget, visible) {
                if (!remote || detailsVisible) return@LaunchedEffect
                val target = returnTarget ?: return@LaunchedEffect
                val index = visible.indexOfFirst { it.url == target }
                if (index == -1) returnTarget = null
                else if (grid.layoutInfo.visibleItemsInfo.none { it.key == target }) grid.scrollToItem(index)
            }
        }
    }
    if (pickFilter && remote) ChoiceDialog(appStringResource(R.string.app_text_watchlist_category),
        CatalogSearchFilter.entries.map { it.name to it.displayLabel() }, filter.name, { pickFilter = false }) {
        filter = CatalogSearchFilter.valueOf(it)
    }

}
