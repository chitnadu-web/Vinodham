package com.devxrohan.nuvora

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal fun nuvioManifestAddress(input: String): HttpUrl? {
    val url = input.trim().toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty()
    } ?: return null
    if (url.pathSegments.last().endsWith(".json", ignoreCase = true)) return url
    return url.newBuilder().addPathSegment("manifest.json").build()
}

internal fun parseNuvioManifest(payload: String, address: HttpUrl): JSONObject {
    val tokens = JSONTokener(payload)
    val manifest = when (val root = tokens.nextValue()) {
        is JSONObject -> root
        is JSONArray -> {
            val name = if (address.host == "raw.githubusercontent.com") address.pathSegments.getOrNull(1) else null
            JSONObject().put("name", name ?: address.host).put("version", "0.0.0").put("scrapers", root)
        }
        else -> throw IllegalArgumentException("Not a valid Nuvio plugin manifest")
    }
    require(tokens.nextClean() == '\u0000' &&
        manifest.optString("name").isNotBlank() && manifest.optString("version").isNotBlank() &&
        manifest.optJSONArray("scrapers")?.length()?.let { it > 0 } == true
    ) { "Not a valid Nuvio plugin manifest" }
    return manifest
}

internal fun JSONObject.supportsNuvioPlatform(vararg tags: String): Boolean {
    val allowed = optJSONArray("supportedPlatforms").manifestValues()
    val denied = optJSONArray("disabledPlatforms").manifestValues()
    return (allowed.isEmpty() || tags.any { tag -> allowed.any { it.equals(tag, ignoreCase = true) } }) &&
        tags.none { tag -> denied.any { it.equals(tag, ignoreCase = true) } }
}

internal fun JSONArray?.manifestValues(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }

internal fun JSONObject.stremioRequestTypes(resource: String, type: String, id: String): List<String> {
    val definitions = optJSONArray("resources") ?: return emptyList()
    val definition = (0 until definitions.length()).asSequence().map { definitions.opt(it) }.firstOrNull {
        it == resource || (it as? JSONObject)?.optString("name") == resource
    } ?: return emptyList()
    val scope = definition as? JSONObject ?: this
    val prefixes = scope.optJSONArray("idPrefixes").manifestValues()
    if (prefixes.isNotEmpty() && prefixes.none { id.startsWith(it) }) return emptyList()

    val preferred = type.trim().lowercase().ifEmpty { "movie" }
    val aliases = when (preferred) {
        "series", "tv", "show" -> listOf("series", "tv", "show")
        "movie", "film" -> listOf("movie", "film")
        "other" -> listOf("movie", "series")
        else -> emptyList()
    }
    val types = scope.optJSONArray("types")
    // Some older manifests omit the array. Try the exact type in that case.
    if (types == null) return listOf(preferred)
    val declared = types.manifestValues()
    return (listOf(preferred) + aliases).distinct().filter { candidate ->
        declared.any { it.equals(candidate, ignoreCase = true) }
    }
}
