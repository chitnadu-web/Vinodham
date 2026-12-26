package com.devxrohan.nuvora

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun FirstRunSetup(
    settings: SettingsState,
    repository: SettingsRepository,
    requestUpdatePermission: () -> Unit,
) {
    val nextFocus = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    LaunchedEffect(remote) {
        if (remote) {
            withFrameNanos { }
            nextFocus.requestFocus()
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().fillMaxSize().padding(horizontal = if (remote) 34.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().weight(1f)
                .padding(top = 22.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NuvoraWordmark(18.dp)
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(appStringResource(R.string.setup_layout), style = MaterialTheme.typography.headlineMedium)
                    Text(appStringResource(R.string.setup_layout_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BrowseLayout.entries.forEach { layout ->
                        SetupChoice(appStringResource(layout.labelResource), settings.browseLayout == layout) { repository.setBrowseLayout(layout) }
                    }
                }
            }
            Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = repository::completeSetup, modifier = Modifier.focusRequester(nextFocus).tvFocusHighlight()) {
                    Text(appStringResource(R.string.setup_done))
                }
            }
        }
    }
}

@Composable
private fun SetupChoice(label: String, selected: Boolean, multiple: Boolean = false, click: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).tvFocusHighlight(shape)
            .selectable(selected, role = if (multiple) Role.Checkbox else Role.RadioButton, onClick = click)
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (multiple) Checkbox(selected, onCheckedChange = null) else RadioButton(selected, onClick = null)
            Text(label)
        }
    }
}

private val setupProviderLanguages = listOf("en", "hi", "ta", "te", "ml", "kn", "ja", "ko", "es", "fr", "ar")
