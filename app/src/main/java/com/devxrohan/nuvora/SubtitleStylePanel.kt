package com.devxrohan.nuvora


import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

private val defaultSubtitleSettings = SettingsState()

@Composable
internal fun SubtitleStylePanel(
    settings: SettingsState,
    repository: SettingsRepository,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
    delayControl: (@Composable () -> Unit)? = null,
) {
    val defaults = defaultSubtitleSettings
    val positions = listOf(0f, 0.05f, 0.10f, 0.15f, 0.20f)
    val lift = positions.minBy { abs(it - settings.subtitleRaise) }
    val textOpacities = listOf(0.25f, 0.5f, 0.75f, 1f)
    val textOpacity = textOpacities.minBy { abs(it - settings.subtitleTextOpacity) }

    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (preview) item("preview") {
            SubtitlePreview(settings)
        }
        item("size") {
            val size = settings.subtitleSize
            PlayerStepperRow("Text size", size.toString(),
                decrease = if (size > 10) ({ repository.setSubtitleSize(size - 1) }) else null,
                increase = if (size < 80) ({ repository.setSubtitleSize(size + 1) }) else null,
                reset = if (size != defaults.subtitleSize) ({ repository.setSubtitleSize(defaults.subtitleSize) }) else null,
                decreaseCoarse = if (size > 10) ({ repository.setSubtitleSize(size - 4) }) else null,
                increaseCoarse = if (size < 80) ({ repository.setSubtitleSize(size + 4) }) else null,
            )
        }
        item("text-color") {
            SubtitleChoice("Text color", subtitleTextColors.keys.toList(), settings.subtitleColor,
                label = { subtitleTextColors[it] ?: colorLabel(it) }, choose = repository::setSubtitleColor, wraps = true,
                reset = { repository.setSubtitleColor(defaults.subtitleColor) })
        }
        item("outline") {
            SubtitleChoice("Outline", subtitleOutlines.keys.toList(), settings.subtitleOutline,
                label = { subtitleOutlines.getValue(it) }, choose = repository::setSubtitleOutline,
                reset = { repository.setSubtitleOutline(defaults.subtitleOutline) })
        }
        item("position") {
            SubtitleChoice("Position", positions, lift,
                label = { if (it == 0f) "Bottom" else "Raised ${(it * 100).roundToInt()}%" },
                choose = repository::setSubtitleRaise, reset = { repository.setSubtitleRaise(defaults.subtitleRaise) })
        }
        if (delayControl != null) item("delay") { delayControl() }
        item("next-title") {
            Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
                Text(appStringResource(R.string.app_text_next_playback), style = MaterialTheme.typography.titleSmall)
                Text(appStringResource(R.string.app_text_these_settings_apply_when_the_built_in_player_next_opens), style = MaterialTheme.typography.bodySmall)
            }
        }
        item("bold") {
            SubtitleChoice("Bold", listOf(false, true), settings.subtitleBold, label = { if (it) "On" else "Off" },
                choose = repository::setSubtitleBold, wraps = true, reset = { repository.setSubtitleBold(defaults.subtitleBold) })
        }
        item("font") {
            SubtitleChoice("Font", SubtitleFont.entries, settings.subtitleFont, label = { it.label },
                choose = repository::setSubtitleFont, wraps = true, reset = { repository.setSubtitleFont(defaults.subtitleFont) })
        }
        item("text-opacity") {
            SubtitleChoice("Text opacity", textOpacities, textOpacity, label = { "${(it * 100).roundToInt()}%" },
                choose = repository::setSubtitleTextOpacity, reset = { repository.setSubtitleTextOpacity(defaults.subtitleTextOpacity) })
        }
        item("encoding") {
            SubtitleChoice("Encoding", subtitleEncodings.keys.toList(), settings.subtitleEncoding,
                label = { subtitleEncodings.getValue(it) }, choose = repository::setSubtitleEncoding, wraps = true,
                reset = { repository.setSubtitleEncoding(defaults.subtitleEncoding) })
        }
        item("reset") {
            TextButton(onClick = repository::resetSubtitleAppearance) { Text(appStringResource(R.string.app_text_reset_subtitle_style)) }
        }
    }
}

@Composable
private fun SubtitlePreview(settings: SettingsState) {
    val configuration = LocalConfiguration.current
    val frameHeight = minOf(configuration.screenWidthDp, configuration.screenHeightDp)
    val fontSize = frameHeight / subtitleRelativeScale(settings.subtitleSize)
    val height = (fontSize * 1.9 + 24).coerceIn(72.0, 160.0).toFloat()
    val outline = when (settings.subtitleOutline) {
        0 -> 0.dp
        4 -> 3.5.dp
        6 -> 5.dp
        else -> 2.dp
    }
    val outlineWidth = with(LocalDensity.current) { outline.toPx() }
    val style = MaterialTheme.typography.bodyMedium.copy(
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.2).sp,
        fontFamily = when (settings.subtitleFont) {
            SubtitleFont.Standard -> FontFamily.Default
            SubtitleFont.Serif -> FontFamily.Serif
            SubtitleFont.Monospace -> FontFamily.Monospace
        },
        fontWeight = if (settings.subtitleBold) FontWeight.Bold else FontWeight.SemiBold,
    )
    Box(
        Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF37474F), Color(0xFF11171A))))
            .padding(start = 8.dp, end = 8.dp, bottom = (8 + height * settings.subtitleRaise).dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            if (outlineWidth > 0) Text(
                appStringResource(R.string.app_text_subtitle_preview), maxLines = 1, color = Color.Black.copy(alpha = settings.subtitleTextOpacity),
                style = style.copy(drawStyle = Stroke(width = outlineWidth)),
            )
            Text(
                appStringResource(R.string.app_text_subtitle_preview), maxLines = 1, style = style,
                color = Color(settings.subtitleColor).copy(alpha = settings.subtitleTextOpacity),
            )
        }
    }
}

private fun colorLabel(argb: Int): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()

@Composable
private fun <T> SubtitleChoice(
    title: String,
    entries: List<T>,
    current: T,
    label: (T) -> String,
    choose: (T) -> Unit,
    reset: () -> Unit,
    wraps: Boolean = false,
) {
    val index = entries.indexOf(current)
    fun step(direction: Int): (() -> Unit)? {
        val next = when {
            index < 0 -> if (direction > 0) 0 else entries.lastIndex
            wraps -> (index + direction + entries.size) % entries.size
            else -> index + direction
        }
        return if (next in entries.indices) ({ choose(entries[next]) }) else null
    }
    PlayerStepperRow(title, label(current), step(-1), step(1), reset)
}

