package com.devxrohan.nuvora

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

private const val MaxSearchHistory = 50

internal class SearchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val recent = MutableStateFlow(read())
    val items = recent.asStateFlow()

    private val providerOrder = MutableStateFlow(readProviderOrder("global"))
    private val addonOrder = MutableStateFlow(readProviderOrder("addons"))

    fun providerOrder(addons: Boolean = false) = (if (addons) addonOrder else providerOrder).asStateFlow()

    fun setProviderOrder(keys: List<String>, addons: Boolean = false) {
        val order = keys.distinct()
        preferences.edit().putString(orderKey(if (addons) "addons" else "global"), JSONArray(order).toString()).apply()
        (if (addons) addonOrder else providerOrder).value = order
    }

    private fun orderKey(scope: String) = "search_provider_order_$scope"

    private fun readProviderOrder(scope: String): List<String> = runCatching {
        val array = JSONArray(preferences.getString(orderKey(scope), "[]"))
        (0 until array.length()).mapNotNull { array.opt(it) as? String }
    }.getOrDefault(emptyList())

    fun record(text: String) {
        val query = text.trim()
        if (query.isEmpty()) return
        val folded = foldForSearch(query)
        save((listOf(query) + recent.value.filterNot { foldForSearch(it) == folded }).take(MaxSearchHistory))
    }

    fun remove(query: String) {
        val folded = foldForSearch(query.trim())
        save(recent.value.filterNot { foldForSearch(it) == folded })
    }
    fun clear() = save(emptyList())

    private fun save(queries: List<String>) {
        if (queries == recent.value) return
        preferences.edit().putString("search_history", JSONArray(queries).toString()).apply()
        recent.value = queries
    }

    private fun read(): List<String> = runCatching {
        val raw = JSONArray(preferences.getString("search_history", "[]"))
        (0 until minOf(raw.length(), MaxSearchHistory)).mapNotNull { (raw.opt(it) as? String)?.takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())
}
