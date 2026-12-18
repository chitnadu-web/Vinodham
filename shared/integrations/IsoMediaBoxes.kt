package com.devxrohan.nuvora

import java.nio.ByteBuffer

internal data class IsoMediaBox(val type: String, val payloadStart: Int, val end: Int)

internal fun isoMediaBoxes(
    data: ByteArray,
    start: Int = 0,
    end: Int = data.size,
): Sequence<IsoMediaBox> = sequence {
    if (start < 0 || end !in start..data.size) return@sequence
    val input = ByteBuffer.wrap(data)
    var cursor = start
    while (end - cursor >= 8) {
        val shortSize = input.getInt(cursor).toUInt().toLong()
        val type = data.decodeToString(cursor + 4, cursor + 8)
        val header = if (shortSize == 1L) 16 else 8
        if (end - cursor < header) return@sequence
        val length = when (shortSize) {
            0L -> (end - cursor).toLong()
            1L -> input.getLong(cursor + 8)
            else -> shortSize
        }
        if (length < header || length > end - cursor) return@sequence
        val next = cursor + length.toInt()
        yield(IsoMediaBox(type, cursor + header, next))
        cursor = next
    }
}

internal fun isIsoMediaPrefix(prefix: ByteArray): Boolean =
    isoMediaBoxes(prefix).take(4).any { box ->
        box.type in listOf("ftyp", "styp") && box.end - box.payloadStart >= 8
    }
