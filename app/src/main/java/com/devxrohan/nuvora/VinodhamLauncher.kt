package com.devxrohan.nuvora

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
internal fun VinodhamLauncher(
    openLive: () -> Unit,
    openMovies: () -> Unit,
    openSettings: () -> Unit,
) {
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    var update by remember { androidx.compose.runtime.mutableStateOf<VinodhamUpdateInfo?>(null) }
    LaunchedEffect(Unit) { update = runCatching { VinodhamUpdate.check(context) }.getOrNull() }
    update?.let { VinodhamUpdateDialog(it) { update = null } }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Picks up playlists and repositories the admin changed since sign-in.
    LaunchedEffect(Unit) { VinodhamAccess.refresh(context) }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1A0A10), VinodhamColors.Background, Color(0xFF07070B)),
                ),
            ),
    ) {
        // Subtle atmospheric crimson spotlight behind the brand header.
        Box(
            Modifier
                .fillMaxWidth()
                .height(320.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x2AE50914), Color.Transparent),
                        radius = 850f,
                    ),
                ),
        )

        Column(
            Modifier
                .safeDrawingPadding()
                .fillMaxSize()
                .padding(horizontal = if (remote) 36.dp else 20.dp, vertical = if (remote) 26.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (remote) 22.dp else 18.dp),
        ) {
            // Top brand header: logo + wordmark on the left, Settings and a menu on the right.
            var menuOpen by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.vinodham_logo),
                    contentDescription = "Vinodham",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(if (remote) 64.dp else 52.dp),
                )
                Text(
                    "VINODHAM",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.sp,
                    color = VinodhamColors.Amber,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                LauncherActionPill("Settings", R.drawable.ic_nav_settings_gear, openSettings)
                Box {
                    val menuShape = RoundedCornerShape(50)
                    Surface(
                        onClick = { menuOpen = true },
                        shape = menuShape,
                        color = VinodhamColors.SurfaceElevated.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, VinodhamColors.Border),
                        modifier = Modifier.tvFocusHighlight(menuShape),
                    ) {
                        Text("⋮", color = VinodhamColors.TextPrimary, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 15.dp, vertical = 7.dp))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false },
                        containerColor = VinodhamColors.SurfaceElevated) {
                        DropdownMenuItem(
                            text = { Text("Check for update", color = VinodhamColors.TextPrimary) },
                            onClick = {
                                menuOpen = false
                                scope.launch {
                                    update = runCatching { VinodhamUpdate.check(context) }.getOrNull()
                                    if (update == null) android.widget.Toast.makeText(context, "You have the latest version.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Switch PIN", color = VinodhamColors.TextPrimary) },
                            onClick = { menuOpen = false; VinodhamAccess.signOut(context) },
                        )
                    }
                }
            }

            // Headline greeting
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Browse & Stream",
                    style = if (remote) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = VinodhamColors.TextPrimary,
                )
                Text(
                    "Choose Live TV or Movies to begin.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VinodhamColors.TextMuted,
                )
            }

            if (VinodhamAccess.contentStatus.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VinodhamColors.SurfaceElevated.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, VinodhamColors.Border),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = VinodhamColors.Amber,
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

            // Responsive Cinema Hub Cards
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val wide = maxWidth >= 600.dp || remote
                if (wide) {
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        LauncherCard(
                            title = "Live TV",
                            subtitle = "News, Entertainment & Sports",
                            badge = "LIVE",
                            iconRes = R.drawable.ic_launcher_live,
                            accent = VinodhamColors.CrimsonBright,
                            gradient = listOf(Color(0xFF4B0C14), Color(0xFF200B12), Color(0xFF13131B)),
                            onClick = openLive,
                            modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(first),
                        )
                        LauncherCard(
                            title = "Movies",
                            subtitle = "Latest releases & classics",
                            badge = "HD",
                            iconRes = R.drawable.ic_launcher_movies,
                            accent = VinodhamColors.Amber,
                            gradient = listOf(Color(0xFF3A2509), Color(0xFF1C1612), Color(0xFF13131B)),
                            onClick = openMovies,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        LauncherCard(
                            title = "Live TV",
                            subtitle = "News, Entertainment & Sports",
                            badge = "LIVE",
                            iconRes = R.drawable.ic_launcher_live,
                            accent = VinodhamColors.CrimsonBright,
                            gradient = listOf(Color(0xFF4B0C14), Color(0xFF200B12), Color(0xFF13131B)),
                            onClick = openLive,
                            modifier = Modifier.fillMaxWidth().weight(1f).focusRequester(first),
                        )
                        LauncherCard(
                            title = "Movies",
                            subtitle = "Latest releases & classics",
                            badge = "HD",
                            iconRes = R.drawable.ic_launcher_movies,
                            accent = VinodhamColors.Amber,
                            gradient = listOf(Color(0xFF3A2509), Color(0xFF1C1612), Color(0xFF13131B)),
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
private fun LauncherActionPill(label: String, iconRes: Int?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Surface(
        onClick = onClick,
        shape = shape,
        color = VinodhamColors.SurfaceElevated.copy(alpha = 0.85f),
        contentColor = VinodhamColors.TextPrimary,
        border = BorderStroke(1.dp, VinodhamColors.Border),
        modifier = Modifier.tvFocusHighlight(shape),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (iconRes != null) {
                Icon(painterResource(iconRes), null, Modifier.size(16.dp), tint = VinodhamColors.AmberSoft)
            }
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun LauncherCard(
    title: String,
    subtitle: String,
    badge: String,
    iconRes: Int,
    accent: Color,
    gradient: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val remote = usesTelevisionLayout()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (remote && focused) 1.035f else 1f,
        animationSpec = tween(160),
        label = "launcherScale",
    )
    val shape = RoundedCornerShape(24.dp)
    val border = if (remote && focused) {
        BorderStroke(2.5.dp, VinodhamColors.AmberSoft)
    } else {
        BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    }

    Surface(
        onClick = onClick,
        shape = shape,
        color = Color.Transparent,
        border = border,
        shadowElevation = if (focused) 18.dp else 8.dp,
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(gradient))
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = if (focused) 0.24f else 0.14f),
                            accent.copy(alpha = if (focused) 0.08f else 0.03f),
                            Color.Transparent,
                        ),
                        center = androidx.compose.ui.geometry.Offset(x = 900f, y = 0f),
                        radius = if (remote) 900f else 680f,
                    ),
                )
                .padding(if (remote) 28.dp else 20.dp),
        ) {

            // Top row: icon container + badge pill
            Row(
                Modifier.fillMaxWidth().align(Alignment.TopStart),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(if (remote) 58.dp else 46.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(accent.copy(alpha = 0.18f))
                        .border(1.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(iconRes),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(if (remote) 30.dp else 24.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = accent.copy(alpha = 0.20f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (badge == "LIVE") {
                            Box(Modifier.size(6.dp).background(VinodhamColors.CrimsonBright, CircleShape))
                        }
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            color = Color.White,
                        )
                    }
                }
            }

            // Bottom row: title, subtitle, and subtle arrow CTA
            Row(
                Modifier.fillMaxWidth().align(Alignment.BottomStart),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        title,
                        style = if (remote) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = VinodhamColors.TextPrimary,
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = VinodhamColors.TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .size(if (remote) 40.dp else 34.dp)
                        .clip(CircleShape)
                        .background(if (focused) accent else Color.White.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_action_next),
                        contentDescription = null,
                        tint = if (focused) Color.Black else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
