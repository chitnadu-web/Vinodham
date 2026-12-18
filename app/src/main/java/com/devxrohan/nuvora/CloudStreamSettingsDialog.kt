package com.devxrohan.nuvora

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.ui.keepScreenOn

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
internal fun CloudStreamExtensionDialog(
    store: ProviderRepository,
    request: CloudStreamScreen,
    embeddedInPicker: Boolean = false,
    settingsApplied: () -> Unit = {},
    dismiss: (String?) -> Unit,
) {
    val usesTvLayout = usesTelevisionLayout()
    val waitingId = (request as? CloudStreamScreen.Waiting)?.id
    var session by remember(request) { mutableStateOf(waitingId) }
    var windows by remember(request) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    val finished = remember(request) { CompletableDeferred<Unit>() }
    val done by rememberUpdatedState(dismiss)
    val applied by rememberUpdatedState(settingsApplied)
    val scope = rememberCoroutineScope()
    val actions = remember(request) { Mutex() }
    val edits = remember(request) { linkedMapOf<Int, String>() }
    var typing by remember(request) { mutableStateOf<Job?>(null) }
    var settingsChanged by remember(request) { mutableStateOf(false) }

    LaunchedEffect(store, request) {
        coroutineScope {
            val early = ArrayDeque<JSONObject>()
            var closedByEngine = false
            fun receive(event: JSONObject) {
                val kind = event.text("event")
                if (kind == "restartRequested" && request is CloudStreamScreen.Settings &&
                    event.text("plugin")?.toPluginPathKey() == request.path.toPluginPathKey()) {
                    settingsChanged = true
                }
                val id = session
                if (id == null) {
                    if (early.size == 32) early.removeFirst()
                    early.addLast(event)
                    return
                }
                if (event.number("session") != id) return
                when (kind) {
                    "ui" -> windows = event.objects("windows")
                    "uiClosed" -> {
                        closedByEngine = true
                        if (event.text("reason") == "error") error = event.text("error") ?: "The extension stopped"
                        finished.complete(Unit)
                    }
                }
            }
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                store.extensionEvents.collect { raw ->
                    runCatching { JSONObject(raw) }.getOrNull()?.let(::receive)
                }
            }
            try {
                if (waitingId == null) {
                    if (embeddedInPicker && usesTvLayout) withFrameNanos { }
                    withContext(NonCancellable) { session = store.openExtensionScreen(request) }
                    early.forEach(::receive)
                    early.clear()
                } else {
                    val opened = store.extensionScreens.waiting.value?.takeIf { it.request.id == waitingId }
                    if (opened == null || opened.closed) {
                        closedByEngine = true
                        error = opened?.error
                        finished.complete(Unit)
                    } else windows = opened.windows
                }
                finished.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Couldn't open the extension screen"
                finished.await()
            } finally {
                listener.cancel()
                typing?.cancel()
                withContext(NonCancellable) {
                    if (!closedByEngine) session?.let { id -> runCatching { store.closeExtensionScreen(id) } }
                    if (request is CloudStreamScreen.Settings && session != null &&
                        (settingsChanged || closedByEngine && error == null)) try {
                        store.applySettings(request.plugin)
                        applied()
                    } catch (failure: Exception) { error = failure.message ?: "Couldn't apply extension settings" }
                }
            }
            done(error)
        }
    }

    suspend fun flush(id: Int) {
        val pending = edits.toMap()
        edits.clear()
        pending.forEach { (node, text) ->
            settingsChanged = true
            store.extensionAction(id, node, "text", text)
        }
    }

    fun act(node: Int, action: String, value: Any? = null) {
        val id = session ?: return
        if (action == "text") {
            edits[node] = value as? String ?: ""
            typing?.cancel()
            typing = scope.launch {
                delay(300)
                actions.withLock {
                    try { flush(id); error = null }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { error = failure.message ?: "Couldn't update the extension field" }
                }
            }
            return
        }
        scope.launch {
            actions.withLock {
                try {
                    flush(id)
                    if (action != "close") settingsChanged = true
                    store.extensionAction(id, node, action, value)
                    error = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: "Couldn't complete the extension action"
                }
            }
        }
    }

    val top = windows.lastOrNull()
    if (request is CloudStreamScreen.Settings && error == null) return
    val topRoot = top?.optJSONObject("root")
    val topKey = top?.text("id")
    val full = windows.lastOrNull { it.optBoolean("fullScreen") }
    val latestTop by rememberUpdatedState(topKey)
    var lastBack by remember(request) { mutableStateOf<Pair<String, Long>?>(null) }
    var escape by remember(request) { mutableStateOf<Job?>(null) }

    fun close() {
        val node = topRoot?.number("id")
        if (node == null || session == null) {
            finished.complete(Unit)
            return
        }
        if (full != null && topKey != null) {
            val now = SystemClock.elapsedRealtime()
            val last = lastBack
            if (last?.first == topKey && now - last.second <= 3000 && escape?.isActive != true) {
                escape = scope.launch {
                    delay(3000)
                    if (latestTop == topKey) act(node, "close", "force")
                }
            }
            lastBack = topKey to now
        }
        act(node, "close")
    }

    val id = session
    if (full != null && id != null) {
        key(full.text("id"), "base") {
            Dialog(onDismissRequest = ::close, properties = DialogProperties(
                dismissOnBackPress = full === top, dismissOnClickOutside = false, usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            )) {
                ExtensionWindowInsets()
                val keepAwake = if (full.optBoolean("keepScreenOn")) Modifier.keepScreenOn() else Modifier
                Surface(Modifier.fillMaxSize().then(keepAwake)) {
                    full.optJSONObject("root")?.let { root ->
                        ExtensionControl(root, store, id, true, ::act, Modifier.fillMaxSize(), showPage = full === top)
                    }
                }
            }
        }
    }
    if (full == null || full !== top) {
        val canClose = full != null || (top?.optBoolean("cancelable", true) ?: true)
        val content: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(top?.text("title") ?: request.title, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    if (canClose) DialogActionButton(onClick = ::close) {
                        Text(if (embeddedInPicker) "Back" else "Close")
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (topRoot != null && id != null) {
                    Column(Modifier.heightIn(max = if (embeddedInPicker) 420.dp else 520.dp)
                        .verticalScroll(rememberScrollState())) {
                        ExtensionControl(topRoot, store, id, false, ::act, Modifier.fillMaxWidth())
                    }
                } else if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        key(topKey, "sheet") {
            if (embeddedInPicker && full == null && !usesTelevisionLayout()) {
                BackHandler(enabled = canClose, onBack = ::close)
                content()
            } else Dialog(onDismissRequest = ::close, properties = DialogProperties(
                dismissOnBackPress = canClose, dismissOnClickOutside = canClose,
            )) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, content = content)
            }
        }
    }
}

