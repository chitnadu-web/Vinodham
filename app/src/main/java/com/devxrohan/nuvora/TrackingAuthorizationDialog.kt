package com.devxrohan.nuvora

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal fun authorizationSecondsRemaining(expiresAt: Long, now: Long): Long {
    if (expiresAt <= now) return 0L
    val remainingMs = expiresAt - now
    return remainingMs / 1000 + if (remainingMs % 1000 == 0L) 0 else 1
}

@Composable
internal fun TrackingAuthorizationDialog(service: Tracker, code: DeviceCode, cancel: () -> Unit) {
    val context = LocalContext.current
    var browserUnavailable by remember(code) { mutableStateOf(false) }
    var copied by remember(code) { mutableStateOf(false) }
    val seconds by produceState(authorizationSecondsRemaining(code.expiresAtElapsed, SystemClock.elapsedRealtime()), code) {
        do {
            value = authorizationSecondsRemaining(code.expiresAtElapsed, SystemClock.elapsedRealtime())
            if (value == 0L) break
            delay(1000)
        } while (true)
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("Authorize ${service.label}") },
        text = {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(appStringResource(R.string.app_text_open_the_verification_address_on_this_device_or_another_one_th))
                SelectionContainer { Text(code.verificationUrl) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SelectionContainer { Text(code.userCode, style = MaterialTheme.typography.headlineSmall) }
                    DialogActionButton(onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Verification code", code.userCode))
                        copied = clipboard != null
                    }) { Text(if (copied) "Copied" else "Copy code") }
                }
                if (seconds > 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (seconds > 0) "Waiting for authorization · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                    else "This code expired", style = MaterialTheme.typography.bodySmall)
                if (browserUnavailable) Text(appStringResource(R.string.app_text_open_the_verification_address_on_another_device),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            DialogActionButton(enabled = seconds > 0 && !browserUnavailable, onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    browserUnavailable = true
                }
            }) { Text(appStringResource(R.string.app_text_open_browser)) }
        },
        dismissButton = { DialogActionButton(onClick = cancel) { Text(appStringResource(R.string.nuvora_cancel)) } },
    )
}
