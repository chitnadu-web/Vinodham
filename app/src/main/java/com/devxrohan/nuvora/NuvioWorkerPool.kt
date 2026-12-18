package com.devxrohan.nuvora

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class NuvioWorkerPool(
    capacity: Int = NUVIO_SCAN_WORKERS,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val slots = Semaphore(capacity.coerceAtLeast(1))

    suspend fun <T> run(work: suspend () -> T): T =
        slots.withPermit { withContext(dispatcher) { work() } }
}
