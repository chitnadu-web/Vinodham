package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal data class ProviderHomeReply(val rows: List<ProviderSection>, val failure: String? = null)

internal suspend fun collectProviderHome(
    sections: List<String>,
    publish: (List<ProviderSection>) -> Unit,
    sequentialDelayMs: Long?,
    fetch: suspend (String?) -> ProviderHomeReply,
): List<ProviderSection> = coroutineScope {
    val requests = sections.distinct().takeIf { it.isNotEmpty() } ?: listOf(null)
    val replies = arrayOfNulls<ProviderHomeReply>(requests.size)
    val slots = Semaphore(3)
    val updates = Mutex()
    var current = emptyList<ProviderSection>()
    suspend fun request(index: Int, section: String?) {
        val reply = slots.withPermit {
            try { fetch(section) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { ProviderHomeReply(emptyList(), providerFailureMessage(error)) }
        }
        updates.withLock {
            replies[index] = reply
            // Publish only a settled prefix so a late response cannot insert shelves above TV focus.
            val merged = replies.asSequence().takeWhile { it != null }.filterNotNull()
                .flatMap { it.rows.asSequence() }
                .groupBy(ProviderSection::name).map { (name, matches) ->
                    val distinctSources = matches.flatMap(ProviderSection::pageSources).distinctBy(SectionPageSource::key)
                    val hasNext = matches.any(ProviderSection::hasNext) || distinctSources.any(SectionPageSource::hasNext)
                    ProviderSection(
                        name = name,
                        titles = matches.flatMap(ProviderSection::titles).distinctBy(ProviderTitle::key),
                        id = matches.first().id,
                        requestSection = matches.firstNotNullOfOrNull(ProviderSection::requestSection),
                        hasNext = hasNext,
                        pageSources = distinctSources,
                    )
                }
            if (merged != current) {
                current = merged
                publish(current)
            }
        }
    }
    if (sequentialDelayMs != null) {
        requests.forEachIndexed { index, section ->
            if (index > 0) delay(sequentialDelayMs.coerceIn(0, 10_000))
            request(index, section)
        }
    } else {
        requests.mapIndexed { index, section -> launch { request(index, section) } }.joinAll()
    }
    if (current.isEmpty()) {
        replies.firstNotNullOfOrNull { it?.failure }?.let { throw ProviderHomeException(it) }
    }
    current
}
