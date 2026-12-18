package com.devxrohan.nuvora

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

internal fun publicExtensionPage(raw: String?): HttpUrl? = raw?.takeIf { it.length in 1..8192 }
    ?.toHttpUrlOrNull()?.takeIf { url ->
        val host = url.host.trimEnd('.')
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            host.contains('.') && host.any(Char::isLetter) &&
            !host.endsWith(".local", true) && !host.endsWith(".localhost", true)
    }

internal fun isPublicBrowserAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    val first = bytes[0].toInt() and 255
    val second = bytes[1].toInt() and 255
    return when (bytes.size) {
        4 -> first in 1..223 && !(first == 100 && second in 64..127) && !(first == 198 && second in 18..19)
        16 -> first in 0x20..0x3f
        else -> false
    }
}

internal fun HttpUrl.looksLikeHls(): Boolean {
    val path = encodedPath.lowercase()
    return path.endsWith(".m3u8") || path.endsWith(".m3u") ||
        encodedQuery.orEmpty().contains(".m3u8", ignoreCase = true)
}

internal fun HttpUrl.looksLikeDash(): Boolean =
    encodedPath.endsWith(".mpd", ignoreCase = true) || encodedQuery.orEmpty().contains(".mpd", ignoreCase = true)

internal fun isMediaVerificationResponse(header: (String) -> String?): Boolean =
    sequenceOf("CF-Mitigated", "X-Amzn-Waf-Action", "X-Vercel-Mitigated").any { name ->
        header(name)?.trim().equals("challenge", true)
    }

internal fun mediaMayExpireQuickly(url: String, headers: Map<String, String>): Boolean =
    url.toHttpUrlOrNull()?.encodedQuery != null ||
        headers.keys.any { it.equals("Authorization", true) || it.equals("Cookie", true) }
