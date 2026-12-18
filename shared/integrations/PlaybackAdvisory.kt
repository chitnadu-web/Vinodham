package com.devxrohan.nuvora

import kotlinx.coroutines.CancellationException
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object PlaybackAdvisories {
    private val imdbId = Regex("tt[0-9]{5,12}")
    private val requests = RequestCoalescer<String, List<String>>()
    private val cache = LinkedHashMap<String, List<String>>(40, .75f, true)
    private val http by lazy { NetworkResolver.builder().callTimeout(4, TimeUnit.SECONDS).build() }
    private val categories = linkedMapOf(
        "SEXUAL_CONTENT" to "Sexual content & nudity",
        "VIOLENCE" to "Violence",
        "PROFANITY" to "Strong language",
        "ALCOHOL_DRUGS" to "Alcohol & drugs",
        "FRIGHTENING_INTENSE_SCENES" to "Intense scenes",
    )

    suspend fun forTitle(id: String?): List<String> {
        if (id == null || !imdbId.matches(id)) return emptyList()
        fun cached() = synchronized(cache) { cache[id] }
        return cached() ?: requests.await(id) {
            cached() ?: try {
                http.read(Request.Builder().url("https://api.tiffara.com/titles/$id/parentsGuide").build()) { response ->
                    if (!response.isSuccessful) return@read null
                    val data = response.body.source()
                    if (data.request(524_289)) return@read null
                    JSONObject(data.readUtf8()).optJSONArray("parentsGuide")?.let { rows ->
                        val warnings = mutableMapOf<String, String>()
                        val severityOrder = listOf("severe", "moderate", "mild")
                        for (index in 0 until rows.length()) {
                            val row = rows.optJSONObject(index) ?: continue
                            val votes = row.optJSONArray("severityBreakdowns") ?: continue
                            val breakdown = (0 until votes.length()).mapNotNull { votes.optJSONObject(it) }
                                .associate { it.optString("severityLevel").lowercase() to it.optInt("voteCount") }
                            val strongest = severityOrder.maxBy { breakdown[it] ?: 0 }
                            if ((breakdown[strongest] ?: 0) > (breakdown["none"] ?: 0)) {
                                warnings[row.optString("category").uppercase()] = strongest
                            }
                        }
                        categories.mapNotNull { (category, label) ->
                            warnings[category]?.let { severity -> label to severity }
                        }.sortedBy { severityOrder.indexOf(it.second) }
                            .map { (label, severity) -> "$label · ${severity.replaceFirstChar { it.uppercase() }}" }
                    }
                }?.also { result ->
                    synchronized(cache) {
                        cache[id] = result
                        while (cache.size > 40) cache.remove(cache.keys.first())
                    }
                }.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

private val hdrPattern = Regex("""\bHDR(?:10\+?)?\b""", RegexOption.IGNORE_CASE)
private val dolbyVisionPattern = Regex("""\b(?:dolby[ ._-]+vision|dovi|dv)\b""", RegexOption.IGNORE_CASE)
private val atmosPattern = Regex("""\b(?:dolby[ ._-]+atmos|atmos)\b""", RegexOption.IGNORE_CASE)
private val dolbyAudioPattern = Regex("""\b(?:dolby[ ._-]+digital(?:[ ._-]+plus)?|e[ ._-]?ac[ ._-]?3|ac[ ._-]?3|truehd|ddp[ ._-]?\d)\b""", RegexOption.IGNORE_CASE)
private val resolutionPattern = Regex("""\b(2160|1440|1080|720|576|540|480|360)p\b""", RegexOption.IGNORE_CASE)
private val uhdPattern = Regex("""\b(?:4K|UHD)\b""", RegexOption.IGNORE_CASE)

internal fun playbackFormatBadges(label: String, height: Int?): List<String> = buildList {
    val known = height?.takeIf { it > 0 } ?: resolutionPattern.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
    when {
        known != null && known >= 2160 || known == null && uhdPattern.containsMatchIn(label) -> add("4K")
        known != null && known >= 1440 -> add("QHD")
        known != null && known >= 1080 -> add("Full HD")
        known != null && known >= 720 || known == null && Regex("""\bHD\b""", RegexOption.IGNORE_CASE).containsMatchIn(label) -> add("HD")
        known != null -> add("${known}p")
    }
    if (dolbyVisionPattern.containsMatchIn(label)) add("Dolby Vision")
    else if (hdrPattern.containsMatchIn(label)) add("HDR")
    if (atmosPattern.containsMatchIn(label)) add("Dolby Atmos")
    else if (dolbyAudioPattern.containsMatchIn(label)) add("Dolby Audio")
}
