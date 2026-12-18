package com.devxrohan.nuvora

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AddonsScreen(
    store: AddonRepository,
    artwork: TmdbService,
    downloads: DownloadRepository,
    history: HistoryRepository,
    open: (PlaybackLaunch) -> Unit,
    download: (MediaItem, StreamResult) -> Unit,
    bookmarked: (MediaItem) -> Boolean,
    bookmark: (MediaItem, Boolean) -> Unit,
    debrid: DebridService,
    requestPlayback: (MediaItem, suspend () -> PlaybackLaunch?) -> Unit,
    requestResume: (HistoryItem) -> Unit,
    preference: QualityPreference,
    filter: QualityFilterMode,
) {
    val addons by store.installed.collectAsState()
    val scope = rememberCoroutineScope()
    var discover by rememberSaveable { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    var activeUrl by remember { mutableStateOf<String?>(null) }
    var activeCatalog by remember { mutableStateOf<AddonCatalog?>(null) }
    var title by remember { mutableStateOf<AddonMedia?>(null) }
    var titles by remember { mutableStateOf<List<AddonMedia>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<String?>(null) }
    var installedView by rememberSaveable { mutableStateOf(false) }
    var remove by remember { mutableStateOf<InstalledAddon?>(null) }
    val addon = addons.firstOrNull { it.address == activeUrl }
    val debridContent = debridAccountContent(debrid)

    fun task(action: suspend () -> Unit) {
        if (busy) return
        issue = null
        busy = true
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { issue = failure.message ?: "Couldn't load the add-on" }
            finally { busy = false }
        }
    }

    fun back() {
        issue = null
        when {
            title != null -> title = null
            activeCatalog != null -> { activeCatalog = null; titles = emptyList() }
            addon != null -> activeUrl = null
            else -> installedView = false
        }
    }
    BackHandler(addon != null || installedView) { if (!busy) back() }

    if (discover) {
        BackHandler { discover = false }
        Box(Modifier.fillMaxSize().pageEntrance("discover")) { CommunityAddonScreen(store, artwork) }
        return
    }

    val route = activeCatalog?.id ?: activeUrl ?: if (installedView) "installed" else "addons"
    LazyColumn(Modifier.fillMaxSize().pageEntrance(route), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            ManagerHeading(activeCatalog?.name ?: addon?.name ?: if (installedView) "Installed add-ons" else "Stremio add-ons")
            if (addon == null && !installedView) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogChoiceButton(onClick = { add = true }, enabled = !busy) { Text(appStringResource(R.string.app_text_add_manifest)) }
                    CatalogChoiceButton(onClick = { installedView = true }, enabled = !busy) { Text(appStringResource(R.string.setup_installed)) }
                    CatalogChoiceButton(onClick = { discover = true }, enabled = !busy) { Text(appStringResource(R.string.app_text_discover)) }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            issue?.let { Text(it, Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.error) }
        }
        when {
            addon == null && !installedView -> {
                item {
                    Text(appStringResource(R.string.app_text_quick_install), style = MaterialTheme.typography.titleLarge)
                }
                val presets = listOf(
                    "Cinemeta" to "https://v3-cinemeta.strem.io/manifest.json",
                    "OpenSubtitles v3" to "https://opensubtitles-v3.strem.io/manifest.json",
                )
                items(presets, key = { it.second }) { (name, url) ->
                    val installed = addons.firstOrNull { it.address.trimEnd('/') == url.trimEnd('/') }
                    val logo by produceState(installed?.manifest?.text("logo"), installed, url) {
                        value = installed?.manifest?.text("logo") ?: try { store.presetLogo(url) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                    val icon = if (name == "OpenSubtitles v3") {
                        logo?.replace("http://www.strem.io/", "https://www.strem.io/")
                            ?: "https://www.strem.io/images/addons/opensubtitles-logo.png"
                    } else logo
                    ExtensionManagerCard(name, "", icon, artwork) {
                        if (installed == null) {
                            ManagerIcon(R.drawable.ic_action_download, "Install $name", !busy) { task { store.install(url) } }
                        } else {
                            ManagerIcon(R.drawable.ic_action_trash, "Remove $name", !busy) { remove = installed }
                        }
                    }
                }
                debridContent(this)
            }
            addon == null -> {
                if (addons.isEmpty()) item { Text(appStringResource(R.string.app_text_no_add_ons_installed), Modifier.padding(12.dp)) }
                itemsIndexed(addons, key = { _, entry -> entry.address }) { index, entry ->
                    var menu by remember { mutableStateOf(false) }
                    ExtensionManagerCard(entry.name, entry.error ?: entry.description, entry.manifest.text("logo"), artwork,
                        open = { if (!busy) activeUrl = entry.address }) {
                        Box {
                            ManagerIcon(R.drawable.ic_nav_settings, appStringResource(R.string.app_text_add_on_settings), !busy) { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(if (entry.enabled) "Disable" else "Enable") }, onClick = {
                                    menu = false
                                    task { store.setEnabled(entry, !entry.enabled) }
                                })
                                DropdownMenuItem(text = { Text(appStringResource(R.string.app_text_move_up)) }, enabled = index > 0, onClick = {
                                    menu = false
                                    task { store.move(entry, -1) }
                                })
                                DropdownMenuItem(text = { Text(appStringResource(R.string.app_text_move_down)) }, enabled = index < addons.lastIndex, onClick = {
                                    menu = false
                                    task { store.move(entry, 1) }
                                })
                            }
                        }
                        ManagerIcon(R.drawable.ic_action_trash, appStringResource(R.string.app_text_remove_add_on), !busy) { remove = entry }
                    }
                }
            }
            activeCatalog != null -> {
                if (titles.isEmpty() && !busy) item { Text(appStringResource(R.string.app_text_no_titles_found)) }
                items(titles, key = AddonMedia::id) { media ->
                    SettingsActionTile(media.item.title, "", enabled = !busy, open = { title = media })
                }
            }
            else -> {
                val entries = addon.catalogs.filterNot(AddonCatalog::requiresExtra)
                if (entries.isEmpty()) item { Text(appStringResource(R.string.app_text_no_browsable_catalogs)) }
                items(entries) { catalog ->
                    SettingsActionTile(catalog.name, catalog.type, enabled = !busy, open = {
                        activeCatalog = catalog
                        task { titles = store.browse(addon, catalog) }
                    })
                }
            }
        }
    }

    title?.let { selected ->
        AddonExploreDetails(selected, store, artwork, downloads, history, close = { title = null },
            requestPlayback = requestPlayback, requestResume = requestResume, preference = preference, filter = filter, play = { launch ->
            title = null
            open(launch)
        }, download = download, bookmarked = bookmarked(selected.item), bookmark = bookmark)
    }

    if (add && !busy) RepositoryInputDialog(
        title = appStringResource(R.string.app_text_add_stremio_add_on),
        label = appStringResource(R.string.app_text_manifest_url),
        value = input,
        onChange = { input = it },
        dismiss = { add = false },
    ) { url ->
        add = false
        task { store.install(url); input = "" }
    }

    remove?.let { entry ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove ${entry.name}?") },
            confirmButton = {
                DialogActionButton(onClick = {
                    remove = null
                    task { store.remove(entry); activeUrl = null }
                }) { Text(appStringResource(R.string.ui_action_remove_from_bookmarks)) }
            }, dismissButton = { DialogActionButton(onClick = { remove = null }) { Text(appStringResource(R.string.nuvora_cancel)) } })
    }
}


