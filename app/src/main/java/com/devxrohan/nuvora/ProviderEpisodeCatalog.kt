package com.devxrohan.nuvora

private const val ProviderEpisodeBatchSize = 20

internal fun providerEpisodeKey(episode: MediaEpisode): String =
    "${episode.season}:${episode.episode}:${episode.dubStatus.name}:${episode.url}"

internal fun numberProviderEpisodes(episodes: List<MediaEpisode>): List<MediaEpisode> {
    if (episodes.none { it.episode <= 0 }) return episodes
    val usedNumbers = episodes.groupBy { it.season to it.dubStatus }.mapValues { (_, group) ->
        group.mapNotNullTo(mutableSetOf()) { it.episode.takeIf { number -> number > 0 } }
    }
    val positions = mutableMapOf<Pair<Int, DubStatus>, Int>()
    return episodes.map { episode ->
        val group = episode.season to episode.dubStatus
        val index = (positions[group] ?: 0) + 1
        positions[group] = index
        if (episode.episode > 0) episode else {
            val used = usedNumbers.getValue(group)
            var number = index
            while (!used.add(number)) number++
            episode.copy(episode = number)
        }
    }
}

internal class ProviderEpisodeCatalog(episodes: List<MediaEpisode>) {
    private val bySeason = episodes.distinctBy(::providerEpisodeKey).groupBy(MediaEpisode::season)
    val seasons: List<Int> = bySeason.keys.sorted()

    fun hasDubChoices(season: Int): Boolean {
        val statuses = bySeason[season].orEmpty().mapTo(hashSetOf(), MediaEpisode::dubStatus)
        return DubStatus.subbed in statuses && DubStatus.dubbed in statuses
    }

    fun pages(season: Int, dub: DubStatus): List<List<MediaEpisode>> {
        val entries = bySeason[season].orEmpty()
        val filtered = if (dub == DubStatus.none || !hasDubChoices(season)) entries
            else entries.filter { it.dubStatus == dub }
        return filtered.sortedBy(MediaEpisode::episode).chunked(ProviderEpisodeBatchSize)
    }
}

internal fun episodeRangeLabel(index: Int, episodes: List<MediaEpisode>): String {
    val first = episodes.first().episode
    val last = episodes.last().episode
    return if (first > 0 && last > first) "Episodes $first–$last" else if (first == last && first > 0)
        "Episode $first" else "Part ${index + 1}"
}
