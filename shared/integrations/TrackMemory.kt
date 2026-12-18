package com.devxrohan.nuvora

private val commentaryOrDescription = Regex(
    """(?<![\p{L}\p{M}])(?:commentar(?:y|ies)|kommentare?|comentarios?|commentaires?|comment[oi]|descriptions?|descriptive|described|ad|audiodeskription|audiodescripci[oó]n|audiodescri[cç][aã]o|audiodescription|hörfilm)(?![\p{L}\p{M}])""",
    RegexOption.IGNORE_CASE,
)

internal data class RememberedTrack(val id: Int, val name: String) {
    val language = languageCodeOfTrack(name)
}

internal fun findRememberedTrack(
    tracks: List<Pair<Int, String>>,
    memory: RememberedTrack,
): Pair<Int, String>? {
    val available = tracks.filter { it.first >= 0 }
    val name = memory.name.trim()
    val language = memory.language
    if (language == null) {
        return available.firstOrNull { name.isNotEmpty() && it.second.trim() == name }
            ?: available.firstOrNull { name.isEmpty() && it.first == memory.id }
    }
    val sameLanguage = available.filter { languageCodeOfTrack(it.second) == language }
    val commentary = commentaryOrDescription.containsMatchIn(name)
    return sameLanguage.firstOrNull { it.second.trim() == name }
        ?: sameLanguage.firstOrNull { it.first == memory.id && commentaryOrDescription.containsMatchIn(it.second) == commentary }
        ?: sameLanguage.firstOrNull { !commentaryOrDescription.containsMatchIn(it.second) }
}

internal fun preferredAudioTrack(tracks: List<Pair<Int, String>>, language: String, active: Int): Int? {
    val matches = tracks.inLanguage(language)
    return matches.firstOrNull { it.first == active }?.first
        ?: matches.firstOrNull { !commentaryOrDescription.containsMatchIn(it.second) }?.first
}

internal fun preferredSubtitleTrack(tracks: List<Pair<Int, String>>, language: String, active: Int): Int? {
    val matches = tracks.inLanguage(language)
    val full = matches.filterNot { it.second.contains("forced", ignoreCase = true) }
    return (full.firstOrNull { it.first == active } ?: full.firstOrNull()
        ?: matches.firstOrNull { it.first == active } ?: matches.firstOrNull())?.first
}

internal fun withTrackLanguageLabels(
    tracks: List<Pair<Int, String>>,
    languages: List<String?>,
): List<Pair<Int, String>> = tracks.filter { it.first >= 0 }.mapIndexed { index, (id, label) ->
    val language = trackLanguageName(languages.getOrNull(index))
    val codeLabel = label.trim()
    val explicitLanguage = languageCodeOfTrack(codeLabel)
    val spokenName = trackLanguageName(explicitLanguage)
    val bareCode = Regex("[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]+)*").matches(codeLabel)
    val display = when {
        bareCode && spokenName != null -> spokenName
        language != null && label.isBlank() -> language
        language != null && explicitLanguage == null -> "$label - [$language]"
        label.isBlank() -> "Track ${index + 1}"
        else -> label
    }
    id to display
}

private fun List<Pair<Int, String>>.inLanguage(language: String): List<Pair<Int, String>> {
    val code = languageCodeOf(language) ?: return emptyList()
    return filter { it.first >= 0 && languageCodeOfTrack(it.second) == code }
}
