package com.devxrohan.nuvora

import org.json.JSONArray

internal data class SetupRepository(
    val name: String,
    val url: String,
    val plugins: Set<String>,
    val icon: String?,
    val previews: List<SetupExtensionPreview>,
)

internal data class SetupExtensionPreview(val name: String, val icon: String)

internal fun parseSetupRepositories(json: String): List<SetupRepository> {
    val list = JSONArray(json)
    return List(list.length()) { index ->
        val repository = list.getJSONObject(index)
        val plugins = repository.getJSONArray("plugins")
        val previews = repository.getJSONArray("previews")
        SetupRepository(
            repository.getString("name"), repository.getString("url"),
            List(plugins.length(), plugins::getString).toSet(), repository.optString("icon").takeIf { it.isNotBlank() && !repository.isNull("icon") },
            List(previews.length()) { previewIndex ->
                val preview = previews.getJSONObject(previewIndex)
                SetupExtensionPreview(preview.getString("name"), preview.getString("url"))
            },
        )
    }
}
