package com.devxrohan.nuvora

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest

internal object TorrentFileParser {
    private const val maxBytes = 4 * 1024 * 1024
    private const val maxDepth = 48
    private const val maxValues = 100_000

    fun magnet(input: InputStream): String = magnetFromMetadata(readMetadata(input))

    fun magnetFromMetadata(bytes: ByteArray): String = Parser(bytes).readMagnet()

    fun readMetadata(input: InputStream): ByteArray {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (result.size() <= maxBytes) {
            val allowed = minOf(buffer.size, maxBytes + 1 - result.size())
            val count = input.read(buffer, 0, allowed)
            if (count < 0) break
            if (count == 0) {
                val next = input.read()
                if (next < 0) break
                result.write(next)
            } else {
                result.write(buffer, 0, count)
            }
        }
        require(result.size() <= maxBytes) { "Torrent metadata is too large" }
        return result.toByteArray()
    }

    private class Parser(private val bytes: ByteArray) {
        private var position = 0
        private var values = 0

        fun readMagnet(): String {
            var rawInfo: IntRange? = null
            var name: String? = null
            var hasV1Pieces = false
            dictionary(0) { key, depth ->
                if (key != "info") {
                    skip(depth)
                } else {
                    require(rawInfo == null) { "Multiple torrent info dictionaries" }
                    val start = position
                    dictionary(depth) { field, childDepth ->
                        when (field) {
                            "name", "name.utf-8" -> {
                                val title = text(string()).trim()
                                if (title.isNotEmpty() && (field == "name.utf-8" || name == null)) name = title
                            }
                            "pieces" -> {
                                val fieldBytes = string()
                                require(fieldBytes.count() % 20 == 0) { "Invalid torrent piece hashes" }
                                hasV1Pieces = true
                            }
                            else -> skip(childDepth)
                        }
                    }
                    rawInfo = start until position
                }
            }
            require(position == bytes.size) { "Trailing torrent metadata" }
            val range = requireNotNull(rawInfo) { "Missing torrent info dictionary" }
            require(hasV1Pieces) { "Only v1 or hybrid torrent files are supported" }
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update(bytes, range.first, range.last - range.first + 1)
            val title = URLEncoder.encode(name ?: "Unknown", Charsets.UTF_8.name()).replace("+", "%20")
            return "magnet:?xt=urn:btih:" + digest.digest().torrentHex() + "&dn=" + title
        }

        private fun dictionary(depth: Int, readField: (String, Int) -> Unit) {
            visit(depth)
            expect('d')
            while (peek() != 'e') readField(text(string()), depth + 1)
            expect('e')
        }

        private fun skip(depth: Int) {
            visit(depth)
            when (peek()) {
                'i' -> {
                    position++
                    if (peek() == '-') position++
                    val start = position
                    while (peek() in '0'..'9') position++
                    require(position > start) { "Invalid torrent integer" }
                    expect('e')
                }
                'l' -> {
                    position++
                    while (peek() != 'e') skip(depth + 1)
                    expect('e')
                }
                'd' -> {
                    position++
                    while (peek() != 'e') {
                        string()
                        skip(depth + 1)
                    }
                    expect('e')
                }
                else -> string()
            }
        }

        private fun string(): IntRange {
            require(peek() in '0'..'9') { "Invalid torrent byte string" }
            var length = 0
            while (peek() in '0'..'9') {
                length = length * 10 + (peek() - '0')
                require(length <= maxBytes) { "Invalid torrent byte string length" }
                position++
            }
            expect(':')
            require(length <= bytes.size - position) { "Truncated torrent byte string" }
            val start = position
            position += length
            return start until position
        }

        private fun text(range: IntRange): String =
            bytes.decodeToString(range.first, range.last + 1)

        private fun visit(depth: Int) {
            require(depth <= maxDepth && ++values <= maxValues) { "Torrent metadata is too complex" }
        }

        private fun peek(): Char = bytes.getOrNull(position)?.toInt()?.toChar() ?: '\u0000'

        private fun expect(value: Char) {
            require(peek() == value) { "Invalid or truncated torrent metadata" }
            position++
        }
    }
}
