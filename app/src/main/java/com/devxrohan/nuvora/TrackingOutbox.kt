package com.devxrohan.nuvora

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal enum class TrackingOperation(val maxAgeMs: Long) {
    Stop(3_600_000L), Watched(604_800_000L),
}

internal data class TrackingWrite(
    val key: String,
    val operation: TrackingOperation,
    val item: MediaItem,
    val progress: Double,
    val remaining: Set<Tracker>,
    val createdAt: Long,
    val dueAt: Long = createdAt,
    val attempts: Int = 0,
) {
    fun json() = JSONObject().put("key", key).put("op", operation.name)
        .put("item", JSONObject()
            .put("title", item.title).put("url", item.url).put("contentType", item.kind.name)
            .put("tmdbId", item.tmdbId).put("imdbId", item.imdbId)
            .put("syncData", JSONObject(item.syncData))
            .put("playbackSeason", item.playbackSeason).put("playbackEpisode", item.playbackEpisode))
        .put("progress", progress)
        .put("remaining", JSONArray(remaining.map(Tracker::name)))
        .put("created", createdAt).put("due", dueAt).put("attempts", attempts)

    fun retry(now: Long): TrackingWrite {
        val backoff = trackingRetryDelayMs(attempts)
        return copy(attempts = attempts + 1, dueAt = now + backoff)
    }

    fun isCurrent(now: Long): Boolean =
        remaining.isNotEmpty() && attempts < 20 && now - createdAt < operation.maxAgeMs

    companion object {
        fun from(data: JSONObject) = TrackingWrite(
            data.getString("key"), TrackingOperation.valueOf(data.getString("op")),
            data.getJSONObject("item").let { item ->
                val ids = item.optJSONObject("syncData")
                MediaItem(
                    title = item.getString("title"), url = item.getString("url"), posterUrl = "",
                    kind = MediaKind.from(item.text("contentType")),
                    tmdbId = item.number("tmdbId"), imdbId = item.text("imdbId"),
                    syncData = ids?.let { map ->
                        map.keys().asSequence().mapNotNull { key -> map.text(key)?.let { key to it } }.toMap()
                    }.orEmpty(),
                    playbackSeason = item.number("playbackSeason"), playbackEpisode = item.number("playbackEpisode"),
                )
            }, data.getDouble("progress"),
            data.getJSONArray("remaining").let { array ->
                (0 until array.length()).map { Tracker.valueOf(array.getString(it)) }.toSet()
            },
            data.getLong("created"), data.getLong("due"), data.getInt("attempts"),
        )
    }
}

internal class TrackingOutbox(context: Context) {
    private val store = context.getSharedPreferences("tracking_outbox", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    suspend fun enqueue(write: TrackingWrite) {
        mutate { events ->
            if (events.any { it.key == write.key }) events else (events + write).takeLast(100)
        }
        wake.trySend(Unit)
    }

    suspend fun run(send: suspend (TrackingWrite, Tracker) -> Boolean) {
        while (true) {
            val pending = mutate { it }.minByOrNull(TrackingWrite::dueAt)
            if (pending == null) {
                wake.receive()
                continue
            }
            val wait = pending.dueAt - System.currentTimeMillis()
            if (wait > 0) {
                withTimeoutOrNull(wait.coerceAtMost(120_000)) { wake.receive() }
                continue
            }
            for (tracker in pending.remaining) {
                val event = mutate { it }.firstOrNull { it.key == pending.key } ?: break
                if (tracker !in event.remaining) continue
                val delivered = try {
                    send(event, tracker)
                } catch (_: IOException) {
                    false
                }
                if (delivered) update(event.key) { it.copy(remaining = it.remaining - tracker) }
            }
            update(pending.key) { it.retry(System.currentTimeMillis()) }
        }
    }

    suspend fun drop(tracker: Tracker) {
        mutate { events -> events.map { it.copy(remaining = it.remaining - tracker) } }
    }

    private suspend fun update(key: String, change: (TrackingWrite) -> TrackingWrite) {
        mutate { events -> events.map { if (it.key == key) change(it) else it } }
    }

    private suspend fun mutate(change: (List<TrackingWrite>) -> List<TrackingWrite>): List<TrackingWrite> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val now = System.currentTimeMillis()
                val original = read()
                val updated = change(original.filter { it.isCurrent(now) }).filter { it.isCurrent(now) }
                if (updated != original &&
                    !store.edit().putString("events", JSONArray(updated.map(TrackingWrite::json)).toString()).commit()
                ) throw IOException("Could not save tracking outbox")
                updated
            }
        }

    private fun read(): List<TrackingWrite> {
        val events = runCatching { JSONArray(store.getString("events", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until events.length()).mapNotNull { i ->
            runCatching { TrackingWrite.from(events.getJSONObject(i)) }.getOrNull()
        }
    }
}
