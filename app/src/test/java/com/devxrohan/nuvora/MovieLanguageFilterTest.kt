package com.devxrohan.nuvora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieLanguageFilterTest {

    @Test
    fun matchesRowAliasLikeTollywoodForTelugu() {
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "Pushpa 2",
                titleUrl = "https://example.com/movies/pushpa-2",
                rowName = "Tollywood Latest",
                providerName = "India4Movies",
                providerLanguage = "Hindi",
                repoLanguage = "Multi",
            ),
        )
    }

    @Test
    fun matchesMovieUrlSlugWhenTitleAndRowAreGeneric() {
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "Devara",
                titleUrl = "https://example.com/telugu-movies/devara-2024",
                rowName = "Latest Movies",
                providerName = "India4Movies",
                providerLanguage = "English",
                repoLanguage = null,
            ),
        )
    }

    @Test
    fun excludesDifferentExplicitLanguageRowEvenWhenRepoMatches() {
        assertFalse(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "Leo",
                titleUrl = "https://example.com/movies/leo",
                rowName = "Kollywood Hits",
                providerName = "TeluguFlix",
                providerLanguage = "Telugu",
                repoLanguage = "Telugu",
            ),
        )
    }

    @Test
    fun allowsDualAudioTitleInBothLanguages() {
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "RRR (Hindi / Telugu)",
                titleUrl = "https://example.com/movies/rrr",
                rowName = "Popular",
                providerName = "CineStream",
                providerLanguage = "Hindi",
                repoLanguage = "Multi",
            ),
        )
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Hindi",
                titleName = "RRR (Hindi / Telugu)",
                titleUrl = "https://example.com/movies/rrr",
                rowName = "Popular",
                providerName = "CineStream",
                providerLanguage = "Telugu",
                repoLanguage = "Multi",
            ),
        )
    }

    @Test
    fun fallsBackToSupabaseRepoLanguageWhenRowAndTitleAreGeneric() {
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "Kalki 2898 AD",
                titleUrl = "https://example.com/watch/12345",
                rowName = "Latest",
                providerName = "Movierulz",
                providerLanguage = "English",
                repoLanguage = "te",
            ),
        )
    }

    @Test
    fun fallsBackToProviderNameWhenLanguageTagsAreGeneric() {
        assertTrue(
            MovieLanguageFilter.matches(
                selectedLanguage = "Telugu",
                titleName = "Salaar",
                titleUrl = "https://example.com/watch/99",
                rowName = "Trending",
                providerName = "TeluguFlix",
                providerLanguage = "Multilingual",
                repoLanguage = "All",
            ),
        )
    }

    @Test
    fun normalizeLanguageTagIgnoresMultiAndResolvesIsoCodes() {
        assertNull(MovieLanguageFilter.normalizeLanguageTag("Multi"))
        assertNull(MovieLanguageFilter.normalizeLanguageTag("All"))
        assertNull(MovieLanguageFilter.normalizeLanguageTag("mul"))
        assertEquals("Telugu", MovieLanguageFilter.normalizeLanguageTag("te"))
        assertEquals("Hindi", MovieLanguageFilter.normalizeLanguageTag("hi"))
        assertEquals("English", MovieLanguageFilter.normalizeLanguageTag("english"))
    }

    @Test
    fun availableLanguagesPrefersConfiguredMovieLanguagesAndDropsIgnoredTags() {
        assertEquals(
            listOf("Telugu", "Tamil"),
            MovieLanguageFilter.availableLanguages(
                configuredMovieLanguages = listOf("te", "Tamil", "All", "Multi"),
                declaredLanguages = listOf("Hindi", "English"),
            ),
        )
        val defaults = MovieLanguageFilter.availableLanguages(
            configuredMovieLanguages = emptyList(),
            declaredLanguages = listOf("Multi", "Undetermined", "Punjabi"),
        )
        assertTrue("Telugu" in defaults)
        assertTrue("English" in defaults)
        assertTrue("Punjabi" in defaults)
        assertFalse("Multi" in defaults)
        assertFalse("Undetermined" in defaults)
    }
}
