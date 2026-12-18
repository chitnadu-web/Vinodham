package com.devxrohan.nuvora

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext

/** Concurrent callers await the same request. Leaving cancels work once nobody needs it. */
internal class RequestCoalescer<K, V> {
    private class Request<V>(val task: Deferred<V>, var waiters: Int = 0)
    private val requests = mutableMapOf<K, Request<V>>()

    suspend fun await(key: K, load: suspend () -> V): V {
        val context = currentCoroutineContext()
        val request = synchronized(requests) {
            requests.getOrPut(key) {
                Request(CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) { load() })
            }.also { it.waiters++ }
        }
        try {
            return request.task.await()
        } finally {
            synchronized(requests) {
                if (--request.waiters == 0) {
                    requests.remove(key)
                    request.task.cancel()
                }
            }
        }
    }
}
