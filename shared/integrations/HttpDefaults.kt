package com.devxrohan.nuvora

internal const val DefaultBrowserUserAgent =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private val mediaHeaderName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

internal fun Map<String, String>.validMediaRequestHeaders(): Map<String, String> =
    filter { (name, value) ->
        name.matches(mediaHeaderName) && value.all { it == '\t' || it in ' '..'~' }
    }

internal fun Map<String, String>.withDefaultMediaUserAgent(): Map<String, String> {
    val safe = validMediaRequestHeaders()
    return if (safe.keys.any { it.equals("User-Agent", ignoreCase = true) }) safe
    else safe + ("User-Agent" to DefaultBrowserUserAgent)
}
