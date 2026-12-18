package com.devxrohan.nuvora

import java.util.Locale
import kotlin.math.roundToLong

internal data class PlayerSourceLabel(val title: String, val quality: String?, val size: String?)

private val sizeToken = Regex("""(\d+(?:[.,]\d+)?)\s*([KMGT])i?B\b""", RegexOption.IGNORE_CASE)
private val spaces = Regex("""\s+""")
private val leftSeparator = Regex("""^(?:\s*[·•|/-]\s*)+""")
private val rightSeparator = Regex("""(?:\s*[·•|/-]\s*)+$""")
private val repeatedSeparator = Regex("""(?:\s*[·•|]\s*){2,}""")

internal fun playerSourceLabel(stream: StreamResult): PlayerSourceLabel {
    val badge = qualityBadge(stream).takeUnless { it == "Auto" }
    val size = sizeToken.find(stream.source)
    val sizeLabel = size?.let {
        val amount = it.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)
        val display = when {
            amount == null -> it.groupValues[1]
            amount >= 100 || amount % 1.0 == 0.0 -> amount.roundToLong().toString()
            else -> String.format(Locale.getDefault(), "%.1f", amount)
        }
        "$display ${it.groupValues[2].uppercase(Locale.ROOT)}B"
    }
    var cleaned = size?.let { stream.source.replaceRange(it.range, " ") } ?: stream.source
    if (badge != null) {
        cleaned = cleaned.split('·', '•', '|').filterNot { it.trim().equals(badge, ignoreCase = true) }.joinToString(" · ")
    }
    cleaned = cleaned.replace(spaces, " ").replace(repeatedSeparator, " · ")
        .replace(leftSeparator, "").replace(rightSeparator, "").trim()
    val provider = stream.providerName.trim().takeUnless { it.isEmpty() || it.equals("Unknown", true) }
    val title = when {
        provider != null && cleaned.isEmpty() -> provider
        provider != null && (
            cleaned.startsWith("$provider ·", true) || cleaned.startsWith("$provider -", true)
        ) -> cleaned
        provider != null && !provider.equals(cleaned, true) -> "$provider · $cleaned"
        cleaned.isNotBlank() -> cleaned
        else -> stream.displaySource
    }
    return PlayerSourceLabel(title, badge, sizeLabel)
}
