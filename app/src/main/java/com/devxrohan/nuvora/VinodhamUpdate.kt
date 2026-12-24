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

/** An update the admin published in Supabase (vin_app_version). */
internal data class VinodhamUpdateInfo(val code: Long, val name: String, val url: String, val notes: String)

internal object VinodhamUpdate {
    fun installedCode(context: Context): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    }.getOrDefault(0L)

    /** The published release when it is newer than the installed app, otherwise null. */
    suspend fun check(context: Context): VinodhamUpdateInfo? {
        val json = VinodhamAccess.latestVersion() ?: return null
        val info = VinodhamUpdateInfo(
            json.optLong("version_code"), json.optString("version_name"),
            json.optString("download_url"), json.optString("notes"),
        )
        return info.takeIf { it.url.startsWith("https://") && it.code > installedCode(context) }
    }

    suspend fun download(context: Context, info: VinodhamUpdateInfo, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "app-updates").apply { mkdirs() }
            folder.listFiles()?.forEach { it.delete() }
            val target = File(folder, "vinodham-${info.code}.apk")
            val partial = File(folder, "download.part")
            var connection = URL(info.url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.instanceFollowRedirects = true
                // GitHub release links redirect across hosts, which HttpURLConnection will not follow by itself.
                var hops = 0
                while (connection.responseCode in 301..308 && hops++ < 5) {
                    val next = connection.getHeaderField("Location") ?: break
                    connection.disconnect()
                    connection = URL(next).openConnection() as HttpURLConnection
                    connection.connectTimeout = 15000
                    connection.readTimeout = 30000
                }
                if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            written += count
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

    AlertDialog(
        onDismissRequest = { if (progress == null) onDismiss() },
        containerColor = VinodhamColors.SurfaceElevated,
        title = { Text("Update available · ${info.name}", color = VinodhamColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
            TextButton(onClick = onDismiss, enabled = progress == null) { Text("Later", color = VinodhamColors.TextMuted) }
        },
    )
}
