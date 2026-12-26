package com.devxrohan.nuvora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CloudStreamPaginationTest {

    private fun provider(name: String) = ProviderRef(
        name = name,
        file = File("/tmp/$name.cs3"),
        hasHome = true,
    )

    private fun title(provider: ProviderRef, id: Int) = ProviderTitle(
        provider = provider,
        name = "Movie $id",
        url = "https://example.com/${provider.name}/movie-$id",
        poster = null,
        kind = MediaKind.movie,
    )

    @Test
    fun multiPageAppendsDeduplicatesAndStopsOnHasNextFalse() {
        val p = provider("India4Movies")
        val src = SectionPageSource(p, "Telugu Movies", "Telugu Movies", hasNext = true)
        val page1 = listOf(title(p, 1), title(p, 2))
        val section = ProviderSection("Telugu Movies", page1, id = "telugu movies", hasNext = true, pageSources = listOf(src))
        val baseKeys = page1.map { it.key }.toSet()

        var state = CloudStreamPagination.syncCursors(null, section)
        assertTrue(state.hasMore)
        assertEquals(2, state.cursors.single().nextPage)

        // Page 2 contains one duplicate (Movie 2) and two new items (Movie 3, 4)
        val (afterPage2, added2) = CloudStreamPagination.applyPageResult(
            state = state,
            sourceKey = src.key,
            existingKeys = baseKeys,
            fetched = listOf(title(p, 2), title(p, 3), title(p, 4)),
            reportedHasNext = true,
        )
        state = afterPage2
        assertEquals(2, added2)
        assertEquals(listOf("Movie 3", "Movie 4"), state.extraTitles.map { it.name })
        assertEquals(3, state.cursors.single().nextPage)
        assertTrue(state.hasMore)

        // Page 3 reports hasNext = false -> pagination stops cleanly
        val (afterPage3, added3) = CloudStreamPagination.applyPageResult(
            state = state,
            sourceKey = src.key,
            existingKeys = baseKeys,
            fetched = listOf(title(p, 5)),
            reportedHasNext = false,
        )
        assertEquals(1, added3)
        assertEquals(listOf("Movie 3", "Movie 4", "Movie 5"), afterPage3.extraTitles.map { it.name })
        assertFalse(afterPage3.hasMore)
    }

    @Test
    fun loopGuardStopsWhenBuggyProviderReturnsDuplicatesWithHasNextTrue() {
        val p = provider("BuggyPlugin")
        val src = SectionPageSource(p, "Latest", "Latest", hasNext = true)
        val page1 = listOf(title(p, 1), title(p, 2))
        val section = ProviderSection("Latest", page1, id = "latest", hasNext = true, pageSources = listOf(src))
        val baseKeys = page1.map { it.key }.toSet()

        var state = CloudStreamPagination.syncCursors(null, section)

        // First empty/duplicate page -> still allows 1 more attempt
        val (after1, added1) = CloudStreamPagination.applyPageResult(state, src.key, baseKeys, page1, reportedHasNext = true)
        assertEquals(0, added1)
        assertTrue(after1.hasMore)

        // Second consecutive duplicate page -> loop guard halts pagination
        val (after2, added2) = CloudStreamPagination.applyPageResult(after1, src.key, baseKeys, page1, reportedHasNext = true)
        assertEquals(0, added2)
        assertFalse(after2.hasMore)
    }

    @Test
    fun multipleProvidersInMergedSectionPaginateIndependently() {
        val pA = provider("ProviderA")
        val pB = provider("ProviderB")
        val srcA = SectionPageSource(pA, "Popular", "Popular", hasNext = true)
        val srcB = SectionPageSource(pB, "Popular", "Popular", hasNext = true)
        val page1 = listOf(title(pA, 1), title(pB, 1))
        val section = ProviderSection("Popular", page1, id = "popular", hasNext = true, pageSources = listOf(srcA, srcB))
        val baseKeys = page1.map { it.key }.toSet()

        var state = CloudStreamPagination.syncCursors(null, section)
        // Provider A finishes on page 2, Provider B still has more
        state = CloudStreamPagination.applyPageResult(state, srcA.key, baseKeys, listOf(title(pA, 2)), reportedHasNext = false).first
        state = CloudStreamPagination.applyPageResult(state, srcB.key, baseKeys, listOf(title(pB, 2)), reportedHasNext = true).first

        assertTrue(state.hasMore)
        assertFalse(state.cursors.first { it.source.key == srcA.key }.canLoadMore)
        assertTrue(state.cursors.first { it.source.key == srcB.key }.canLoadMore)
    }

    @Test
    fun shouldPrefetchNextPage_enforcesThresholdAndGuards() {
        assertTrue(CloudStreamPagination.shouldPrefetchNextPage(lastVisibleIndex = 16, totalItemsCount = 20, threshold = 4, hasMore = true, loadingMore = false, hasError = false))
        assertFalse(CloudStreamPagination.shouldPrefetchNextPage(lastVisibleIndex = 10, totalItemsCount = 20, threshold = 4, hasMore = true, loadingMore = false, hasError = false))
        assertFalse(CloudStreamPagination.shouldPrefetchNextPage(lastVisibleIndex = 19, totalItemsCount = 20, threshold = 4, hasMore = true, loadingMore = true, hasError = false))
        assertFalse(CloudStreamPagination.shouldPrefetchNextPage(lastVisibleIndex = 19, totalItemsCount = 20, threshold = 4, hasMore = true, loadingMore = false, hasError = true))
        assertFalse(CloudStreamPagination.shouldPrefetchNextPage(lastVisibleIndex = 19, totalItemsCount = 20, threshold = 4, hasMore = false, loadingMore = false, hasError = false))
    }

    @Test
    fun searchPagination_appendsWithoutDuplicatesAndResetsOnNewQuery() {
        val p = provider("SearchProvider")
        val src = SectionPageSource(p, requestSection = null, displayName = p.name, hasNext = true)
        val query1Page1 = listOf(title(p, 10), title(p, 11))
        val query1Section = ProviderSection(p.name, query1Page1, id = p.key, hasNext = true, pageSources = listOf(src))
        val base1 = query1Page1.map { it.key }.toSet()

        var state = CloudStreamPagination.syncCursors(null, query1Section)
        val (afterP2, added2) = CloudStreamPagination.applyPageResult(
            state = state,
            sourceKey = src.key,
            existingKeys = base1,
            fetched = listOf(title(p, 11), title(p, 12), title(p, 13)),
            reportedHasNext = true,
        )
        state = afterP2
        assertEquals(2, added2)
        assertEquals(3, state.cursors.single().nextPage)
        assertEquals(listOf("Movie 12", "Movie 13"), state.extraTitles.map { it.name })

        // New search query resets pagination state back to page 2
        val query2Page1 = listOf(title(p, 99))
        val query2Section = ProviderSection(p.name, query2Page1, id = p.key, hasNext = true, pageSources = listOf(src))
        val resetState = CloudStreamPagination.syncCursors(null, query2Section)
        assertTrue(resetState.extraTitles.isEmpty())
        assertEquals(2, resetState.cursors.single().nextPage)
        assertTrue(resetState.hasMore)
    }

    @Test
    fun collectProviderHome_preservesHasNextAndPageSources() = kotlinx.coroutines.runBlocking {
        val p = provider("India4Movies")
        val src = SectionPageSource(p, requestSection = "Latest Releases", displayName = "Latest Releases", hasNext = true)
        val merged = collectProviderHome(
            sections = listOf("Latest Releases"),
            publish = {},
            sequentialDelayMs = null,
        ) { sectionName ->
            ProviderHomeReply(
                rows = listOf(
                    ProviderSection(
                        name = "Latest Releases",
                        titles = listOf(title(p, 1), title(p, 2)),
                        id = "Latest Releases",
                        requestSection = sectionName,
                        hasNext = true,
                        pageSources = listOf(src),
                    ),
                ),
            )
        }
        assertEquals(1, merged.size)
        val row = merged.single()
        assertTrue(row.hasNext)
        assertEquals("Latest Releases", row.requestSection)
        assertEquals(1, row.pageSources.size)
        assertTrue(row.pageSources.single().hasNext)
    }
}
