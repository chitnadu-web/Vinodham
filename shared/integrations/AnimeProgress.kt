package com.devxrohan.nuvora

internal data class AnimeProgress(val id: Int, val episode: Int?, val movie: Boolean)

internal fun nextAnimeProgress(target: AnimeProgress, watched: Int, total: Int, completed: Boolean): Int? {
    if (completed) return null
    val desired = target.episode ?: if (target.movie) maxOf(total, watched, 1) else return null
    if (desired < 1 || total > 0 && desired > total || !target.movie && desired <= watched) return null
    return desired
}
