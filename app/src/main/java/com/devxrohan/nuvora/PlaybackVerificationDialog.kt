package com.devxrohan.nuvora

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import android.os.SystemClock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp

@Composable
internal fun PlaybackVerificationDialog(notice: VerificationNotice, close: () -> Unit, retry: () -> Unit) {
    val checking = notice.result == VerificationResult.Checking
    val canCheck by produceState(SystemClock.elapsedRealtime() >= notice.retryAfter, notice.retryAfter) {
        val remaining = (notice.retryAfter - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        value = remaining == 0L
        if (remaining > 0) {
            delay(remaining)
            value = true
        }
    }
    val focus = remember { FocusRequester() }
    val tv = usesTelevisionLayout()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appStringResource(R.string.app_text_provider_verification)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer { Text(notice.site) }
                Text(when (notice.result) {
                    VerificationResult.AwaitingUser -> "Complete verification with the provider, then check this source again."
                    VerificationResult.Checking -> "Checking the selected source…"
                    VerificationResult.StillRequired -> "The provider is still asking for verification."
                    VerificationResult.Blocked -> "The provider denied access. Choose another source."
                    VerificationResult.Unreachable -> "The source did not return playable media."
                    VerificationResult.Ready -> "The source responded. Retrying playback…"
                })
                if (checking) LinearProgressIndicator()
            }
        },
        confirmButton = {
            val enabled = canCheck && !checking && notice.result !in setOf(VerificationResult.Blocked, VerificationResult.Ready)
            DialogActionButton(onClick = retry, enabled = enabled, modifier = Modifier.focusRequester(focus)) {
                Text(appStringResource(R.string.app_text_check_source))
            }
            LaunchedEffect(tv, enabled) {
                if (tv && enabled) {
                    withFrameNanos { }
                    focus.requestFocus()
                }
            }
        },
        dismissButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_close)) } },
    )
}
