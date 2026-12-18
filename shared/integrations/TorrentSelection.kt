package com.devxrohan.nuvora

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal data class TorrentSelection(val infoHash: String, val fileIndex: Int?) {
    companion object {
        fun fromMagnet(address: String): TorrentSelection? {
            if (!address.startsWith("magnet:?", ignoreCase = true) || address.length > 16_384) return null
            val parameters = address.substringAfter('?').substringBefore('#').split('&')
                .mapNotNull { part ->
                    val key = part.substringBefore('=')
                    if (key !in setOf("xt", "so")) return@mapNotNull null
                    val value = runCatching { URLDecoder.decode(part.substringAfter('=', ""), Charsets.UTF_8.name()) }
                        .getOrNull() ?: return@mapNotNull null
                    key to value
                }
            val hashes = parameters.asSequence().filter { it.first == "xt" }
                .mapNotNull { (_, value) ->
                    val prefix = "urn:btih:"
                    if (value.startsWith(prefix, ignoreCase = true)) normalizeTorrentInfoHash(value.drop(prefix.length))
                    else null
                }.distinct().toList()
            val hash = hashes.singleOrNull() ?: return null
            val selections = parameters.filter { it.first == "so" }
            if (selections.size > 1) return null
            val index = selections.singleOrNull()?.second?.let { value ->
                value.substringBefore(',').substringBefore('-')
                    .toIntOrNull()?.takeIf { it >= 0 } ?: return null
            }
            return TorrentSelection(hash, index)
        }
    }
}

private val hexadecimalInfoHash = Regex("[0-9a-fA-F]{40}")
private const val base32Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

internal fun normalizeTorrentInfoHash(value: String): String? {
    if (hexadecimalInfoHash.matches(value)) return value.lowercase(Locale.ROOT)
    if (value.length != 32) return null
    val result = ByteArray(20)
    var written = 0
    var pendingBits = 0
    var pending = 0
    for (char in value) {
        val digit = base32Alphabet.indexOf(char.uppercaseChar())
        if (digit < 0) return null
        pending = (pending shl 5) or digit
        pendingBits += 5
        if (pendingBits >= 8) {
            pendingBits -= 8
            result[written++] = (pending shr pendingBits).toByte()
            pending = pending and ((1 shl pendingBits) - 1)
        }
    }
    return result.torrentHex()
}

internal fun isTorrentAddress(address: String): Boolean {
    if (address.startsWith("magnet:", ignoreCase = true)) return true
    val path = runCatching { URI(address).path }.getOrNull() ?: address.substringBefore('?').substringBefore('#')
    return path.endsWith(".torrent", ignoreCase = true)
}

internal fun ByteArray.torrentHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
