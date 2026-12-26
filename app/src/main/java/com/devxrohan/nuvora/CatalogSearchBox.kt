package com.devxrohan.nuvora

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun catalogTitleSuggestions(
    artwork: TmdbService,
    apiKey: String,
    term: String,
    active: Boolean,
): List<String> = key(artwork, apiKey, term, active) {
    val suggestions by produceState(emptyList<String>()) {
        if (!active || term.length < 2) return@produceState
        val cached = artwork.cachedTitleSuggestions(term, apiKey)
        if (cached != null) {
            value = cached
            return@produceState
        }
        delay(160)
        value = artwork.titleSuggestions(term, apiKey).ifEmpty {
            withContext(Dispatchers.Default) { artwork.browsedTitleSuggestions(term) }
        }
    }
    suggestions
}

@Composable
internal fun CatalogSearchBox(
    query: String, label: String, requester: FocusRequester, autoFocus: Boolean,
    change: (String) -> Unit, submit: (String) -> Unit, options: (() -> Unit)?,
    filtered: Boolean, recents: List<String>, suggestions: List<String>, clearHistory: () -> Unit,
    focusBelow: () -> Boolean = { false },
    focusChanged: (Boolean) -> Unit = {},
    focusRequest: Int = 0,
    removeRecent: ((String) -> Unit)? = null,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val remote = usesTelevisionLayout()
    var editingOnTv by remember { mutableStateOf(false) }
    LaunchedEffect(editingOnTv) {
        if (remote && editingOnTv) {
            withFrameNanos { }
            keyboard?.show()
        }
    }
    val context = LocalContext.current
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
        if (reply.resultCode == Activity.RESULT_OK) {
            reply.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)?.let {
                    change(it)
                    requester.requestFocus()
                }
        }
    }
    LaunchedEffect(autoFocus, remote, focusRequest) {
        if (autoFocus) {
            withFrameNanos { }
            requester.requestFocus()
            if (!remote) keyboard?.show()
        }
    }

    val suggestionFocus = remember { FocusRequester() }
    fun submitTerm(value: String) {
        if (value.trim().length >= 2) {
            editingOnTv = false
            keyboard?.hide()
            submit(value)
        }
    }

    Surface(Modifier.fillMaxWidth().padding(horizontal = if (remote) 4.dp else 8.dp, vertical = if (remote) 0.dp else 4.dp),
        shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            val buttons: @Composable () -> Unit = {
                Row {
                    IconButton(onClick = {
                        keyboard?.hide()
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        try { speech.launch(intent) }
                        catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "Voice input is unavailable on this device", Toast.LENGTH_SHORT).show()
                        }
                    }, modifier = Modifier.tvIconFocus()) {
                        Icon(painterResource(R.drawable.ic_action_mic), appStringResource(R.string.app_text_voice_search))
                    }
                    if (options != null) IconButton(onClick = { keyboard?.hide(); options() }, modifier = Modifier.tvIconFocus()) {
                        Icon(painterResource(R.drawable.ic_action_filter), appStringResource(R.string.app_text_search_filters),
                            tint = if (filtered) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                    }
                }
            }
            val field: @Composable (Modifier) -> Unit = { modifier ->
                TextField(value = query, onValueChange = change, singleLine = true,
                    readOnly = remote && !editingOnTv,
                    modifier = modifier.fillMaxWidth().focusRequester(requester)
                        .tvFocusHighlight(RoundedCornerShape(20.dp), verticalInset = 3.dp, horizontalInset = 3.dp)
                        .onFocusChanged {
                            if (!it.isFocused) editingOnTv = false
                            focusChanged(it.isFocused)
                        }.onPreviewKeyEvent { event ->
                            if (!remote || (event.key != Key.Enter && event.key != Key.NumPadEnter)) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyUp) {
                                if (editingOnTv) submitTerm(query) else editingOnTv = true
                            }
                            true
                        }.remoteTextField(focusBelow = {
                            if (recents.isNotEmpty() || suggestions.isNotEmpty()) {
                                runCatching { suggestionFocus.requestFocus() }.getOrDefault(false)
                            } else focusBelow()
                        }, startEditing = { editingOnTv = true }),
                    placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { DestinationIcon(Destination.Search) },
                    trailingIcon = if (remote) null else buttons,
                    colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, showKeyboardOnFocus = !remote),
                    keyboardActions = KeyboardActions(
                        onSearch = { submitTerm(query) },
                        onDone = { submitTerm(query) },
                        onGo = { submitTerm(query) },
                    ))
            }
            if (remote) {
                Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    field(Modifier.weight(1f))
                    buttons()
                }
            } else field(Modifier)

            if (recents.isNotEmpty() || suggestions.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                LazyColumn(Modifier.heightIn(max = 230.dp)) {
                    val entries = suggestions.map { it to false } + recents.map { it to true }
                    items(entries, key = { (title, recent) -> "$recent:$title" }) { (title, recent) ->
                        val focus = if (title == entries.first().first)
                            Modifier.focusRequester(suggestionFocus) else Modifier
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { submitTerm(title) }, modifier = Modifier.weight(1f).then(focus).tvFocusHighlight()) {
                                Icon(painterResource(if (recent) R.drawable.ic_action_history else R.drawable.ic_nav_search), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (recent && removeRecent != null) TextButton(onClick = { removeRecent(title) }, modifier = Modifier.tvFocusHighlight()) {
                                Text(appStringResource(R.string.ui_action_remove))
                            }
                        }
                    }
                }
                if (recents.isNotEmpty()) TextButton(onClick = clearHistory,
                    modifier = Modifier.align(Alignment.End).padding(end = 6.dp).tvFocusHighlight()) {
                    Text(appStringResource(R.string.app_text_clear_recent_searches))
                }
            }
        }
    }
}

