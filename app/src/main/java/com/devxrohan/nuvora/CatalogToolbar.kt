package com.devxrohan.nuvora

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private const val WordmarkAspectRatio = 600f / 180f

@Composable
internal fun CatalogBrowseFrame(
    listState: LazyListState,
    heroAtTop: Boolean,
    title: String? = if (BuildConfig.CATALOG_PREVIEW == "picker") null else appStringResource(R.string.nuvora_explore),
    actions: @Composable () -> Unit,
    content: @Composable (topPadding: Dp) -> Unit,
) {
    if (usesTelevisionLayout()) {
        Column(Modifier.fillMaxSize()) {
            CatalogToolbar(solid = true, title = title, actions = actions)
            Box(Modifier.weight(1f)) { content(0.dp) }
        }
        return
    }

    val inset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val fadeDistance = with(LocalDensity.current) { 108.dp.toPx().coerceAtLeast(1f) }
    val scrollShade by remember(listState, fadeDistance) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else {
                val fraction = (listState.firstVisibleItemScrollOffset / fadeDistance).coerceIn(0f, 1f)
                (fraction * 16f).toInt() / 16f
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        content(if (heroAtTop) 0.dp else inset + 56.dp)
        CatalogToolbar(solid = !heroAtTop, scrollShade = scrollShade, title = title, actions = actions)
    }
}

@Composable
internal fun CatalogToolbar(solid: Boolean, scrollShade: Float = 0f, title: String? = null,
    actions: @Composable () -> Unit) {
    val background = MaterialTheme.colorScheme.background
    val dark = background == Color.Black
    val foreground = if (dark) Color.White else Color.Black
    val opacity = animateFloatAsState(if (solid) 1f else scrollShade, tween(240), label = "Catalog header")
    val view = LocalView.current
    val window = view.context.findActivity()?.window
    DisposableEffect(window, view, dark) {
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = !dark
        onDispose { if (previous != null) controller?.isAppearanceLightStatusBars = previous }
    }
    CompositionLocalProvider(LocalContentColor provides foreground) {
        Row(
            Modifier.fillMaxWidth()
                .drawBehind {
                    val fraction = opacity.value
                    drawRect(Brush.verticalGradient(
                        0f to background.copy(alpha = .48f + fraction * .52f),
                        1f to background.copy(alpha = fraction),
                    ))
                }
                .statusBarsPadding().height(56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (title == null) {
                BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    val height = (maxWidth / WordmarkAspectRatio).coerceIn(0.dp, 24.dp)
                    NuvoraWordmark(height)
                }
            } else Text(title, Modifier.weight(1f), color = foreground,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
    }
}

@Composable
internal fun NuvoraWordmark(height: Dp, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.height(height),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "VINODHAM",
            color = VinodhamColors.TextPrimary,
            fontWeight = FontWeight.Black,
            letterSpacing = 2.2.sp,
            maxLines = 1,
            style = MaterialTheme.typography.titleMedium,
        )
        Box(
            Modifier
                .size(6.dp)
                .background(VinodhamColors.Crimson, CircleShape),
        )
    }
}

@Composable
internal fun CatalogSearchIcon(open: () -> Unit) {
    IconButton(onClick = open, modifier = Modifier.tvIconFocus()) { DestinationIcon(Destination.Search, "Search") }
}

@Composable
internal fun MissingCatalogHero() {
    if (!usesTelevisionLayout()) Spacer(Modifier.statusBarsPadding().height(56.dp))
}

@Composable
internal fun CatalogSelector(label: String, open: () -> Unit) {
    Surface(
        onClick = open, shape = CircleShape, modifier = Modifier.widthIn(max = 152.dp)
            .heightIn(min = 44.dp).tvFocusHighlight(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .88f),
        contentColor = LocalContentColor.current,
    ) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExploreCatalogSelector(mode: ExploreMode, pick: (ExploreMode) -> Unit, filters: (@Composable () -> Unit)? = null) {
    var choosing by remember { mutableStateOf(false) }
    val sourcePicker = LocalHomeSourcePicker.current
    fun setChoosing(open: Boolean) {
        if (sourcePicker != null) sourcePicker.setOpen(open) else choosing = open
    }
    val choices = previewCatalogs
    val providers = LocalPreviewProviderHome.current
    CatalogSelector(choices.first { it.first == mode }.second) { setChoosing(true) }
    if (!(sourcePicker?.open ?: choosing)) return
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sourcePicker != null) HomeSourceTabs(mode, sourcePicker.select)
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (providers != null) CatalogChoiceChip(false, { choosing = false; providers() },
                    label = { Text("Providers") })
                choices.forEach { (option, name) ->
                    CatalogChoiceChip(option == mode, onClick = {
                        if (option != mode) { choosing = false; pick(option) }
                    }, label = { Text(name) }, modifier = Modifier.tvFocusHighlight())
                }
            }
            if (filters != null) {
                HorizontalDivider()
                filters()
            }
        }
    }
    val title = appStringResource(if (sourcePicker != null) R.string.app_text_select_provider else R.string.app_text_explore_catalog)
    if (usesTelevisionLayout()) AlertDialog(onDismissRequest = { setChoosing(false) }, title = { Text(title) },
        text = content, confirmButton = { DialogActionButton(onClick = { setChoosing(false) }) { Text(appStringResource(R.string.ui_setup_done)) } })
    else ModalBottomSheet(onDismissRequest = { setChoosing(false) },
        sheetState = sourcePicker?.sheetState ?: rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
        content()
    }
}
