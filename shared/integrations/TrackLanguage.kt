package com.devxrohan.nuvora

private data class TrackLanguage(val code: String, val codes: List<String>, val name: String, val aliases: List<String>)
private val trackLanguages = listOf(
    TrackLanguage("af", listOf("afr"), "Afrikaans", emptyList()),
    TrackLanguage("am", listOf("amh"), "Amharic", emptyList()),
    TrackLanguage("ar", listOf("ara"), "Arabic", listOf("العربية")),
    TrackLanguage("as", listOf("asm"), "Assamese", listOf("অসমীয়া", "অসমীয়া")),
    TrackLanguage("az", listOf("aze"), "Azerbaijani", emptyList()),
    TrackLanguage("be", listOf("bel"), "Belarusian", listOf("беларуская")),
    TrackLanguage("bg", listOf("bul"), "Bulgarian", listOf("български")),
    TrackLanguage("bn", listOf("ben"), "Bengali", listOf("bangla", "বাংলা")),
    TrackLanguage("bs", listOf("bos"), "Bosnian", emptyList()),
    TrackLanguage("ca", listOf("cat"), "Catalan", emptyList()),
    TrackLanguage("cs", listOf("cze", "ces"), "Czech", listOf("čeština")),
    TrackLanguage("da", listOf("dan"), "Danish", listOf("dansk")),
    TrackLanguage("de", listOf("ger", "deu"), "German", listOf("deutsch")),
    TrackLanguage("el", listOf("gre", "ell"), "Greek", listOf("ελληνικά")),
    TrackLanguage("en", listOf("eng"), "English", emptyList()),
    TrackLanguage("es", listOf("spa", "spl", "spn"), "Spanish", listOf("español", "espanol", "castellano")),
    TrackLanguage("et", listOf("est"), "Estonian", emptyList()),
    TrackLanguage("eu", listOf("baq", "eus"), "Basque", emptyList()),
    TrackLanguage("fa", listOf("per", "fas"), "Persian", listOf("farsi")),
    TrackLanguage("fi", listOf("fin"), "Finnish", listOf("suomi")),
    TrackLanguage("fil", listOf("fil", "tgl", "tl"), "Filipino", listOf("tagalog")),
    TrackLanguage("fr", listOf("fre", "fra"), "French", listOf("français", "francais")),
    TrackLanguage("gl", listOf("glg"), "Galician", listOf("gallegan")),
    TrackLanguage("gu", listOf("guj"), "Gujarati", listOf("ગુજરાતી")),
    TrackLanguage("he", listOf("heb", "iw"), "Hebrew", listOf("עברית")),
    TrackLanguage("hi", listOf("hin"), "Hindi", listOf("हिन्दी", "हिंदी")),
    TrackLanguage("hr", listOf("hrv"), "Croatian", listOf("hrvatski")),
    TrackLanguage("hu", listOf("hun"), "Hungarian", listOf("magyar")),
    TrackLanguage("hy", listOf("arm", "hye"), "Armenian", emptyList()),
    TrackLanguage("id", listOf("ind", "in"), "Indonesian", listOf("bahasa")),
    TrackLanguage("is", listOf("ice", "isl"), "Icelandic", emptyList()),
    TrackLanguage("it", listOf("ita"), "Italian", listOf("italiano")),
    TrackLanguage("ja", listOf("jpn"), "Japanese", listOf("日本語")),
    TrackLanguage("ka", listOf("geo", "kat"), "Georgian", emptyList()),
    TrackLanguage("kk", listOf("kaz"), "Kazakh", emptyList()),
    TrackLanguage("km", listOf("khm"), "Khmer", emptyList()),
    TrackLanguage("kn", listOf("kan"), "Kannada", listOf("ಕನ್ನಡ")),
    TrackLanguage("ko", listOf("kor"), "Korean", listOf("한국어")),
    TrackLanguage("ku", listOf("kur"), "Kurdish", emptyList()),
    TrackLanguage("lo", listOf("lao"), "Lao", emptyList()),
    TrackLanguage("lt", listOf("lit"), "Lithuanian", emptyList()),
    TrackLanguage("lv", listOf("lav"), "Latvian", listOf("latviešu")),
    TrackLanguage("mk", listOf("mac", "mkd"), "Macedonian", listOf("македонски")),
    TrackLanguage("ml", listOf("mal"), "Malayalam", listOf("മലയാളം")),
    TrackLanguage("mn", listOf("mon"), "Mongolian", emptyList()),
    TrackLanguage("mr", listOf("mar"), "Marathi", listOf("मराठी")),
    TrackLanguage("ms", listOf("may", "msa"), "Malay", listOf("melayu")),
    TrackLanguage("my", listOf("bur", "mya"), "Burmese", emptyList()),
    TrackLanguage("nb", listOf("nob"), "Norwegian Bokmål", emptyList()),
    TrackLanguage("ne", listOf("nep"), "Nepali", emptyList()),
    TrackLanguage("nl", listOf("dut", "nld"), "Dutch", listOf("nederlands", "flemish")),
    TrackLanguage("no", listOf("nor"), "Norwegian", listOf("norsk")),
    TrackLanguage("or", listOf("ori", "ory"), "Odia", listOf("oriya", "ଓଡ଼ିଆ", "ଓଡ଼ିଆ")),
    TrackLanguage("pa", listOf("pan"), "Punjabi", listOf("panjabi", "ਪੰਜਾਬੀ")),
    TrackLanguage("pl", listOf("pol"), "Polish", listOf("polski")),
    TrackLanguage("ps", listOf("pus"), "Pashto", listOf("pushto")),
    TrackLanguage("pt", listOf("por", "pob"), "Portuguese", listOf("português", "portugues")),
    TrackLanguage("ro", listOf("rum", "ron"), "Romanian", listOf("română", "romana")),
    TrackLanguage("ru", listOf("rus"), "Russian", listOf("русский")),
    TrackLanguage("si", listOf("sin"), "Sinhala", listOf("sinhalese")),
    TrackLanguage("sk", listOf("slo", "slk"), "Slovak", emptyList()),
    TrackLanguage("sl", listOf("slv"), "Slovenian", emptyList()),
    TrackLanguage("sq", listOf("alb", "sqi"), "Albanian", emptyList()),
    TrackLanguage("sr", listOf("srp", "scc"), "Serbian", listOf("srpski")),
    TrackLanguage("sv", listOf("swe"), "Swedish", listOf("svenska")),
    TrackLanguage("sw", listOf("swa"), "Swahili", emptyList()),
    TrackLanguage("ta", listOf("tam"), "Tamil", listOf("தமிழ்")),
    TrackLanguage("te", listOf("tel"), "Telugu", listOf("తెలుగు")),
    TrackLanguage("th", listOf("tha"), "Thai", listOf("ไทย")),
    TrackLanguage("tr", listOf("tur"), "Turkish", listOf("türkçe", "turkce")),
    TrackLanguage("uk", listOf("ukr"), "Ukrainian", listOf("українська")),
    TrackLanguage("ur", listOf("urd"), "Urdu", listOf("اردو")),
    TrackLanguage("uz", listOf("uzb"), "Uzbek", emptyList()),
    TrackLanguage("vi", listOf("vie"), "Vietnamese", listOf("tiếng việt")),
    TrackLanguage("zh", listOf("chi", "zho", "zht", "zhe", "ze"), "Chinese", listOf("中文", "mandarin", "cantonese")),
)

