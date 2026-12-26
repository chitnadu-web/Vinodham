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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun VinodhamLauncher(
    openLive: () -> Unit,
    openMovies: () -> Unit,
    openSettings: () -> Unit,
) {
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    var update by remember { mutableStateOf<VinodhamUpdateInfo?>(null) }

    LaunchedEffect(Unit) { update = runCatching { VinodhamUpdate.check(context) }.getOrNull() }
    update?.let { VinodhamUpdateDialog(it) { update = null } }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Picks up playlists and repositories the admin changed since sign-in.
    LaunchedEffect(Unit) { VinodhamAccess.refresh(context) }

    Box(
        Modifier
            .fillMaxSize()
            .background(VinodhamColors.Background),
    ) {
        Column(
            Modifier
                .safeDrawingPadding()
                .fillMaxSize()
                .padding(horizontal = if (remote) 32.dp else 20.dp, vertical = if (remote) 24.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (remote) 24.dp else 20.dp),
        ) {
            // Quiet broadcast header: logo + wordmark on the left, Settings and overflow menu on the right.
            var menuOpen by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.vinodham_logo),
                    contentDescription = "Vinodham",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(if (remote) 48.dp else 40.dp),
                )
                Text(
                    "Vinodham",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = VinodhamColors.TextPrimary,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                LauncherActionButton("Settings", R.drawable.ic_nav_settings_gear, openSettings)
                Box {
                    val menuShape = RoundedCornerShape(8.dp)
                    Surface(
                        onClick = { menuOpen = true },
                        shape = menuShape,
                        color = VinodhamColors.SurfaceElevated,
                        border = BorderStroke(1.dp, VinodhamColors.Border),
                        modifier = Modifier.tvFocusHighlight(menuShape),
                    ) {
                        Text(
                            "⋮",
                            color = VinodhamColors.TextPrimary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        containerColor = VinodhamColors.SurfaceElevated,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Switch PIN", color = VinodhamColors.TextPrimary) },
                            onClick = { menuOpen = false; VinodhamAccess.signOut(context) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Watch",
                    style = if (remote) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Medium,
                    color = VinodhamColors.TextPrimary,
                )
                Text(
                    "Choose Live TV or Movies",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VinodhamColors.TextMuted,
                )
            }

            if (VinodhamAccess.contentStatus.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = VinodhamColors.SurfaceCard,
                    border = BorderStroke(1.dp, VinodhamColors.Border),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = VinodhamColors.TextPrimary,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            VinodhamAccess.contentStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = VinodhamColors.TextPrimary,
                        )
                    }
                }
            }

            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val wide = maxWidth >= 600.dp || remote
                if (wide) {
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        LauncherCard(
                            title = "Live TV",
                            subtitle = "News, entertainment and sports",
                            isLive = true,
                            iconRes = R.drawable.ic_launcher_live,
                            onClick = openLive,
                            modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(first),
                        )
                        LauncherCard(
                            title = "Movies",
                            subtitle = "Latest releases and classics",
                            isLive = false,
                            iconRes = R.drawable.ic_launcher_movies,
                            onClick = openMovies,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        LauncherCard(
                            title = "Live TV",
                            subtitle = "News, entertainment and sports",
                            isLive = true,
                            iconRes = R.drawable.ic_launcher_live,
                            onClick = openLive,
                            modifier = Modifier.fillMaxWidth().weight(1f).focusRequester(first),
                        )
                        LauncherCard(
                            title = "Movies",
                            subtitle = "Latest releases and classics",
                            isLive = false,
                            iconRes = R.drawable.ic_launcher_movies,
                            onClick = openMovies,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LauncherActionButton(label: String, iconRes: Int?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = VinodhamColors.SurfaceElevated,
        contentColor = VinodhamColors.TextPrimary,
        border = BorderStroke(1.dp, VinodhamColors.Border),
        modifier = Modifier.tvFocusHighlight(shape),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (iconRes != null) {
                Icon(painterResource(iconRes), null, Modifier.size(16.dp), tint = VinodhamColors.TextMuted)
            }
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun LauncherCard(
    title: String,
    subtitle: String,
    isLive: Boolean,
    iconRes: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val remote = usesTelevisionLayout()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)

    Surface(
        onClick = onClick,
        shape = shape,
        color = if (focused) VinodhamColors.SurfaceElevated else VinodhamColors.SurfaceCard,
        border = BorderStroke(
            width = if (focused) 1.5.dp else 1.dp,
            color = if (focused) VinodhamColors.TextPrimary.copy(alpha = 0.45f) else VinodhamColors.Border,
        ),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(if (remote) 24.dp else 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(if (remote) 48.dp else 44.dp)
                        .background(VinodhamColors.SurfaceElevated, RoundedCornerShape(8.dp))
                        .border(1.dp, VinodhamColors.Border, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(iconRes),
                        contentDescription = null,
                        tint = VinodhamColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (isLive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(VinodhamColors.Crimson, CircleShape))
                        Text(
                            "Live",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = VinodhamColors.TextMuted,
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        title,
                        style = if (remote) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Medium,
                        color = VinodhamColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = VinodhamColors.TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Icon(
                    painterResource(R.drawable.ic_action_next),
                    contentDescription = null,
                    tint = if (focused) VinodhamColors.TextPrimary else VinodhamColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
