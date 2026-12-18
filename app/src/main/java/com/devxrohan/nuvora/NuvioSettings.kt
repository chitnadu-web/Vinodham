package com.devxrohan.nuvora

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun NuvioSettings(
    store: NuvioRepository,
    runtime: NuvioRuntime,
    settings: SettingsState,
    catalog: TmdbService,
    saveTmdbKey: (String) -> Unit,
) {
    val repos by store.repositories.collectAsState()
    val autoUpdate by store.autoUpdateEnabled.collectAsState()
    val scope = rememberCoroutineScope()
    var selectedUrl by remember { mutableStateOf<String?>(null) }
    var add by remember { mutableStateOf(false) }
    var editTmdbKey by remember { mutableStateOf(false) }
    var testScrapers by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var installedView by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf<Triple<NuvioManifest, NuvioScraper, List<JSONObject>>?>(null) }
    var remove by remember { mutableStateOf<NuvioManifest?>(null) }
    val active = repos.firstOrNull { it.url == selectedUrl }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { failure = error.message ?: "Couldn't read Nuvio plugin" }
            finally { busy = false }
        }
    }

    BackHandler(active != null || installedView) {
        if (!busy) {
            if (active != null) selectedUrl = null else installedView = false
        }
    }
    val route = selectedUrl ?: if (installedView) "installed" else "repositories"
    Box(Modifier.fillMaxSize().pageEntrance(route)) {
        val target = route
        val repo = repos.firstOrNull { it.url == target }
        val visible = when {
            repo != null -> repo.scrapers.map { repo to it }
            target == "installed" -> repos.flatMap { item -> item.scrapers.filter { it.enabled && it.android }.map { item to it } }
            else -> emptyList()
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                ManagerHeading(repo?.name ?: if (target == "installed") "Installed scrapers" else "Nuvio plugins")
                if (target == "repositories") Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    CatalogChoiceButton(onClick = { add = true }, enabled = !busy) { Text(appStringResource(R.string.ui_add_repository)) }
                    CatalogChoiceButton(onClick = { installedView = true }) { Text(appStringResource(R.string.setup_installed)) }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            if (target == "repositories") {
                item {
                    SettingsGroup("Plugin settings") {
                        SettingsTile(appStringResource(R.string.app_text_tmdb_api_key), when {
                            settings.nuvioTmdbKey.isNotBlank() -> "Configured"
                            hasTmdbCatalog(settings.nuvioTmdbKey) -> "Using the Nuvora catalog endpoint"
                            else -> "Configure a catalog key"
                        }) {
                            editTmdbKey = true
                        }
                        HorizontalDivider()
                        SettingsTile("Test scrapers", "Check each installed scraper individually") { testScrapers = true }
                        HorizontalDivider()
                        SettingsSwitchRow(appStringResource(R.string.app_text_auto_update), autoUpdate, change = { enabled ->
                            store.setAutoUpdate(enabled)
                            if (enabled) run { store.refreshAll(automatic = true, onFailure = { failure = it }) }
                        }, enabled = !busy)
                    }
                }
                item(key = "repository-heading") { SettingsGroupHeading(appStringResource(R.string.app_text_repositories)) }
                if (repos.isEmpty()) item { Text(appStringResource(R.string.app_text_add_a_repository_manifest_to_install_its_scrapers)) }
                items(repos, key = NuvioManifest::url) { entry ->
                    ExtensionManagerCard(entry.name, "${entry.scrapers.size} scrapers",
                        entry.json.text("iconUrl") ?: entry.json.text("logo"), catalog,
                        open = { selectedUrl = entry.url }) {
                        ManagerIcon(R.drawable.ic_action_trash, appStringResource(R.string.app_text_remove_repository), !busy) { remove = entry }
                    }
                }
            } else {
                if (visible.isEmpty()) item { Text(appStringResource(R.string.app_text_no_scrapers), Modifier.padding(12.dp)) }
                items(visible, key = { (entry, scraper) -> "${entry.url}:${scraper.id}" }) { (entry, scraper) ->
                    val enabled = scraper.android && !busy
                    val metadata = entry.json.objects("scrapers").firstOrNull { it.text("id") == scraper.id }
                    ExtensionManagerCard(scraper.name, if (scraper.android) "Version ${scraper.version}" else "Unavailable on Android",
                        metadata?.text("iconUrl") ?: metadata?.text("logo") ?: entry.json.text("iconUrl"), catalog) {
                        if (scraper.hasSettings && scraper.android) ManagerIcon(R.drawable.ic_nav_settings, appStringResource(R.string.app_text_scraper_settings), enabled) {
                            run {
                                val fields = runtime.settings(store.code(entry, scraper), scraper, store.options(entry, scraper), settings.nuvioTmdbKey)
                                custom = Triple(entry, scraper, fields)
                            }
                        }
                        ManagerIcon(if (scraper.enabled) R.drawable.ic_action_trash else R.drawable.ic_action_download,
                            if (scraper.enabled) "Disable scraper" else "Enable scraper", enabled) {
                            run { store.setEnabled(entry, scraper, !scraper.enabled) }
                        }
                    }
                }
            }
        }
    }
    if (testScrapers) NuvioDiagnosticsDialog(repos, store, runtime, catalog, settings.nuvioTmdbKey) { testScrapers = false }
    if (editTmdbKey) TmdbKeyDialog(settings.tmdbKey, catalog, { editTmdbKey = false }, saveTmdbKey)

    if (add && !busy) RepositoryInputDialog(
        title = appStringResource(R.string.app_text_add_nuvio_repository),
        label = appStringResource(R.string.app_text_manifest_url),
        value = input,
        onChange = { input = it },
        dismiss = { add = false },
    ) { url ->
        add = false
        run { selectedUrl = store.install(url).url; input = "" }
    }
    remove?.let { repo ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text(appStringResource(R.string.ui_remove_repo_question, repo.name)) }, confirmButton = {
            DialogActionButton(onClick = { remove = null; run { store.remove(repo); selectedUrl = null } }) { Text(appStringResource(R.string.ui_action_remove_from_bookmarks)) }
        }, dismissButton = { DialogActionButton(onClick = { remove = null }) { Text(appStringResource(R.string.nuvora_cancel)) } })
    }
    custom?.let { (repo, scraper, fields) ->
        PluginOptions(scraper.name, fields, store.options(repo, scraper), close = { custom = null }) { configured ->
            store.saveOptions(repo, scraper, configured)
        }
    }
}

