package com.devxrohan.nuvora

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal val LocalCatalogTitlePlacement = compositionLocalOf { CatalogTitlePlacement.Below }

@Composable
internal fun posterTitleSlotHeight(lines: Int): androidx.compose.ui.unit.Dp {
    val lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    return with(LocalDensity.current) { lineHeight.toDp() } * lines + 12.dp
}

@Composable
internal fun MultimediaCard(
    title: String,
    poster: String?,
    catalog: TmdbService,
    overlay: Boolean,
    modifier: Modifier,
    catalogCard: Boolean = false,
    posterHeaders: Map<String, String> = emptyMap(),
    refreshPoster: (suspend () -> List<ArtworkCandidate>)? = null,
    fallbackPoster: (suspend () -> ArtworkCandidate?)? = null,
    open: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val titleLines = if (catalogCard) 1 else 2
    val placement = if (catalogCard) LocalCatalogTitlePlacement.current
        else if (overlay) CatalogTitlePlacement.Inside else CatalogTitlePlacement.Below
    val label = if (placement == CatalogTitlePlacement.Hidden && title.isNotBlank())
        Modifier.semantics { contentDescription = title } else Modifier
    Column(modifier.mediaCardFocus(shape).clip(shape).then(label).clickable(onClick = open)) {
        Box {
            TmdbArtwork(poster, false, catalog, Modifier.fillMaxWidth().aspectRatio(PosterAspectRatio),
                shimmer = true, headers = posterHeaders, refreshAlternatives = refreshPoster, lastResort = fallbackPoster)
            if (placement == CatalogTitlePlacement.Inside) Text(
                title,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .90f))))
                    .padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 7.dp),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (placement == CatalogTitlePlacement.Below) {
            Box(Modifier.fillMaxWidth().height(posterTitleSlotHeight(titleLines)).padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium,
                    maxLines = titleLines, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Modifier.mediaCardFocus(shape: Shape): Modifier {
    if (!usesTelevisionLayout()) return this
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .border(2.dp, if (focused) MaterialTheme.colorScheme.onSurface else Color.Transparent, shape)
        .padding(2.dp)
}
