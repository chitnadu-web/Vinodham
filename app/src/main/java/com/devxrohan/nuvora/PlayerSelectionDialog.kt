package com.devxrohan.nuvora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lingjhf.vlc_player.NativePlaybackState

@Composable
internal fun PlayerSelectionDialog(
    sourcesMode: Boolean, data: PlayerPanelData, playbackState: NativePlaybackState, artwork: TmdbService,
    audioTracks: List<Pair<Int, String>>, subtitleTracks: List<Pair<Int, String>>,
    sidecarTracks: List<SidecarTrack>, selectedSidecar: SidecarTrack?,
    onFindMoreSources: (() -> Unit)?, loadingAdditionalSources: Boolean = false, onPickSource: (Int) -> Unit, onPickQuality: (Int?) -> Unit,
    onPickAudio: (Int) -> Unit, onPickSubtitle: (Int) -> Unit, onPickSidecar: (SidecarTrack) -> Unit,
    onOpenLocalSubtitle: () -> Unit, onSearchSubtitles: () -> Unit, onClose: () -> Unit,
    subtitleSettings: @Composable (Modifier) -> Unit,
) {
    val remote = usesTelevisionLayout()
    var source by remember { mutableIntStateOf(data.activeSource) }
    var audio by remember { mutableIntStateOf(playbackState.audioTrack) }
    var subtitle by remember { mutableIntStateOf(playbackState.subtitleTrack) }
    var subtitleChanged by remember { mutableStateOf(false) }
    var sidecar by remember { mutableStateOf(selectedSidecar) }
    var quality by remember { mutableStateOf(data.qualityPick) }
    var providerFilter by remember { mutableStateOf<String?>(null) }
    val sourceGroups = remember(data.sources) {
        data.sources.groupBy { it.addonOrigin ?: it.providerName }
    }
    val visibleSources = remember(data.sources, providerFilter) {
        data.sources.withIndex().filter { (_, stream) ->
            providerFilter == null || (stream.addonOrigin ?: stream.providerName) == providerFilter
        }
    }
    val subtitleList = remember(source, data.activeSource, data.sources, sidecarTracks) {
        if (source == data.activeSource) sidecarTracks
        else (data.sources.getOrNull(source)?.playerSidecars().orEmpty() + sidecarTracks.filterNot { it.fromSource })
            .distinctBy(SidecarTrack::url)
    }
    val initialFocus = remember { FocusRequester() }
    val settingsBackFocus = remember { FocusRequester() }
    val settingsButtonFocus = remember { FocusRequester() }
    val subtitleScroll = rememberLazyListState()
    var showSubtitleSettings by remember { mutableStateOf(false) }
    var restoreSettingsButton by remember { mutableStateOf(false) }
    fun closeSettings() { showSubtitleSettings = false; restoreSettingsButton = true }

    Dialog(onDismissRequest = { if (showSubtitleSettings) closeSettings() else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        if (showSubtitleSettings) {
            Surface(
                Modifier.fillMaxWidth(.90f).widthIn(max = 620.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = VinodhamColors.SurfaceCard,
                border = androidx.compose.foundation.BorderStroke(1.dp, VinodhamColors.Border),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        PlayerIcon(R.drawable.ic_player_back, appStringResource(R.string.setup_previous),
                            modifier = Modifier.focusRequester(settingsBackFocus), onClick = ::closeSettings)
                        Text(appStringResource(R.string.app_text_subtitle_settings), style = MaterialTheme.typography.titleLarge, color = VinodhamColors.TextPrimary)
                    }
                    HorizontalDivider(color = VinodhamColors.Divider)
                    subtitleSettings(Modifier.fillMaxWidth().heightIn(max = if (remote) 340.dp else 220.dp))
                }
            }
            LaunchedEffect(remote) {
                if (remote) {
                    withFrameNanos { }
                    settingsBackFocus.requestFocus()
                }
            }
            return@Dialog
        }
        Surface(
            Modifier.fillMaxWidth(.90f).widthIn(max = 960.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = VinodhamColors.SurfaceCard,
            border = androidx.compose.foundation.BorderStroke(1.dp, VinodhamColors.Border),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appStringResource(if (sourcesMode) R.string.ui_player_source_title else R.string.ui_player_tracks_title), style = MaterialTheme.typography.titleLarge, color = VinodhamColors.TextPrimary)
                Row(Modifier.fillMaxWidth().heightIn(min = 104.dp, max = if (remote) 290.dp else 210.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        if (!sourcesMode) Text(appStringResource(R.string.ui_player_video_title), style = MaterialTheme.typography.titleMedium)
                        if (sourcesMode && sourceGroups.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item {
                                    FilterChip(providerFilter == null, onClick = { providerFilter = null },
                                        label = { Text("All providers") }, modifier = Modifier.tvFocusHighlight())
                                }
                                items(sourceGroups.keys.toList(), key = { it }) { provider ->
                                    FilterChip(providerFilter == provider, onClick = { providerFilter = provider },
                                        label = { Text(sourceGroups.getValue(provider).first().providerName) },
                                        modifier = Modifier.tvFocusHighlight())
                                }
                            }
                        }
                        LazyColumn {
                            if (sourcesMode) {
                                if (data.sources.isEmpty()) item { Text(appStringResource(R.string.app_text_looking_for_sources)) }
                                items(visibleSources, key = { entry -> "${entry.index}:${entry.value.url}" }) { (index, stream) ->
                                    val label = playerSourceLabel(stream)
                                    PlayerRadioRow(label.title, source == index,
                                        badges = { StreamFormatBadges(stream, artwork, size = label.size) }) {
                                        if (source != index) {
                                            source = index
                                            subtitleChanged = false
                                            subtitle = if (index == data.activeSource) playbackState.subtitleTrack else -1
                                            sidecar = selectedSidecar?.takeIf { !it.fromSource || index == data.activeSource }
                                        }
                                    }
                                }
                                if (loadingAdditionalSources) item {
                                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
                                }
                                if (onFindMoreSources != null) item {
                                    DialogActionButton(onClick = onFindMoreSources) { Text(appStringResource(R.string.ui_nuvora_find_more_sources)) }
                                }
                            } else {
                                item {
                                    val height = playbackState.videoHeight
                                    PlayerRadioRow(if (height > 0) "Auto · ${hlsQualityLabel(height)}" else "Auto", quality == null) { quality = null }
                                }
                                items(data.qualityLadder, key = { it }) { height ->
                                    PlayerRadioRow(hlsQualityLabel(height), quality == height) { quality = height }
                                }
                            }
                        }
                    }
                    VerticalDivider()
                    Column(Modifier.weight(1f)) {
                        Text(appStringResource(if (sourcesMode) R.string.ui_player_subtitles_title else R.string.ui_player_audio_title), style = MaterialTheme.typography.titleMedium)
                        LazyColumn(state = subtitleScroll) {
                            if (sourcesMode) {
                                item {
                                    PlayerRadioRow("Off", sidecar == null && subtitle < 0) {
                                        subtitleChanged = true
                                        sidecar = null
                                        subtitle = -1
                                    }
                                }
                                items(subtitleTracks.takeIf { source == data.activeSource }.orEmpty(), key = { it.first }) { (id, label) ->
                                    PlayerRadioRow(label, sidecar == null && subtitle == id) {
                                        subtitleChanged = true
                                        sidecar = null
                                        subtitle = id
                                    }
                                }
                                items(subtitleList, key = SidecarTrack::url) { track ->
                                    PlayerRadioRow(track.label.ifBlank { "Subtitle file" }, sidecar == track) {
                                        subtitleChanged = true
                                        sidecar = track
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        DialogActionButton(onClick = onOpenLocalSubtitle, modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                            Text(appStringResource(R.string.app_text_load_subtitle_file),
                                                style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                        DialogActionButton(onClick = { showSubtitleSettings = true },
                                            modifier = Modifier.weight(1f).focusRequester(settingsButtonFocus),
                                            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                            Text(appStringResource(R.string.app_text_subtitle_settings),
                                                style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                    }
                                }
                                item {
                                    DialogActionButton(onClick = onSearchSubtitles, modifier = Modifier.fillMaxWidth(),
                                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                        Text(appStringResource(R.string.app_text_search_subtitles_online),
                                            style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                    }
                                }
                            } else {
                                if (audioTracks.none { it.first >= 0 }) item { Text(appStringResource(R.string.app_text_no_audio_tracks_reported)) }
                                items(audioTracks.filter { it.first >= 0 }, key = { it.first }) { (id, label) ->
                                    PlayerRadioRow(label, audio == id) { audio = id }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DialogActionButton(onClick = onClose) { Text(appStringResource(R.string.nuvora_cancel)) }
                    DialogActionButton(onClick = {
                        if (sourcesMode) {
                            val picked = sidecar
                            if (subtitleChanged) {
                                if (picked != null) onPickSidecar(picked) else onPickSubtitle(subtitle)
                            }
                            if (source >= 0 && source != data.activeSource) onPickSource(source) else onClose()
                        } else {
                            if (audio >= 0 && audio != playbackState.audioTrack) onPickAudio(audio)
                            if (quality != data.qualityPick) onPickQuality(quality) else onClose()
                        }
                    }, modifier = Modifier.focusRequester(initialFocus)) { Text(appStringResource(R.string.ui_sort_apply)) }
                }
            }
        }
        LaunchedEffect(remote, restoreSettingsButton) {
            if (remote) {
                withFrameNanos { }
                if (restoreSettingsButton) {
                    if (!runCatching { settingsButtonFocus.requestFocus() }.getOrDefault(false)) initialFocus.requestFocus()
                } else initialFocus.requestFocus()
            }
        }
    }
}

@Composable
private fun PlayerRadioRow(label: String, selected: Boolean, badges: (@Composable () -> Unit)? = null, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).tvFocusHighlight(MaterialTheme.shapes.small)
        .selectable(selected, role = Role.RadioButton, onClick = pick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 8.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            badges?.invoke()
        }
    }
}
