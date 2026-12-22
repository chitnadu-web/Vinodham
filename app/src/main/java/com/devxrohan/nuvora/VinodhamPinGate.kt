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

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0x38E50914), Color(0x16F5A623), VinodhamColors.Background),
                    radius = 950f,
                ),
            )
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
        Column(
            Modifier
                .safeDrawingPadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = VinodhamColors.SurfaceCard.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, VinodhamColors.Border),
                shadowElevation = 24.dp,
                modifier = Modifier.widthIn(max = if (remote) 420.dp else 360.dp).fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(horizontal = if (remote) 32.dp else 24.dp, vertical = if (remote) 28.dp else 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        painter = painterResource(R.drawable.vinodham_mark),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, VinodhamColors.Amber.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                    )
                    Spacer(Modifier.height(12.dp))
                    NuvoraWordmark(26.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Enter Access PIN",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = VinodhamColors.TextPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Enter your 6-digit PIN to start watching.",
                        color = VinodhamColors.TextMuted,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))

                    // Animated PIN indicator slots.
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        repeat(6) { index ->
                            val filled = index < pin.length
                            val active = index == pin.length && !checking
                            val dotColor by animateColorAsState(
                                targetValue = when {
                                    filled -> VinodhamColors.Crimson
                                    active -> VinodhamColors.SurfaceElevated
                                    else -> VinodhamColors.SurfaceLow
                                },
                                animationSpec = tween(160),
                                label = "pinSlotColor",
                            )
                            val borderColor by animateColorAsState(
                                targetValue = when {
                                    filled -> VinodhamColors.CrimsonBright
                                    active -> VinodhamColors.Amber
                                    else -> VinodhamColors.Border
                                },
                                animationSpec = tween(160),
                                label = "pinSlotBorder",
                            )
                            val size by animateDpAsState(
                                targetValue = if (filled) 16.dp else 14.dp,
                                animationSpec = tween(160),
                                label = "pinSlotSize",
                            )
                            Box(
                                Modifier
                                    .size(34.dp, 40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (filled) VinodhamColors.Crimson.copy(alpha = 0.14f) else VinodhamColors.SurfaceLow)
                                    .border(1.5.dp, borderColor, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(size).background(dotColor, CircleShape))
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.heightIn(min = 38.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when {
                            checking -> CircularProgressIndicator(
                                Modifier.size(26.dp),
                                color = VinodhamColors.Amber,
                                strokeWidth = 2.5.dp,
                            )
                            message.isNotBlank() -> Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    message,
                                    color = Color(0xFFFF8A8A),
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    val rows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("⌫", "0", "OK"),
                    )
                    rows.forEachIndexed { rowIndex, row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        ) {
                            row.forEachIndexed { column, key ->
                                val isOk = key == "OK"
                                val isBack = key == "⌫"
                                val ready = pin.length == 6
                                val shape = RoundedCornerShape(14.dp)
                                val bg = when {
                                    isOk && ready -> VinodhamColors.Crimson
                                    isOk -> VinodhamColors.CrimsonDark.copy(alpha = 0.45f)
                                    isBack -> VinodhamColors.SurfaceLow
                                    else -> VinodhamColors.SurfaceElevated
                                }
                                val fg = when {
                                    isOk && ready -> Color.White
                                    isOk -> Color.White.copy(alpha = 0.5f)
                                    isBack -> VinodhamColors.TextMuted
                                    else -> VinodhamColors.TextPrimary
                                }
                                val border = when {
                                    isOk && ready -> BorderStroke(1.dp, VinodhamColors.CrimsonBright)
                                    else -> BorderStroke(1.dp, VinodhamColors.Border)
                                }
                                val base = Modifier.weight(1f).height(if (remote) 54.dp else 52.dp)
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
                                            fontWeight = if (isOk) FontWeight.Bold else FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