@Composable
private fun PluginOptions(title: String, fields: List<JSONObject>, previous: JSONObject, close: () -> Unit, save: (JSONObject) -> Unit) {
    val values = remember(fields) { mutableStateMapOf<String, Any>().apply {
        previous.keys().forEach { key -> previous.opt(key)?.takeIf { it != JSONObject.NULL }?.let { put(key, it) } }
        fields.forEach { field ->
            val key = field.text("key") ?: field.text("name") ?: return@forEach
            val preset = previous.opt(key) ?: field.opt("defaultValue") ?: field.opt("default")
            if (preset != null && preset != JSONObject.NULL) put(key, preset)
        }
    } }
    val numberKeys = remember(fields) {
        fields.filter { it.optString("type") == "number" }.mapNotNull { it.text("key") ?: it.text("name") }
    }
    var choices by remember { mutableStateOf<Pair<String, List<Pair<String, String>>>?>(null) }
    AlertDialog(onDismissRequest = close, title = { Text(appStringResource(R.string.ui_named_extension_settings, title)) }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (fields.isEmpty()) item { Text(appStringResource(R.string.app_text_no_configurable_options)) }
            items(fields) { field ->
                val key = field.text("key") ?: field.text("name")
                val label = field.text("label") ?: key.orEmpty()
                when (field.optString("type", "info")) {
                    "header" -> Text(label, style = MaterialTheme.typography.titleMedium)
                    "info" -> Text(field.text("description") ?: label)
                    "toggle" -> if (key != null) SettingsSwitchRow(
                        label, values[key] == true, { values[key] = it }, field.text("description"),
                    )
                    "text", "number" -> if (key != null) {
                        val numeric = field.optString("type") == "number"
                        val password = field.optBoolean("isPassword")
                        val raw = values[key]?.toString().orEmpty()
                        OutlinedTextField(values[key]?.toString().orEmpty(), { input ->
                            values[key] = input
                        }, label = { Text(label) }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().remoteTextField(),
                            isError = numeric && raw.isNotBlank() && raw.toDoubleOrNull()?.isFinite() != true,
                            keyboardOptions = KeyboardOptions(keyboardType = when {
                                numeric -> KeyboardType.Decimal
                                password -> KeyboardType.Password
                                else -> KeyboardType.Text
                            }),
                            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None)
                    }
                    "select" -> if (key != null) {
                        val entries = field.optJSONArray("options")
                        if (entries != null) {
                            val options = (0 until entries.length()).mapNotNull { index ->
                                val raw = entries.opt(index)
                                when (raw) {
                                    is String -> raw to raw
                                    is JSONObject -> raw.text("value")?.let { value -> value to (raw.text("label") ?: value) }
                                    else -> null
                                }
                            }
                            val selected = values[key]?.toString()
                            val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: selected
                            SettingsActionTile(label, selectedLabel.orEmpty(), enabled = options.isNotEmpty(),
                                open = { choices = key to options })
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        val valid = numberKeys.all { key ->
            val raw = values[key]?.toString().orEmpty()
            raw.isBlank() || raw.toDoubleOrNull()?.isFinite() == true
        }
        DialogActionButton(enabled = valid, onClick = {
            val saved = JSONObject(values)
            for (key in numberKeys) {
                val number = values[key]?.toString()?.toDoubleOrNull()
                if (number == null) saved.remove(key) else saved.put(key, number)
            }
            save(saved)
            close()
        }) { Text(appStringResource(R.string.nuvora_save)) }
    }, dismissButton = {
        Row {
            DialogActionButton(onClick = close) { Text(appStringResource(R.string.nuvora_cancel)) }
            DialogActionButton(onClick = { save(JSONObject()); close() }) { Text(appStringResource(R.string.ui_reset_btn)) }
        }
    })
    choices?.let { (key, options) ->
        ChoiceDialog(appStringResource(R.string.app_text_choose_an_option), options, values[key]?.toString().orEmpty(), close = { choices = null }) { values[key] = it }
    }
}
