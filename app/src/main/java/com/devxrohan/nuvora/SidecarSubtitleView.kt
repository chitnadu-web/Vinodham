package com.devxrohan.nuvora

import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SidecarSubtitleView(
    timeline: SubtitleTimeline,
    player: AdaptivePlaybackEngine,
    generation: Int,
    seekRevision: Long,
    settings: SettingsState,
    controlInset: Dp,
    modifier: Modifier = Modifier,
) {
    val cues by produceState<List<SubtitleCue>>(emptyList(), timeline, player, generation, seekRevision) {
        val clock = SubtitlePlaybackClock()
        player.state.collectLatest { snapshot ->
            if (snapshot.pictureHeld || snapshot.state !in setOf("playing", "paused", "buffering")) {
                value = emptyList()
                clock.report(snapshot.position, SystemClock.elapsedRealtime(), 0.0, reset = true)
                return@collectLatest
            }
            val rate = if (snapshot.state == "playing") snapshot.playbackSpeed.toDouble() else 0.0
            clock.report(snapshot.position, SystemClock.elapsedRealtime(), rate)
            val delayMs = snapshot.subtitleDelay / 1000
            while (true) {
                val now = SystemClock.elapsedRealtime()
                val position = clock.read(now) - delayMs
                val visible = timeline.at(position)
                value = visible
                val next = timeline.nextChange(position, visible) ?: break
                val wait = clock.timeUntil(next + delayMs, now) ?: break
                delay(wait + 1)
            }
        }
    }
    if (cues.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics { }) {
        val frame = minOf(maxWidth.value, maxHeight.value)
        val fontSize = frame / subtitleRelativeScale(settings.subtitleSize)
        val margin = (frame * 0.06).dp
        val bottom by animateDpAsState(maxOf(margin, controlInset + margin / 2) + (frame * settings.subtitleRaise).dp, label = "Caption position")
        val groups = remember(cues) { cues.groupBy(SubtitleCue::placement) }
        val side = maxWidth * 0.05f
        groups.forEach { (place, lines) ->
            val align = when (place) {
                SubtitlePlacement.Bottom -> Alignment.BottomCenter
                SubtitlePlacement.Middle -> Alignment.Center
                SubtitlePlacement.Top -> Alignment.TopCenter
            }
            val inset = when (place) {
                SubtitlePlacement.Bottom -> Modifier.padding(bottom = bottom)
                SubtitlePlacement.Middle -> Modifier
                SubtitlePlacement.Top -> Modifier.padding(top = margin)
            }
            Column(Modifier.align(align).padding(horizontal = side).then(inset), horizontalAlignment = Alignment.CenterHorizontally) {
                val ordered = if (place == SubtitlePlacement.Bottom) lines.asReversed() else lines
                ordered.forEach { SidecarCaption(it, settings, fontSize) }
            }
        }
    }
}

@Composable
private fun SidecarCaption(cue: SubtitleCue, settings: SettingsState, fontSize: Double) {
    val outline = when (settings.subtitleOutline) {
        0 -> 0.dp
        4 -> 3.5.dp
        6 -> 5.dp
        else -> 2.dp
    }
    val stroke = with(LocalDensity.current) { outline.toPx() }
    val caption = remember(cue, settings.subtitleBold) {
        buildAnnotatedString {
            cue.spans.forEach { span ->
                withStyle(SpanStyle(
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    fontWeight = if (span.bold) {
                        if (settings.subtitleBold) FontWeight.Black else FontWeight.ExtraBold
                    } else null,
                )) { append(span.text) }
            }
        }
    }
    val style = MaterialTheme.typography.bodyMedium.copy(
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.2).sp,
        textAlign = TextAlign.Center,
        textDirection = TextDirection.Content,
        fontFamily = when (settings.subtitleFont) {
            SubtitleFont.Standard -> FontFamily.Default
            SubtitleFont.Serif -> FontFamily.Serif
            SubtitleFont.Monospace -> FontFamily.Monospace
        },
        fontWeight = if (settings.subtitleBold) FontWeight.ExtraBold else FontWeight.SemiBold,
    )
    Box(Modifier.padding(top = (fontSize * 0.15).dp)
        .padding(horizontal = 6.dp, vertical = 2.dp)) {
        if (stroke > 0) Text(
            caption, color = Color.Black.copy(alpha = settings.subtitleTextOpacity),
            style = style.copy(drawStyle = Stroke(width = stroke)),
        )
        Text(caption, color = Color(settings.subtitleColor).copy(alpha = settings.subtitleTextOpacity), style = style)
    }
}
