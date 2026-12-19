package com.devxrohan.nuvora

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp

internal val LocalPreviewCatalogPicker = compositionLocalOf<((ExploreMode) -> Unit)?> { null }
internal val LocalPreviewProviderHome = compositionLocalOf<(() -> Unit)?> { null }
internal val LocalHomeSourcePicker = compositionLocalOf<HomeSourcePicker?> { null }
internal val LocalCatalogContinueWatching = compositionLocalOf<(@Composable () -> Unit)?> { null }

@OptIn(ExperimentalMaterial3Api::class)
internal class HomeSourcePicker(
    val open: Boolean,
    val setOpen: (Boolean) -> Unit,
    val sheetState: SheetState,
    val select: (ExploreMode?) -> Unit,
)

@Composable
internal fun HomeSourceTabs(selected: ExploreMode?, select: (ExploreMode?) -> Unit) {
    val tabs = listOf(null to "CloudStream", ExploreMode.nuvio to "Nuvio",
        ExploreMode.stremio to "Stremio", ExploreMode.movies to "TMDB", ExploreMode.anime to "Anime")
    val focus = remember { FocusRequester() }
    val television = usesTelevisionLayout()
    LaunchedEffect(selected, television) {
        if (television) focus.requestFocus()
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEach { (mode, name) ->
            CatalogChoiceChip(mode == selected, { select(mode) }, label = { Text(name) },
                modifier = if (mode == selected) Modifier.focusRequester(focus) else Modifier)
        }
    }
}
internal val previewCatalogs = listOf(
    ExploreMode.movies to "TMDB",
    ExploreMode.anime to "Anime",
    ExploreMode.stremio to "Stremio",
    ExploreMode.nuvio to "Nuvio",
)

@Composable
internal fun PreviewCatalogChips(
    selected: ExploreMode? = null,
    providers: (() -> Unit)? = null,
    pick: (ExploreMode) -> Unit,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (providers != null) CatalogChoiceChip(selected == null, providers, label = { Text("Providers") })
        previewCatalogs.forEach { (mode, title) ->
            CatalogChoiceChip(selected == mode, { pick(mode) }, label = { Text(title) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreviewCatalogButton(pick: (ExploreMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.tvIconFocus()) {
        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_nav_explore), "Catalogs")
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Catalogs") },
        text = { PreviewCatalogChips { mode -> open = false; pick(mode) } },
        confirmButton = { DialogActionButton({ open = false }) { Text(appStringResource(R.string.nuvora_close)) } },
    )
}
