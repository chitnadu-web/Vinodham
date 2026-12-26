package com.devxrohan.nuvora

import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun DetailMetadataPlaceholder() {
    val phase = rememberShimmerPhase()
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        listOf(0.45f, 0.64f, 0.31f).forEach { fraction ->
            Box(Modifier.fillMaxWidth(fraction).height(12.dp).clip(RoundedCornerShape(4.dp)).shimmerPlaceholder(phase))
        }
    }
}

@Composable
internal fun RecommendedTitles(titles: List<TmdbTitle>, catalog: TmdbService, open: (TmdbTitle) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(appStringResource(R.string.ui_more_like_this_header), style = MaterialTheme.typography.titleLarge)
        val width = if (usesTelevisionLayout()) 152.dp else 138.dp
        LazyRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(titles, key = TmdbTitle::key) { title ->
                PosterCard(title, catalog, false, Modifier.width(width)) { open(title) }
            }
        }
    }
}

@Composable
internal fun DetailEpisodeCard(
    number: Int,
    title: String,
    still: String?,
    summary: String?,
    airDate: String?,
    runtime: Int?,
    artwork: TmdbService,
    play: (() -> Unit)?,
    actions: @Composable () -> Unit,
) {
    val remote = usesTelevisionLayout()
    val shape = RoundedCornerShape(14.dp)
    var focused by remember { mutableStateOf(false) }
    val borderColor = if (remote && focused) VinodhamColors.AmberSoft else VinodhamColors.Border
    val borderWidth = if (remote && focused) 2.dp else 1.dp
    Column(Modifier.width(if (remote) 260.dp else 216.dp).clip(shape)
        .border(borderWidth, borderColor, shape)
        .background(if (focused) VinodhamColors.SurfaceElevated else VinodhamColors.SurfaceCard)
        .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        val open = if (play != null) Modifier.onFocusChanged { focused = it.isFocused }.clickable(onClick = play)
            else Modifier
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(open), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            TmdbArtwork(still, true, artwork, Modifier.fillMaxWidth().aspectRatio(BackdropAspectRatio))
            Text("$number. $title",
                style = MaterialTheme.typography.titleSmall,
                color = VinodhamColors.TextPrimary)
            val info = listOfNotNull(airDate?.take(10), runtime?.let { "$it min" })
            if (info.isNotEmpty()) Text(info.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = VinodhamColors.AmberSoft)
            if (!summary.isNullOrBlank()) Text(summary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = VinodhamColors.TextMuted)
        }
        actions()
    }
}

@Composable
internal fun SeasonPicker(seasons: List<TmdbSeason>, selected: Int?, close: () -> Unit, pick: (TmdbSeason) -> Unit) {
    val unique = remember(seasons) { seasons.distinctBy(TmdbSeason::number) }
    ChoiceDialog(appStringResource(R.string.ui_season), unique.map { it.number.toString() to it.name }, selected?.toString().orEmpty(), close) { id ->
        unique.firstOrNull { it.number.toString() == id }?.let(pick)
    }
}
@Composable
internal fun DetailPlayButton(resume: HistoryItem? = null, modifier: Modifier = Modifier, play: () -> Unit) {
    val television = usesTelevisionLayout()
    val width = if (television) Modifier.widthIn(min = 150.dp, max = 320.dp) else Modifier.fillMaxWidth()
    LightPlaybackButton(
        onClick = play,
        modifier = modifier.then(width).heightIn(min = 52.dp),
    ) {
        Icon(painterResource(R.drawable.ic_action_play), null, Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(appStringResource(if (resume != null) R.string.ui_action_resume else R.string.ui_home_play))
            if (resume?.episode != null) {
                val episode = episodeDisplayTag(resume.season, resume.episode)
                Text(listOfNotNull(episode, resume.episodeTitle?.takeIf(String::isNotBlank)).joinToString(" · "),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun DetailEpisodeRow(
    title: String, still: String?, runtime: Int?, artwork: TmdbService,
    play: (() -> Unit)?, watchHistory: HistoryItem? = null, focusKey: String? = null,
    headers: Map<String, String> = emptyMap(), end: @Composable () -> Unit = {},
) {
    val remote = usesTelevisionLayout()
    val shape = RoundedCornerShape(14.dp)
    val label = appStringResource(R.string.app_text_play_episode)
    val progress = watchHistory?.progress?.toFloat()?.coerceIn(0f, 1f) ?: 0f
    val timeLeft = watchHistory?.takeIf { it.position in 1L until it.duration }?.let(::watchTimeLeftLabel)
    val navigation = LocalTelevisionDetailFocus.current
    val episodeFocus = remember { FocusRequester() }
    val restore = remote && play != null && focusKey != null && navigation?.restoreEpisode == focusKey
    LaunchedEffect(restore) {
        if (restore) {
            withFrameNanos { }
            if (episodeFocus.requestFocus()) navigation.restoreEpisode = null
        }
    }
    val card = if (remote && play != null) {
        Modifier.clip(shape).focusRequester(episodeFocus).tvFocusHighlight(shape).clickable(
            interactionSource = null, indication = null, onClickLabel = label,
            role = androidx.compose.ui.semantics.Role.Button, onClick = {
                focusKey?.let { navigation?.rememberEpisode?.invoke(it) }
                play()
            },
        )
    } else Modifier
    Surface(
        Modifier.fillMaxWidth().then(card),
        shape = shape,
        color = VinodhamColors.SurfaceCard,
        border = androidx.compose.foundation.BorderStroke(1.dp, VinodhamColors.Border),
    ) {
        val group = if (remote) Modifier else Modifier.focusGroup()
        Row(group.padding(if (remote) 12.dp else 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val body = Modifier.weight(1f).then(if (!remote && play != null)
                Modifier.clickable(onClickLabel = label, onClick = play) else Modifier)
            Row(body.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.width(if (remote) 150.dp else 88.dp).aspectRatio(BackdropAspectRatio).clip(RoundedCornerShape(10.dp)),
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    TmdbArtwork(still, true, artwork, Modifier.matchParentSize(), shimmer = true, headers = headers)
                    if (play != null) Surface(shape = androidx.compose.foundation.shape.CircleShape,
                        color = Color(0xB30B0B0F)) {
                        Icon(painterResource(R.drawable.ic_action_play), null, Modifier.padding(6.dp).size(16.dp),
                            tint = Color.White)
                    }
                    if (progress > 0f) androidx.compose.material3.LinearProgressIndicator(
                        progress = { progress },
                        color = VinodhamColors.CrimsonBright,
                        trackColor = Color(0x4DFFFFFF),
                        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                            .fillMaxWidth().height(if (remote) 4.dp else 3.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = if (remote) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                        color = VinodhamColors.TextPrimary,
                        maxLines = if (remote) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                    val durationLabel = timeLeft ?: runtime?.let { "$it min" }
                    if (durationLabel != null) Text(durationLabel, style = MaterialTheme.typography.labelSmall,
                        color = if (timeLeft != null) VinodhamColors.AmberSoft else VinodhamColors.TextMuted)
                }
            }
            if (!remote) end()
        }
    }
}

@Composable
internal fun DetailWatchProgress(entry: HistoryItem?) {
    if (entry == null || entry.position <= 0L) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(watchPositionLabel(entry), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (entry.duration > 0L) androidx.compose.material3.LinearProgressIndicator(
            progress = { entry.progress.toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(3.dp),
        )
    }
}
