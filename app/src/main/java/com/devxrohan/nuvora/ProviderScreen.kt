package com.devxrohan.nuvora

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProviderScreen(
    store: ProviderRepository,
    artwork: TmdbService,
    catalog: ProviderCatalog? = null,
    checkingUpdates: Boolean = false,
    checkUpdates: (() -> Unit)? = null,
) {
    val repositories by store.repositories.collectAsState()
    val installed by store.installed.collectAsState()
    val notices = LocalAppNotices.current
    val scope = rememberCoroutineScope()
    var repositoryUrl by remember { mutableStateOf<String?>(null) }
    var add by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val operationBusy = busy || checkingUpdates
    var installing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showInstalled by remember { mutableStateOf(false) }
    var testExtensions by remember { mutableStateOf(false) }
    var pluginScreen by remember { mutableStateOf<CloudStreamScreen?>(null) }
    var remove by remember { mutableStateOf<InstalledPlugin?>(null) }
    var removeRepository by remember { mutableStateOf<ExtensionRepository?>(null) }

    fun runTask(action: suspend () -> Unit) {
        if (operationBusy) return
        busy = true
        error = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "Couldn't complete the extension operation" }
            finally { busy = false }
        }
    }

    LaunchedEffect(store) {
        try { store.restore() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Couldn't load extensions" }
    }
    BackHandler(repositoryUrl != null || showInstalled) {
        if (repositoryUrl != null) repositoryUrl = null else showInstalled = false
    }
    val screen = repositoryUrl ?: if (showInstalled) "installed" else "repositories"
    LaunchedEffect(repositoryUrl) {
        val repository = repositories.firstOrNull { it.url == repositoryUrl } ?: return@LaunchedEffect
        if (repository.entries.isEmpty()) runTask {
            error = store.refreshRepository(repository.url)
        }
    }
    Box(Modifier.fillMaxSize().pageEntrance(screen)) {
        val target = screen
        val repository = repositories.firstOrNull { it.url == target }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            ManagerHeading(repository?.name ?: if (target == "installed") "Installed extensions" else "CloudStream extensions")
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (operationBusy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
            error?.let { Text(it, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.error) }
            if (target == "repositories" || target == "installed") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(bottom = 12.dp),
                ) {
                    if (target == "repositories") {
                        CatalogChoiceButton(onClick = { add = true }, enabled = !operationBusy) {
                            Text(appStringResource(R.string.ui_add_repository))
                        }
                        CatalogChoiceButton(onClick = { showInstalled = true }) { Text(appStringResource(R.string.setup_installed)) }
                    }
                }
                if (target == "repositories" && (catalog != null || checkUpdates != null)) {
                    SettingsGroup("Extension tools") {
                        if (catalog != null) SettingsActionTile("Test extensions", "Check each installed provider individually",
                            enabled = !operationBusy, open = { testExtensions = true })
                        if (catalog != null && checkUpdates != null) HorizontalDivider()
                        if (checkUpdates != null) SettingsActionTile(
                            appStringResource(R.string.update_check_extensions),
                            if (checkingUpdates) appStringResource(R.string.update_checking_extensions) else "",
                            enabled = !operationBusy, open = checkUpdates,
                        ) {
                            val rotation = if (checkingUpdates) {
                                androidx.compose.animation.core.rememberInfiniteTransition(label = "Extension updates")
                                    .animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(
                                        androidx.compose.animation.core.tween(1000, easing = androidx.compose.animation.core.LinearEasing)
                                    ), label = "Refresh icon")
                            } else null
                            Icon(painterResource(R.drawable.ic_action_refresh), null,
                                Modifier.size(22.dp).graphicsLayer { rotationZ = rotation?.value ?: 0f })
                        }
                    }
                }
            }
            LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    repository != null -> items(repository.entries, key = PluginEntry::identity) { entry ->
                        val plugin = installed.firstOrNull { it.metadata.identity == entry.identity }
                        val taskActive = installing == entry.identity
                        val canInstall = plugin == null || plugin.metadata.version < entry.version
                        val version = if (taskActive) "Version ${entry.version} · Installing…" else "Version ${entry.version}"
                        ExtensionManagerCard(entry.name, version, entry.iconUrl ?: repository.iconUrl, artwork) {
                            ManagerIcon(
                                if (canInstall) R.drawable.ic_action_download else R.drawable.ic_action_trash,
                                when {
                                    taskActive -> "Installing"
                                    !canInstall -> "Uninstall"
                                    plugin == null -> "Install"
                                    else -> "Update"
                                },
                            ) {
                                if (!operationBusy) {
                                    if (!canInstall) remove = plugin else runTask {
                                        installing = entry.identity
                                        try { store.install(entry) }
                                        finally { installing = null }
                                    }
                                }
                            }
                            if (canInstall && plugin != null) {
                                ManagerIcon(R.drawable.ic_action_trash, appStringResource(R.string.app_text_uninstall), !operationBusy) { remove = plugin }
                            }
                        }
                    }
                    target == "installed" -> {
                        if (installed.isEmpty() && !operationBusy) item { Text(appStringResource(R.string.app_text_no_extensions_installed), Modifier.padding(12.dp)) }
                        items(installed, key = { it.metadata.identity }) { plugin ->
                            val repo = repositories.firstOrNull { it.url == plugin.metadata.repository }
                            val icon = plugin.metadata.iconUrl ?: repo?.entries?.firstOrNull {
                                it.identity == plugin.metadata.identity
                            }?.iconUrl ?: repo?.iconUrl
                            ExtensionManagerCard(plugin.metadata.name, plugin.error ?: plugin.providers.joinToString().ifBlank { "No providers" },
                                icon, artwork) {
                                if (plugin.hasSettings && plugin.error == null) {
                                    ManagerIcon(R.drawable.ic_nav_settings, appStringResource(R.string.app_text_extension_settings), !operationBusy) {
                                        pluginScreen = CloudStreamScreen.Settings(plugin)
                                    }
                                }
                                ManagerIcon(R.drawable.ic_action_trash, appStringResource(R.string.app_text_uninstall), !operationBusy) { remove = plugin }
                            }
                        }
                    }
                    else -> {
                        item(key = "repository-heading") { SettingsGroupHeading(appStringResource(R.string.app_text_repositories)) }
                        if (repositories.isEmpty() && !operationBusy) item { Text(appStringResource(R.string.app_text_no_repositories_added), Modifier.padding(12.dp)) }
                        items(repositories, key = { it.url }) { repo ->
                            ExtensionManagerCard(repo.name, repo.refreshError ?: repo.entries.size.takeIf { it > 0 }?.let { "$it extensions" }.orEmpty(),
                                repo.iconUrl ?: repo.entries.firstNotNullOfOrNull(PluginEntry::iconUrl), artwork,
                                open = { if (!operationBusy) repositoryUrl = repo.url }) {
                                ManagerIcon(R.drawable.ic_action_trash, appStringResource(R.string.app_text_remove_repository), !operationBusy) { removeRepository = repo }
                            }
                        }
                    }
                }
            }
        }
    }

    pluginScreen?.let { screen ->
        key(screen) {
            CloudStreamExtensionDialog(store, screen) { failure ->
                pluginScreen = null
                error = failure
            }
        }
    }

    if (testExtensions && catalog != null) CloudStreamDiagnosticsDialog(store, catalog) { testExtensions = false }
    if (add && !operationBusy) RepositoryInputDialog(
        title = appStringResource(R.string.ui_add_repository),
        label = appStringResource(R.string.app_text_repository_url_or_shortcode),
        value = address,
        onChange = { address = it },
        dismiss = { add = false },
    ) { url ->
        add = false
        runTask {
            if (isMegaRepoShortcut(url)) {
                val count = store.importMegaRepositories()
                notices.show(if (count == 0) "Mega Repo is already imported" else "Added $count repositories")
            } else {
                repositoryUrl = store.addRepository(url).url
            }
            address = ""
        }
    }
    remove?.let { plugin ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(appStringResource(R.string.ui_extension_uninstall_prompt, plugin.metadata.name)) },
            confirmButton = {
                DialogActionButton(onClick = {
                    remove = null
                    runTask { store.uninstall(plugin) }
                }) { Text(appStringResource(R.string.app_text_uninstall)) }
            }, dismissButton = { DialogActionButton(onClick = { remove = null }) { Text(appStringResource(R.string.nuvora_cancel)) } })
    }
    removeRepository?.let { repo ->
        AlertDialog(onDismissRequest = { removeRepository = null }, title = { Text(appStringResource(R.string.ui_remove_repo_question, repo.name)) },
            text = { Text(appStringResource(R.string.ui_remove_repository_cascade)) },
            confirmButton = {
                DialogActionButton(onClick = {
                    removeRepository = null
                    runTask {
                        store.removeRepository(repo)
                        repositoryUrl = null
                    }
                }) { Text(appStringResource(R.string.ui_action_remove_from_bookmarks)) }
            }, dismissButton = { DialogActionButton(onClick = { removeRepository = null }) { Text(appStringResource(R.string.nuvora_cancel)) } })
    }
}
