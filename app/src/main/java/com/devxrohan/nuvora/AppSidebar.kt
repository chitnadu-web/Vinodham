package com.devxrohan.nuvora

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun AppSidebar(
    destinations: List<Destination>,
    selected: Destination,
    railFocus: FocusRequester,
    enterContent: () -> Boolean,
    open: (Destination) -> Unit,
) {
    if (destinations.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val active = if (selected in destinations) selected else destinations.first()
    val railWidth = televisionBrowseMetrics().railWidth

    Row(Modifier.width(railWidth).fillMaxHeight().background(colors.surfaceContainerLow)) {
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(horizontal = 7.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()).selectableGroup().focusRestorer().focusGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        ) {
            destinations.forEach { destination ->
                val current = destination == active
                val iconTint = if (current) Color.White else colors.onSurfaceVariant
                val initial = if (current) Modifier.focusRequester(railFocus) else Modifier
                Box(
                    Modifier.fillMaxWidth().height(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (current) {
                        Box(
                            Modifier
                                .align(Alignment.CenterStart)
                                .width(3.dp)
                                .height(22.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(colors.primary),
                        )
                    }
                    Box(
                        initial.size(46.dp).clip(shape)
                            .onPreviewKeyEvent { event ->
                                event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight && enterContent()
                            }
                            .background(if (current) colors.primary.copy(alpha = 0.22f) else Color.Transparent)
                            .tvFocusHighlight(shape)
                            .selectable(selected = current, role = Role.Tab) { open(destination) },
                        contentAlignment = Alignment.Center,
                    ) {
                        DestinationIcon(destination, description = appStringResource(destination.label), tint = iconTint)
                    }
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outlineVariant))
    }

    LaunchedEffect(Unit) { withFrameNanos { }; railFocus.requestFocus() }
}
