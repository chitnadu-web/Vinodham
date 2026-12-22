package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
internal fun VinodhamLauncher(store: ProviderRepository, openLive: () -> Unit, openMovies: () -> Unit, openSeries: () -> Unit,
    openSettings: () -> Unit) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    if (choosing) VinodhamProvidersDialog(store) { choosing = false }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // Picks up playlists and repositories the admin changed since sign-in.
    LaunchedEffect(Unit) { VinodhamAccess.refresh(context) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Vinodham", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
            TextButton({ choosing = true }, Modifier.tvFocusHighlight(RoundedCornerShape(12.dp))) { Text("Providers") }
            TextButton(openSettings, Modifier.tvFocusHighlight(RoundedCornerShape(12.dp))) { Text("Settings") }
            TextButton({ VinodhamAccess.signOut(context) }, Modifier.tvFocusHighlight(RoundedCornerShape(12.dp))) { Text("Switch PIN") }
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            LauncherCard("Live TV", openLive, Modifier.weight(1f).fillMaxHeight().focusRequester(first))
            LauncherCard("Movies", openMovies, Modifier.weight(1f).fillMaxHeight())
            LauncherCard("Series", openSeries, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun LauncherCard(title: String, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(24.dp)
    Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.tvFocusHighlight(shape)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        }
    }
}
