package com.devxrohan.nuvora


import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val LocalDetailSettings = staticCompositionLocalOf<SettingsRepository?> { null }

@Composable
internal fun DetailHeadingActions(heading: @Composable () -> Unit) {
    if (usesTelevisionLayout()) {
        heading()
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 420.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { heading() }
                DetailPlaybackChoices()
            }
        } else {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth()) { heading() }
                DetailPlaybackChoices()
            }
        }
    }
}

@Composable
internal fun DetailPlaybackChoices() {
    val repository = LocalDetailSettings.current ?: return
    val settings by repository.settings.collectAsState()
    val audioOptions = remember { listOf("" to "Auto") + playerLanguages }
    val quality = if (settings.wifiQuality == settings.mobileQuality) settings.wifiQuality else null
    var choice by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val audio = audioOptions.firstOrNull { it.first == settings.audioLanguage }?.second ?: "Auto"
        val qualityLabel = quality?.label?.substringBefore(" (") ?: "Per network"
        if (usesTelevisionLayout()) {
            DetailChoiceButton(R.drawable.ic_video_quality, "Quality", qualityLabel) { choice = "Quality" }
            DetailChoiceButton(R.drawable.ic_player_audio, "Audio", audio) { choice = "Audio" }
        } else {
            DetailChoiceButton(R.drawable.ic_player_audio, "Audio", audio) { choice = "Audio" }
            DetailChoiceButton(R.drawable.ic_video_quality, "Quality", qualityLabel) { choice = "Quality" }
        }
    }
    when (choice) {
        "Audio" -> ChoiceDialog(appStringResource(R.string.ui_nuvora_preferred_audio), audioOptions, settings.audioLanguage, { choice = null }) {
            repository.setAudioLanguage(it)
        }
        "Quality" -> ChoiceDialog(appStringResource(R.string.app_text_preferred_quality), QualityPreference.entries.map { it.name to it.label },
            quality?.name.orEmpty(), { choice = null }) { repository.setPlaybackQuality(QualityPreference.valueOf(it)) }
    }
}

@Composable
private fun DetailChoiceButton(icon: Int, title: String?, label: String, selected: Boolean = false, open: () -> Unit) {
    CatalogChoiceButton(open, Modifier.widthIn(max = 142.dp), selected = selected) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), title, Modifier.size(16.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TelevisionDetailActions(
    saved: Boolean, toggleSaved: () -> Unit, play: (() -> Unit)? = null, resume: HistoryItem? = null,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        if (play != null) {
            val focus = remember { FocusRequester() }
            val navigation = LocalTelevisionDetailFocus.current
            DisposableEffect(navigation, focus) {
                navigation?.play = focus
                onDispose {
                    navigation?.let {
                        if (it.play === focus) {
                            it.play = null
                            it.playFocused = false
                        }
                    }
                }
            }
            LaunchedEffect(focus) {
                if (navigation?.restoreEpisode != null) return@LaunchedEffect
                withFrameNanos { }
                focus.requestFocus()
            }
            DetailPlayButton(resume, Modifier.focusRequester(focus)
                .focusProperties { navigation?.let { up = it.back } }
                .onFocusChanged { navigation?.playFocused = it.isFocused }, play)
        }
        DetailPlaybackChoices()
        DetailChoiceButton(if (saved) R.drawable.ic_action_check else R.drawable.ic_action_watchlist,
            null, appStringResource(R.string.nuvora_watchlist), selected = saved, open = toggleSaved)
    }
}
