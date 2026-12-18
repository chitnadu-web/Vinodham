package com.devxrohan.nuvora

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

internal const val MaxSubtitleBytes = 8 * 1024 * 1024
private const val MaxArchiveEntries = 128

internal data class SubtitlePayload(val bytes: ByteArray, val entryName: String? = null)

internal fun unpackSubtitlePayload(
    input: ByteArray,
    season: Int?,
    episode: Int?,
    language: String?,
    checkActive: () -> Unit = {},
): SubtitlePayload? {
    if (input.isEmpty() || input.size > MaxSubtitleBytes) return null
    if (input.size >= 4 && input[0] == 0x50.toByte() && input[1] == 0x4B.toByte()) {
        val entries = linkedMapOf<String, ByteArray>()
        var remaining = MaxSubtitleBytes
        ZipInputStream(ByteArrayInputStream(input)).use { archive ->
            var count = 0
            while (true) {
                checkActive()
                val entry = archive.nextEntry ?: break
                if (++count > MaxArchiveEntries || entry.size > remaining) throw IOException("Subtitle archive is too large")
                val content = archive.readWithLimit(remaining, checkActive)
                remaining -= content.size
                if (!entry.isDirectory && content.isNotEmpty()) entries.putIfAbsent(entry.name, content)
            }
        }
        val picked = pickSubtitleEntry(entries.map { it.key to it.value.size }, season, episode, language) ?: return null
        return SubtitlePayload(entries.getValue(picked), picked)
    }
    if (input.size >= 2 && input[0] == 0x1F.toByte() && input[1] == 0x8B.toByte()) {
        val decoded = GZIPInputStream(ByteArrayInputStream(input)).use { it.readWithLimit(MaxSubtitleBytes, checkActive) }
        return decoded.takeIf { it.isNotEmpty() }?.let { SubtitlePayload(it) }
    }
    return SubtitlePayload(input)
}

private fun InputStream.readWithLimit(limit: Int, checkActive: () -> Unit): ByteArray {
    val output = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(8192)
    var remaining = limit
    while (true) {
        checkActive()
        val count = read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count < 0) return output.toByteArray()
        if (count > remaining) throw IOException("Subtitle archive is too large")
        output.write(buffer, 0, count)
        remaining -= count
    }
}
