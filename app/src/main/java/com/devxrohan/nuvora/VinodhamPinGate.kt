package com.devxrohan.nuvora

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val RECHECK_MS = 5L * 60 * 1000

/** Shows [content] only after a valid PIN. A saved PIN restores immediately and re-verifies silently on launch and every few minutes afterwards. */
@Composable
internal fun PinGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val restored = remember {
        VinodhamAccess.signedIn || VinodhamAccess.continueOffline(context)
    }
    var checking by remember { mutableStateOf(!restored && VinodhamAccess.savedPin(context) != null) }
    var message by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (VinodhamAccess.savedPin(context) == null) return@LaunchedEffect
        when (val verdict = VinodhamAccess.refresh(context)) {
            VinodhamAccess.Verdict.Ok -> Unit
            is VinodhamAccess.Verdict.Rejected -> message = verdict.message
            VinodhamAccess.Verdict.Offline -> if (!VinodhamAccess.signedIn && !VinodhamAccess.continueOffline(context)) {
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

    if (checking) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AtlasBackdrop()
            CircularProgressIndicator(color = VinodhamColors.Crimson)
        }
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

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || checking) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> {
                        val digit = event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_0
                        if (pin.length < 6) pin += digit
                        true
                    }
                    in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> {
                        val digit = event.nativeKeyEvent.keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0
                        if (pin.length < 6) pin += digit
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DEL -> {
                        if (pin.isNotEmpty()) pin = pin.dropLast(1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (pin.length == 6) { submit(); true } else false
                    }
                    else -> false
                }
            },
    ) {
        AtlasBackdrop()
        val pinHeader: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painter = painterResource(R.drawable.vinodham_logo),
                    contentDescription = "Vinodham",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(if (remote) 64.dp else 52.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Vinodham",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = VinodhamColors.TextPrimary,
                )
                Spacer(Modifier.height(if (remote) 12.dp else 14.dp))
                Text(
                    "Enter access PIN",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = VinodhamColors.TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Enter your 6-digit PIN to watch",
                    color = VinodhamColors.TextMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(if (remote) 16.dp else 18.dp))

                // PIN indicator slots on 4dp grid.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(6) { index ->
                        val filled = index < pin.length
                        val active = index == pin.length && !checking
                        val dotColor by animateColorAsState(
                            targetValue = when {
                                filled -> VinodhamColors.Crimson
                                active -> VinodhamColors.SurfaceElevated
                                else -> VinodhamColors.Surface
                            },
                            animationSpec = tween(150),
                            label = "pinSlotColor",
                        )
                        val borderColor by animateColorAsState(
                            targetValue = when {
                                filled -> VinodhamColors.Crimson
                                active -> VinodhamColors.TextPrimary.copy(alpha = 0.45f)
                                else -> VinodhamColors.Border
                            },
                            animationSpec = tween(150),
                            label = "pinSlotBorder",
                        )
                        val size by animateDpAsState(
                            targetValue = if (filled) 12.dp else 8.dp,
                            animationSpec = tween(150),
                            label = "pinSlotSize",
                        )
                        Box(
                            Modifier
                                .size(36.dp, 44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(VinodhamColors.Surface)
                                .border(1.dp, borderColor, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(size).background(dotColor, CircleShape))
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Box(Modifier.heightIn(min = 32.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        checking -> CircularProgressIndicator(
                            Modifier.size(24.dp),
                            color = VinodhamColors.TextPrimary,
                            strokeWidth = 2.dp,
                        )
                        message.isNotBlank() -> Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.32f)),
                        ) {
                            Text(
                                message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        val keypad: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth()) {
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("⌫", "0", "OK"),
                )
                rows.forEachIndexed { rowIndex, row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        row.forEachIndexed { column, key ->
                            val isOk = key == "OK"
                            val isBack = key == "⌫"
                            val ready = pin.length == 6
                            val shape = RoundedCornerShape(8.dp)
                            val bg = when {
                                isOk && ready -> VinodhamColors.Crimson
                                isOk -> VinodhamColors.SurfaceElevated
                                isBack -> VinodhamColors.Surface
                                else -> VinodhamColors.SurfaceElevated
                            }
                            val fg = when {
                                isOk && ready -> Color.White
                                isOk -> VinodhamColors.TextMuted
                                isBack -> VinodhamColors.TextMuted
                                else -> VinodhamColors.TextPrimary
                            }
                            val border = BorderStroke(1.dp, if (isOk && ready) VinodhamColors.Crimson else VinodhamColors.Border)
                            val base = Modifier.weight(1f).height(48.dp)
                            Surface(
                                onClick = {
                                    when (key) {
                                        "⌫" -> pin = pin.dropLast(1)
                                        "OK" -> submit()
                                        else -> if (pin.length < 6) pin += key
                                    }
                                },
                                enabled = !checking,
                                shape = shape,
                                color = bg,
                                contentColor = fg,
                                border = border,
                                modifier = (if (rowIndex == 0 && column == 0) base.focusRequester(firstKey) else base)
                                    .tvFocusHighlight(shape),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        key,
                                        style = if (isOk) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(
            Modifier
                .safeDrawingPadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (remote) 16.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = VinodhamColors.SurfaceCard,
                border = BorderStroke(1.dp, VinodhamColors.Border),
                modifier = Modifier.widthIn(max = if (remote) 700.dp else 360.dp).fillMaxWidth(),
            ) {
                if (remote) {
                    Row(
                        Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                    ) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { pinHeader() }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { keypad() }
                    }
                } else {
                    Column(
                        Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        pinHeader()
                        Spacer(Modifier.height(4.dp))
                        keypad()
                    }
                }
            }
        }
    }
}
