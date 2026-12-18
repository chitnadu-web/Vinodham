package com.devxrohan.nuvora

import dev.devxrohan.cs3engine.android.ProviderEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal class ExtensionBrowserRequests(private val engine: ProviderEngine) {
    private val slots = Semaphore(2)
    private val client = AppNetwork.builder().dns { host ->
        val answers = AppNetwork.lookup(host)
        if (answers.isEmpty() || answers.any { !isPublicBrowserAddress(it) }) throw UnknownHostException("Non-public browser address")
        answers
    }.proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()

    suspend fun respond(event: JSONObject) {
        val id = event.optLong("rid", -1).takeIf { it > 0 } ?: return
        val op = event.text("op")
        if (op in setOf("page", "navigate", "closePage")) return
        try {
            if (op == "resolve" && slots.tryAcquire()) {
                try {
                    val timeout = event.optLong("timeoutMs", 5000).coerceIn(250, 6500)
                    withTimeoutOrNull(timeout) { resolve(id, event) }
                } finally {
                    slots.release()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A provider still receives a terminal response if a page could not be opened.
        } finally {
            withContext(NonCancellable) {
                withTimeoutOrNull(1000) {
                    try { engine.call("webReply", JSONObject().put("rid", id)) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { }
                }
            }
        }
    }

    private suspend fun resolve(id: Long, event: JSONObject) {
        val address = publicExtensionPage(event.text("url")) ?: return
        val visited = hashSetOf<HttpUrl>()
        var page = address
        val media = run {
            repeat(3) {
                if (!visited.add(page)) return
                when (val reply = getPage(page)) {
                    is ResolverReply.Move -> page = reply.address
                    is ResolverReply.Media -> return@run reply.urls
                }
            }
            emptyList()
        }
        for (url in media) {
            val captured = engine.call("webCaptured", JSONObject().put("rid", id).put("url", url).put("method", "GET"))
            if (captured == true) break
        }
    }

    private sealed interface ResolverReply {
        data class Move(val address: HttpUrl) : ResolverReply
        data class Media(val urls: List<String> = emptyList()) : ResolverReply
    }

    private suspend fun getPage(address: HttpUrl): ResolverReply {
        val request = Request.Builder().url(address).header("Accept", "text/html, application/xhtml+xml, */*").build()
        return client.read(request) { response ->
            if (sourceAccessFromHeaders { response.header(it) } != null) return@read ResolverReply.Media()
            val moved = sameOriginPageMove(address, response.code, response.header("Location"))
            if (moved != null) return@read ResolverReply.Move(moved)
            if (!response.isSuccessful) return@read ResolverReply.Media()
            val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (type.startsWith("video/") || type.startsWith("audio/") ||
                type in setOf("application/dash+xml", "application/vnd.apple.mpegurl", "application/x-mpegurl")) {
                return@read ResolverReply.Media(listOf(address.toString()))
            }
            if (type.isNotEmpty() && type !in setOf("text/html", "application/xhtml+xml")) return@read ResolverReply.Media()
            val source = response.body.source()
            source.request(262_145L)
            if (source.buffer.size > 262_144L) return@read ResolverReply.Media()
            val bytes = source.readByteArray()
            if (sourceAccessFromBody(response.code, response.header("Server"), type, bytes) != null) return@read ResolverReply.Media()
            ResolverReply.Media(extensionPageMedia(address, bytes.decodeToString()))
        }
    }
}

internal fun sameOriginPageMove(address: HttpUrl, code: Int, location: String?): HttpUrl? {
    if (code !in setOf(301, 302, 303, 307, 308) || location.isNullOrBlank() || location.length > 8192) return null
    val next = address.resolve(location) ?: return null
    if (!next.isHttps || next.host != address.host || next.port != address.port ||
        next.username.isNotEmpty() || next.password.isNotEmpty()) return null
    return next.newBuilder().fragment(null).build()
}

internal fun extensionPageMedia(origin: HttpUrl, html: String): List<String> {
    val page = Jsoup.parse(html)
    return page.select("video[src], audio[src], video source[src], audio source[src]").asSequence()
        .mapNotNull { node ->
            val raw = node.attr("src").trim().takeIf { it.length in 1..8192 } ?: return@mapNotNull null
            val address = origin.resolve(raw) ?: return@mapNotNull null
            address.takeIf { it.scheme == origin.scheme && it.host == origin.host && it.port == origin.port &&
                it.username.isEmpty() && it.password.isEmpty() }?.newBuilder()?.fragment(null)?.build()?.toString()
        }.distinct().take(12).toList()
}
