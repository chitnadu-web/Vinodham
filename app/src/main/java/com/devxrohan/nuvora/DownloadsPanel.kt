package com.devxrohan.nuvora


import android.app.DownloadManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DownloadTab(val title: String) { All("All"), Queue("Queue"), Saved("Saved") }

@Composable
internal fun DownloadsPanel(repository: DownloadRepository, artwork: TmdbService, play: (MediaItem, StreamResult) -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<DownloadEntry>?>(null) }
    var storage by remember { mutableStateOf<DownloadStorage?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var queryError by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Set<Long>?>(null) }
    var tab by rememberSaveable { mutableStateOf(DownloadTab.All.name) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var retrying by remember { mutableStateOf<Long?>(null) }
    var managing by rememberSaveable { mutableStateOf<Long?>(null) }
    var changingQueue by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val revision by repository.changes.collectAsState()
    val managedRevision by repository.managedChanges.collectAsState()

    val visibleNow = downloadUiVisible()
    LaunchedEffect(repository, revision, managedRevision, refresh, visibleNow) {
        if (!visibleNow) return@LaunchedEffect
        var verifyStorage = true
        while (true) {
            try {
                val current = repository.entries()
                entries = current
                if (verifyStorage || current.none(DownloadEntry::needsPolling)) {
                    storage = try { repository.storage() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    verifyStorage = false
                }
                queryError = null
                if (current.none(DownloadEntry::needsPolling)) break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                queryError = error.message ?: "Couldn't read downloads"
                break
            }
            delay(1500)
        }
    }

    fun doneSelecting() {
        selected = emptySet()
        selecting = false
    }

    val all = entries.orEmpty()
    val pausable = all.filter(DownloadEntry::canPause).map(DownloadEntry::id).toSet()
    val resumable = all.filter(DownloadEntry::manuallyPaused).map(DownloadEntry::id).toSet()

    fun setPaused(ids: Set<Long>, paused: Boolean) {
        if (changingQueue || ids.isEmpty()) return
        changingQueue = true
        issue = null
        scope.launch {
            try { repository.setPaused(ids, paused) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { issue = failure.message ?: "Couldn't update the download queue" }
            finally { changingQueue = false }
        }
    }

    val currentTab = DownloadTab.valueOf(tab)
    val visible = when (currentTab) {
        DownloadTab.All -> all
        DownloadTab.Queue -> all.filter { it.uri == null }
        DownloadTab.Saved -> all.filter { it.uri != null }
    }
    BackHandler(selecting, ::doneSelecting)
    var expanded by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val groups = visible.groupBy(DownloadEntry::group)
    val remote = usesTelevisionLayout()
    val sidePadding = if (remote) 28.dp else 16.dp

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = if (remote) 12.dp else 5.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    Text(appStringResource(R.string.ui_selected_count, selected.size), Modifier.weight(1f))
                    TextButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { selected = visible.map(DownloadEntry::id).toSet() }) { Text(appStringResource(R.string.setup_all)) }
                    TextButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { deleting = selected }, enabled = selected.isNotEmpty()) { Text(appStringResource(R.string.ui_action_remove_from_bookmarks)) }
                    TextButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = ::doneSelecting) { Text(appStringResource(R.string.ui_setup_done)) }
                } else {
                    DownloadTab.entries.forEach { option ->
                        CatalogChoiceChip(tab == option.name, { tab = option.name }, label = { Text(option.title) })
                    }
                    Spacer(Modifier.weight(1f))
                    if (visible.isNotEmpty()) TextButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { selecting = true }) { Text(appStringResource(R.string.app_text_select)) }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val data = storage
                if (data != null && data.capacity > 0) {
                    val saved = all.filter { it.uri != null }.sumOf { it.bytes.coerceAtLeast(0) }
                    val free = formatFileSize(data.available)
                    val savedSize = formatFileSize(saved)
                    Text(appStringResource(R.string.ui_download_storage_summary, savedSize, free), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LinearProgressIndicator(progress = {
                        (1.0 - data.available.toDouble() / data.capacity).toFloat().coerceIn(0f, 1f)
                    }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (!selecting && (pausable.isNotEmpty() || resumable.isNotEmpty())) item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pausable.isNotEmpty()) OutlinedButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { setPaused(pausable, true) }, enabled = !changingQueue) {
                    Text(appStringResource(R.string.app_text_pause_all))
                }
                if (resumable.isNotEmpty()) OutlinedButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { setPaused(resumable, false) }, enabled = !changingQueue) {
                    Text(appStringResource(R.string.app_text_resume_all))
                }
            }
        }
        queryError?.let { message -> item {
            Text(message, color = MaterialTheme.colorScheme.error)
            TextButton(modifier = Modifier.tvFocusHighlight(verticalInset = 4.dp), onClick = { refresh++ }) { Text(appStringResource(R.string.setup_retry)) }
        } }
        issue?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (entries == null && queryError == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (visible.isEmpty() && queryError == null) item {
            Box(Modifier.fillParentMaxHeight(.62f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(appStringResource(if (currentTab == DownloadTab.Queue) R.string.ui_download_queue_empty else R.string.ui_download_empty))
            }
        }
        items(groups.entries.toList(), key = { it.key }) { (group, matches) ->
            val isOpen = matches.size == 1 || group in expanded || selecting
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (matches.size > 1) {
                    val title = matches.first().item.title.substringBeforeLast(" · ")
                    TextButton(onClick = { expanded = if (group in expanded) expanded - group else expanded + group },
                        modifier = Modifier.fillMaxWidth().tvFocusHighlight()) {
                        Icon(painterResource(R.drawable.ic_player_episodes), null, Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("$title · " + appPluralStringResource(R.plurals.ui_episode_count, matches.size, matches.size),
                            Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Icon(painterResource(R.drawable.ic_action_next), null, Modifier.size(18.dp))
                    }
                }
                if (isOpen) matches.sortedWith(compareBy({ it.item.playbackSeason }, { it.item.playbackEpisode })).forEach { entry ->
                    DownloadQueueItem(entry, artwork, selecting, entry.id in selected, retrying == entry.id, changingQueue,
                        select = {
                            selected = if (entry.id in selected) selected - entry.id else selected + entry.id
                        }, manage = { managing = entry.id },
                        retry = {
                            if (retrying == null) {
                                retrying = entry.id
                                issue = null
                                scope.launch {
                                    try { repository.retry(entry) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (failure: Exception) { issue = failure.message ?: "Couldn't restart the download" }
                                    finally { retrying = null }
                                }
                            }
                        },
                        pause = { setPaused(setOf(entry.id), !entry.manuallyPaused) },
                        remove = { deleting = setOf(entry.id) })
                }
            }
        }
    }

    DownloadEntryDialogs(repository, progressEntry = null, manageEntry = all.firstOrNull { it.id == managing },
        closeProgress = {}, closeManage = { managing = null }, play = play)

    deleting?.let { ids ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(if (ids.size == 1) appStringResource(R.string.ui_download_remove_prompt) else appStringResource(R.string.ui_download_remove_many_prompt, ids.size)) },
            confirmButton = {
                DialogActionButton(onClick = {
                    deleting = null
                    issue = null
                    scope.launch {
                        try {
                            repository.remove(ids)
                            doneSelecting()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            issue = failure.message ?: "Couldn't remove the downloads"
                        }
                    }
                }) { Text(appStringResource(R.string.ui_action_remove_from_bookmarks)) }
            }, dismissButton = { DialogActionButton(onClick = { deleting = null }) { Text(appStringResource(R.string.app_text_keep)) } })
    }
}

