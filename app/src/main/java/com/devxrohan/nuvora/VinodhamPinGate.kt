package com.devxrohan.nuvora

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val RECHECK_MS = 5L * 60 * 1000

/** Shows [content] only after a valid PIN. A saved PIN is re-verified on launch and every few minutes afterwards. */
@Composable
internal fun PinGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(VinodhamAccess.savedPin(context) != null) }
    var message by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (VinodhamAccess.savedPin(context) == null) return@LaunchedEffect
        when (val verdict = VinodhamAccess.refresh(context)) {
            VinodhamAccess.Verdict.Ok -> Unit
            is VinodhamAccess.Verdict.Rejected -> message = verdict.message
            VinodhamAccess.Verdict.Offline -> if (!VinodhamAccess.continueOffline(context)) {
                message = "Connect to the internet to verify your PIN."
            }
        }
        checking = false
    }

    // Revoking a PIN or device takes effect while the app is open, not only at the next launch.
    LaunchedEffect(VinodhamAccess.signedIn) {
        while (VinodhamAccess.signedIn) {
            delay(RECHECK_MS)
            val verdict = VinodhamAccess.refresh(context)
            if (verdict is VinodhamAccess.Verdict.Rejected) message = verdict.message
        }
    }

    if (VinodhamAccess.signedIn) {
        content()
        return
    }

    fun submit() {
        if (pin.length != 6 || checking) return
        scope.launch {
            checking = true
            message = ""
            when (val verdict = VinodhamAccess.signIn(context, pin)) {
                VinodhamAccess.Verdict.Ok -> Unit
                is VinodhamAccess.Verdict.Rejected -> { message = verdict.message; pin = "" }
                VinodhamAccess.Verdict.Offline -> message = "Could not reach the server. Check your connection."
            }
            checking = false
        }
    }

    val firstKey = remember { FocusRequester() }
    val remote = usesTelevisionLayout()
    LaunchedEffect(checking, remote) {
        if (remote && !checking) {
            withFrameNanos { }
            runCatching { firstKey.requestFocus() }
        }
    }

    Surface(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        val digit = when (event.nativeKeyEvent.keyCode) {
            in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_0
            in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
        if (digit != null && event.type == KeyEventType.KeyDown && !checking) {
            if (pin.length < 6) pin += digit
            true
        } else false
    }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            NuvoraWordmark(28.dp)
            Spacer(Modifier.height(18.dp))
            Text("Enter your PIN", style = MaterialTheme.typography.headlineSmall)
            Text("Use the 6-digit PIN you were given.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(6) { index ->
                    Box(Modifier.size(16.dp).background(
                        if (index < pin.length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        CircleShape))
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                when {
                    checking -> CircularProgressIndicator(Modifier.size(28.dp))
                    message.isNotBlank() -> Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
            }
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("⌫", "0", "OK"))
            rows.forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 5.dp)) {
                    row.forEachIndexed { column, key ->
                        val shape = RoundedCornerShape(14.dp)
                        val base = Modifier.width(if (remote) 92.dp else 84.dp).height(if (remote) 56.dp else 52.dp)
                        Button(
                            onClick = {
                                when (key) {
                                    "⌫" -> pin = pin.dropLast(1)
                                    "OK" -> submit()
                                    else -> if (pin.length < 6) pin += key
                                }
                            },
                            enabled = !checking,
                            shape = shape,
                            modifier = (if (rowIndex == 0 && column == 0) base.focusRequester(firstKey) else base).tvFocusHighlight(shape),
                        ) { Text(key, style = MaterialTheme.typography.titleLarge) }
                    }
                }
            }
        }
    }
}
