package com.devxrohan.nuvora

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Live clock shown in the top-right corner of the player overlay. */
@Composable
internal fun MtiviClock(modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    val text = remember(now) { SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now)) }
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.92f),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(top = 10.dp),
    )
}

/** Rounded dark-glass control tile used in the mtivi-style bottom player bar. */
@Composable
internal fun MtiviActionTile(
    icon: Int,
    label: String,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (highlighted) Color.White else Color(0xCC111924),
        contentColor = if (highlighted) Color(0xFF0D1824) else Color.White,
        border = BorderStroke(1.dp, if (highlighted) Color.White else Color.White.copy(alpha = 0.16f)),
        modifier = modifier.tvFocusHighlight(shape),
    ) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** mtivi-style frosted bottom bar for Live TV showing the channel name and a clickable Live button to jump to the live edge. */
@Composable
internal fun MtiviLiveInfoBar(
    channelName: String,
    category: String,
    country: String,
    isPaused: Boolean,
    onJumpToLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xD90B121C),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    channelName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(country, category).filter { it.isNotBlank() }.joinToString("  ·  ")
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = VinodhamColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val liveShape = RoundedCornerShape(50)
            Surface(
                onClick = onJumpToLive,
                shape = liveShape,
                color = if (isPaused) VinodhamColors.LiveDot else Color(0x33EF4444),
                contentColor = Color.White,
                border = BorderStroke(1.dp, VinodhamColors.LiveDot),
                modifier = Modifier.tvFocusHighlight(liveShape),
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .background(if (isPaused) Color.White else VinodhamColors.LiveDot, CircleShape),
                    )
                    Text(
                        if (isPaused) "Go Live" else "LIVE",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/** mtivi-style slide-in left channel list overlay for Live TV playback. */
@Composable
internal fun MtiviLiveChannelDrawer(
    channels: List<LiveChannel>,
    currentUrl: String,
    onSelectChannel: (LiveChannel) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isTv = usesTelevisionLayout()
    val favIds = LiveTvMemory.favoriteIds
    val listState = rememberLazyListState()
    val activeFocus = remember { FocusRequester() }
    val activeIndex = remember(channels, currentUrl) {
        channels.indexOfFirst { it.url == currentUrl }.coerceAtLeast(0)
    }
    LaunchedEffect(activeIndex) {
        if (activeIndex > 0) runCatching { listState.scrollToItem((activeIndex - 2).coerceAtLeast(0)) }
        if (isTv && channels.isNotEmpty()) {
            withFrameNanos { }
            withFrameNanos { }
            runCatching { activeFocus.requestFocus() }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xE60B111A),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp)
            .widthIn(min = 240.dp, max = 310.dp)
            .fillMaxHeight(),
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Channels (${channels.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                val closeShape = CircleShape
                Surface(
                    onClick = onClose,
                    shape = closeShape,
                    color = Color.White.copy(alpha = 0.1f),
                    modifier = Modifier.size(32.dp).tvFocusHighlight(closeShape),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("✕", color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f).focusGroup(),
            ) {
                itemsIndexed(channels, key = { _, ch -> "${ch.source}|${ch.url}" }) { index, channel ->
                    val isPlaying = channel.url == currentUrl
                    val isFav = LiveTvMemory.channelId(channel) in favIds
                    val rowShape = RoundedCornerShape(12.dp)
                    Surface(
                        onClick = { onSelectChannel(channel) },
                        shape = rowShape,
                        color = if (isPlaying) Color.White.copy(alpha = 0.14f) else Color.Transparent,
                        border = if (isPlaying) BorderStroke(1.5.dp, Color.White) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (index == activeIndex) Modifier.focusRequester(activeFocus) else Modifier)
                            .tvFocusHighlight(rowShape),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                String.format(Locale.US, "%02d", index + 1),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isPlaying) Color.White else Color.White.copy(alpha = 0.55f),
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                channel.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isTv) {
                                if (isFav) {
                                    Text(
                                        "★",
                                        color = Color(0xFFF5C451),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            } else {
                                val starShape = CircleShape
                                Surface(
                                    onClick = { LiveTvMemory.toggleFavorite(context, channel) },
                                    shape = starShape,
                                    color = Color.Transparent,
                                    modifier = Modifier.size(28.dp).tvFocusHighlight(starShape),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            if (isFav) "★" else "☆",
                                            color = if (isFav) Color(0xFFF5C451) else Color.White.copy(alpha = 0.45f),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
