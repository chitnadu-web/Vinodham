package com.devxrohan.nuvora

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private data class DiagnosticInput(val query: String, val series: Boolean, val season: Int, val episode: Int)
private data class DiagnosticTarget(
    val name: String,
    val unavailable: String? = null,
    val test: suspend (DiagnosticInput, TmdbTitle?) -> String,
)

@Composable
internal fun NuvioDiagnosticsDialog(
    repos: List<NuvioManifest>, store: NuvioRepository, runtime: NuvioRuntime,
    catalog: TmdbService, apiKey: String, close: () -> Unit,
) {
    val targets = remember(repos, store, runtime, apiKey) {
        repos.flatMap { repo -> repo.scrapers.map { scraper ->
            DiagnosticTarget("${scraper.name} · ${repo.name}", when {
                !scraper.android -> "Unsupported on this device"
                !scraper.enabled -> "Disabled"
                else -> null
            }) { input, title ->
                val selected = requireNotNull(title)
                if (scraper.supportedTypes.none { normalizeNuvioType(it) == selected.kind }) {
                    "Unsupported media type"
                } else {
                    val streams = runtime.sources(store.code(repo, scraper), scraper, selected,
                        input.season.takeIf { input.series }, input.episode.takeIf { input.series },
                        store.options(repo, scraper), apiKey, refresh = true)
                    diagnosticSources(streams) + if (streams.isEmpty()) runtime.diagnosticReport(scraper.id)?.let { " · $it" }.orEmpty() else ""
                }
            }
        } }
    }
    ExtensionDiagnosticsDialog("Test scrapers", targets, close, automaticTitle = true, resolveTitle = { input ->
        val shelf = if (input.series) ExploreShelf.PopularTv else ExploreShelf.PopularMovies
        shelf.load(catalog, apiKey, "en-US", ExploreFilters(), 1).titles.firstOrNull()
    })
}