@Composable
private fun CommunityAddonScreen(store: AddonRepository, artwork: TmdbService) {
    val context = LocalContext.current
    val installed by store.installed.collectAsState()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<CommunityAddon>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store, reload) {
        error = null
        try { entries = store.community(refresh = reload > 0) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Couldn't load the add-on directory" }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val suggestions = remember(entries, query, submitted) {
            if (submitted || query.trim().length < 2) emptyList()
            else matchingSearchHistory(entries.orEmpty().map(CommunityAddon::name).distinct(), query, 6)
        }
        CatalogSearchBox(query, "Search community add-ons", remember { androidx.compose.ui.focus.FocusRequester() },
            autoFocus = false, change = { query = it; submitted = false },
            submit = { query = it; submitted = true }, options = null,
            filtered = false, recents = emptyList(), suggestions = suggestions, clearHistory = {})
        if (entries == null && error != null) TextButton(onClick = { reload++ }) { Text(appStringResource(R.string.setup_retry)) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val directory = entries
        if (directory == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        val term = query.trim()
        val found = directory.orEmpty().filter {
            term.isEmpty() || it.name.contains(term, ignoreCase = true) || it.description.contains(term, ignoreCase = true)
        }
        if (directory != null && found.isEmpty()) Text(appStringResource(R.string.app_text_no_add_ons_found))
        LazyColumn {
            items(found, key = CommunityAddon::id) { entry ->
                val added = installed.any { it.address == entry.address || it.manifest.text("id") == entry.id }
                ListItem(headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(entry.description, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { ProviderBadge(entry.name, entry.logo, artwork, Modifier.size(38.dp)) },
                    trailingContent = {
                        when {
                            added -> Text(appStringResource(R.string.setup_installed))
                            entry.setup != null -> TextButton(onClick = {
                                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(entry.setup))
                                try { context.startActivity(intent) }
                                catch (_: android.content.ActivityNotFoundException) { error = "No app available to open setup" }
                            }) { Text(appStringResource(R.string.app_text_set_up)) }
                            else -> TextButton(enabled = installing == null, onClick = {
                                error = null
                                installing = entry.id
                                scope.launch {
                                    try { store.install(entry.address) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (failure: Exception) { error = failure.message ?: "Couldn't install the add-on" }
                                    finally { installing = null }
                                }
                            }) { Text(if (installing == entry.id) "Installing…" else "Install") }
                        }
                    })
                HorizontalDivider()
            }
        }
    }
}