internal val playerLanguages = listOf(
    "en" to "English",
    "hi" to "Hindi",
    "bn" to "Bengali",
    "te" to "Telugu",
    "mr" to "Marathi",
    "ta" to "Tamil",
    "gu" to "Gujarati",
    "kn" to "Kannada",
    "ml" to "Malayalam",
    "pa" to "Punjabi",
    "ar" to "Arabic",
    "as" to "Assamese",
    "az" to "Azerbaijani",
    "be" to "Belarusian",
    "bg" to "Bulgarian",
    "cs" to "Czech",
    "de" to "German",
    "el" to "Greek",
    "es" to "Spanish",
    "fa" to "Persian",
    "fi" to "Finnish",
    "fil" to "Filipino",
    "fr" to "French",
    "he" to "Hebrew",
    "hr" to "Croatian",
    "hu" to "Hungarian",
    "id" to "Indonesian",
    "it" to "Italian",
    "ja" to "Japanese",
    "ko" to "Korean",
    "lv" to "Latvian",
    "mk" to "Macedonian",
    "nl" to "Dutch",
    "pl" to "Polish",
    "pt" to "Portuguese",
    "ro" to "Romanian",
    "ru" to "Russian",
    "sv" to "Swedish",
    "th" to "Thai",
    "tr" to "Turkish",
    "uk" to "Ukrainian",
    "ur" to "Urdu",
    "vi" to "Vietnamese",
    "zh" to "Chinese",
)