@Composable
internal fun CloudStreamDiagnosticsDialog(
    store: ProviderRepository, catalog: ProviderCatalog, close: () -> Unit,
) {
    val targets = remember(store, catalog) {
        store.registeredProviders().map { provider ->
            DiagnosticTarget(provider.name) { _, _ ->
                val home = try { catalog.diagnosticHome(provider) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
                val queries = (home.mapNotNull { it.name.trim().substringBefore(' ').takeIf(String::isNotBlank) }
                    .distinct().take(3) + listOf("over", "iron", "guy")).distinct().take(3)
                var matches = emptyList<ProviderTitle>()
                for (query in queries) {
                    val found = try { catalog.search(provider, query, refresh = true) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                    if (found.isNotEmpty()) {
                        matches = found
                        break
                    }
                }
                val homeStatus = if (!provider.hasHome) "Home unsupported" else "Home ${home.size}"
                if (matches.isEmpty()) "$homeStatus · Search returned no titles"
                else {
                    var detailsLoaded = 0
                    var linkCount = 0
                    var compatible = 0
                    for (title in matches.take(3)) {
                        val detail = try { catalog.details(title, refresh = true) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { continue }
                        detailsLoaded++
                        val token = detail.movieData?.takeIf(String::isNotBlank)
                            ?: detail.item.episodes.firstOrNull { it.url.isNotBlank() }?.url
                            ?: continue
                        val links = try { catalog.sources(title, token, refresh = true) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { emptyList() }
                        linkCount = links.size
                        compatible = links.count(StreamResult::canPlayInApp)
                        if (linkCount > 0) break
                    }
                    "$homeStatus · Search ${matches.size} · Details $detailsLoaded · $compatible compatible / $linkCount links"
                }
            }
        } + store.installed.value.filter { it.capabilities.isEmpty() }.map { plugin ->
            DiagnosticTarget(plugin.metadata.name, "No registered providers") { _, _ -> "" }
        }
    }
    ExtensionDiagnosticsDialog("Test extensions", targets, close, providerTest = true)
}

private fun diagnosticSources(streams: List<StreamResult>): String {
    val playable = streams.count(StreamResult::canPlayInApp)
    return if (streams.isEmpty()) "No links" else "$playable compatible / ${streams.size} links returned"
}

@Composable
private fun ExtensionDiagnosticsDialog(
    title: String, targets: List<DiagnosticTarget>, close: () -> Unit,
    resolveTitle: (suspend (DiagnosticInput) -> TmdbTitle?)? = null,
    automaticTitle: Boolean = false,
    providerTest: Boolean = false,
) {
    var query by remember { mutableStateOf("") }
    var series by remember { mutableStateOf(false) }
    var season by remember { mutableStateOf("1") }
    var episode by remember { mutableStateOf("1") }
    var run by remember { mutableStateOf<DiagnosticInput?>(null) }
    var running by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var sampleTitle by remember { mutableStateOf<String?>(null) }
    val results = remember(targets) { mutableStateListOf<String>().apply { addAll(targets.map { it.unavailable ?: "Waiting" }) } }
    var completed by remember { mutableIntStateOf(0) }

    LaunchedEffect(run) {
        val input = run ?: return@LaunchedEffect
        running = true
        completed = 0
        notice = null
        sampleTitle = null
        targets.forEachIndexed { index, target -> results[index] = target.unavailable ?: "Waiting" }
        try {
            val mapped = if (resolveTitle == null) null else try {
                withTimeoutOrNull(20_000) { resolveTitle(input) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (resolveTitle != null && mapped == null) {
                notice = if (automaticTitle) "Could not load a popular title from the catalog." else "No matching TMDB title."
                return@LaunchedEffect
            }
            sampleTitle = mapped?.title
            targets.forEachIndexed { index, target ->
                if (target.unavailable == null) {
                    results[index] = "Testing…"
                    val started = SystemClock.elapsedRealtime()
                    val result = try {
                        withTimeoutOrNull(90_000) { target.test(input, mapped) } ?: "Timed out"
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        redactAppLog(failure.message ?: failure.javaClass.simpleName).take(180)
                    }
                    results[index] = "$result · ${(SystemClock.elapsedRealtime() - started) / 1000}s"
                }
                completed++
            }
        } finally {
            running = false
            run = null
        }
    }

    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (providerTest) Text("Tests each provider using its own Home, search results, details and links.",
                style = MaterialTheme.typography.bodyMedium)
            else if (automaticTitle) Text(sampleTitle ?: "Uses a popular title from the catalog.", style = MaterialTheme.typography.bodyMedium)
            else OutlinedTextField(query, { query = it }, enabled = !running, singleLine = true,
                modifier = Modifier.fillMaxWidth().remoteTextField(),
                label = { Text("Title") })
            if (!providerTest) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!series, { series = false }, { Text("Movie") }, enabled = !running, modifier = Modifier.tvFocusHighlight())
                FilterChip(series, { series = true }, { Text("Series") }, enabled = !running, modifier = Modifier.tvFocusHighlight())
            }
            if (series && !automaticTitle && !providerTest) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(season, { season = it.filter(Char::isDigit).take(4) }, singleLine = true,
                    enabled = !running, modifier = Modifier.weight(1f).remoteTextField(), label = { Text("Season") })
                OutlinedTextField(episode, { episode = it.filter(Char::isDigit).take(4) }, singleLine = true,
                    enabled = !running, modifier = Modifier.weight(1f).remoteTextField(), label = { Text("Episode") })
            }
            if (targets.isEmpty()) Text("No installed providers")
            else {
                Text("Checked $completed of ${targets.size}", style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(progress = { completed.toFloat() / targets.size }, modifier = Modifier.fillMaxWidth())
            }
            notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.heightIn(max = if (usesTelevisionLayout()) 170.dp else 255.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                itemsIndexed(targets) { index, target ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(target.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(results[index], color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }, confirmButton = {
        DialogActionButton(enabled = !running && targets.isNotEmpty() && (automaticTitle || providerTest || query.isNotBlank()) &&
            (!series || (season.toIntOrNull() ?: -1) >= 0 && (episode.toIntOrNull() ?: 0) > 0),
            onClick = { run = DiagnosticInput(query.trim(), series, season.toIntOrNull() ?: 1, episode.toIntOrNull() ?: 1) },
            modifier = Modifier.tvFocusHighlight()) { Text("Start test") }
    }, dismissButton = {
        DialogActionButton(onClick = close) { Text(if (running) "Cancel" else "Close") }
    })
}
