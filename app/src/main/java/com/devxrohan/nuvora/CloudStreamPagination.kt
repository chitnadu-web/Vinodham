package com.devxrohan.nuvora

/**
 * Pure, deterministic state machine for CloudStream category pagination.
 *
 * Guarantees:
 * - No duplicate titles (deduplicated by [ProviderTitle.key])
 * - No duplicate page requests while [loadingMore] is true
 * - Loop guard when a provider returns a buggy `hasNext = true` with 0 new unique items
 * - Preserves already-loaded titles on error and retries the exact failed page
 */
internal object CloudStreamPagination {
    const val MAX_AUTO_PAGES = 30
    const val MAX_CONSECUTIVE_EMPTY = 2

    data class SourceCursor(
        val source: SectionPageSource,
        val nextPage: Int = 2,
        val hasNext: Boolean = source.hasNext,
        val consecutiveEmptyPages: Int = 0,
    ) {
        val canLoadMore: Boolean
            get() = hasNext && nextPage <= MAX_AUTO_PAGES && consecutiveEmptyPages < MAX_CONSECUTIVE_EMPTY
    }

    data class SectionState(
        val sectionId: String,
        val extraTitles: List<ProviderTitle> = emptyList(),
        val cursors: List<SourceCursor> = emptyList(),
        val loadingMore: Boolean = false,
        val error: String? = null,
    ) {
        val hasMore: Boolean get() = cursors.any(SourceCursor::canLoadMore)
    }

    /** Creates or refreshes pagination cursors when Page 1 sections arrive/merge. */
    fun syncCursors(existing: SectionState?, section: ProviderSection): SectionState {
        val existingByKey = existing?.cursors?.associateBy { it.source.key }.orEmpty()
        val syncedCursors = section.pageSources.distinctBy(SectionPageSource::key).map { src ->
            val prev = existingByKey[src.key]
            when {
                prev == null -> SourceCursor(source = src, nextPage = 2, hasNext = src.hasNext)
                prev.nextPage == 2 && !prev.hasNext && src.hasNext -> prev.copy(source = src, hasNext = true)
                else -> prev
            }
        }
        return (existing ?: SectionState(section.id)).copy(cursors = syncedCursors)
    }

    /**
     * Merges a newly fetched page for one [SourceCursor] into [state], deduplicating against [existingKeys].
     * Updates the cursor's [SourceCursor.nextPage], [SourceCursor.hasNext], and [SourceCursor.consecutiveEmptyPages].
     */
    fun applyPageResult(
        state: SectionState,
        sourceKey: String,
        existingKeys: Set<String>,
        fetched: List<ProviderTitle>,
        reportedHasNext: Boolean,
    ): Pair<SectionState, Int> {
        val known = HashSet<String>(existingKeys.size + state.extraTitles.size)
        known.addAll(existingKeys)
        state.extraTitles.forEach { known.add(it.key) }

        val fresh = ArrayList<ProviderTitle>(fetched.size)
        for (item in fetched) {
            if (known.add(item.key)) fresh.add(item)
        }

        val updatedCursors = state.cursors.map { cursor ->
            if (cursor.source.key != sourceKey) cursor
            else {
                val emptyStreak = if (fresh.isEmpty()) cursor.consecutiveEmptyPages + 1 else 0
                val nextPage = cursor.nextPage + 1
                val stillHasNext = reportedHasNext &&
                    nextPage <= MAX_AUTO_PAGES &&
                    emptyStreak < MAX_CONSECUTIVE_EMPTY
                cursor.copy(
                    nextPage = nextPage,
                    hasNext = stillHasNext,
                    consecutiveEmptyPages = emptyStreak,
                )
            }
        }

        return state.copy(
            extraTitles = if (fresh.isEmpty()) state.extraTitles else state.extraTitles + fresh,
            cursors = updatedCursors,
            error = null,
        ) to fresh.size
    }

    /** Returns true when a lazy list/grid scroll position is close enough to the end to auto-load the next page. */
    fun shouldPrefetchNextPage(
        lastVisibleIndex: Int,
        totalItemsCount: Int,
        threshold: Int,
        hasMore: Boolean,
        loadingMore: Boolean,
        hasError: Boolean,
    ): Boolean {
        if (!hasMore || loadingMore || hasError || totalItemsCount <= 0 || lastVisibleIndex < 0) return false
        return lastVisibleIndex >= (totalItemsCount - threshold).coerceAtLeast(0)
    }
}
