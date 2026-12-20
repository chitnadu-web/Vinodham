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

private enum class SetupStep(@StringRes val heading: Int, @StringRes val description: Int) {
    Welcome(R.string.setup_welcome_to_nuvora, 0),
    Language(R.string.setup_app_language, 0),
    ProviderLanguages(R.string.setup_provider_languages, R.string.setup_provider_languages_hint),
    Media(R.string.setup_media, R.string.setup_media_hint),
    Layout(R.string.setup_layout, R.string.setup_layout_hint),
}

@Composable
internal fun FirstRunSetup(
    settings: SettingsState,
    repository: SettingsRepository,
    requestUpdatePermission: () -> Unit,
) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    val step = SetupStep.entries[index.coerceIn(SetupStep.entries.indices)]
    val nextFocus = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    val languageOptions = remember { appLanguageOptions().sortedBy { it.first != "en" } }
    val appLanguageChoices = listOf("" to appStringResource(R.string.setup_system_default)) + languageOptions
    LaunchedEffect(step, remote) {
        if (remote) {
            withFrameNanos { }
            nextFocus.requestFocus()
        }
    }
    BackHandler(index > 0) { index-- }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.safeDrawingPadding().fillMaxSize().padding(horizontal = if (remote) 34.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().weight(1f)
                .padding(top = 22.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step != SetupStep.Welcome) NuvoraWordmark(18.dp)
                LinearProgressIndicator(
                    progress = { (index + 1f) / SetupStep.entries.size },
                    modifier = Modifier.fillMaxWidth(),
                )
                AnimatedContent(step, modifier = Modifier.fillMaxWidth().weight(1f),
                    transitionSpec = { fadeIn(tween(140, delayMillis = 40)) togetherWith fadeOut(tween(80)) },
                    label = "Setup step") { shownStep ->
                    val scrollState = rememberScrollState()
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val height = maxHeight
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(scrollState).heightIn(min = height),
                            verticalArrangement = Arrangement.spacedBy(12.dp,
                                if (shownStep == SetupStep.Welcome) Alignment.CenterVertically else Alignment.Top),
                        ) {
                            if (shownStep != SetupStep.Welcome) Text(appStringResource(shownStep.heading),
                                style = MaterialTheme.typography.headlineMedium)
                            if (shownStep.description != 0) Text(appStringResource(shownStep.description),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            when (shownStep) {
                                SetupStep.Welcome -> SetupWelcome(requestUpdatePermission)
                                SetupStep.Language -> appLanguageChoices.chunked(if (remote) 2 else 1).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        row.forEach { (code, label) ->
                                            Box(Modifier.weight(1f)) {
                                                SetupChoice(label, code == settings.language.orEmpty()) {
                                                    repository.setLanguage(code.ifBlank { null })
                                                }
                                            }
                                        }
                                        if (remote && row.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                                SetupStep.ProviderLanguages -> {
                                    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                                    setupProviderLanguages.forEach { code ->
                                        val label = java.util.Locale.forLanguageTag(code).getDisplayLanguage(locale)
                                        val selected = code in settings.providerLanguages
                                        SetupChoice(label, selected, multiple = true) {
                                            repository.setProviderLanguages(if (selected) settings.providerLanguages - code else settings.providerLanguages + code)
                                        }
                                    }
                                }
                                SetupStep.Media -> {
                                    val selected = settings.setupMediaFilters
                                    SetupChoice(appStringResource(R.string.setup_all), selected.isEmpty(), multiple = true) {
                                        repository.setSetupMediaFilters(emptySet())
                                    }
                                    CatalogSearchFilter.entries.filterNot { it == CatalogSearchFilter.All }.forEach { filter ->
                                        SetupChoice(filter.displayLabel(), filter in selected, multiple = true) {
                                            repository.setSetupMediaFilters(if (filter in selected) selected - filter else selected + filter)
                                        }
                                    }
                                }
                                SetupStep.Layout -> BrowseLayout.entries.forEach { layout ->
                                    SetupChoice(appStringResource(layout.labelResource), settings.browseLayout == layout) { repository.setBrowseLayout(layout) }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (index > 0) TextButton(onClick = { index-- }, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.setup_previous)) }
                Spacer(Modifier.weight(1f))
                if (step != SetupStep.Layout) {
                    TextButton(onClick = repository::completeSetup, modifier = Modifier.tvFocusHighlight()) { Text(appStringResource(R.string.setup_skip)) }
                }
                Button(onClick = { if (step == SetupStep.Layout) repository.completeSetup() else index++ },
                    modifier = Modifier.focusRequester(nextFocus).tvFocusHighlight()) {
                    Text(appStringResource(if (step == SetupStep.Layout) R.string.setup_done else R.string.setup_next))
                }
            }
        }
    }
}

@Composable
private fun SetupWelcome(requestNotifications: () -> Unit) {
    val context = LocalContext.current
    val icon = remember(context) {
        context.packageManager.getApplicationIcon(context.packageName).toBitmap(width = 192, height = 192).asImageBitmap()
    }
    val displayBrowserError = appStringResource(R.string.setup_could_not_open_link)
    fun open(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(context, displayBrowserError, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(icon, contentDescription = null, modifier = Modifier.size(80.dp).clip(shape))
        Text(appStringResource(R.string.setup_welcome_to_nuvora), style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center)
        SetupWelcomeAction(R.string.setup_star_github, star = true) {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/chitnadu-web/Vinodham")))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            SetupWelcomeAction(R.string.setup_allow_notifications, onClick = requestNotifications)
        }
        if (Build.VERSION.SDK_INT >= 26 && BuildConfig.UPDATE_INSTALL_ENABLED && AppUpdates.repository != null) {
            OutlinedButton(onClick = { open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)) },
                modifier = Modifier.fillMaxWidth().tvFocusHighlight()) {
                Text(appStringResource(R.string.setup_allow_app_updates))
            }
        }
    }
}

@Composable
private fun SetupWelcomeAction(@StringRes label: Int, star: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = shape, color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 52.dp).tvFocusHighlight(shape)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            if (star) {
                Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_setup_star), contentDescription = null,
                            modifier = Modifier.size(20.dp), tint = colors.onPrimaryContainer)
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            Text(appStringResource(label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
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
