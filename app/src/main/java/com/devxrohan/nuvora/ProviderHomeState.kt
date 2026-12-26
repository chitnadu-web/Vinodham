package com.devxrohan.nuvora

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

internal sealed interface ProviderHomeState {
    val rows: List<ProviderSection>

    data class Loading(override val rows: List<ProviderSection> = emptyList()) : ProviderHomeState
    data object NoProvider : ProviderHomeState { override val rows = emptyList<ProviderSection>() }
    data class Ready(override val rows: List<ProviderSection>) : ProviderHomeState
    data class Failed(val message: String, override val rows: List<ProviderSection>) : ProviderHomeState
}

internal suspend fun loadProviderHome(
    provider: ProviderRef,
    cached: List<ProviderSection>,
    lastPublished: () -> List<ProviderSection> = { cached },
    load: suspend (ProviderRef) -> List<ProviderSection>,
): ProviderHomeState = try {
    val result = load(provider)
    ProviderHomeState.Ready(result.ifEmpty { cached })
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    ProviderHomeState.Failed(providerFailureMessage(error), lastPublished())
}

internal class ProviderHomeCache(
    private val clock: () -> Long,
    private val ttlMs: Long = 120_000,
    private val storage: SharedPreferences? = null,
    private val versionOf: (ProviderRef) -> Long = { it.file.lastModified() },
) {
    private data class Entry(val modifiedMs: Long, val writtenMs: Long, val rows: List<ProviderSection>)
    private val entries = LinkedHashMap<String, Entry>(8, 0.75f, true)

    @Synchronized
    fun read(provider: ProviderRef, allowStale: Boolean = false): List<ProviderSection>? {
        val entry = entries[provider.key] ?: readDisk(provider) ?: return null
        if (entry.modifiedMs != versionOf(provider)) return null
        return entry.rows.takeIf { allowStale || clock() - entry.writtenMs in 0L until ttlMs }
    }

    @Synchronized
    fun write(provider: ProviderRef, rows: List<ProviderSection>, modifiedMs: Long = versionOf(provider)) {
        if (rows.isEmpty() || modifiedMs != versionOf(provider)) return
        val entry = Entry(modifiedMs, clock(), rows)
        entries[provider.key] = entry
        if (entries.size > 8) entries.remove(entries.keys.first())
        val disk = storage ?: return
        val limited = JSONArray()
        rows.take(24).forEach { row ->
            val titles = JSONArray()
            row.titles.take(30).forEach { title ->
                titles.put(JSONObject().put("name", title.name).put("url", title.url)
                    .put("poster", title.poster).put("posterHeaders", JSONObject(title.posterHeaders)).put("kind", title.kind.name).put("year", title.year).put("contentType", title.contentType))
            }
            limited.put(
                JSONObject()
                    .put("id", row.id)
                    .put("name", row.name)
                    .put("requestSection", row.requestSection)
                    .put("hasNext", row.hasNext)
                    .put("titles", titles),
            )
        }
        val record = JSONObject().put("modified", modifiedMs).put("at", entry.writtenMs).put("rows", limited).put("schema", 3).toString()
        if (record.length > 512 * 1024) return
        val editor = disk.edit()
        val existing = disk.all
        if (existing.size >= 8 && provider.key !in existing) {
            existing.minByOrNull { (_, value) ->
                runCatching { JSONObject(value as String).optLong("at") }.getOrDefault(0L)
            }?.let { editor.remove(it.key) }
        }
        editor.putString(provider.key, record).apply()
    }

    private fun readDisk(provider: ProviderRef): Entry? = runCatching {
        val raw = storage?.getString(provider.key, null) ?: return null
        val json = JSONObject(raw)
        val modified = json.optLong("modified")
        val written = json.optLong("at")
        if (json.optInt("schema") != 3) return null
        if (modified != versionOf(provider) || clock() - written !in 0..86_400_000L) return null
        val rows = json.objects("rows").map { row ->
            val name = row.getString("name")
            val reqSection = row.text("requestSection")
            val hasNext = row.optBoolean("hasNext", false)
            ProviderSection(
                name = name,
                titles = row.objects("titles").map { title ->
                    ProviderTitle(provider, title.getString("name"), title.getString("url"), title.text("poster"),
                        MediaKind.from(title.text("kind")), title.optInt("year").takeIf { it > 0 }, title.text("contentType"),
                        title.stringMap("posterHeaders"))
                },
                id = row.getString("id"),
                requestSection = reqSection,
                hasNext = hasNext,
                pageSources = listOf(SectionPageSource(provider, reqSection, name, hasNext)),
            )
        }
        Entry(modified, written, rows).takeIf { rows.isNotEmpty() }
    }.getOrNull()
}
