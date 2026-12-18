package com.devxrohan.nuvora

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun PlayerMattePill(
    text: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    remote: Boolean, enabled: Boolean = true, primary: Boolean = false, icon: Int? = null, loading: Boolean = false,
    onHold: (() -> Unit)? = null,
    onHoldEnd: ((Boolean) -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val holdStep by rememberUpdatedState(onHold)
    val finishHold by rememberUpdatedState(onHoldEnd)
    var holdJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(interaction, enabled, onHold != null) {
        try {
            interaction.interactions.collect { event ->
                if (event is PressInteraction.Release || event is PressInteraction.Cancel) {
                    if (holdJob != null) {
                        holdJob?.cancel()
                        holdJob = null
                        finishHold?.invoke(event is PressInteraction.Release)
                    }
                }
            }
        } finally {
            if (holdJob != null) {
                holdJob?.cancel()
                holdJob = null
                finishHold?.invoke(false)
            }
        }
    }
    val click = if (onHold == null) {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
            onLongClick = {
                holdStep?.invoke()
                holdJob = scope.launch {
                    while (true) {
                        delay(160)
                        holdStep?.invoke()
                    }
                }
            },
        )
    }
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (remote && focused) 1.04f else 1f,
        tween(PlayerChromeStyle.MotionMs), label = "player focus")
    val background = when {
        remote && focused -> PlayerChromeStyle.FocusFill
        primary -> Color(0xDBFFFFFF)
        else -> Color(0x7D101010)
    }
    Box(
        modifier.defaultMinSize(minWidth = if (primary) 64.dp else 48.dp, minHeight = if (primary) 64.dp else 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape).background(background)
            .border(PlayerChromeStyle.FocusWidth, if (remote && focused) {
                if (primary) TvLightControlFocus else Color.White
            } else Color.Transparent, CircleShape)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (!remote || !enabled || event.key != Key.ButtonA) false
                else {
                    if (event.type == KeyEventType.KeyUp) onClick()
                    true
                }
            }
            .semantics { contentDescription = label }
            .then(click)
            .padding(horizontal = if (primary) 16.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val color = when {
            !enabled -> PlayerChromeStyle.Foreground.copy(alpha = .38f)
            primary && !focused -> Color.Black
            else -> PlayerChromeStyle.Foreground
        }
        if (loading) CircularProgressIndicator(Modifier.size(36.dp), color = color, strokeWidth = 3.dp)
        else if (icon != null) Icon(painterResource(icon), null, Modifier.size(if (primary) 36.dp else 29.dp), tint = color)
        else Text(text, color = color, style = MaterialTheme.typography.labelLarge)
    }
}
 
@Composable
internal fun PlayerFailureMessage(
    message: String,
    actionLabel: String,
    actionFocus: Modifier,
    modifier: Modifier = Modifier,
    onAction: () -> Unit,
    openSources: (() -> Unit)?,
) {
    Column(modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(appStringResource(R.string.player_link_unavailable_title), color = Color.White,
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(message, color = Color.White.copy(alpha = .75f), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onAction, modifier = actionFocus.tvFocusHighlight()) { Text(actionLabel, color = Color.White) }
            if (openSources != null) TextButton(onClick = openSources, modifier = Modifier.tvFocusHighlight()) {
                Text(appStringResource(R.string.app_text_sources), color = Color.White)
            }
        }
    }
}

@Composable
internal fun TelevisionPauseDetails(item: MediaItem, artwork: TmdbService) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .78f))) {
        val posterWidth = (maxWidth * .14f).coerceIn(82.dp, 172.dp)
        Row(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(.72f)
                .padding(start = 32.dp + LocalTvOverscan.current, end = 20.dp, bottom = 105.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (item.posterUrl.isNotBlank() || !item.bannerUrl.isNullOrBlank()) {
                TmdbArtwork(item.posterUrl.takeIf(String::isNotBlank) ?: item.bannerUrl, false, artwork,
                    Modifier.width(posterWidth).aspectRatio(PosterAspectRatio), headers = item.headers)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(playbackDisplayTitle(item), color = Color.White, style = MaterialTheme.typography.headlineMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val metadata = listOfNotNull(item.year?.toString(), item.duration?.let { "$it min" }, item.contentRating)
                if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), color = Color.White.copy(alpha = .75f))
                item.description?.takeIf(String::isNotBlank)?.let {
                    Text(it, color = Color.White.copy(alpha = .85f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun PlayerTransport(
    playing: Boolean, seekSeconds: Int, canSeek: Boolean, remote: Boolean, focus: FocusRequester,
    rewind: () -> Unit, toggle: () -> Unit, forward: () -> Unit, modifier: Modifier = Modifier,
    controlModifier: Modifier = Modifier, loading: Boolean = false,
    holdSeek: ((Int) -> Unit)? = null, finishHold: ((Boolean) -> Unit)? = null,
) {
    Row(modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(if (remote) 26.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PlayerMattePill("−${seekSeconds}s", "Rewind $seekSeconds seconds", rewind, modifier = controlModifier, remote = remote, enabled = canSeek,
            icon = R.drawable.ic_replay_10.takeIf { seekSeconds == 10 },
            onHold = holdSeek?.let { seek -> { seek(-1) } }, onHoldEnd = finishHold)
        PlayerMattePill(if (playing) "Ⅱ" else "▶", if (playing) "Pause" else "Play",
            toggle, Modifier.focusRequester(focus).then(controlModifier), remote, primary = true,
            icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow, loading = loading)
        PlayerMattePill("+${seekSeconds}s", "Forward $seekSeconds seconds", forward, modifier = controlModifier, remote = remote, enabled = canSeek,
            icon = R.drawable.ic_forward_10.takeIf { seekSeconds == 10 },
            onHold = holdSeek?.let { seek -> { seek(1) } }, onHoldEnd = finishHold)
    }
}

@Composable
internal fun PlayerIcon(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.tvIconFocus()) {
        Icon(painterResource(icon), label, Modifier.size(24.dp), tint = Color.White)
    }
}

internal val PlayerActionShape = RoundedCornerShape(10.dp)

@Composable
internal fun TvPlayerAction(
    icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = PlayerActionShape
    val scale = animateFloatAsState(if (focused) 1.045f else 1f, tween(135), label = "TV player action focus")
    val filled = primary || focused
    Button(
        onClick = onClick,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }.heightIn(min = 46.dp),
        shape = shape,
        border = if (focused) BorderStroke(2.dp, TvLightControlFocus) else null,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (filled) Color.White else Color(0x901C1D21),
            contentColor = if (filled) Color.Black else Color.White,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp))
        Spacer(Modifier.width(7.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
