package com.devxrohan.nuvora

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Atmospheric Atlas Glass backdrop image with a slate-navy scrim so text and cards stay crisp. */
@Composable
internal fun AtlasBackdrop(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(VinodhamColors.Background)) {
        Image(
            painter = painterResource(R.drawable.vinodham_atlas_bg),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x6B0D1824),
                        0.55f to Color(0xC20D1824),
                        1.0f to Color(0xEE0A131D),
                    ),
                ),
        )
    }
}

/**
 * Floating Atlas Glass top navigation bar:
 * Left: Vinodham brand
 * Center: Live TV | Movies frosted glass pill tabs
 * Right: Live date/time, Search, Settings, and Profile avatar (Switch PIN)
 */
@Composable
internal fun AtlasTopBar(
    current: Destination,
    onSelect: (Destination) -> Unit,
    onSwitchPin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val remote = usesTelevisionLayout()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    var profileOpen by remember { mutableStateOf(false) }
    val savedPin = remember(VinodhamAccess.signedIn) { VinodhamAccess.savedPin(context) }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = if (remote) 28.dp else 12.dp, vertical = if (remote) 6.dp else 10.dp),
    ) {
        val wide = maxWidth >= 680.dp || remote
        val showClock = wide || maxWidth >= 380.dp
        val dateText = remember(now, wide) {
            val pattern = if (wide) "EEEE, MMM d  ·  h:mm a" else "h:mm a"
            SimpleDateFormat(pattern, Locale.getDefault()).format(Date(now))
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 6.dp),
        ) {
            // Frosted brand + primary tabs pill (Live TV | Movies)
            Surface(
                shape = RoundedCornerShape(50),
                color = VinodhamColors.GlassBar,
                border = BorderStroke(1.dp, VinodhamColors.Border),
            ) {
                Row(
                    Modifier.padding(horizontal = if (wide) 10.dp else 6.dp, vertical = if (remote) 2.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 4.dp),
                ) {
                    Row(
                        Modifier.padding(start = 4.dp, end = if (wide) 6.dp else 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Image(
                            painter = painterResource(R.drawable.vinodham_logo),
                            contentDescription = "Vinodham",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(if (remote) 24.dp else if (wide) 30.dp else 26.dp),
                        )
                        if (wide) {
                            Text(
                                "Vinodham",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = VinodhamColors.TextPrimary,
                                maxLines = 1,
                            )
                        }
                    }
                    AtlasNavPill(
                        label = "Live TV",
                        selected = current == Destination.LiveTv,
                        compact = !wide,
                        onClick = { onSelect(Destination.LiveTv) },
                    )
                    AtlasNavPill(
                        label = "Movies",
                        selected = current == Destination.Home || current == Destination.Explore,
                        compact = !wide,
                        onClick = { onSelect(Destination.Home) },
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // Right side: Date/Time + Search + Settings + Profile avatar
            if (showClock) {
                Text(
                    dateText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = VinodhamColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = if (wide) 4.dp else 2.dp),
                )
            }

            AtlasCircleIconButton(
                iconRes = R.drawable.ic_nav_search,
                contentDescription = "Search",
                active = current == Destination.Search,
                onClick = { onSelect(Destination.Search) },
            )
            AtlasCircleIconButton(
                iconRes = R.drawable.ic_nav_settings_gear,
                contentDescription = "Settings",
                active = current == Destination.Settings,
                onClick = { onSelect(Destination.Settings) },
            )

            Box {
                val userName = VinodhamAccess.catalog.userName
                val avatarInitial = userName.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "V"
                val avatarShape = CircleShape
                Surface(
                    onClick = { profileOpen = true },
                    shape = avatarShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.5.dp, VinodhamColors.BorderStrong),
                    modifier = Modifier.size(36.dp).tvFocusHighlight(avatarShape),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    listOf(VinodhamColors.Crimson, Color(0xFF1D4ED8)),
                                ),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            avatarInitial,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
                DropdownMenu(
                    expanded = profileOpen,
                    onDismissRequest = { profileOpen = false },
                    containerColor = VinodhamColors.SurfaceElevated,
                ) {
                    if (userName.isNotBlank()) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    userName,
                                    color = VinodhamColors.TextPrimary,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            },
                            enabled = false,
                            onClick = {},
                        )
                    }
                    if (savedPin != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "PIN ••••${savedPin.takeLast(2)}",
                                    color = VinodhamColors.TextMuted,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            enabled = false,
                            onClick = {},
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Switch PIN", color = VinodhamColors.TextPrimary) },
                        onClick = {
                            profileOpen = false
                            onSwitchPin()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AtlasNavPill(
    label: String,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val bgColor = when {
        focused -> VinodhamColors.Amber
        selected -> VinodhamColors.Crimson
        else -> Color.Transparent
    }
    val fgColor = when {
        focused -> Color(0xFF0A1220)
        selected -> Color.White
        else -> VinodhamColors.TextMuted
    }
    val border = when {
        focused -> BorderStroke(2.dp, Color.White)
        selected -> BorderStroke(1.dp, VinodhamColors.CrimsonBright.copy(alpha = 0.6f))
        else -> null
    }
    Surface(
        onClick = onClick,
        shape = shape,
        color = bgColor,
        contentColor = fgColor,
        border = border,
        modifier = Modifier.onFocusChanged { focused = it.isFocused },
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = if (compact) 11.dp else 16.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun AtlasCircleIconButton(
    iconRes: Int,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val shape = CircleShape
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (active) VinodhamColors.Crimson else VinodhamColors.GlassBar,
        contentColor = if (active) Color.White else VinodhamColors.TextPrimary,
        border = BorderStroke(1.dp, if (active) VinodhamColors.CrimsonBright else VinodhamColors.Border),
        modifier = Modifier.size(36.dp).tvFocusHighlight(shape),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                contentDescription = contentDescription,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
