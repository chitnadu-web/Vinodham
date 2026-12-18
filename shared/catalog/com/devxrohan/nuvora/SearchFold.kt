package com.devxrohan.nuvora

import java.lang.Character.UnicodeScript
import java.util.Locale

private val chillu = Regex("([കണനരലള])്\u200D")
private val chilluLetters = mapOf('ക' to 'ൿ', 'ണ' to 'ൺ', 'ന' to 'ൻ', 'ര' to 'ർ', 'ല' to 'ൽ', 'ള' to 'ൾ')
private val joinerAfterVirama = Regex("([\u094D\u09CD\u0A4D\u0ACD\u0B4D\u0BCD\u0C4D\u0CCD\u0D4D\u0DCA])[\u200C\u200D]")
private val nukta = Regex("[\u093C\u0A3C]")
private val nasal = Regex("[ङञणनम]्(?=[क-ह])")

internal fun foldForSearch(text: String): String = foldSearchText(text, foldNasals = true)

private fun foldSearchText(text: String, foldNasals: Boolean): String {
    val lower = text.lowercase(Locale.ROOT)
    if (lower.all { it.code < 0x80 }) return lower
    val folded = buildString(lower.length) {
        var index = 0
        while (index < lower.length) {
            val point = lower.codePointAt(index)
            index += Character.charCount(point)
            if (point < 0x80) {
                append(point.toChar())
                continue
            }
            if (withinSearchRange(SearchFoldTable.dropRanges, point, ranges = true) >= 0) continue
            val digit = withinSearchRange(SearchFoldTable.digitZeros, point, ranges = false)
            val mapped = SearchFoldTable.letters[point]
            when {
                digit >= 0 -> append('0' + (point - digit))
                point in 0xFF01..0xFF5E -> append((point - 0xFEE0).toChar().lowercaseChar())
                mapped != null -> append(mapped)
                point in 0x3400..0x9FFF || point in 0xF900..0xFAFF || point >= 0x20000 ->
                    appendCodePoint(SearchFoldTable.han[point] ?: point)
                else -> appendCodePoint(point)
            }
        }
    }
    val joined = if ('\u200C' in folded || '\u200D' in folded) {
        folded.replace(chillu) { chilluLetters.getValue(it.groupValues[1].single()).toString() }
            .replace(joinerAfterVirama) { it.groupValues[1] }
    } else folded
    val indic = joined.replace(nukta, "").replace('\u0901', '\u0902')
    return if (foldNasals) indic.replace(nasal, "\u0902") else indic
}

private fun withinSearchRange(table: IntArray, codePoint: Int, ranges: Boolean): Int {
    val stride = if (ranges) 2 else 1
    var left = 0
    var right = table.size / stride - 1
    while (left <= right) {
        val middle = (left + right) ushr 1
        val index = middle * stride
        val start = table[index]
        val end = if (ranges) table[index + 1] else start + 9
        when {
            codePoint < start -> right = middle - 1
            codePoint > end -> left = middle + 1
            else -> return start
        }
    }
    return -1
}

private fun nasalSpellings(text: String): Sequence<String> {
    if ('्' !in text) return emptySequence()
    val original = foldSearchText(text, foldNasals = false)
    return nasal.findAll(original).map { current ->
        original.replace(nasal) { earlier -> if (earlier.range.first < current.range.first) "ं" else earlier.value }
    }
}

private val wordBreak = Regex("""[^\p{L}\p{M}\p{N}]+""")
private val joiners = "'`\\-.·\u200C\u200D"
private val joinedRun = Regex("[\\p{L}\\p{M}\\p{N}]+(?:[$joiners][\\p{L}\\p{M}\\p{N}]+)+")
private val joiner = Regex("[$joiners]")
private val umlaut = Regex("[äöü]|[aou]\u0308")
private val umlautSpelling = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'a' to "ae", 'o' to "oe", 'u' to "ue")
private val arabicArticles = listOf("ال", "بال", "كال", "فال", "لل")
private val unspacedScripts = setOf(
    UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL,
    UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR,
)

private fun words(folded: String) = folded.split(wordBreak).filter(String::isNotEmpty)

internal class SearchTitleOrder(query: String) {
    private val foldedQuery = foldForSearch(query.trim())
    private val queryWords = words(foldedQuery)
    private val wordGroups = queryWords.partition { word ->
        word.codePoints().anyMatch { UnicodeScript.of(it) in unspacedScripts }
    }
    private val anywhere = wordGroups.first
    private val prefixes = wordGroups.second

    fun score(title: String): Int {
        if (queryWords.isEmpty()) return 0
        val folded = foldForSearch(title)
        if (folded == foldedQuery) return 3
        if (folded.startsWith(foldedQuery)) return 2
        val basic = words(folded)
        if (anywhere.isNotEmpty()) {
            val joined = basic.joinToString("")
            if (anywhere.any { it !in joined }) return 0
        }
        if (prefixes.all { query -> basic.any { it.startsWith(query) } }) return 1
        val alternatives = buildList {
            addAll(basic)
            addAll(joinedRun.findAll(folded).map { it.value.replace(joiner, "") })
            val lowerTitle = title.lowercase(Locale.ROOT)
            if (umlaut.containsMatchIn(lowerTitle)) {
                val spelled = foldForSearch(lowerTitle.replace(umlaut) { umlautSpelling.getValue(it.value.first()) })
                addAll(words(spelled))
                addAll(joinedRun.findAll(spelled).map { it.value.replace(joiner, "") })
            }
            nasalSpellings(title).forEach { addAll(words(it)) }
            basic.filter { it.first() in '\u0620'..'\u064A' }.forEach { word ->
                val withoutAnd = if (word.startsWith('و') && word.length >= 4) word.drop(1).also(::add) else word
                arabicArticles.firstOrNull { withoutAnd.startsWith(it) && withoutAnd.length >= it.length + 2 }
                    ?.let { add(withoutAnd.drop(it.length)) }
            }
        }
        return if (prefixes.all { query -> alternatives.any { it.startsWith(query) } }) 1 else 0
    }
}

internal fun <T> List<T>.rankSearchTitles(query: String, titleOf: (T) -> String): List<T> {
    if (size < 2) return this
    val order = SearchTitleOrder(query)
    return map { it to order.score(titleOf(it)) }.sortedByDescending { it.second }.map { it.first }
}

internal fun matchingSearchHistory(history: List<String>, text: String, limit: Int): List<String> {
    if (limit <= 0) return emptyList()
    val query = foldForSearch(text.trim())
    if (query.isEmpty()) return history.take(limit)
    val prefix = mutableListOf<String>()
    val contains = mutableListOf<String>()
    for (entry in history) {
        val folded = foldForSearch(entry)
        if (folded.startsWith(query)) prefix.add(entry)
        else if (query in folded) contains.add(entry)
    }
    return (prefix + contains).take(limit)
}

internal fun <T> List<T>.excludeSearchHistory(history: List<String>, titleOf: (T) -> String): List<T> {
    if (history.isEmpty()) return this
    val seen = history.map(::foldForSearch).toSet()
    return filterNot { foldForSearch(titleOf(it)) in seen }
}