internal const val STREMIO_SEARCH_ICON = "https://raw.githubusercontent.com/Stremio/stremio-brand/master/favicons/stremio-favicon-96px.png"
internal const val NUVIO_SEARCH_ICON = "https://raw.githubusercontent.com/NuvioMedia/NuvioMobile/0.4.11/iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png"

internal fun List<String>.searchOrder(key: String): Int = indexOf(key).takeIf { it >= 0 } ?: Int.MAX_VALUE

internal data class SearchProviderOption(val key: String, val name: String, val iconUrl: String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchFilterSheet(
    filter: CatalogSearchFilter, setFilter: (CatalogSearchFilter) -> Unit,
    close: () -> Unit, providers: List<SearchProviderOption> = emptyList(), chosen: Set<String>? = null,
    setProviders: ((Set<String>?) -> Unit)? = null,
    filters: List<CatalogSearchFilter> = CatalogSearchFilter.entries,
    artwork: TmdbService? = null, scopedProvider: SearchProviderOption? = null,
    providerOrder: List<String> = emptyList(), setProviderOrder: ((List<String>) -> Unit)? = null,
) {
    val remote = usesTelevisionLayout()
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                filters.forEach { option ->
                    CatalogChoiceChip(filter == option, { setFilter(option) }, label = { Text(option.displayLabel()) })
                }
            }
            if (scopedProvider != null) Row(
                Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Checkbox(true, onCheckedChange = null)
                if (artwork != null) ProviderBadge(scopedProvider.name, scopedProvider.iconUrl, artwork)
                Text(scopedProvider.name, style = MaterialTheme.typography.bodyMedium)
            }
            if (setProviders != null && providers.isNotEmpty()) {
                val all = providers.map(SearchProviderOption::key).toSet()
                val enabled = chosen ?: all
                Row(Modifier.fillMaxWidth().tvFocusHighlight(MaterialTheme.shapes.small).toggleable(enabled == all, role = Role.Checkbox) { setProviders(if (it) null else emptySet()) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(enabled == all, onCheckedChange = null)
                    Text(appStringResource(R.string.app_text_all_providers), Modifier.padding(start = 12.dp))
                }
                SearchProviderOptions(providers, providerOrder, setProviderOrder, enabled, setProviders, artwork, remote)
            }
        }
    }
    if (remote) AlertDialog(onDismissRequest = close, title = { Text(appStringResource(R.string.app_text_search_filters)) }, text = content,
        confirmButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.ui_setup_done)) } })
    else ModalBottomSheet(onDismissRequest = close) {
        Text(appStringResource(R.string.app_text_search_filters), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
        content()
        DialogActionButton(onClick = close, modifier = Modifier.align(Alignment.End).padding(horizontal = 16.dp)) { Text(appStringResource(R.string.ui_setup_done)) }
    }
}

