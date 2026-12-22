package com.devxrohan.nuvora

import android.content.Context
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import dev.devxrohan.cs3engine.android.ProviderEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class ProviderRepository(private val context: Context, private val engine: ProviderEngine) {
    private val prefs = context.getSharedPreferences("extension_repositories", Context.MODE_PRIVATE)
    private val directory = File(context.filesDir, "providers")
    private val settingsRevisions = context.getSharedPreferences("provider_settings_revisions", Context.MODE_PRIVATE)
    private val client = AppNetwork.repositoryClient(context, 45)
    private val shortcodeClient = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
    private val commands = Mutex()
    private val refreshes = Mutex()
    private val extensionUpdates = Mutex()
    private val autoBackoff = AutomaticRepositoryBackoff()
    private val savedRepositories = MutableStateFlow<List<ExtensionRepository>>(emptyList())
    private val savedPlugins = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    val repositories = savedRepositories.asStateFlow()
    val installed = savedPlugins.asStateFlow()
    private val savedHomePins = MutableStateFlow(prefs.getStringSet("home_provider_pins", null).orEmpty().toSet())
    val homePins = savedHomePins.asStateFlow()
    val extensionEvents = engine.events
    val extensionScreens = CloudStreamExtensionEvents()
    private val requestedPage = MutableStateFlow<okhttp3.HttpUrl?>(null)
    val manualExtensionPage = requestedPage.asStateFlow()

    fun closeManualExtensionPage() {
        requestedPage.value = null
    }

    suspend fun observeExtensionScreens(): Unit = coroutineScope {
        val browser = ExtensionBrowserRequests(engine)
        extensionEvents.collect { raw ->
            val event = runCatching { JSONObject(raw) }.getOrNull() ?: return@collect
            if (event.text("event") == "webRequest") {
                launch { browser.respond(event) }
                return@collect
            }
            if (event.text("event") == "repositoryAdded") {
                launch { acceptMegaRepoOffer(event) }
                return@collect
            }
            if (event.text("event") == "manualBrowser") {
                publicExtensionPage(event.text("url"))?.let { requestedPage.compareAndSet(null, it) }
                return@collect
            }
            extensionScreens.receive(event) { path ->
                savedPlugins.value.firstOrNull { it.file.absolutePath.toPluginPathKey() == path.toPluginPathKey() }
                    ?.metadata?.name ?: "CloudStream"
            }
        }
    }

    fun registeredProviders(includeStartupCache: Boolean = false): List<ProviderRef> {
        val cached = if (includeStartupCache) startupProviders else emptyList()
        val registered = installed.value.flatMap { plugin ->
            val repository = repositories.value.firstOrNull { it.url == plugin.metadata.repository }
            val entry = repository?.entries?.firstOrNull { it.internalName == plugin.metadata.internalName }
            plugin.capabilities.map { provider ->
                val icon = listOf(provider.iconUrl, entry?.iconUrl, plugin.metadata.iconUrl, repository?.iconUrl)
                    .firstNotNullOfOrNull { candidate -> candidate?.let { artworkUrl(it.replace("%size%", "160"), "w185") } }
                provider.copy(iconUrl = icon)
            }
        }
        return (registered + cached.filter { provider -> provider.file.isFile &&
            (!restored || installed.value.any { it.file == provider.file && it.error != null }) }).distinctBy(ProviderRef::key)
    }

    private val startupProviders by lazy {
        readArray("provider_catalog_index").flatMap { record ->
            val name = record.text("file") ?: return@flatMap emptyList()
            if (!artifactName.matches(name)) return@flatMap emptyList()
            val file = File(directory, name)
            if (!file.isFile || file.lastModified() != record.optLong("modified")) return@flatMap emptyList()
            parseInstalledPlugin(PluginEntry("", "", "", "", 0), file, record).capabilities
        }
    }

    private fun saveProviderIndex(editor: android.content.SharedPreferences.Editor) {
        val previous = readArray("provider_catalog_index").associateBy { it.optString("file") }
        val records = savedPlugins.value.mapNotNull { plugin ->
            if (plugin.capabilities.isEmpty()) {
                return@mapNotNull previous[plugin.file.name]?.takeIf {
                    plugin.error != null && plugin.file.isFile && it.optLong("modified") == plugin.file.lastModified()
                }
            }
            JSONObject().put("file", plugin.file.name).put("modified", plugin.file.lastModified())
                .put("providers", JSONArray(plugin.capabilities.map { provider ->
                    JSONObject().put("name", provider.name).put("hasMainPage", provider.hasHome)
                        .put("types", JSONArray(provider.contentTypes.toList())).put("sections", JSONArray(provider.homeSections))
                        .put("iconUrl", provider.iconUrl).put("sequentialHomeDelayMs", provider.sequentialHomeDelayMs)
                        .put("lang", provider.language)
                }))
        }
        editor.putString("provider_catalog_index", JSONArray(records).toString())
    }

    fun providerUsage(key: String): Int = prefs.getInt("provider_usage:$key", 0)

    fun recordProviderUse(key: String) {
        prefs.edit().putInt("provider_usage:$key", (providerUsage(key) + 1).coerceAtMost(10_000)).apply()
    }

    fun homeProviderKey(): String? = prefs.getString("active_provider_id", null)

    fun setHomeProviderKey(key: String?) {
        prefs.edit().putString("active_provider_id", key).apply()
    }

    fun toggleHomePin(key: String) {
        val pins = savedHomePins.value
        val updated = if (key in pins) pins - key else pins + key
        savedHomePins.value = updated
        prefs.edit().putStringSet("home_provider_pins", updated).apply()
    }

    fun catalog() = ProviderCatalog(
        engine,
        context.getSharedPreferences("provider_hero_metadata", Context.MODE_PRIVATE),
        context.getSharedPreferences("provider_home_rows", Context.MODE_PRIVATE),
        versionOf = { provider -> maxOf(provider.file.lastModified(), settingsRevisions.getLong(provider.file.name, 0L)) },
    )

    suspend fun restore() = commands.withLock {
        if (restored) return@withLock
        withContext(Dispatchers.IO) { recoverPendingInstall() }
        savedRepositories.value = readArray("repositories").mapNotNull { record ->
            runCatching {
                val address = requireHttps(record.getString("url"))
                ExtensionRepository(record.optString("name", address.host), address.toString(),
                    record.objects("plugins").mapNotNull { parsePlugin(it, address, address) }, record.text("refreshError"), record.text("iconUrl"))
            }.getOrNull()
        }
        syncEngineRepositories()
        val files = readArray("installed").mapNotNull { record ->
            val origin = record.text("repository")?.let { it.toHttpUrlOrNull() } ?: return@mapNotNull null
            parsePlugin(record, origin, origin)?.let { it to artifact(it) }
        }
        val preferred = homeProviderKey()
        val ordered = files.sortedBy { (_, file) -> if (preferred?.startsWith("${file.name}:") == true) 0 else 1 }
        val restoredPlugins = ArrayList<InstalledPlugin>(ordered.size)
        for ((index, pair) in ordered.withIndex()) {
            val (entry, file) = pair
            val loaded = try {
                load(entry, file)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                InstalledPlugin(entry, file, emptyList(), failure.message ?: "Couldn't load plugin")
            }
            // Publish the preferred provider as soon as its local artifact is usable.
            restoredPlugins += loaded
            if (index == 0) savedPlugins.value = listOf(loaded)
        }
        restored = true
        savedPlugins.value = restoredPlugins
        prefs.edit().also(::saveProviderIndex).apply()
    }
    private var restored = false

    private val removedRepositoriesKey = "removed_repository_urls"
    private val assignedRepositoriesKey = "vinodham_assigned_repositories"

    suspend fun importMegaRepositories(): Int {
        restore()
        val records = json(requireHttps(CommunityRepoIndex)) as? JSONArray
            ?: throw IOException("Invalid Mega Repo index")
        val candidates = (0 until records.length()).mapNotNull { index ->
            when (val item = records.opt(index)) {
                is String -> communityRepository(item, null, null)
                is JSONObject -> communityRepository(item.text("url"), item.text("name"), item.text("iconUrl"))
                else -> null
            }
        }.distinctBy(ExtensionRepository::url)
        if (candidates.isEmpty()) throw IOException("Mega Repo listed no valid repositories")
        return commands.withLock {
            val known = savedRepositories.value.mapTo(mutableSetOf(), ExtensionRepository::url)
            val removed = prefs.getStringSet(removedRepositoriesKey, null).orEmpty()
            val additions = candidates.filter { it.url !in known && it.url !in removed }
            if (additions.isNotEmpty()) {
                savedRepositories.value += additions
                persistRepositories()
            }
            additions.size
        }
    }

    private fun communityRepository(raw: String?, name: String?, icon: String?): ExtensionRepository? {
        val address = publicExtensionPage(raw) ?: return null
        if (address.fragment != null) return null
        val label = address.pathSegments.dropLast(1).getOrNull(1) ?: address.host
        return ExtensionRepository(name ?: label, address.toString(), emptyList(),
            iconUrl = publicExtensionPage(icon)?.toString())
    }

    private suspend fun acceptMegaRepoOffer(event: JSONObject) {
        val source = event.text("plugin")?.toPluginPathKey() ?: return
        val repo = communityRepository(event.text("url"), event.text("name"), event.text("iconUrl")) ?: return
        restore()
        commands.withLock {
            if (savedPlugins.value.none {
                    it.file.absolutePath.toPluginPathKey() == source &&
                        it.metadata.repository == MegaRepoManifest && it.metadata.internalName == "MegaProvider"
                }) return@withLock
            if (repo.url in prefs.getStringSet(removedRepositoriesKey, null).orEmpty() ||
                savedRepositories.value.any { it.url == repo.url }) return@withLock
            savedRepositories.value += repo
            persistRepositories()
        }
    }

    suspend fun addRepository(address: String): ExtensionRepository {
        restore()
        val url = resolveCloudStreamRepository(address, shortcodeClient)
        return refreshes.withLock {
            savedRepositories.value.firstOrNull { it.url == url.toString() && it.entries.isNotEmpty() }?.let { return@withLock it }
            val repository = fetchRepository(url)
            commands.withLock {
                savedRepositories.value = savedRepositories.value.filterNot { it.url == repository.url } + repository
                persistRepositories(prefs.getStringSet(removedRepositoriesKey, null).orEmpty() - repository.url)
            }
            repository
        }
    }

    /**
     * Makes the installed CloudStream repositories match what the PIN is assigned: installs every plugin of each
     * assigned repository and removes repositories that an earlier assignment installed. Returns what failed.
     */
    suspend fun syncAssignedRepositories(assigned: Map<String, Set<String>>): List<String> {
        val addresses = assigned.keys.toList()
        restore()
        val managed = JSONObject(prefs.getString(assignedRepositoriesKey, null) ?: "{}")
        fun saveManaged() = prefs.edit().putString(assignedRepositoriesKey, managed.toString()).apply()
        for (address in managed.keys().asSequence().toList().filterNot { it in addresses }) {
            val resolved = managed.getString(address)
            savedRepositories.value.firstOrNull { it.url == resolved }?.let { removeRepository(it) }
            managed.remove(address)
            saveManaged()
        }
        val failures = mutableListOf<String>()
        for (address in addresses) {
            try {
                val url = addRepository(address).url
                managed.put(address, url)
                saveManaged()
                refreshRepository(url)
                // Only the plugins ticked in the admin dashboard are kept.
                val selected = assigned.getValue(address)
                savedPlugins.value.filter { it.metadata.repository == url && it.metadata.internalName !in selected }
                    .forEach { uninstall(it) }
                for (entry in savedRepositories.value.firstOrNull { it.url == url }?.entries.orEmpty()) {
                    if (entry.internalName !in selected) continue
                    if (savedPlugins.value.any { it.metadata.identity == entry.identity }) continue
                    try {
                        install(entry)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failures += "${entry.name}: ${failure.message ?: "Couldn't install"}"
                    }
                }
                val working = savedPlugins.value.filter { it.metadata.repository == url && it.capabilities.isNotEmpty() }
                    .map { it.metadata.internalName }
                (selected - working.toSet()).forEach { failures += "$it: not loaded" }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failures += failure.message ?: "Couldn't add a repository"
            }
        }
        return failures
    }

    suspend fun refreshRepository(address: String, revalidate: Boolean = false): String? {
        restore()
        return refreshes.withLock {
            val existing = savedRepositories.value.firstOrNull { it.url == address } ?: return@withLock null
            val refreshed = try { fetchRepository(requireHttps(existing.url), revalidate) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { existing.copy(refreshError = failure.message ?: "Couldn't refresh repository") }
            commands.withLock {
                if (savedRepositories.value.any { it.url == address }) {
                    savedRepositories.value = savedRepositories.value.map { if (it.url == address) refreshed else it }
                    persistRepositories()
                }
            }
            refreshed.refreshError
        }
    }

    private suspend fun refreshInstalledRepositories(manual: Boolean): List<String> {
        val origins = savedPlugins.value.map { it.metadata.repository }.toSet()
        val repositories = savedRepositories.value.filter { it.url in origins }
        return repositories.mapNotNull { repository ->
            if (!manual && !autoBackoff.ready(repository.url)) return@mapNotNull null
            val issue = refreshRepository(repository.url, revalidate = manual)
            autoBackoff.result(repository.url, issue == null)
            issue?.let { "${repository.name}: $it" }
        }
    }

    suspend fun updateInstalled(manual: Boolean = false): CloudStreamUpdates = extensionUpdates.withLock {
        restore()
        if (savedPlugins.value.isEmpty()) return@withLock CloudStreamUpdates(emptyList(), emptyList())
        val failures = refreshInstalledRepositories(manual).toMutableList()
        val candidates = savedRepositories.value.filter { it.refreshError == null }
            .flatMap(ExtensionRepository::entries).associateBy(PluginEntry::identity)
        val updates = mutableListOf<String>()
        for (plugin in savedPlugins.value) {
            val entry = candidates[plugin.metadata.identity]?.takeIf { it.isUpdateFor(plugin.metadata) } ?: continue
            try {
                if (install(entry, requireNewerVersion = true)) updates += entry.name
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failures += "${entry.name}: ${failure.message ?: "Couldn't update"}"
            }
        }
        CloudStreamUpdates(updates, failures)
    }

    private suspend fun fetchRepository(url: HttpUrl, revalidate: Boolean = false): ExtensionRepository {
        val manifest = json(url, revalidate)
        val name = (manifest as? JSONObject)?.optString("name", url.host) ?: url.host
        val entries = buildList {
            fun addList(array: JSONArray?, base: HttpUrl) {
                if (array == null) return
                for (i in 0 until array.length()) array.optJSONObject(i)?.let { add(it to base) }
            }
            when (manifest) {
                is JSONArray -> addList(manifest, url)
                is JSONObject -> {
                    addList(manifest.optJSONArray("plugins"), url)
                    val lists = manifest.optJSONArray("pluginLists")
                    if (lists != null) for (i in 0 until lists.length()) {
                        val listUrl = url.resolve(lists.optString(i))?.takeIf(HttpUrl::isHttps) ?: continue
                        try {
                            val list = when (val data = json(listUrl, revalidate)) {
                                is JSONArray -> data
                                is JSONObject -> data.optJSONArray("plugins")
                                else -> null
                            }
                            addList(list, listUrl)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Other lists can still provide entries.
                        }
                    }
                }
                else -> throw IOException("Invalid repository manifest")
            }
        }.mapNotNull { (entry, base) -> parsePlugin(entry, url, base) }
            .distinctBy(PluginEntry::identity).sortedBy { it.name.lowercase() }
        if (entries.isEmpty()) throw IOException("Couldn't read any plugin list")
        val icon = (manifest as? JSONObject)?.let { it.text("iconUrl") ?: it.text("icon") ?: it.text("logo") }
            ?.let(url::resolve)?.takeIf(HttpUrl::isHttps)?.toString()
        return ExtensionRepository(name, url.toString(), entries, iconUrl = icon)
    }

    suspend fun removeRepository(repository: ExtensionRepository) {
        restore()
        refreshes.withLock {
            commands.withLock {
                withContext(NonCancellable + Dispatchers.IO) {
                    val plugins = savedPlugins.value.filter { it.metadata.repository == repository.url }
                    for (plugin in plugins) uninstallLocked(plugin)
                    savedRepositories.value = savedRepositories.value.filterNot { it.url == repository.url }
                    persistRepositories(prefs.getStringSet(removedRepositoriesKey, null).orEmpty() + repository.url)
                }
            }
        }
    }

    suspend fun install(entry: PluginEntry) {
        install(entry, requireNewerVersion = false)
    }

    private suspend fun install(entry: PluginEntry, requireNewerVersion: Boolean): Boolean = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Couldn't open the plugins directory"
        }
        val staged = File.createTempFile("provider-", ".cs3", directory)
        try {
            downloadPlugin(entry, staged)
            currentCoroutineContext().ensureActive()
            restore()
            commands.withLock {
                check(entry.repository !in prefs.getStringSet(removedRepositoriesKey, null).orEmpty()) {
                    "This repository was removed"
                }
                val current = savedPlugins.value.firstOrNull { it.metadata.identity == entry.identity }
                if (current != null && entry.version != -1 && current.metadata.version > entry.version) return@withLock false
                if (requireNewerVersion && (current == null || !entry.isUpdateFor(current.metadata) ||
                        savedRepositories.value.none { repo -> repo.entries.any { it == entry } })) return@withLock false
                if (requireNewerVersion && entry.version == -1 && current != null &&
                    current.file.isFile && current.file.length() == staged.length() &&
                    fileDigest(current.file).contentEquals(fileDigest(staged))) return@withLock false
                withContext(NonCancellable) {
                    replacePlugin(entry, current, staged)
                }
                true
            }
        } finally {
            staged.delete()
        }
    }

    private fun PluginEntry.isUpdateFor(installed: PluginEntry): Boolean =
        version == -1 || version > installed.version

    private fun fileDigest(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private fun downloadPlugin(entry: PluginEntry, staged: File) {
        val expectedHash = entry.fileHash?.trim()?.lowercase()?.removePrefix("sha256-")
        val digest = expectedHash?.let { MessageDigest.getInstance("SHA-256") }
        client.newCall(Request.Builder().url(requireHttps(entry.url)).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Plugin HTTP ${response.code}")
            staged.outputStream().use { output ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var written = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > 24L * 1024 * 1024) throw IOException("Plugin file is too large")
                        digest?.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
        if (digest != null && digest.digest().joinToString("") { "%02x".format(it) } != expectedHash) {
            throw IOException("The extension's SHA-256 checksum does not match its repository entry")
        }
        java.util.zip.ZipFile(staged).use { archive ->
            if (archive.getEntry("classes.dex") == null) throw IOException("Plugin archive contains no classes.dex")
        }
    }

    private suspend fun replacePlugin(entry: PluginEntry, current: InstalledPlugin?, staged: File) {
        val file = artifact(entry)
        val backup = previousFile(file)
        val hadArtifact = file.isFile
        if (backup.exists() && !backup.delete()) throw IOException("Couldn't clear the previous plugin backup")
        val journal = JSONObject().put("file", file.name).put("hadArtifact", hadArtifact)
        if (!prefs.edit().putString(pendingInstall, journal.toString()).commit()) {
            restored = false
            throw IOException("Couldn't prepare the plugin replacement")
        }

        var unloaded = false
        var placedReplacement = false
        try {
            if (hadArtifact) {
                engine.call("unloadPlugin", JSONObject().put("path", file.absolutePath))
                unloaded = true
                check(file.renameTo(backup)) { "Couldn't move the previous plugin" }
            }
            check(staged.renameTo(file)) { "Couldn't store plugin" }
            placedReplacement = true
            val installed = load(entry, file)
            val next = savedPlugins.value.filterNot { it.metadata.identity == entry.identity } + installed
            val data = JSONArray(next.map { it.metadata.json() }).toString()
            if (!prefs.edit().putString("installed", data).remove(pendingInstall).commit()) {
                throw IOException("Couldn't save the updated plugin record")
            }
            savedPlugins.value = next
            backup.delete()
        } catch (failure: Exception) {
            if (placedReplacement) {
                try { engine.call("unloadPlugin", JSONObject().put("path", file.absolutePath)) }
                catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            }
            val restoredFile = try {
                rollBackArtifact(file, hadArtifact)
                true
            } catch (rollback: Exception) {
                failure.addSuppressed(rollback)
                false
            }
            if (!restoredFile) restored = false
            if (restoredFile) {
                val prior = JSONArray(savedPlugins.value.map { it.metadata.json() }).toString()
                if (!prefs.edit().putString("installed", prior).remove(pendingInstall).commit()) {
                    restored = false
                    failure.addSuppressed(IOException("Couldn't save the previous plugin record"))
                }
            }
            if (current != null && unloaded) {
                val restored = try {
                    if (!restoredFile) throw IOException("Couldn't restore the previous plugin file")
                    load(current.metadata, file)
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                    current.copy(providers = emptyList(), capabilities = emptyList(),
                        error = rollback.message ?: "Couldn't reload the previous plugin")
                }
                savedPlugins.value = savedPlugins.value.map {
                    if (it.metadata.identity == current.metadata.identity) restored else it
                }
            }
            throw failure
        }
    }

    private fun recoverPendingInstall() {
        val raw = prefs.getString(pendingInstall, null) ?: return
        val journal = JSONObject(raw)
        val name = journal.text("file")?.takeIf { it.matches(artifactName) }
            ?: throw IOException("The extension update record is invalid")
        rollBackArtifact(File(directory, name), journal.optBoolean("hadArtifact"))
        if (!prefs.edit().remove(pendingInstall).commit()) throw IOException("Couldn't recover the extension update")
    }

    private fun rollBackArtifact(file: File, hadArtifact: Boolean) {
        val backup = previousFile(file)
        if (backup.isFile) {
            if (file.exists() && !file.delete()) throw IOException("Couldn't remove the unfinished plugin")
            if (!backup.renameTo(file)) throw IOException("Couldn't restore the previous plugin file")
        } else if (!hadArtifact && file.exists() && !file.delete()) {
            throw IOException("Couldn't remove the unfinished plugin")
        }
    }

    private fun previousFile(file: File) = File(directory, file.name + ".previous")

    suspend fun uninstall(plugin: InstalledPlugin) {
        restore()
        commands.withLock {
            val current = savedPlugins.value.firstOrNull { it.metadata.identity == plugin.metadata.identity } ?: return@withLock
            withContext(NonCancellable + Dispatchers.IO) { uninstallLocked(current) }
        }
    }

    private suspend fun uninstallLocked(plugin: InstalledPlugin) {
        if (plugin.error == null) engine.call("unloadPlugin", JSONObject().put("path", plugin.file.absolutePath))
        if (plugin.file.isFile && !plugin.file.delete()) {
            if (plugin.error == null) load(plugin.metadata, plugin.file)
            throw IOException("Couldn't remove plugin file")
        }
        savedPlugins.value = savedPlugins.value.filterNot { it.metadata.identity == plugin.metadata.identity }
        persistInstalled()
    }

    suspend fun openExtensionScreen(request: CloudStreamScreen): Int {
        val method = when (request) {
            is CloudStreamScreen.Settings -> "openSettings"
            is CloudStreamScreen.Waiting -> return request.id
        }
        val result = engine.call(method, JSONObject().put("path", request.path)) as? JSONObject
            ?: throw IOException("Invalid extension screen response")
        return result.number("session")?.takeIf { it >= 0 } ?: throw IOException("The extension didn't open a screen")
    }

    suspend fun extensionAction(session: Int, node: Int, action: String, value: Any? = null) {
        engine.call("uiAction", JSONObject().put("session", session).put("node", node)
            .put("action", action).put("value", value ?: JSONObject.NULL))
    }

    suspend fun closeExtensionScreen(session: Int) {
        engine.call("closeUi", JSONObject().put("session", session).put("force", true))
    }

    fun createExtensionPage(context: Context, session: Int, node: Int, fullScreen: Boolean,
                            onExit: (String) -> Unit): android.view.View =
        engine.createExtensionPage(context, session, node, fullScreen, onExit)

    fun releaseExtensionPage(view: android.view.View) = engine.releaseExtensionPage(view)

    suspend fun retryProvider(provider: ProviderRef) {
        commands.withLock {
            val failed = installed.value.firstOrNull { it.file == provider.file && it.error != null } ?: return@withLock
            val replacement = try {
                load(failed.metadata, failed.file)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed.copy(error = error.message ?: "Couldn't load the provider")
            }
            savedPlugins.value = savedPlugins.value.map { if (it.file == failed.file) replacement else it }
            prefs.edit().also(::saveProviderIndex).apply()
        }
    }

    suspend fun applySettings(plugin: InstalledPlugin) {
        commands.withLock {
            val current = savedPlugins.value.firstOrNull { it.metadata.identity == plugin.metadata.identity } ?: return@withLock
            try {
                val result = engine.call("reloadPlugin", JSONObject().put("path", current.file.absolutePath)
                    .put("url", current.metadata.url)) as? JSONObject ?: throw IOException("Invalid plugin reload response")
                val reloaded = parseInstalledPlugin(current.metadata, current.file, result)
                val previous = settingsRevisions.getLong(current.file.name, 0L)
                val revision = maxOf(System.currentTimeMillis(), previous + 1, current.file.lastModified() + 1)
                settingsRevisions.edit().putLong(current.file.name, revision).apply()
                savedPlugins.value = savedPlugins.value.map { if (it.metadata.identity == current.metadata.identity) reloaded else it }
                prefs.edit().also(::saveProviderIndex).apply()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val failed = current.copy(providers = emptyList(), capabilities = emptyList(),
                    error = failure.message ?: "Couldn't reload the extension")
                savedPlugins.value = savedPlugins.value.map { if (it.metadata.identity == current.metadata.identity) failed else it }
                throw failure
            }
        }
    }

    private suspend fun load(entry: PluginEntry, file: File): InstalledPlugin {
        if (!file.isFile) throw IOException("Plugin file is missing")
        val result = engine.call("loadPlugin", JSONObject().put("path", file.absolutePath).put("url", entry.url)) as? JSONObject
            ?: throw IOException("Invalid plugin response")
        return parseInstalledPlugin(entry, file, result)
    }

    private suspend fun json(url: HttpUrl, revalidate: Boolean = false): Any {
        val request = Request.Builder().url(url)
        if (revalidate) request.cacheControl(okhttp3.CacheControl.Builder().maxAge(0, java.util.concurrent.TimeUnit.SECONDS).build())
        return client.read(request.build()) {
            if (!it.isSuccessful) throw IOException("Repository HTTP ${it.code}")
            val source = it.body.source()
            if (source.request(4L * 1024 * 1024 + 1)) throw IOException("Repository response is too large")
            JSONTokener(source.readUtf8()).nextValue()
        }
    }

    private fun parsePlugin(item: JSONObject, repository: HttpUrl, base: HttpUrl): PluginEntry? {
        val path = item.text("url") ?: return null
        val url = base.resolve(path)?.takeIf(HttpUrl::isHttps) ?: return null
        val name = item.text("name") ?: item.text("internalName") ?: return null
        val icon = (item.text("iconUrl") ?: item.text("icon") ?: item.text("logo"))
            ?.replace("%size%", "160")?.let(base::resolve)?.takeIf(HttpUrl::isHttps)
        return PluginEntry(repository.toString(), name, item.optString("internalName", name), url.toString(),
            item.optInt("version"), icon?.toString(), item.text("fileHash"))
    }

    private fun readArray(name: String): List<JSONObject> = runCatching {
        val array = JSONArray(prefs.getString(name, "[]"))
        (0 until array.length()).mapNotNull(array::optJSONObject)
    }.getOrDefault(emptyList())

    private fun persistRepositories(removed: Set<String>? = null) {
        val entries = savedRepositories.value.map {
            JSONObject().put("url", it.url).put("name", it.name).put("plugins", JSONArray(it.entries.map(PluginEntry::json)))
                .put("refreshError", it.refreshError).put("iconUrl", it.iconUrl)
        }
        prefs.edit().putString("repositories", JSONArray(entries).toString()).apply {
            if (removed != null) putStringSet(removedRepositoriesKey, removed)
        }.apply()
        syncEngineRepositories()
    }

    private fun syncEngineRepositories() {
        engine.setRepositoryList(savedRepositories.value.map { RepositoryData(it.iconUrl, it.name, it.url) })
    }

    private fun persistInstalled() {
        prefs.edit().putString("installed", JSONArray(savedPlugins.value.map { it.metadata.json() }).toString())
            .also(::saveProviderIndex).apply()
    }

    private fun artifact(entry: PluginEntry): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(entry.identity.toByteArray(Charsets.UTF_8))
        return File(directory, hash.joinToString("") { "%02x".format(it) } + ".cs3")
    }

    private fun requireHttps(text: String): HttpUrl =
        text.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: throw IOException("Enter a valid HTTPS repository URL")
}

private const val pendingInstall = "pending_install"
private val artifactName = Regex("[a-f0-9]{64}[.]cs3")
