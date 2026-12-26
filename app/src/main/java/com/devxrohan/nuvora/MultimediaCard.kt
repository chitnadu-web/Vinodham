package com.devxrohan.nuvora

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
    val remote = usesTelevisionLayout()
    var focused by remember { mutableStateOf(false) }
    val showFocus = remote && focused
    val scale by animateFloatAsState(
        targetValue = if (showFocus) 1.05f else 1f,
        animationSpec = tween(150),
        label = "posterScale",
    )
    val shape = RoundedCornerShape(12.dp)
    val titleLines = if (catalogCard) 1 else 2
    val placement = if (catalogCard) LocalCatalogTitlePlacement.current
        else if (overlay) CatalogTitlePlacement.Inside else CatalogTitlePlacement.Below
    val label = if (placement == CatalogTitlePlacement.Hidden && title.isNotBlank())
        Modifier.semantics { contentDescription = title } else Modifier
    Column(
        modifier
            .then(label)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = open),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(VinodhamColors.SurfaceCard)
                .border(
                    width = if (showFocus) 3.dp else 1.dp,
                    color = if (showFocus) VinodhamColors.Amber else VinodhamColors.Border,
                    shape = shape,
                ),
        ) {
            TmdbArtwork(poster, false, catalog, Modifier.fillMaxWidth().aspectRatio(PosterAspectRatio),
                shimmer = true, headers = posterHeaders, refreshAlternatives = refreshPoster, lastResort = fallbackPoster)
            if (showFocus) {
                Box(
                    Modifier
                        .matchParentSize()
                        .border(3.dp, VinodhamColors.Amber, shape),
                )
            }
            if (placement == CatalogTitlePlacement.Inside) Text(
                title,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.45f to Color(0x9909111B),
                            1.0f to Color(0xF009111B),
                        ),
                    )
                    .padding(start = 10.dp, end = 10.dp, top = 28.dp, bottom = 8.dp),
                color = if (showFocus) VinodhamColors.Amber else VinodhamColors.TextPrimary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (showFocus) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (placement == CatalogTitlePlacement.Below) {
            Text(
                title,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                color = if (showFocus) VinodhamColors.Amber else VinodhamColors.TextPrimary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (showFocus) FontWeight.Bold else FontWeight.Medium,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
