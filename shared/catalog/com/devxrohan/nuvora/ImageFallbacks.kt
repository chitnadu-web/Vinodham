package com.devxrohan.nuvora

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun artworkUrl(value: String?, tmdbSize: String): String? {
    val path = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (path.startsWith('/') && !path.startsWith("//")) return "https://image.tmdb.org/t/p/$tmdbSize$path"
    val address = if (path.startsWith("//")) "https:$path" else path
    return address.toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        ?.let { if (it.isHttps) it else it.newBuilder().scheme("https").build() }
        ?.let { url ->
            if (url.host == "image.tmdb.org" && url.pathSegments.size == 4 &&
                url.pathSegments.take(2) == listOf("t", "p") && url.encodedQuery == null
            ) url.newBuilder().setPathSegment(2, tmdbSize).build().toString()
            else url.toString()
        }
}
