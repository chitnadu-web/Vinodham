package com.devxrohan.nuvora

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** An update the admin published in Supabase (vin_app_updates / vin_app_version). */
internal data class VinodhamUpdateInfo(
    val code: Long,
    val name: String,
    val url: String,
    val notes: String,
    val abi: String = "arm64-v8a",
    val minSupportedVersion: Long = 1L,
    val mandatory: Boolean = false,
    val enabled: Boolean = true,
)

internal object VinodhamUpdate {
    fun detectDeviceAbi(supported64BitAbis: Array<String> = Build.SUPPORTED_64_BIT_ABIS): String =
        if (supported64BitAbis.any { it.equals("arm64-v8a", ignoreCase = true) }) "arm64-v8a" else "armeabi-v7a"

    fun installedCode(context: Context): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    }.getOrDefault(0L)

    internal fun parseUpdateInfo(json: org.json.JSONObject, defaultAbi: String = detectDeviceAbi()): VinodhamUpdateInfo =
        VinodhamUpdateInfo(
            code = json.optLong("version_code"),
            name = json.optString("version_name"),
            url = json.optString("download_url"),
            notes = json.optString("notes"),
            abi = json.optString("abi").ifBlank { defaultAbi },
            minSupportedVersion = json.optLong("min_supported_version", 1L).coerceAtLeast(1L),
            mandatory = json.optBoolean("mandatory", false),
            enabled = json.optBoolean("enabled", true),
        )

    internal fun shouldOfferUpdate(info: VinodhamUpdateInfo, installedVersionCode: Long): Boolean =
        info.enabled && info.url.startsWith("https://") && info.code > installedVersionCode

    internal fun isMandatoryUpdate(info: VinodhamUpdateInfo, installedVersionCode: Long): Boolean =
        shouldOfferUpdate(info, installedVersionCode) &&
            (info.mandatory || installedVersionCode < info.minSupportedVersion)

    /** The published release for this device's ABI, or null when unreachable. */
    suspend fun latest(): VinodhamUpdateInfo? {
        val abi = detectDeviceAbi()
        val json = VinodhamAccess.latestVersion(abi) ?: return null
        return parseUpdateInfo(json, abi)
    }

    fun installedName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "Unknown" }

    suspend fun check(context: Context): VinodhamUpdateInfo? {
        val info = latest() ?: return null
        return info.takeIf { shouldOfferUpdate(it, installedCode(context)) }
    }

    internal fun resolveApkUrl(rawUrl: String, abi: String = detectDeviceAbi()): String {
        val is64Bit = abi.equals("arm64-v8a", ignoreCase = true)
        val targetFile = if (is64Bit) "Vinodham-64bit.apk" else "Vinodham-32bit.apk"
        val fileName = rawUrl.substringAfterLast('/')
        return if (fileName in setOf(
                "Vinodham.apk",
                "Vinodham-64bit.apk",
                "Vinodham-32bit.apk",
                "Vinodham-phone-64bit.apk",
                "Vinodham-firestick-32bit.apk",
            )
        ) {
            rawUrl.substringBeforeLast('/') + "/" + targetFile
        } else rawUrl
    }

    suspend fun download(context: Context, info: VinodhamUpdateInfo, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "app-updates").apply { mkdirs() }
            folder.listFiles()?.forEach { it.delete() }
            val target = File(folder, "vinodham-${info.code}.apk")
            val partial = File(folder, "download.part")
            val maxBytes = 256L * 1024 * 1024
            val resolvedUrl = resolveApkUrl(info.url)
            if (!resolvedUrl.startsWith("https://")) throw IOException("Insecure update URL")
            var connection = URL(resolvedUrl).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.instanceFollowRedirects = false
                // GitHub release links redirect across hosts; follow manually while requiring HTTPS on every hop.
                var hops = 0
                while (connection.responseCode in 301..308 && hops++ < 5) {
                    val next = connection.getHeaderField("Location") ?: break
                    if (!next.startsWith("https://")) throw IOException("Insecure redirect")
                    connection.disconnect()
                    connection = URL(next).openConnection() as HttpURLConnection
                    connection.connectTimeout = 15000
                    connection.readTimeout = 30000
                    connection.instanceFollowRedirects = false
                }
                if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
                val total = connection.contentLengthLong
                if (total > maxBytes) throw IOException("Update file is too large")
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            if (written > maxBytes) throw IOException("Update file is too large")
                            output.write(buffer, 0, count)
                            if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                        }
                        if (written == 0L || total > 0 && written != total) throw IOException("Incomplete download")
                    }
                }
                if (!partial.renameTo(target)) throw IOException("Could not save the update")
                target
            } finally {
                connection.disconnect()
                partial.delete()
            }
        }

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