private val languagesByCode = buildMap {
    trackLanguages.forEach { entry ->
        put(entry.code, entry)
        entry.codes.forEach { put(it, entry) }
    }
}
private val languagesByName = buildMap {
    trackLanguages.forEach { entry ->
        put(entry.name.lowercase(), entry)
        entry.aliases.forEach { put(it, entry) }
    }
}
private val codeTag = Regex("^([a-zA-Z]{2,3})(?:[-_][a-zA-Z0-9]+)*$")
private val wordsInTrack = Regex("[\\p{L}\\p{M}]+")
private val declared = Regex("^(.*) - \\[([^\\]]+)\\]$")
private val leadingWord = Regex("^[^\\p{L}\\p{M}]*([\\p{L}\\p{M}]+)")
private val shorthandTail = Regex(
    """^(?:[\s\])}>]*$|\s+-\s|[\s\[\](){}<>|:,._/+-]*(?:\d|(?:aac|he-?aac|e?-?ac-?3|ddp?|dts|truehd|atmos|flac|alac|opus|vorbis|mp[23]|l?pcm|stereo|mono|surround|dolby|sdh|cc|forced|full|signs)(?![\p{L}\p{M}])))""",
    RegexOption.IGNORE_CASE,
)
private val everydayWords = setOf("alb","arm","bel","ben","cat","ces","chi","dan","ell","est","fil","fin","ice","lit",
    "mac","mar","may","mon","nor","ori","pan","per","por","pus","ron","rum","sin","vie")

internal fun languageCodeOf(tag: String?): String? {
    val value = tag?.trim()?.takeIf(String::isNotEmpty) ?: return null
    codeTag.matchEntire(value)?.let { return languagesByCode[it.groupValues[1].lowercase()]?.code }
    val lowered = value.lowercase()
    languagesByName[lowered]?.let { return it.code }
    wordsInTrack.findAll(lowered).firstNotNullOfOrNull { languagesByName[it.value]?.code }?.let { return it }
    return languagesByName.entries.firstOrNull { ' ' in it.key && lowered.contains(it.key) }?.value?.code
}

internal fun languageCodeOfTrack(name: String?): String? {
    val value = name?.trim()?.takeIf(String::isNotEmpty) ?: return null
    declared.matchEntire(value)?.let { return languageCodeOf(it.groupValues[2]) ?: languageCodeOfTrack(it.groupValues[1]) }
    val bare = codeTag.matchEntire(value)?.groupValues?.get(1)?.lowercase()
    if (bare in everydayWords) return null
    languageCodeOf(value)?.let { return it }
    val lead = leadingWord.find(value) ?: return null
    val word = lead.groupValues[1].lowercase()
    if (word.length != 3 || word in everydayWords || !shorthandTail.containsMatchIn(value.substring(lead.range.last + 1))) return null
    return languagesByCode[word]?.code
}

internal fun trackLanguageName(tag: String?): String? = languagesByCode[languageCodeOf(tag)]?.name

private val sourceQualitySuffix = Regex("""\s+\d{3,4}p(?:\b.*)?$""", RegexOption.IGNORE_CASE)

internal fun hasAdvertisedAudioLanguages(source: String): Boolean {
    val names = source.substringAfter(" - ", source).replace(sourceQualitySuffix, "")
    if (',' !in names && '/' !in names) return false
    return names.split(',', '/').mapNotNull { part ->
        val normalized = part.trim().trim('[', ']', '(', ')').trim()
        languagesByName[normalized.lowercase()]?.code
            ?: codeTag.matchEntire(normalized)?.let { languageCodeOf(normalized) }
    }.distinct().size > 1
}

internal fun vlcLanguageCodes(tag: String?): List<String> {
    val entry = languagesByCode[languageCodeOf(tag)] ?: return emptyList()
    return (entry.codes + entry.code).distinct()
}
