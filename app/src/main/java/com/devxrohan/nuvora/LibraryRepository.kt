package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal class LibraryRepository(context: Context) {
    private val preferences = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val bookmarks = MutableStateFlow(read())
    val items = bookmarks.asStateFlow()

    fun setBookmarked(item: MediaItem, saved: Boolean) {
        require(item.url.isNotBlank())
        preferences.edit().apply {
            if (saved) {
                val entry = JSONObject().put("savedAt", System.currentTimeMillis()).put("item", item.json())
                putString(item.url, entry.toString())
            } else remove(item.url)
        }.apply()
        bookmarks.value = read()
    }

    fun refreshBookmarkCategory(details: MediaItem) {
        val saved = bookmarks.value.firstOrNull { it.url == details.url } ?: return
        val category = CatalogSearchFilter.watchlistCategory(details)
        if (CatalogSearchFilter.watchlistCategory(saved) == category) return
        val entry = preferences.getString(details.url, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        val kind = if (category == CatalogSearchFilter.Shows) MediaKind.series else details.kind
        val rawType = details.syncData["providerContentType"]
            ?.takeUnless { category == CatalogSearchFilter.Shows && CatalogSearchFilter.Movies.accepts(MediaKind.movie, it) }
        val metadata = saved.syncData - "providerContentType"
        val updated = saved.copy(kind = kind, syncData = if (rawType == null) metadata else metadata + ("providerContentType" to rawType))
        preferences.edit().putString(details.url, entry.put("item", updated.json()).toString()).apply()
        bookmarks.value = read()
    }

    private fun read(): List<MediaItem> = preferences.all.values.mapNotNull { raw ->
        if (raw !is String) return@mapNotNull null
        runCatching {
            val value = JSONObject(raw)
            value.optLong("savedAt") to MediaItem.from(value.getJSONObject("item"))
        }.getOrNull()
    }.sortedByDescending { it.first }.map { it.second }
}