@Composable
internal fun VinodhamUpdateDialog(info: VinodhamUpdateInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var needsPermission by remember { mutableStateOf(false) }

    fun start() {
        error = null
        needsPermission = false
        progress = 0f
        scope.launch {
            try {
                val apk = VinodhamUpdate.download(context, info) { progress = it }
                progress = null
                if (!VinodhamUpdate.canInstall(context)) {
                    needsPermission = true
                    context.startActivity(VinodhamUpdate.permissionIntent(context))
                    return@launch
                }
                context.startActivity(VinodhamUpdate.installIntent(context, apk))
            } catch (e: Exception) {
                progress = null
                error = "Download failed. Check your connection and try again."
            }
        }
    }

    val installed = remember { VinodhamUpdate.installedCode(context) }
    val mandatory = VinodhamUpdate.isMandatoryUpdate(info, installed)

    AlertDialog(
        onDismissRequest = { if (progress == null && !mandatory) onDismiss() },
        containerColor = VinodhamColors.SurfaceElevated,
        title = {
            Text(
                if (mandatory) "Required update · ${info.name}" else "Update available · ${info.name}",
                color = VinodhamColors.TextPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mandatory) {
                    Text("This update is required to continue using Vinodham.", color = VinodhamColors.AmberSoft, style = MaterialTheme.typography.bodySmall)
                }
                if (info.notes.isNotBlank()) Text(info.notes, color = VinodhamColors.TextMuted, style = MaterialTheme.typography.bodyMedium)
                progress?.let {
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth(), color = VinodhamColors.Crimson)
                    Text("Downloading… ${(it * 100).toInt()}%", color = VinodhamColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                }
                if (needsPermission) Text("Allow Vinodham to install apps, then press Update again.", color = VinodhamColors.AmberSoft, style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = VinodhamColors.CrimsonBright, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { start() }, enabled = progress == null) { Text("Update", color = VinodhamColors.Crimson) }
        },
        dismissButton = {
            if (!mandatory) {
                TextButton(onClick = onDismiss, enabled = progress == null) { Text("Later", color = VinodhamColors.TextMuted) }
            }
        },
    )
}

/** Settings → About: shows the installed and published versions and offers the update when there is one. */
@Composable
internal fun VinodhamUpdateStatusDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var latest by remember { mutableStateOf<VinodhamUpdateInfo?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val installed = remember { VinodhamUpdate.installedCode(context) }
    val installedName = remember { VinodhamUpdate.installedName(context) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        latest = runCatching { VinodhamUpdate.latest() }.getOrNull()
        loading = false
    }
    val newer = latest?.let { VinodhamUpdate.shouldOfferUpdate(it, installed) } == true

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        containerColor = VinodhamColors.SurfaceElevated,
        title = { Text("App updates", color = VinodhamColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Installed: $installedName (build $installed)", color = VinodhamColors.TextPrimary, style = MaterialTheme.typography.bodyMedium)
                when {
                    loading -> Text("Checking for updates…", color = VinodhamColors.TextMuted, style = MaterialTheme.typography.bodyMedium)
                    latest == null -> Text("Could not reach the update server. Check your connection and try again.", color = VinodhamColors.CrimsonBright, style = MaterialTheme.typography.bodyMedium)
                    else -> {
                        val info = latest!!
                        Text("Latest: ${info.name} (build ${info.code})", color = VinodhamColors.TextPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text(if (newer) "A new version is available." else "You have the latest version.",
                            color = if (newer) VinodhamColors.AmberSoft else VinodhamColors.TextMuted, style = MaterialTheme.typography.bodyMedium)
                        if (newer && info.notes.isNotBlank()) Text(info.notes, color = VinodhamColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                progress?.let {
                    LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth(), color = VinodhamColors.Crimson)
                    Text("Downloading… ${(it * 100).toInt()}%", color = VinodhamColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                }
                message?.let { Text(it, color = VinodhamColors.AmberSoft, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (newer) TextButton(enabled = progress == null, onClick = {
                val info = latest ?: return@TextButton
                message = null
                progress = 0f
                scope.launch {
                    try {
                        val apk = VinodhamUpdate.download(context, info) { progress = it }
                        progress = null
                        if (!VinodhamUpdate.canInstall(context)) {
                            message = "Allow Vinodham to install apps, then press Update again."
                            context.startActivity(VinodhamUpdate.permissionIntent(context))
                        } else context.startActivity(VinodhamUpdate.installIntent(context, apk))
                    } catch (e: Exception) {
                        progress = null
                        message = "Download failed. Try again."
                    }
                }
            }) { Text("Update", color = VinodhamColors.Crimson) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = progress == null) { Text("Close", color = VinodhamColors.TextMuted) } },
    )
}