@Composable
private fun SearchProviderOptions(
    providers: List<SearchProviderOption>,
    providerOrder: List<String>,
    saveOrder: ((List<String>) -> Unit)?,
    enabled: Set<String>,
    setProviders: (Set<String>?) -> Unit,
    artwork: TmdbService?,
    remote: Boolean,
) {
    val list = rememberLazyListState()
    val base = remember(providers, providerOrder) { providers.sortedBy { providerOrder.searchOrder(it.key) } }
    val providerKeys = remember(providers) { providers.map(SearchProviderOption::key).toSet() }
    val drag = remember(providerKeys) { SearchProviderDrag(list) }
    val displayed = drag.order ?: base
    val canReorder = saveOrder != null && providers.size > 1
    val saveLatest by rememberUpdatedState(saveOrder)
    val currentBase by rememberUpdatedState(base)
    val currentOrder by rememberUpdatedState(providerOrder)

    fun persist(entries: List<SearchProviderOption>) {
        saveLatest?.invoke(entries.map(SearchProviderOption::key) + currentOrder.filterNot(providerKeys::contains))
    }
    fun step(from: Int, to: Int) {
        if (to !in currentBase.indices) return
        persist(currentBase.toMutableList().apply { add(to, removeAt(from)) })
    }

    val density = LocalDensity.current
    LaunchedEffect(drag.key, density) {
        while (drag.key != null) {
            withFrameNanos { }
            val info = list.layoutInfo
            val threshold = with(density) { 34.dp.toPx() }
            val step = with(density) { 10.dp.toPx() }
            val speed = when {
                drag.center < info.viewportStartOffset + threshold -> -step
                drag.center > info.viewportEndOffset - threshold -> step
                else -> 0f
            }
            if (speed != 0f && list.scrollBy(speed) != 0f) drag.move(0f)
        }
    }

    LazyColumn(Modifier.heightIn(max = if (remote) 175.dp else 300.dp), state = list) {
        itemsIndexed(displayed, key = { _, provider -> provider.key }, contentType = { _, _ -> "provider" }) { index, provider ->
            val selected = provider.key in enabled
            val lifted = drag.key == provider.key
            val colors = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth().zIndex(if (lifted) 1f else 0f).graphicsLayer {
                translationY = if (lifted) drag.translation(provider.key) else 0f
            }.then(if (lifted) Modifier.background(colors.surfaceContainerHigh, MaterialTheme.shapes.small) else Modifier),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 46.dp).tvFocusHighlight(MaterialTheme.shapes.small)
                    .toggleable(selected, role = Role.Checkbox) { checked ->
                        setProviders((if (checked) enabled + provider.key else enabled - provider.key).takeUnless { it == providerKeys })
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selected, onCheckedChange = null)
                    if (artwork != null) ProviderBadge(provider.name, provider.iconUrl, artwork)
                    Text(provider.name, Modifier.padding(horizontal = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (canReorder) {
                    if (remote) {
                        ProviderOrderButton(index > 0, up = true) { step(index, index - 1) }
                        ProviderOrderButton(index < base.lastIndex, up = false) { step(index, index + 1) }
                    } else {
                        val label = appStringResource(R.string.app_text_reorder_provider, provider.name)
                        val up = appStringResource(R.string.app_text_move_provider_up)
                        val down = appStringResource(R.string.app_text_move_provider_down)
                        Box(Modifier.size(48.dp).semantics {
                            contentDescription = label
                            customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(up) { step(index, index - 1); true })
                                if (index < base.lastIndex) add(CustomAccessibilityAction(down) { step(index, index + 1); true })
                            }
                        }.pointerInput(provider.key, drag) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { drag.start(provider.key, currentBase) },
                                onDrag = { change, amount -> change.consume(); drag.move(amount.y) },
                                onDragEnd = {
                                    val order = drag.finish()
                                    if (order != null && order != currentBase) persist(order)
                                },
                                onDragCancel = { drag.finish() },
                            )
                        }, contentAlignment = Alignment.Center) {
                            Canvas(Modifier.size(20.dp)) {
                                for (row in 1..3) {
                                    val y = size.height * row / 4f
                                    drawLine(colors.onSurfaceVariant, Offset(size.width * .2f, y),
                                        Offset(size.width * .8f, y), strokeWidth = 1.6.dp.toPx())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class SearchProviderDrag(private val list: LazyListState) {
    var key by mutableStateOf<String?>(null)
        private set
    var order by mutableStateOf<List<SearchProviderOption>?>(null)
        private set
    private var top by mutableFloatStateOf(0f)
    private var height = 0
    val center: Float get() = top + height / 2f

    fun start(key: String, entries: List<SearchProviderOption>) {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        top = row.offset.toFloat()
        height = row.size
        order = entries
        this.key = key
    }

    fun translation(key: String): Float =
        list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { top - it.offset } ?: 0f

    fun move(delta: Float) {
        val key = key ?: return
        val entries = order ?: return
        top += delta
        val from = entries.indexOfFirst { it.key == key }
        val layout = list.layoutInfo.visibleItemsInfo
        val current = layout.firstOrNull { it.key == key } ?: return
        // Wait for the lazy list to place the dragged row at its new index before moving it again.
        if (current.index != from) return
        val target = layout.firstOrNull { row -> row.key != key && center >= row.offset && center < row.offset + row.size } ?: return
        if (target.index in entries.indices) {
            order = entries.toMutableList().apply { add(target.index, removeAt(from)) }
        }
    }

    fun finish(): List<SearchProviderOption>? = order.also {
        key = null
        order = null
    }
}

@Composable
private fun ProviderOrderButton(enabled: Boolean, up: Boolean, move: () -> Unit) {
    IconButton(onClick = move, enabled = enabled, modifier = Modifier.size(42.dp).tvIconFocus()) {
        Icon(
            painterResource(R.drawable.ic_action_chevron),
            appStringResource(if (up) R.string.app_text_move_provider_up else R.string.app_text_move_provider_down),
            Modifier.size(18.dp).rotate(if (up) 180f else 0f),
        )
    }
}