@Composable
private fun DownloadQueueItem(
    entry: DownloadEntry,
    artwork: TmdbService,
    selecting: Boolean,
    selected: Boolean,
    retrying: Boolean,
    changingQueue: Boolean,
    select: () -> Unit,
    manage: () -> Unit,
    retry: () -> Unit,
    pause: () -> Unit,
    remove: () -> Unit,
) {
    val state = when (entry.status) {
        DownloadManager.STATUS_PENDING -> if (entry.error == null) "Queued" else "Waiting to retry"
        DownloadManager.STATUS_PAUSED -> if (entry.manuallyPaused) "Paused" else when (entry.reason) {
            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for a network"
            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi"
            DownloadManager.PAUSED_WAITING_TO_RETRY -> "Waiting to retry"
            else -> "Waiting"
        }
        DownloadManager.STATUS_RUNNING -> "Downloading"
        DownloadManager.STATUS_SUCCESSFUL -> "Downloaded"
        else -> when (entry.reason) {
            DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Storage full"
            DownloadManager.ERROR_CANNOT_RESUME -> "Download could not resume"
            null -> if (entry.error == null) "File unavailable" else "Download failed"
            else -> "Download failed"
        }
    }
    val downloaded = entry.uri != null
    val size = if (entry.active) formatDownloadSizePair(entry.bytes, entry.total) else formatFileSize(entry.bytes)
    Surface(
        modifier = Modifier.fillMaxWidth().then(
            if (downloaded && !selecting) Modifier.clip(MaterialTheme.shapes.large).tvFocusHighlight().clickable(onClick = manage)
            else Modifier,
        ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DownloadArtwork(entry.item, artwork, Modifier.size(width = 76.dp, height = 54.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val metadata = listOfNotNull(
                        episodeDisplayTag(entry.item.playbackSeason, entry.item.playbackEpisode)
                            ?.takeUnless { entry.item.title.contains(it, ignoreCase = true) },
                        state, size,
                    ).joinToString(" · ")
                    Text(metadata, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                entry.error?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                if (retrying || (entry.status == DownloadManager.STATUS_RUNNING && entry.total <= 0)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (entry.active && entry.total > 0) {
                    LinearProgressIndicator(progress = { (entry.bytes.toFloat() / entry.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                }
            }
            if (selecting) Checkbox(selected, onCheckedChange = { select() })
            else if (downloaded) {
                DownloadIcon(R.drawable.ic_action_info, appStringResource(R.string.app_text_details), onClick = manage)
            } else {
                if (entry.canPause || entry.manuallyPaused) {
                    DownloadIcon(if (entry.manuallyPaused) R.drawable.ic_action_play else R.drawable.ic_pause,
                        appStringResource(if (entry.manuallyPaused) R.string.ui_action_resume else R.string.ui_action_pause),
                        enabled = !changingQueue, onClick = pause)
                } else if (entry.status == DownloadManager.STATUS_FAILED && entry.canRetry) {
                    DownloadIcon(R.drawable.ic_player_replay, appStringResource(R.string.setup_retry), !retrying, retry)
                }
                DownloadIcon(R.drawable.ic_action_trash, appStringResource(if (entry.active) R.string.nuvora_cancel else R.string.ui_action_remove),
                    !retrying, remove)
            }
        }
    }
}

@Composable
private fun DownloadIcon(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.tvFocusHighlight()) {
        Icon(painterResource(icon), label, Modifier.size(21.dp))
    }
}

@Composable
internal fun DownloadArtwork(item: MediaItem, artwork: TmdbService, modifier: Modifier) {
    val candidates = remember(item) {
        val episode = currentEpisodeOf(item)
        continueWatchingArtwork(item, episode?.posterUrl, episode?.headers.orEmpty())
    }
    val first = candidates.firstOrNull()
    TmdbArtwork(first?.url, wide = true, artwork, modifier.clip(MaterialTheme.shapes.small),
        headers = first?.headers.orEmpty(), alternatives = candidates.drop(1), fallback = {
            Icon(painterResource(R.drawable.ic_action_download), null, Modifier.align(Alignment.Center).size(21.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        })
}
