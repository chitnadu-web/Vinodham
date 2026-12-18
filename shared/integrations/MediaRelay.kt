package com.devxrohan.nuvora

import okhttp3.Request
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class RelayRequest(val head: Boolean, val range: String?, val target: String = "")

private val singleRange = Regex("bytes=(?:[0-9]{1,19}-[0-9]{0,19}|-[0-9]{1,19})")

internal fun relayRequest(line: String, headers: Map<String, String>, path: String, port: Int, children: Boolean = false): RelayRequest? {
    if (headers["host"] != "127.0.0.1:$port" ||
        headers.keys.any { it in setOf("origin", "sec-fetch-site", "transfer-encoding", "content-length") }) return null
    val parts = line.split(' ')
    if (parts.size != 3 || parts[0] !in setOf("GET", "HEAD") ||
        (if (children) !parts[1].startsWith("$path/") else parts[1] != path) ||
        parts[2] !in setOf("HTTP/1.0", "HTTP/1.1")) return null
    val range = headers["range"]
    if (range != null && !singleRange.matches(range)) return null
    return RelayRequest(parts[0] == "HEAD", range, parts[1])
}

internal class MediaRelay(
    private val upstream: HttpUrl,
    private val upstreamMime: String?,
    private val upstreamHeaders: Map<String, String>,
    private val segmentClient: OkHttpClient = networkClient,
    private val onInvalidRequest: () -> Unit = {},
) : Closeable {
    private val adaptive = upstreamMime != null
    private val client = networkClient
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val calls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private val workers = ThreadPoolExecutor(0, if (adaptive) 6 else 2, 20L, TimeUnit.SECONDS, SynchronousQueue())
    private val token = ByteArray(24).also(SecureRandom()::nextBytes)
    private val path = "/media/" + Base64.getUrlEncoder().withoutPadding().encodeToString(token)
    private val localRoot = "http://127.0.0.1:" + server.localPort + path
    val url = if (adaptive) localUrl(upstream) else localRoot

    private fun localUrl(target: HttpUrl): String =
        localRoot + target.encodedPath + (target.encodedQuery?.let { "?$it" } ?: "")

    private fun targetOf(request: RelayRequest): HttpUrl {
        if (!adaptive) return upstream
        val target = request.target.removePrefix(path)
        return upstream.newBuilder().encodedPath(target.substringBefore('?'))
            .encodedQuery(target.substringAfter('?', "").takeIf { '?' in target }).build()
    }

    private fun rewriteAddress(base: HttpUrl, value: String): String {
        if (value.contains('$') || value.startsWith("data:", ignoreCase = true)) return value
        val resolved = base.resolve(value) ?: return value
        if (resolved.scheme != upstream.scheme || resolved.host != upstream.host || resolved.port != upstream.port) return value
        return localUrl(resolved)
    }

    init {
        Thread(::listen, "Nuvora media relay").apply { isDaemon = true }.start()
    }

    private fun listen() {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: java.io.IOException) { break }
            sockets.add(socket)
            try {
                workers.execute {
                    try { socket.use(::handle) }
                    catch (_: java.io.IOException) { }
                    catch (_: IllegalArgumentException) { onInvalidRequest() }
                    finally { sockets.remove(socket) }
                }
            } catch (_: RejectedExecutionException) {
                sockets.remove(socket)
                runCatching(socket::close)
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 1500
        val input = BufferedInputStream(socket.getInputStream())
        val line = readLine(input) ?: return
        val headers = linkedMapOf<String, String>()
        var ended = false
        repeat(24) {
            if (ended) return@repeat
            val header = readLine(input) ?: return
            if (header.isEmpty()) {
                ended = true
            } else {
                val key = header.substringBefore(':').lowercase()
                if (':' !in header || !key.matches(Regex("[a-z0-9-]+")) ||
                    headers.put(key, header.substringAfter(':').trim()) != null) return
            }
        }
        val request = if (ended) relayRequest(line, headers, path, server.localPort, children = adaptive) else null
        val out = socket.getOutputStream()
        if (request == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val target = targetOf(request)
        val manifest = adaptive && (target.looksLikeHls() || target.looksLikeDash() || target == upstream && upstreamMime != null)
        val transport = if (!manifest && !request.head && request.range == null && target != upstream) segmentClient else client
        val call = transport.newCall(Request.Builder().url(target).apply {
            upstreamHeaders.forEach { (name, value) -> header(name, value) }
            header("Accept-Encoding", "identity")
            if (!manifest) request.range?.let { header("Range", it) }
            if (request.head) head()
        }.build())
        calls.add(call)
        try {
            if (server.isClosed) return
            call.execute().use { response ->
                val status = when (response.code) {
                    200 -> "200 OK"
                    206 -> "206 Partial Content"
                    416 -> "416 Range Not Satisfiable"
                    else -> null
                }
                val type = response.header("Content-Type")?.substringBefore(';')?.trim()
                val encoded = response.header("Content-Encoding")?.equals("identity", true) == false
                val adaptiveMedia = adaptive && (manifest || type?.lowercase() in adaptiveTypes)
                if (status == null || encoded || isMediaVerificationResponse(response::header) ||
                    response.code != 416 && !adaptiveMedia && type != null && !type.startsWith("video/", true) &&
                    !type.startsWith("audio/", true) && !type.equals("application/octet-stream", true)) {
                    out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return
                }
                if (manifest && !request.head && response.code == 200) {
                    val body = response.body.source()
                    if (body.request(2L * 1024 * 1024 + 1)) return
                    val original = body.readUtf8()
                    val hls = target.looksLikeHls() || target == upstream && upstreamMime == "application/x-mpegURL"
                    if (hls && !original.trimStart().startsWith("#EXTM3U") ||
                        !hls && !original.contains("<MPD", ignoreCase = true)) return
                    val playlist = if (hls) original.lineSequence().joinToString("\n") { line ->
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) line
                        else if (trimmed.startsWith('#')) hlsUri.replace(line) { match ->
                            "URI=\"" + rewriteAddress(target, match.groupValues[1]) + "\""
                        }
                        else rewriteAddress(target, trimmed)
                    } else dashRoot.replace(original) { match ->
                        val replacement = rewriteAddress(target, match.groupValues[2].replace("&amp;", "&"))
                        match.groupValues[1] + replacement.replace("&", "&amp;")
                    }
                    val data = playlist.toByteArray(Charsets.UTF_8)
                    val mime = if (hls) "application/vnd.apple.mpegurl" else "application/dash+xml"
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(data)
                    return
                }
                val head = buildString {
                    append("HTTP/1.1 ").append(status).append("\r\nConnection: close\r\nCache-Control: no-store\r\n")
                    for (key in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) {
                        val value = response.header(key) ?: continue
                        if (value.length <= 256 && value.all { it in ' '..'~' }) {
                            append(key).append(": ").append(value).append("\r\n")
                        }
                    }
                    append("\r\n")
                }
                out.write(head.toByteArray(Charsets.US_ASCII))
                if (!request.head) response.body.byteStream().copyTo(out, 32 * 1024)
                out.flush()
            }
        } finally {
            calls.remove(call)
        }
    }

    override fun close() {
        runCatching(server::close)
        calls.forEach { it.cancel() }
        workers.shutdownNow()
        sockets.forEach { runCatching(it::close) }
    }

    companion object {
        private val adaptiveTypes = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml",
            "application/mp4", "application/ttml+xml", "text/vtt", "binary/octet-stream")
        private val hlsUri = Regex("""URI="([^"]+)"""")
        private val dashRoot = Regex("""(<BaseURL(?:\s[^>]*)?>|(?:media|initialization|sourceURL)=")(https?://[^"<]+|/[^"<]+)""")
        internal val networkClient by lazy {
            NetworkResolver.builder().dns { host ->
                NetworkResolver.lookup(host).takeIf { it.isNotEmpty() && it.all(::isPublicBrowserAddress) }
                    ?: throw UnknownHostException("Non-public media address")
            }.proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS).build()
        }

        private fun readLine(input: InputStream): String? {
            val line = StringBuilder()
            repeat(2048) {
                when (val char = input.read()) {
                    13 -> return if (input.read() == 10) line.toString() else null
                    in 32..126 -> line.append(char.toChar())
                    else -> return null
                }
            }
            return null
        }
    }
}

internal fun mediaSegmentClient(cacheDirectory: java.io.File, unsignedOnly: Boolean = false): OkHttpClient = MediaRelay.networkClient.newBuilder()
    .cache(okhttp3.Cache(cacheDirectory, 128L * 1024 * 1024))
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        val contentType = response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
        val size = response.header("Content-Length")?.toLongOrNull()
        val publicMedia = !unsignedOnly || run {
            val request = response.request
            request.url.encodedQuery == null && request.header("Authorization") == null && request.header("Cookie") == null &&
                (response.code == 304 || contentType.startsWith("video/") || contentType.startsWith("audio/") ||
                    request.url.encodedPath.substringAfterLast('.').lowercase() in setOf("ts", "m4s", "mp4", "m4a", "aac", "webm"))
        }
        val cacheable = publicMedia && response.code == 200 && response.header("Set-Cookie") == null &&
            size != null && size in 1..(24L * 1024 * 1024) &&
            (contentType.startsWith("video/") || contentType.startsWith("audio/") ||
                contentType in setOf("application/mp4", "application/octet-stream", "binary/octet-stream"))
        if (cacheable || unsignedOnly && publicMedia && response.code == 304) response
        else response.newBuilder().header("Cache-Control", "no-store").build()
    }.build()