@Composable
private fun ExtensionWindowInsets() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun ExtensionControl(
    node: JSONObject,
    store: ProviderRepository,
    session: Int,
    fullScreen: Boolean,
    action: (Int, String, Any?) -> Unit,
    modifier: Modifier = Modifier,
    showPage: Boolean = true,
) {
    val id = node.number("id") ?: return
    val words = node.text("text") ?: node.text("label")
    val enabled = node.optBoolean("enabled", true)
    val interactive = if (node.optBoolean("tappable")) modifier.clickable(enabled = enabled) { action(id, "click", null) } else modifier

    when (node.text("kind")) {
        "column", "list" -> Column(interactive.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            node.objects("children").forEach { child ->
                key(child.number("id")) { ExtensionControl(child, store, session, fullScreen, action, showPage = showPage) }
            }
        }
        "row" -> Row(interactive, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            node.objects("children").forEach { child ->
                val weight = child.optDouble("weight").toFloat().takeIf { it.isFinite() && it > 0 }
                val layout = if (weight == null) Modifier else Modifier.weight(weight)
                key(child.number("id")) { ExtensionControl(child, store, session, fullScreen, action, layout, showPage) }
            }
        }
        "button", "iconButton" -> FilledTonalButton(modifier = modifier.tvFocusHighlight(), onClick = { action(id, "click", null) }, enabled = enabled) {
            Text(words ?: "Open")
        }
        "switch", "checkbox", "radio" -> {
            val checked = node.optBoolean("checked")
            Row(modifier.tvFocusHighlight().toggleable(checked, enabled = enabled, onValueChange = { action(id, "click", null) }).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (node.text("kind")) {
                    "switch" -> Switch(checked, null, enabled = enabled)
                    "radio" -> RadioButton(checked, null, enabled = enabled)
                    else -> Checkbox(checked, null, enabled = enabled)
                }
                if (words != null) Text(words)
            }
        }
        "field" -> ExtensionField(node, id, action, modifier)
        "dropdown" -> {
            var showing by remember(id) { mutableStateOf(false) }
            val values = node.optJSONArray("options")
            val options = (0 until (values?.length() ?: 0)).map { values?.optString(it).orEmpty() }
            Box(modifier) {
                OutlinedButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { showing = true }, enabled = enabled && options.isNotEmpty()) {
                    Text(options.getOrNull(node.optInt("selected", -1)) ?: words ?: "Select")
                }
                DropdownMenu(showing, { showing = false }) {
                    options.forEachIndexed { index, option ->
                        DropdownMenuItem(text = { Text(option) }, onClick = {
                            showing = false
                            action(id, "select", index)
                        })
                    }
                }
            }
        }
        "slider" -> {
            val max = node.optDouble("max", 100.0).toFloat().takeIf { it.isFinite() && it > 0 } ?: 100f
            val current = node.optDouble("value", 0.0).toFloat().coerceIn(0f, max)
            var drag by remember(id) { mutableStateOf<Float?>(null) }
            LaunchedEffect(current) { if (drag?.roundToInt() == current.roundToInt()) drag = null }
            val remote = usesTelevisionLayout()
            Slider(drag ?: current, onValueChange = { drag = it },
                modifier = modifier.tvFocusHighlight().remoteSliderKeys(
                    remote && enabled, drag ?: current, 0f..max, (max / 100f).coerceAtLeast(1f),
                ) {
                    drag = it
                    action(id, "slide", it.roundToInt())
                },
                valueRange = 0f..max, enabled = enabled, onValueChangeFinished = {
                    drag?.let { action(id, "slide", it.roundToInt()) }
                    drag = null
                })
        }
        "progress" -> {
            val maximum = node.optDouble("max", 0.0)
            if (maximum > 0) LinearProgressIndicator(progress = { (node.optDouble("value", 0.0) / maximum).toFloat().coerceIn(0f, 1f) },
                modifier = modifier)
            else LinearProgressIndicator(modifier)
        }
        "page" -> {
            if (!showPage) {
                Spacer(modifier.fillMaxSize())
                return
            }
            val focus = LocalFocusManager.current
            val exited by rememberUpdatedState<(String) -> Unit> { direction ->
                focus.moveFocus(when (direction) {
                    "up", "backward" -> FocusDirection.Up
                    "left" -> FocusDirection.Left
                    "right" -> FocusDirection.Right
                    else -> FocusDirection.Down
                })
            }
            val dialogs = remember(store, session, id) { ExtensionPageDialogs() }
            AndroidView(
                factory = { context ->
                    store.createExtensionPage(context, session, id, fullScreen) { exited(it) }.also(dialogs::attach)
                },
                modifier = if (fullScreen) modifier.fillMaxSize() else modifier.fillMaxWidth().height(340.dp),
                onReset = null,
                onRelease = { view ->
                    dialogs.release()
                    store.releaseExtensionPage(view)
                },
            )
            ExtensionPagePrompt(dialogs)
        }
        else -> if (words != null) Text(words, modifier = interactive.padding(vertical = 3.dp),
            style = if (node.optBoolean("heading")) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ExtensionField(node: JSONObject, id: Int, action: (Int, String, Any?) -> Unit, modifier: Modifier) {
    val text = node.optString("text")
    var focused by remember(id) { mutableStateOf(false) }
    var edited by remember(id) { mutableStateOf(text) }
    LaunchedEffect(text, focused) { if (!focused) edited = text }
    val type = node.text("input")
    val multiline = type == "multiline"
    val hint = node.text("hint")
    val keyboard = when (type) {
        "number" -> KeyboardType.Number
        "password" -> KeyboardType.Password
        "email" -> KeyboardType.Email
        "url" -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
    OutlinedTextField(
        value = edited,
        onValueChange = { edited = it; action(id, "text", it) },
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.let {
            if (multiline) it else it.remoteTextField()
        },
        label = { if (hint != null) Text(hint) },
        enabled = node.optBoolean("enabled", true),
        singleLine = !multiline,
        visualTransformation = if (type == "password") PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = if (multiline) ImeAction.Default else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { action(id, "submit", null) }),
    )
}
