package com.devxrohan.nuvora

import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun AppUpdateDialog(
    repository: ReleaseRepository?,
    knownRelease: GithubRelease? = null,
    remindLater: Boolean = false,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val television = usesTelevisionLayout() || isTelevision(context)
    val scope = rememberCoroutineScope()
    val primaryFocus = remember { FocusRequester() }
    val dismissFocus = remember { FocusRequester() }
    var attempt by remember { mutableIntStateOf(0) }
    var operationError by remember { mutableStateOf<Int?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var apk by remember { mutableStateOf<File?>(null) }
    var needsPermission by remember { mutableStateOf(false) }
    var offerBrowser by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    val installed = remember(context) { AppUpdates.installedVersion(context) }
    val state by key(repository, installed, attempt, knownRelease) {
        produceState<AppUpdateState>(knownRelease?.let { AppUpdateState.Available(it) } ?: AppUpdateState.Checking) {
            value = when {
                knownRelease != null -> AppUpdateState.Available(knownRelease)
                repository == null -> AppUpdateState.NotConfigured
                else -> AppUpdates.check(repository, installed)
            }
        }
    }

    val result = state
    val release = (result as? AppUpdateState.Available)?.release
    val asset = remember(context, release) {
        release?.takeIf { BuildConfig.UPDATE_INSTALL_ENABLED }?.let { AppUpdateInstaller.asset(context, it) }
    }
    fun openBrowser() {
        val url = asset?.url ?: return
        offerBrowser = true
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()))
                .addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (failure: Exception) {
            AppLogger.warn("Couldn't open the update URL", failure)
            operationError = R.string.update_browser_unavailable
        }
    }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    fun install(file: File) {
        operationError = null
        needsPermission = false
        if (television) {
            if (installing) return
            installing = true
            scope.launch {
                try {
                    when (val status = AppUpdateInstaller.installOnTelevision(context, file, context::startActivity)) {
                        PackageInstaller.STATUS_SUCCESS -> Unit
                        PackageInstaller.STATUS_FAILURE_ABORTED -> offerBrowser = true
                        else -> {
                            AppLogger.warn("Android TV update installation failed with status $status")
                            operationError = R.string.update_installer_unavailable
                            openBrowser()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AppLogger.warn("Couldn't run the Android TV update installer", failure)
                    operationError = R.string.update_installer_unavailable
                    openBrowser()
                } finally {
                    installing = false
                }
            }
            return
        }
        try {
            installer.launch(AppUpdateInstaller.installIntent(context, file))
        } catch (failure: Exception) {
            AppLogger.warn("Couldn't open the update installer", failure)
            operationError = R.string.update_installer_unavailable
        }
    }
    fun downloadUpdate() {
        val available = release ?: return
        val file = asset ?: return
        downloading = true
        progress = 0f
        operationError = null
        scope.launch {
            try {
                val prepared = AppUpdateInstaller.prepare(context, available, file) { progress = it }
                apk = prepared
                install(prepared)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.warn("Couldn't prepare app update", failure)
                operationError = (failure as? UpdateApkException)?.messageResource ?: R.string.update_download_failed
                if (television) openBrowser()
            } finally {
                downloading = false
            }
        }
    }
    val installPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) {
            needsPermission = false
            val prepared = apk
            if (prepared != null) install(prepared) else downloadUpdate()
        } else if (television) {
            needsPermission = false
            openBrowser()
        }
    }
    fun requestInstall(file: File?) {
        if (context.packageManager.canRequestPackageInstalls()) {
            if (file != null) install(file) else downloadUpdate()
            return
        }
        needsPermission = true
        try {
            installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
        } catch (failure: Exception) {
            AppLogger.warn("Couldn't open app installation settings", failure)
            operationError = R.string.update_installer_unavailable
            if (television) openBrowser()
        }
    }
    val actionable = !downloading && !installing &&
        (asset != null || result is AppUpdateState.Failed || result == AppUpdateState.NoRelease)
    LaunchedEffect(television, actionable, apk != null, offerBrowser) {
        if (television) {
            withFrameNanos { }
            if (actionable) primaryFocus.requestFocus() else dismissFocus.requestFocus()
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (release != null) appStringResource(R.string.update_available_title, release.tag)
            else appStringResource(R.string.update_check)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (result) {
                        AppUpdateState.Checking -> {
                            AppLoadingIndicator()
                            Text(appStringResource(R.string.app_text_checking_the_release_feed))
                        }
                        AppUpdateState.Current -> Text(appStringResource(R.string.app_text_nuvora_is_up_to_date))
                        AppUpdateState.NotConfigured -> Text(appStringResource(R.string.update_feed_unconfigured))
                        AppUpdateState.NoRelease -> Text(appStringResource(R.string.app_text_no_public_release_is_available_from_the_configured_feed))
                        is AppUpdateState.Failed -> Text(result.reason, color = MaterialTheme.colorScheme.error)
                        is AppUpdateState.Available -> {
                            Text(appStringResource(R.string.update_installed_version, installed), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            asset?.let { Text(it.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            if (result.release.notes.isNotBlank()) ReleaseNotes(result.release)
                            if (asset == null) Text(
                                appStringResource(if (BuildConfig.UPDATE_INSTALL_ENABLED) R.string.update_no_compatible_apk else R.string.update_debug_preview),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (downloading) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(appStringResource(R.string.update_download_progress, (progress * 100).toInt()))
                } else if (installing) {
                    Text(appStringResource(R.string.update_install_pending))
                } else if (apk != null && !offerBrowser) Text(appStringResource(R.string.update_install_ready))
                if (needsPermission) {
                    Text(appStringResource(R.string.update_allow_install_hint))
                }
                operationError?.let { Text(appStringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                offerBrowser && asset != null -> DialogActionButton(onClick = ::openBrowser,
                    modifier = Modifier.focusRequester(primaryFocus)) {
                    Text(appStringResource(R.string.update_download_in_browser))
                }
                apk != null -> DialogActionButton(enabled = !installing, onClick = { apk?.let(::requestInstall) },
                    modifier = Modifier.focusRequester(primaryFocus)) {
                    Text(appStringResource(if (needsPermission) R.string.update_allow_install else R.string.update_install))
                }
                release != null && asset != null -> DialogActionButton(enabled = !downloading, onClick = {
                    requestInstall(null)
                }, modifier = Modifier.focusRequester(primaryFocus)) { Text(appStringResource(R.string.update_download)) }
                result is AppUpdateState.Failed || result == AppUpdateState.NoRelease ->
                    DialogActionButton(onClick = { attempt++ }, modifier = Modifier.focusRequester(primaryFocus)) { Text(appStringResource(R.string.setup_retry)) }
                else -> Unit
            }
        },
        dismissButton = {
            DialogActionButton(onClick = close, modifier = Modifier.focusRequester(dismissFocus)) {
                Text(appStringResource(if (remindLater && release != null) R.string.update_later else R.string.nuvora_close))
            }
        },
    )
}
