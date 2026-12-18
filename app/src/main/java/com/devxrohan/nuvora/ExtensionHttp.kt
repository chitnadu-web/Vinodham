package com.devxrohan.nuvora

import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

internal const val NUVIO_CATALOG_MARKER = "nuvora-catalog"

internal class ExtensionHttp(private val useCatalogFallback: Boolean = false) {
    private data class ExplicitCookie(val origin: HttpUrl, val value: String)
    private val cookies = mutableListOf<Cookie>()
    private companion object {
        val baseClient = AppNetwork.builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
    private val client = baseClient.newBuilder()
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(this@ExtensionHttp.cookies) {
                    val jar = this@ExtensionHttp.cookies
                    cookies.forEach { cookie ->
                        jar.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                        if (cookie.expiresAt > System.currentTimeMillis()) jar.add(cookie)
                    }
                    jar.removeAll { it.expiresAt <= System.currentTimeMillis() }
                    while (jar.size > 256) jar.removeAt(0)
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
                cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
                cookies.filter { it.matches(url) }
            }
        })
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val explicit = request.tag(ExplicitCookie::class.java)
            val outgoing = if (explicit != null && request.url.host == explicit.origin.host &&
                request.url.scheme == explicit.origin.scheme && request.url.port == explicit.origin.port) {
                request.newBuilder().header("Cookie", explicit.value).build()
            } else request
            chain.proceed(outgoing)
        }
        .build()

    suspend fun fetch(message: JSONObject, deadline: Long): JSONObject {
        val safeToRetry = message.optString("method", "GET").equals("GET", true)
        var response = try {
            fetchOnce(message, deadline)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            if (!safeToRetry || deadline - SystemClock.elapsedRealtime() < 5_000 || failure !is java.net.SocketTimeoutException) throw failure
            delay(350)
            return fetchOnce(message, deadline)
        }
        if (safeToRetry && response.optInt("status") in setOf(502, 504, 522) &&
            !response.optBoolean("verificationRequired") && deadline - SystemClock.elapsedRealtime() >= 5_000) {
            delay(350)
            response = fetchOnce(message, deadline)
        }
        return response
    }

    private suspend fun fetchOnce(message: JSONObject, deadline: Long): JSONObject {
        val url = message.text("url")?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?: throw IOException("Invalid HTTP target")
        val left = deadline - SystemClock.elapsedRealtime()
        if (left <= 0) throw IOException("Extension request timed out")
        val method = message.optString("method", "GET").uppercase()
        val fallback = catalogFallbackAddress(url, method)
        val request = Request.Builder().url(fallback ?: url)
        val headers = message.optJSONObject("headers")
        headers?.keys()?.forEach { key ->
            val value = headers.optString(key)
            if (!key.equals("Accept-Encoding", true) && '\r' !in value && '\n' !in value &&
                (fallback == null || key.equals("Accept", true))) {
                request.header(key, value)
                if (key.equals("Cookie", true)) request.tag(ExplicitCookie::class.java, ExplicitCookie(url, value))
            }
        }
        if (headers?.keys()?.asSequence()?.none { it.equals("Accept", true) } != false) request.header("Accept", "*/*")
        require(method in listOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")) { "Unsupported HTTP method" }
        val contentType = headers?.keys()?.asSequence()?.firstOrNull { it.equals("Content-Type", true) }
            ?.let { headers.optString(it).toMediaTypeOrNull() }
        val body = if (method == "GET" || method == "HEAD") null
            else if (message.has("bodyBase64")) {
                val encoded = message.optString("bodyBase64")
                require(encoded.length <= 12 * 1024 * 1024) { "Extension request is too large" }
                Base64.decode(encoded, Base64.DEFAULT).toRequestBody(contentType)
            } else message.text("body").orEmpty().toRequestBody(contentType)
        val follow = message.optBoolean("follow", true)
        val requestClient = client.newBuilder().followRedirects(follow && fallback == null).followSslRedirects(false)
            .callTimeout(left.coerceAtMost(30_000), TimeUnit.MILLISECONDS)
            .build()
        return requestClient.read(request.method(method, body).build()) { response ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            val content = response.body.contentType()
            val binary = content != null && content.type != "text" &&
                !content.subtype.contains("json") && !content.subtype.contains("xml") &&
                content.subtype !in setOf("javascript", "x-javascript", "x-www-form-urlencoded")
            val media = content?.type in setOf("video", "audio", "image")
            val limit = if (media || binary) 1024 * 1024 else 8 * 1024 * 1024
            response.body.byteStream().use { input ->
                while (output.size() < limit) {
                    val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                if (!media && output.size() == limit && input.read() != -1) {
                    throw IOException("Extension response exceeds size limit")
                }
            }
            val responseHeaders = JSONObject()
            response.headers.names().forEach { key ->
                responseHeaders.put(key.lowercase(), response.headers.values(key).joinToString(", "))
            }
            val bytes = output.toByteArray()
            val type = response.header("Content-Type")
            val server = response.header("Server")
            val access = (if (shouldInspectAccessPage(response.code, type, server))
                sourceAccessFromBody(response.code, server, type, bytes.copyOf(minOf(bytes.size, 64 * 1024)))
                else null) ?: sourceAccessFromHeaders { response.header(it) }
            JSONObject().put("ok", response.isSuccessful).put("status", response.code)
                .put("verificationRequired", fallback == null && access == SourceAccess.Verification)
                .put("statusText", response.message).put("url", (if (fallback != null) url else response.request.url).toString())
                .put("redirected", response.priorResponse != null).put("headers", responseHeaders)
                .put("body", bytes.toString(Charsets.UTF_8))
                .apply {
                    if (binary) put("bodyBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
        }
    }

    private fun catalogFallbackAddress(url: HttpUrl, method: String): HttpUrl? {
        if (!useCatalogFallback || method != "GET" || !url.isHttps || url.host != "api.themoviedb.org" || url.port != 443) return null
        val segments = url.pathSegments
        if (segments.firstOrNull() != "3" || segments.size < 3) return null
        val path = segments.drop(1).joinToString("/")
        val publicMetadata = listOf(
            Regex("""(?:movie|tv)/\d+(?:/(?:external_ids|credits|alternative_titles|translations|images|videos|recommendations|similar|release_dates|content_ratings))?"""),
            Regex("""tv/\d+/season/\d+(?:/episode/\d+)?(?:/(?:external_ids|credits|images))?"""),
            Regex("""(?:search|discover)/(?:movie|tv|multi)"""),
            Regex("""find/tt\d+"""),
            Regex("""genre/(?:movie|tv)/list"""),
            Regex("""trending/(?:all|movie|tv)/(?:day|week)"""),
            Regex("""(?:movie|tv)/(?:popular|top_rated|now_playing|upcoming|on_the_air|airing_today)"""),
        )
        if (publicMetadata.none { it.matches(path) }) return null
        val base = publicExtensionPage(BuildConfig.TMDB_FALLBACK_URL) ?: return null
        val result = base.newBuilder()
        segments.drop(1).forEach(result::addPathSegment)
        for (name in url.queryParameterNames) {
            if (name !in setOf("language", "page", "query", "append_to_response", "external_source",
                    "include_adult", "include_image_language", "region", "year", "first_air_date_year",
                    "sort_by", "with_genres", "with_original_language", "vote_count.gte", "vote_average.gte")) continue
            url.queryParameterValues(name).forEach { value -> result.addQueryParameter(name, value) }
        }
        return result.build()
    }

}
