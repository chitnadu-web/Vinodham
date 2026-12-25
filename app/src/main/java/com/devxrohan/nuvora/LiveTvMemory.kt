package com.devxrohan.nuvora

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray

/** Persists Live TV favorites and recently watched channels on-device, and shares the active channel list with the player drawer. */
internal object LiveTvMemory {
    private const val PREFS = "vinodham_live_memory"
    private const val KEY_FAVS = "favorites"
    private const val KEY_RECENT = "recent"
    private const val MAX_RECENT = 20

    var favoriteIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var recentIds by mutableStateOf<List<String>>(emptyList())
        private set
    var loadedChannels by mutableStateOf<List<LiveChannel>>(emptyList())
    var currentChannel by mutableStateOf<LiveChannel?>(null)

    private var initialized = false

    fun channelId(channel: LiveChannel): String = "${channel.source}|${channel.url}"

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        favoriteIds = p.getStringSet(KEY_FAVS, emptySet()).orEmpty().toSet()
        recentIds = parseJsonList(p.getString(KEY_RECENT, null))
    }

    fun isFavorite(channel: LiveChannel): Boolean = channelId(channel) in favoriteIds

    fun toggleFavorite(context: Context, channel: LiveChannel) {
        init(context)
        val id = channelId(channel)
        val next = if (id in favoriteIds) favoriteIds - id else favoriteIds + id
        favoriteIds = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY_FAVS, next).apply()
    }

    fun recordPlayed(context: Context, channel: LiveChannel) {
        init(context)
        currentChannel = channel
        val id = channelId(channel)
        val next = (listOf(id) + recentIds.filter { it != id }).take(MAX_RECENT)
        recentIds = next
        val arr = JSONArray()
        next.forEach { arr.put(it) }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RECENT, arr.toString()).apply()
    }

    private fun parseJsonList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }.getOrDefault(emptyList())
    }
}
