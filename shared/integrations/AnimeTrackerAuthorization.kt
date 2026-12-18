package com.devxrohan.nuvora

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal data class MalAuthorization(val clientId: String, val verifier: String, val state: String) {
    val url: HttpUrl get() = "https://myanimelist.net/v1/oauth2/authorize".toHttpUrl().newBuilder()
        .addQueryParameter("response_type", "code").addQueryParameter("client_id", clientId)
        .addQueryParameter("code_challenge", verifier).addQueryParameter("code_challenge_method", "plain")
        .addQueryParameter("redirect_uri", malRedirect).addQueryParameter("state", state).build()

    fun code(address: String): String? {
        if (!isMalCallback(address)) return null
        val query = URI(address).rawQuery.orEmpty().split('&')
        fun field(key: String) = query.filter { it.substringBefore('=') == key }.singleOrNull()?.let {
            runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrNull()
        }
        if (field("error") != null) return null
        val returnedState = field("state") ?: return null
        if (!MessageDigest.isEqual(state.toByteArray(), returnedState.toByteArray())) return null
        return field("code")?.takeIf { it.length in 1..2048 && it.none(Char::isWhitespace) }
    }

    companion object {
        fun start(clientId: String): MalAuthorization {
            val random = SecureRandom()
            fun nonce(size: Int) = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(ByteArray(size).also(random::nextBytes))
            return MalAuthorization(clientId, nonce(48), nonce(24))
        }
    }
}

internal const val malRedirect = "http://localhost"

internal fun isMalCallback(address: String): Boolean {
    if (address.length > 8192) return false
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return uri.scheme == "http" && uri.rawAuthority == "localhost" &&
        (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawFragment == null
}

internal fun isMalSignInPage(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return uri.scheme.equals("https", true) && uri.host.equals("myanimelist.net", true) &&
        uri.userInfo == null && uri.port in listOf(-1, 443)
}

internal fun aniListPinUrl(clientId: String): String = "https://anilist.co/api/v2/oauth/authorize".toHttpUrl()
    .newBuilder().addQueryParameter("client_id", clientId).addQueryParameter("response_type", "token").build().toString()
