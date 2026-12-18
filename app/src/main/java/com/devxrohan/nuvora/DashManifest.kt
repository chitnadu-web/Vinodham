package com.devxrohan.nuvora

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.StringReader
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory

private const val DashMaxBytes = 2L * 1024 * 1024
private val dashClient by lazy { AppNetwork.builder().callTimeout(8, TimeUnit.SECONDS).followRedirects(false).build() }

internal suspend fun readDashManifest(stream: StreamResult): AdaptiveManifestInfo? {
    var url = stream.url.toHttpUrlOrNull()?.takeIf { stream.adaptiveMimeType() == "application/dash+xml" && it.username.isEmpty() && it.password.isEmpty() }
        ?: return null
    val original = url
    repeat(4) {
        val headers = if (url.scheme == original.scheme && url.host == original.host && url.port == original.port)
            stream.headers else stream.headers.filterKeys { it.equals("User-Agent", ignoreCase = true) }
        val response = try {
            val request = Request.Builder().url(url).apply {
                headers.withDefaultMediaUserAgent().forEach { (name, value) -> header(name, value) }
            }.build()
            dashClient.read(request) { reply ->
                when {
                    reply.code in setOf(301, 302, 303, 307, 308) -> reply.header("Location")?.let(url::resolve)
                    !reply.isSuccessful || reply.body.contentLength() > DashMaxBytes -> null
                    reply.body.source().request(DashMaxBytes + 1) -> null
                    else -> parseDashManifest(reply.body.source().readUtf8())
                }
            }
        } catch (_: IOException) { return null }
        catch (_: IllegalArgumentException) { return null }

        when (response) {
            is AdaptiveManifestInfo -> return response
            is HttpUrl -> {
                if (response.username.isNotEmpty() || response.password.isNotEmpty() ||
                    url.isHttps && !response.isHttps
                ) return null
                url = response
            }
            else -> return null
        }
    }
    return null
}

internal fun parseDashManifest(xml: String): AdaptiveManifestInfo? {
    if (xml.length > DashMaxBytes || xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) return null
    val document = DashManifestHandler()
    return try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val reader = factory.newSAXParser().xmlReader.apply {
            entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External entity") }
            contentHandler = document
            errorHandler = document
        }
        reader.parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))))
        document.result()
    } catch (_: SAXException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: ParserConfigurationException) {
        null
    }
}

private class DashManifestHandler : DefaultHandler() {
    private var depth = 0
    private var mpd = false
    private var live = false
    private var duration: Long? = null
    private var nonVideo = false
    private var segmentMs: Long? = null
    private val heights = sortedSetOf<Int>(compareByDescending { it })

    override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
        val name = localName.ifEmpty { qName }
        if (depth++ == 0) {
            if (name != "MPD") throw SAXException("Not a DASH manifest")
            mpd = true
            live = attributes.getValue("type").equals("dynamic", true)
            if (!live) duration = attributes.getValue("mediaPresentationDuration")?.let { value ->
                runCatching { Duration.parse(value).toMillis() }.getOrNull()?.takeIf { it > 0 }
            }
        }
        when (name) {
            "AdaptationSet" -> nonVideo = unsuitable(attributes)
            "Representation" -> if (!nonVideo && !unsuitable(attributes)) {
                attributes.getValue("height")?.toIntOrNull()?.takeIf { it in 1..8640 }?.let(heights::add)
            }
            "SegmentTemplate" -> if (live && !nonVideo && segmentMs == null) {
                val ticks = attributes.getValue("duration")?.toDoubleOrNull()
                val timescale = attributes.getValue("timescale")?.toDoubleOrNull() ?: 1.0
                if (ticks != null && ticks > 0 && timescale > 0) {
                    segmentMs = (ticks / timescale * 1000).takeIf { it in 250.0..120_000.0 }?.toLong()
                }
            }
        }
    }

    override fun endElement(uri: String?, localName: String, qName: String) {
        depth--
        if (localName.ifEmpty { qName } == "AdaptationSet") nonVideo = false
    }

    private fun unsuitable(attributes: Attributes): Boolean =
        listOfNotNull(attributes.getValue("contentType"), attributes.getValue("mimeType"))
            .any { it.substringBefore('/') in setOf("audio", "text", "image") }

    fun result(): AdaptiveManifestInfo? =
        if (!mpd) null else AdaptiveManifestInfo(heights.toList(), durationMs = duration, segmentMs = segmentMs)
}
