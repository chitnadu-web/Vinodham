package com.devxrohan.nuvora

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal data class NuvioSourceProgress(
    val total: Int,
    val finished: Int = 0,
    val failed: Int = 0,
    val streams: List<StreamResult> = emptyList(),
    val verificationRequired: Int = 0,
) {
    val running: Boolean get() = finished < total

    fun emptyMessage(): String? = when {
        running || streams.isNotEmpty() -> null
        total == 0 -> "No enabled Nuvio scraper supports this title."
        verificationRequired == total -> "These Nuvio providers require verification."
        verificationRequired > 0 -> "Some Nuvio providers require verification. No sources were found."
        failed == total -> "All Nuvio scrapers failed to finish."
        failed > 0 -> "Some Nuvio scrapers failed. The others found no sources."
        else -> "The enabled Nuvio scrapers found no sources."
    }
}

internal fun normalizeNuvioType(type: String): String = when (type.trim().lowercase()) {
    "series", "show", "anime" -> "tv"
    "film" -> "movie"
    else -> type.trim().lowercase()
}

internal const val NUVIO_SCAN_WORKERS = 4

internal fun List<NuvioManifest>.sourceScrapers(kind: String): List<Pair<NuvioManifest, NuvioScraper>> =
    flatMap { repo ->
        repo.scrapers.filter { scraper -> scraper.android && scraper.enabled &&
            scraper.supportedTypes.any { type -> normalizeNuvioType(type) == normalizeNuvioType(kind) }
        }
            .map { repo to it }
    }

internal class NuvioVerificationBatch : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NuvioVerificationBatch>

    enum class Choice { Ask, OpenInOrder, CloseAll }
    @Volatile var choice = Choice.Ask
    val attemptedHosts = mutableSetOf<String>()
}

private data class ScraperResult(val streams: List<StreamResult>?, val verification: Boolean = false)

internal suspend fun <T> scanNuvioSources(
    plugins: List<T>,
    onProgress: (NuvioSourceProgress) -> Unit = {},
    resolve: suspend (T) -> List<StreamResult>,
): List<StreamResult> = coroutineScope {
    var progress = NuvioSourceProgress(plugins.size)
    onProgress(progress)
    if (plugins.isEmpty()) return@coroutineScope emptyList()

    val verification = currentCoroutineContext()[NuvioVerificationBatch] ?: NuvioVerificationBatch()
    val completed = Channel<ScraperResult>(capacity = NUVIO_SCAN_WORKERS)
    val queue = plugins.iterator()
    // Workers claim each scraper once. Only the consumer updates the sheet.
    val queueLock = Any()
    repeat(minOf(plugins.size, NUVIO_SCAN_WORKERS)) {
        launch(verification) {
            while (true) {
                val next = synchronized(queueLock) { if (queue.hasNext()) queue.next() else return@launch }
                val rows = try {
                    ScraperResult(supervisorScope { async { resolve(next) }.await() })
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    ScraperResult(null)
                } catch (failure: Exception) {
                    ScraperResult(null, failure is ProviderIssueException && failure.issue == ProviderIssue.Verification)
                }
                completed.send(rows)
            }
        }
    }

    val unique = LinkedHashMap<Triple<String, String, Map<String, String>>, StreamResult>()
    repeat(plugins.size) {
        val result = completed.receive()
        val previousSize = unique.size
        result.streams.orEmpty().forEach { stream -> unique.putIfAbsent(stream.sourceChoiceKey(), stream) }
        progress = progress.copy(
            finished = progress.finished + 1,
            failed = progress.failed + if (result.streams == null) 1 else 0,
            verificationRequired = progress.verificationRequired + if (result.verification) 1 else 0,
            streams = if (previousSize == unique.size) progress.streams else unique.values.toList(),
        )
        onProgress(progress)
    }
    progress.streams
}

/** A quick response can seed the chooser while other providers remain available to scan. */
internal suspend fun <T> firstPlayableProviderBatch(
    providers: List<T>,
    completed: MutableSet<T>,
    workers: Int,
    resolve: suspend (T) -> List<StreamResult>,
): List<StreamResult> = coroutineScope {
    val results = Channel<Pair<T, List<StreamResult>>>(workers)
    val permits = kotlinx.coroutines.sync.Semaphore(workers)
    val jobs = providers.mapIndexed { index, provider ->
        launch {
            if (index > 0) kotlinx.coroutines.delay(160L * minOf(index, workers - 1))
            permits.acquire()
            val sources = try {
                resolve(provider).filter(StreamResult::canPlayInApp)
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                emptyList()
            } catch (_: Exception) {
                emptyList()
            } finally {
                permits.release()
            }
            results.send(provider to sources)
        }
    }
    try {
        repeat(providers.size) {
            val (provider, sources) = results.receive()
            completed += provider
            if (sources.isNotEmpty()) return@coroutineScope sources
        }
        emptyList()
    } finally {
        jobs.forEach { it.cancel() }
    }
}

internal class ProviderScanSession(val scope: CoroutineScope, val forceRefresh: Boolean = false) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ProviderScanSession>
}

internal fun StreamResult.sourceChoiceKey() = Triple(addonOrigin ?: providerName, url, headers)

internal class ContinuousProviderScan {
    private data class Progress(val finished: Boolean, val streams: List<StreamResult>)
    private val state = MutableStateFlow(Progress(false, emptyList()))

    fun publish(streams: List<StreamResult>, finished: Boolean = false) {
        val next = streams.filter(StreamResult::canPlayInApp).distinctBy(StreamResult::sourceChoiceKey)
        state.value = Progress(finished, next)
    }

    fun finish() { state.value = state.value.copy(finished = true) }

    suspend fun first(): List<StreamResult> = state.first { it.finished || it.streams.isNotEmpty() }.streams

    suspend fun updates(emit: (List<StreamResult>) -> Unit) {
        state.onEach { emit(it.streams) }.first { it.finished }
    }
}

internal suspend fun startProviderScan(
    scan: suspend ((List<StreamResult>) -> Unit) -> List<StreamResult>,
): ContinuousProviderScan? {
    val session = currentCoroutineContext()[ProviderScanSession] ?: return null
    val result = ContinuousProviderScan()
    session.scope.launch(session) {
        try {
            val streams = scan { result.publish(it) }
            result.publish(streams, finished = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result.finish()
        }
    }
    return result
}
