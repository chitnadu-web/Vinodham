package com.devxrohan.nuvora

import java.util.Locale

internal val unsupportedTypes = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/x-mpegurl",
    "application/dash+xml", "text/html", "application/json")
private val headerName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
private val reservedHeaders = setOf("range", "if-range", "host", "content-length", "connection", "transfer-encoding", "accept-encoding")

internal fun downloadRequestHeaders(headers: Map<String, String>) = headers.filter { (name, value) ->
    name.matches(headerName) && name.lowercase(Locale.ROOT) !in reservedHeaders && '\r' !in value && '\n' !in value
}.withDefaultMediaUserAgent()
