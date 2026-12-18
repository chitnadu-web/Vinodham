package com.devxrohan.nuvora

import okhttp3.HttpUrl

internal enum class SourceAccess { Verification, Blocked }

internal fun sourceAccessFromHeaders(header: (String) -> String?): SourceAccess? =
    SourceAccess.Verification.takeIf { isMediaVerificationResponse(header) }

internal fun shouldInspectAccessPage(status: Int, type: String?, server: String?): Boolean {
    if (!mayBeSourcePage(type)) return false
    if (status == 200 || status == 206) return true
    return status in setOf(403, 429, 503) &&
        (server?.contains("cloudflare", true) == true || server?.contains("ddos-guard", true) == true)
}

internal fun sourceAccessFromBody(status: Int, server: String?, type: String?, prefix: ByteArray): SourceAccess? {
    if (!shouldInspectAccessPage(status, type, server) || prefix.isEmpty()) return null
    val text = prefix.decodeToString()
    if (text.contains("sorry, you have been blocked", true) ||
        text.contains("attention required! | cloudflare", true) || text.contains("cf-error-details", true)) {
        return SourceAccess.Blocked
    }
    if (sequenceOf("_cf_chl_opt", "/cdn-cgi/challenge-platform/h/", "<title>Just a moment...</title>")
            .any { text.contains(it, true) } ||
        text.contains("ddos-guard", true) && text.contains("check.ddos-guard.net", true)) return SourceAccess.Verification
    return null
}

internal fun sourceSite(url: HttpUrl): String =
    runCatching { url.topPrivateDomain() }.getOrNull() ?: url.host

internal fun sourceAccessMessage(access: SourceAccess, site: String?): String {
    val domain = site?.let { "$it " } ?: "This site "
    return when (access) {
        SourceAccess.Verification -> domain + "requires verification. Complete it with the provider, then retry."
        SourceAccess.Blocked -> domain + "denied access to this source."
    }
}
