package com.devxrohan.nuvora

import android.content.Context
import android.net.Uri

internal class SubtitleSearchService(context: Context, private val addons: AddonRepository) {
    private val service = OnlineSubtitleService(
        { appTempDirectory(context, AppTempBucket.Subtitles).ensureTempDirectory() }, ::searchAddons,
    )

    suspend fun search(target: SubtitleSearchTarget, language: String, settings: SettingsState): SubtitleSearchOutcome =
        service.search(target, language, settings.subtitleKeys())

    suspend fun downloadAndPrepare(subtitle: OnlineSubtitle, season: Int?, episode: Int?, settings: SettingsState): Uri? =
        service.downloadAndPrepare(subtitle, season, episode, settings.subtitleKeys())?.let(Uri::fromFile)

    suspend fun resolveTarget(target: SubtitleSearchTarget, item: MediaItem, artwork: TmdbService, settings: SettingsState): SubtitleSearchTarget {
        if (target.imdbId != null) return target
        val key = if (item.syncData["nuvoraDiscovery"] == "nuvio") settings.nuvioTmdbKey else settings.tmdbKey
        val imdb = try {
            kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                artwork.playbackAdvisoryMetadata(item.copy(title = target.title), settings.exploreLanguage, key).first
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        return target.copy(imdbId = imdb)
    }

    suspend fun addonTracks(target: SubtitleSearchTarget): List<SidecarTrack> =
        addons.subtitleTracks(target).map { (addon, _, file) ->
            SidecarTrack(file.url, "${file.language.orEmpty()} · $addon · ${file.label}", file.language, fromSource = true)
        }

    private suspend fun searchAddons(target: SubtitleSearchTarget, language: String): List<OnlineSubtitle> {
        val tracks = addons.subtitleTracks(target)
        val wanted = languageCodeOf(language)
        return tracks.mapNotNull { (addonName, id, file) ->
            val trackLang = languageCodeOf(file.language)
            if (wanted != null && trackLang != null && trackLang != wanted) return@mapNotNull null
            OnlineSubtitle(
                id = "$addonName#$id",
                name = file.label,
                language = file.language ?: language,
                source = addonName,
                downloadUrl = file.url,
            )
        }
    }

}

private fun SettingsState.subtitleKeys() = SubtitleSearchKeys(effectiveOpenSubtitlesKey, subdlKey, subsourceKey)
