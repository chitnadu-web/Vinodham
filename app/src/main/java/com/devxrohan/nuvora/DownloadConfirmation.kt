package com.devxrohan.nuvora

import android.Manifest
import android.app.DownloadManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun rememberDownloadEntries(repository: DownloadRepository): List<DownloadEntry> {
    var entries by remember(repository) { mutableStateOf<List<DownloadEntry>>(emptyList()) }
    val revision by repository.changes.collectAsState()
    val managedRevision by repository.managedChanges.collectAsState()
    val visible = downloadUiVisible()
    LaunchedEffect(repository, revision, managedRevision, visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            val current = try {
                repository.entries()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                break
            }
            entries = current
            if (current.none(DownloadEntry::needsPolling)) break
            delay(1500)
        }
    }
    return entries
}

internal fun List<DownloadEntry>.findForItem(itemUrl: String): DownloadEntry? =
    firstOrNull { it.item.url == itemUrl && (it.active || it.uri != null) }

@Composable
internal fun DetailDownloadButton(
    entry: DownloadEntry?,
    loading: Boolean = false,
    onStart: () -> Unit,
    onManage: (DownloadEntry) -> Unit,
    onProgress: (DownloadEntry) -> Unit,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
) {
    if (usesTelevisionLayout()) return
    val label = when {
        loading -> "Loading…"
        entry == null -> "Download"
        entry.uri != null -> "Downloaded"
        entry.status == DownloadManager.STATUS_FAILED -> "Download failed"
        entry.manuallyPaused -> "Paused"
        entry.total > 0 -> "${(entry.bytes * 100 / entry.total).coerceIn(0, 100)}%"
        entry.status == DownloadManager.STATUS_RUNNING -> "Downloading"
        else -> "Queued"
    }
    val action: () -> Unit = when {
        entry == null -> onStart
        entry.uri != null -> { { onManage(entry) } }
        else -> { { onProgress(entry) } }
    }
    if (iconOnly) IconButton(onClick = action, modifier = modifier.tvFocusHighlight(), enabled = !loading) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            if (entry?.active == true && entry.total > 0) {
                CircularProgressIndicator(progress = { (entry.bytes.toDouble() / entry.total).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.matchParentSize(), strokeWidth = 2.dp)
            } else if (entry?.status == DownloadManager.STATUS_RUNNING) {
                CircularProgressIndicator(Modifier.matchParentSize(), strokeWidth = 2.dp)
            }
            Icon(painterResource(R.drawable.ic_action_download), label, Modifier.size(18.dp))
        }
    } else OutlinedButton(onClick = action, modifier = modifier.heightIn(min = 52.dp)
        .tvFocusHighlight(androidx.compose.foundation.shape.CircleShape), enabled = !loading,
        shape = androidx.compose.foundation.shape.CircleShape) {
        if (entry?.uri == null) {
            Icon(painterResource(R.drawable.ic_action_download), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadEntryDialogs(
    repository: DownloadRepository,
    progressEntry: DownloadEntry?,
    manageEntry: DownloadEntry?,
    closeProgress: () -> Unit,
    closeManage: () -> Unit,
    play: (MediaItem, StreamResult) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember(manageEntry?.id) { mutableStateOf(false) }
    var error by remember(progressEntry?.id, manageEntry?.id) { mutableStateOf<String?>(null) }

    if (progressEntry != null) {
        val sizeText = formatDownloadSizePair(progressEntry.bytes, progressEntry.total)
        val failed = progressEntry.status == DownloadManager.STATUS_FAILED
        val statusLabel = when {
            failed -> "Download failed"
            progressEntry.manuallyPaused -> "Download paused"
            progressEntry.status == DownloadManager.STATUS_RUNNING -> "Downloading"
            else -> "Queued"
        }
        AlertDialog(
            onDismissRequest = { if (!busy) closeProgress() },
            title = { Text(statusLabel) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(progressEntry.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!failed) {
                        if (progressEntry.total > 0) {
                            val fraction = (progressEntry.bytes.toFloat() / progressEntry.total).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } else if (progressEntry.status == DownloadManager.STATUS_RUNNING) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    Text(sizeText, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    (error ?: progressEntry.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DialogActionButton(enabled = !busy, onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                repository.remove(setOf(progressEntry.id))
                                closeProgress()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't cancel download"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text(appStringResource(if (failed) R.string.ui_delete else R.string.app_text_cancel_download)) }
                    if (if (failed) progressEntry.canRetry else progressEntry.managed) {
                        DialogActionButton(enabled = !busy, onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    if (failed) repository.retry(progressEntry)
                                    else repository.setPaused(setOf(progressEntry.id), !progressEntry.manuallyPaused)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (e: Exception) {
                                    error = e.message ?: "Couldn't update download"
                                } finally {
                                    busy = false
                                }
                            }
                        }) {
                            Text(appStringResource(when {
                                failed -> R.string.setup_retry
                                progressEntry.manuallyPaused -> R.string.ui_action_resume
                                else -> R.string.ui_action_pause
                            }))
                        }
                    }
                }
            },
        )
    }

    if (manageEntry != null) {
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { if (!busy) confirmDelete = false },
                title = { Text(appStringResource(R.string.app_text_delete_download)) },
                text = { Text("Remove the downloaded file for ${manageEntry.item.title}?") },
                confirmButton = {
                    DialogActionButton(enabled = !busy, onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                repository.remove(setOf(manageEntry.id))
                                confirmDelete = false
                                closeManage()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                error = e.message ?: "Couldn't delete download"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text(appStringResource(R.string.ui_delete)) }
                },
                dismissButton = {
                    DialogActionButton(enabled = !busy, onClick = { confirmDelete = false }) {
                        Text(appStringResource(R.string.app_text_keep))
                    }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = closeManage,
                title = { Text(manageEntry.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(formatFileSize(manageEntry.bytes), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val offline = manageEntry.offlineStream()
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth().tvFocusHighlight(verticalInset = 4.dp),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                            enabled = offline != null,
                            onClick = {
                                if (offline != null) {
                                    closeManage()
                                    play(manageEntry.item, offline)
                                }
                            },
                        ) { DownloadActionLabel(R.drawable.ic_action_play, appStringResource(R.string.app_text_play_now)) }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                dismissButton = {
                    DialogActionButton(onClick = { confirmDelete = true }) {
                        Text(appStringResource(R.string.ui_delete))
                    }
                },
                confirmButton = {
                    DialogActionButton(onClick = closeManage) {
                        Text(appStringResource(R.string.nuvora_close))
                    }
                },
            )
        }
    }
}

@Composable
private fun DownloadActionLabel(icon: Int, label: String) {
    Icon(painterResource(icon), null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(label)
}

internal class DownloadSourceRequest(
    val title: String,
    val resolve: suspend (publish: (MediaItem, List<StreamResult>) -> Unit) -> Unit,
)

internal fun StreamResult.isDownloadCandidate(): Boolean = runCatching { downloadAddress(this) }.isSuccess

@Composable
internal fun DownloadSourcePickerDialog(
    request: DownloadSourceRequest,
    close: () -> Unit,
    pick: (MediaItem, StreamResult) -> Unit,
) {
    var retry by remember(request) { mutableIntStateOf(0) }
    var result by remember(request, retry) { mutableStateOf<Pair<MediaItem, List<StreamResult>>?>(null) }
    var loading by remember(request, retry) { mutableStateOf(true) }
    var error by remember(request, retry) { mutableStateOf(false) }
    val remote = usesTelevisionLayout()
    val firstSource = remember { FocusRequester() }
    LaunchedEffect(request, retry) {
        try {
            request.resolve { item, sources ->
                val downloadable = sources.filter(StreamResult::isDownloadCandidate)
                if (downloadable.isNotEmpty()) {
                    result = item to (result?.second.orEmpty() + downloadable).distinctBy { it.url to it.headers }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appStringResource(R.string.app_text_select_download_source)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(request.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val selected = result
                when {
                    loading && selected == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(appStringResource(R.string.app_text_finding_links))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    selected == null || selected.second.isEmpty() -> {
                        Text(appStringResource(if (error) R.string.download_source_lookup_failed else R.string.app_text_no_downloadable_sources_available))
                        DialogActionButton(onClick = { retry++ }) {
                            Text(appStringResource(R.string.setup_retry))
                        }
                    }
                    else -> LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(selected.second) { index, stream ->
                            val shape = MaterialTheme.shapes.medium
                            val focus = if (remote && index == 0) Modifier.focusRequester(firstSource) else Modifier
                            if (remote && index == 0) LaunchedEffect(firstSource) {
                                withFrameNanos { }
                                firstSource.requestFocus()
                            }
                            Surface(
                                onClick = { pick(selected.first, stream) },
                                modifier = Modifier.fillMaxWidth().then(focus).tvFocusHighlight(shape),
                                shape = shape,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(stream.displaySource, style = MaterialTheme.typography.titleSmall,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(qualityBadge(stream), style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Icon(painterResource(R.drawable.ic_action_download), contentDescription = null, Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
                if (loading && selected != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_cancel)) } },
    )
}

@Composable
internal fun DownloadConfirmation(
    repository: DownloadRepository,
    item: MediaItem,
    stream: StreamResult,
    close: () -> Unit,
    queued: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var retry by remember(item.url, stream.url) { mutableIntStateOf(0) }
    var file by remember(item.url, stream.url, retry) { mutableStateOf<DownloadFile?>(null) }
    var failure by remember(item.url, stream.url, retry) { mutableStateOf<String?>(null) }
    var saving by remember(item.url, stream.url) { mutableStateOf(false) }

    LaunchedEffect(repository, item.url, stream, retry) {
        try { file = repository.inspect(stream) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { failure = error.message ?: "Couldn't verify the download" }
    }

    fun save() {
        val verified = file ?: run {
            saving = false
            return
        }
        scope.launch {
            try {
                repository.enqueue(item, stream, verified)
                queued()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "Couldn't start the download"
            } finally {
                saving = false
            }
        }
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { save() }

    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(appStringResource(R.string.app_text_download_video)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium)
                Text(stream.displaySource, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val verified = file
                val message = failure
                when {
                    message != null -> {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        if (verified == null) DialogActionButton(onClick = { retry++ }) { Text(appStringResource(R.string.setup_retry)) }
                    }
                    verified == null -> {
                        Text(appStringResource(R.string.app_text_checking_the_source))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    else -> {
                        val size = verified.size?.let { formatFileSize(it) } ?: "Unknown size"
                        Text("${verified.extension.uppercase()} · $size")
                    }
                }
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = { DialogActionButton(onClick = close, enabled = !saving) { Text(appStringResource(R.string.nuvora_cancel)) } },
        confirmButton = {
            DialogActionButton(enabled = file != null && !saving, onClick = {
                saving = true
                failure = null
                if (repository.shouldRequestNotifications()) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                else save()
            }) { Text(appStringResource(R.string.setup_download)) }
        },
    )
}

@Composable
internal fun downloadUiVisible(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = context.findActivity() as? androidx.lifecycle.LifecycleOwner
    return owner?.lifecycle?.currentStateFlow?.collectAsState()?.value
        ?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) != false
}
