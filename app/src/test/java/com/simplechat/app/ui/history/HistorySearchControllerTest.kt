package com.simplechat.app.ui.history

import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.ConversationSearchHit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin history-search page lifecycle
 * (`HistorySearchState.kt`) and its Compose-facing controller, plus the
 * compatibility projection `HistoryViewModel` publishes as `searchPage`.
 *
 * Two full suites live in this file so the JNI boundary removal dropped no
 * assertion:
 * - the 35 former Rust `history_search.rs` tests (wire shapes, updateQuery /
 *   loadMore / results / failed / restart transitions, generation staleness,
 *   paging arithmetic, restore normalization and event rejection), ported
 *   one-for-one to the pure state machine;
 * - the 33 former controller tests (DTO encoding, raw event dispatch, paging,
 *   failure/retry, restart, save/restore, corrupt restore, closed controller,
 *   independent controllers, and the `HistorySearchPageFlow` + `commitResults`
 *   / `commitFailure` production protocol). They are now plain JUnit with no
 *   `Assume` gates: `HistoryViewModel` itself still needs Android's `Main`
 *   dispatcher / `android.util.Log` / a Room-backed repository, so the page-flow
 *   tests drive the production projection and commit helpers directly through
 *   the same sequences the device regressions use (`HotfixRegression`
 *   100→109, immediate loading/cleared hits, empty result;
 *   `SearchNavigationRegression` 25/24-hit pages and `history.query`).
 */
class HistorySearchControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in the former `history_search.rs`
        // (`default_state_json_is_locked` / `searching_state_json_is_locked_...`).
        const val DEFAULT_JSON =
            """{"query":"","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}"""
        const val SEARCHING_JSON =
            """{"query":"needle","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}"""
        const val MORE_JSON =
            """{"query":"needle","limit":100,"isLoading":false,"hasMore":true,"failed":false,"generation":1}"""
        const val PAGING_JSON =
            """{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":false,"generation":2}"""
        const val FAILED_KEPT_JSON =
            """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2}"""
    }

    /** [count] distinct hits with stable ids, mirroring Room's `limit + 1` lookahead rows. */
    private fun rows(count: Int): List<ConversationSearchHit> = List(count) { index -> hit(index) }

    private fun hit(index: Int): ConversationSearchHit = ConversationSearchHit(
        conversation = ConversationEntity(
            id = "conv-$index",
            title = "Title $index",
            mode = "CREATIVE",
            provider = "DEEPSEEK",
            model = "deepseek-flash",
            createdAt = 1_000L + index,
            updatedAt = 1_000L + index,
        ),
        snippet = "needle $index",
        messageId = "msg-$index",
        messageRole = "user",
        messageCreatedAt = 1_000L + index,
    )

    // ── State-machine helpers ─────────────────────────────────────────────────

    private fun state(json: String): HistorySearchStateDto =
        decodeHistorySearchState(json) ?: error("expected valid state json: $json")

    private fun save(state: HistorySearchStateDto): String =
        HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), state)

    private fun event(json: String): HistorySearchEvent =
        parseHistorySearchEvent(json) ?: error("expected valid event json: $json")

    private fun apply(state: HistorySearchStateDto, event: HistorySearchEvent): HistorySearchStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        return next
    }

    /** Applies one wire-shape event to [state] and checks the invariants. */
    private fun on(state: HistorySearchStateDto, json: String): HistorySearchStateDto =
        apply(state, event(json))

    private fun query(value: String): HistorySearchEvent = HistorySearchEvent.UpdateQuery(value)

    private fun results(generation: Long, received: Int): HistorySearchEvent =
        HistorySearchEvent.Results(generation, received)

    private fun failed(generation: Long, keepHits: Boolean): HistorySearchEvent =
        HistorySearchEvent.Failed(generation, keepHits)

    private fun restart(keepHits: Boolean): HistorySearchEvent = HistorySearchEvent.Restart(keepHits)

    /** Search "needle" and accept a first page of [limit] rows out of `limit + 1` fetched. */
    private fun sampleFirstPage(limit: Int): HistorySearchStateDto {
        var next = apply(HistorySearchStateDto(), query("needle"))
        next = apply(next, results(1, limit + 1))
        return next
    }

    // ══ Pure state machine: former Rust `history_search` tests ═══════════════

    // ── Wire shape ────────────────────────────────────────────────────────────

    @Test
    fun defaultStateJsonIsLocked() {
        val default = HistorySearchStateDto()
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, save(default))
        assertTrue(default.invariantsHold())
    }

    @Test
    fun searchingStateJsonIsLockedAndCamelCase() {
        val loading = apply(HistorySearchStateDto(), query("needle"))
        assertEquals(
            """{"query":"needle","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}""",
            save(loading),
        )
        assertEquals(loading, state(save(loading)))

        val more = apply(loading, results(1, 101))
        assertEquals(
            """{"query":"needle","limit":100,"isLoading":false,"hasMore":true,"failed":false,"generation":1}""",
            save(more),
        )
        val paging = apply(more, HistorySearchEvent.LoadMore)
        assertEquals(
            """{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":false,"generation":2}""",
            save(paging),
        )
        val keptFailure = apply(paging, failed(2, true))
        assertEquals(
            """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2}""",
            save(keptFailure),
        )
        val restarted = apply(keptFailure, restart(false))
        assertEquals(
            """{"query":"needle","limit":200,"isLoading":true,"hasMore":false,"failed":false,"generation":3}""",
            save(restarted),
        )
    }

    @Test
    fun eventJsonShapesAreLocked() {
        val cases = listOf(
            query("needle") to """{"type":"updateQuery","value":"needle"}""",
            HistorySearchEvent.LoadMore to """{"type":"loadMore"}""",
            results(2, 150) to """{"type":"results","generation":2,"received":150}""",
            failed(2, true) to """{"type":"failed","generation":2,"keepHits":true}""",
            failed(2, false) to """{"type":"failed","generation":2,"keepHits":false}""",
            restart(false) to """{"type":"restart","keepHits":false}""",
            restart(true) to """{"type":"restart","keepHits":true}""",
        )
        for ((value, json) in cases) {
            assertEquals(json, value.toJson())
            assertEquals(value, event(json))
        }

        // `keepHits` is optional on the two retry-ish events; omitting it means
        // "do not keep hits" (plain failed page / options re-search).
        assertEquals(failed(2, false), event("""{"type":"failed","generation":2}"""))
        assertEquals(restart(false), event("""{"type":"restart"}"""))
    }

    // ── updateQuery ───────────────────────────────────────────────────────────

    @Test
    fun updateQueryStartsASearchAndPreservesTheRawValue() {
        val next = apply(HistorySearchStateDto(), query("  needle  "))
        assertEquals("  needle  ", next.query)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, next.limit)
        assertTrue(next.isLoading)
        assertFalse(next.hasMore)
        assertFalse(next.failed)
        assertEquals(1L, next.generation)
    }

    @Test
    fun sameQueryIsANoOp() {
        val failedPage = apply(sampleFirstPage(100), failed(1, false))
        // Same raw value after a failure: no retry, no reset, no bump.
        assertEquals(failedPage, apply(failedPage, query("needle")))
        // Even when the current state is loading a first page.
        val loading = apply(HistorySearchStateDto(), query("needle"))
        assertEquals(loading, apply(loading, query("needle")))
    }

    @Test
    fun whitespaceQueryIsBlankButPreserved() {
        val next = apply(HistorySearchStateDto(), query("   "))
        assertEquals("   ", next.query)
        assertEquals(next, HistorySearchStateDto().apply(query("   ")))
        assertFalse(next.isLoading)
        assertFalse(next.hasMore)
        assertFalse(next.failed)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, next.limit)
        assertEquals(1L, next.generation)
        assertTrue(next.invariantsHold())

        // Typing after whitespace is a new query that starts loading.
        val typed = apply(next, query("  x"))
        assertEquals("  x", typed.query)
        assertTrue(typed.isLoading)
        assertEquals(2L, typed.generation)
    }

    @Test
    fun blankQueryResetsToAnIdleEmptyPage() {
        val loaded = apply(sampleFirstPage(100), HistorySearchEvent.LoadMore)
        val cleared = apply(loaded, query(""))
        assertEquals("", cleared.query)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, cleared.limit)
        assertFalse(cleared.isLoading)
        assertFalse(cleared.hasMore)
        assertFalse(cleared.failed)
        assertEquals(3L, cleared.generation)

        // Blanking an already blank search is the same value: a no-op that
        // neither bumps the generation nor revives anything.
        val twice = apply(cleared, query(""))
        assertEquals(cleared, twice)
        assertEquals(3L, twice.generation)
        assertFalse(twice.isLoading)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, twice.limit)

        // A whitespace-only value differs from the empty string: it is stored
        // raw and still is an idle blank page.
        val spaces = apply(cleared, query("   "))
        assertEquals("   ", spaces.query)
        assertEquals(4L, spaces.generation)
        assertFalse(spaces.isLoading)
        assertFalse(spaces.hasMore)
        assertFalse(spaces.failed)
    }

    @Test
    fun newQueryResetsPagingAndDropsThePreviousPage() {
        val loaded = apply(sampleFirstPage(100), HistorySearchEvent.LoadMore)
        val withMore = apply(loaded, results(2, 201))
        assertTrue(withMore.invariantsHold())
        assertTrue(withMore.hasMore)
        assertEquals(200, withMore.limit)

        val next = apply(withMore, query("other"))
        assertEquals("other", next.query)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, next.limit)
        assertTrue(next.isLoading)
        assertFalse("the old page's hasMore must not leak", next.hasMore)
        assertFalse(next.failed)
        assertEquals(3L, next.generation)
    }

    @Test
    fun updateQuerySameValueAfterFailureDoesNotRetry() {
        val loading = apply(HistorySearchStateDto(), query("needle"))
        val failedPage = apply(loading, failed(1, false))
        assertTrue(failedPage.failed)
        assertEquals(failedPage, apply(failedPage, query("needle")))
        // A real retry is `restart`.
        val retried = apply(failedPage, restart(false))
        assertTrue(retried.isLoading)
        assertFalse(retried.failed)
        assertEquals(2L, retried.generation)
    }

    // ── loadMore ──────────────────────────────────────────────────────────────

    @Test
    fun loadMoreRequiresMoreResultsAndAnIdlePage() {
        // Fresh page: nothing more to load.
        val fresh = HistorySearchStateDto()
        assertEquals(fresh, apply(fresh, HistorySearchEvent.LoadMore))

        // First page fully consumed: hasMore is false.
        val exhausted = apply(sampleFirstPage(100), results(1, 100))
        assertFalse(exhausted.hasMore)
        assertEquals(exhausted, apply(exhausted, HistorySearchEvent.LoadMore))

        // While the first page is still loading.
        val loading = apply(HistorySearchStateDto(), query("needle"))
        assertEquals(loading, apply(loading, HistorySearchEvent.LoadMore))
    }

    @Test
    fun loadMoreGrowsLimitAndGeneration() {
        val first = sampleFirstPage(100)
        assertTrue(first.hasMore)
        val more = apply(first, HistorySearchEvent.LoadMore)
        assertEquals("needle", more.query)
        assertEquals(200, more.limit)
        assertTrue(more.isLoading)
        assertTrue("the button stays until the next page answers", more.hasMore)
        assertFalse(more.failed)
        assertEquals(2L, more.generation)

        // A second page with 150 rows is the last one: limit 200, no more.
        val last = apply(more, results(2, 150))
        assertEquals(200, last.limit)
        assertFalse(last.isLoading)
        assertFalse(last.hasMore)
        assertFalse(last.failed)
        assertEquals(2L, last.generation)
    }

    @Test
    fun loadMoreIsIgnoredWhileAlreadyLoading() {
        val first = sampleFirstPage(100)
        val loadingMore = apply(first, HistorySearchEvent.LoadMore)
        assertEquals(
            loadingMore,
            apply(loadingMore, HistorySearchEvent.LoadMore),
        )
        assertEquals(200, loadingMore.limit)
        assertEquals(2L, loadingMore.generation)
    }

    @Test
    fun loadMoreCanWalkAcrossSeveralPages() {
        val first = sampleFirstPage(100)
        val secondLoading = apply(first, HistorySearchEvent.LoadMore)
        val second = apply(secondLoading, results(2, 201))
        assertEquals(200, second.limit)
        assertTrue("201 fetched > 200 kept", second.hasMore)

        val thirdLoading = apply(second, HistorySearchEvent.LoadMore)
        assertEquals(300, thirdLoading.limit)
        assertEquals(3L, thirdLoading.generation)
        val third = apply(thirdLoading, results(3, 300))
        assertFalse("exactly `limit` rows: no lookahead row", third.hasMore)
        assertEquals(300, third.limit)

        val afterLast = apply(third, HistorySearchEvent.LoadMore)
        assertEquals(third, afterLast)
    }

    // ── results ───────────────────────────────────────────────────────────────

    @Test
    fun resultsAcceptTheCurrentGenerationAndComputeHasMore() {
        var current = apply(HistorySearchStateDto(), query("needle"))

        // `limit + 1` rows fetched: the extra row becomes hasMore = true.
        current = apply(current, results(1, 101))
        assertFalse(current.isLoading)
        assertTrue(current.hasMore)
        assertFalse(current.failed)
        assertEquals("needle", current.query)
        assertEquals(100, current.limit)

        // Exactly `limit` rows: nothing more.
        val exact = apply(sampleFirstPage(100), results(1, 100))
        assertFalse(exact.hasMore)
        assertFalse(exact.isLoading)

        // Nothing found still finishes the load (no stuck spinner).
        val empty = apply(sampleFirstPage(100), results(1, 0))
        assertFalse(empty.isLoading)
        assertFalse(empty.hasMore)
        assertFalse(empty.failed)
        assertEquals(1L, empty.generation)

        // The boundary follows the current limit, not a hard-coded 100.
        val paging = apply(sampleFirstPage(100), HistorySearchEvent.LoadMore)
        val atLimit = apply(paging, results(2, 200))
        assertFalse(atLimit.hasMore)
        val overLimit = apply(paging, results(2, 201))
        assertTrue(overLimit.hasMore)
    }

    @Test
    fun resultsForTheSameGenerationCanRefreshThePage() {
        // A Room flow may re-emit for the same in-flight search after a DB
        // change; each emission replaces the page, exactly like the old collect.
        val first = sampleFirstPage(100)
        val fewer = apply(first, results(1, 50))
        assertEquals(100, fewer.limit)
        assertFalse(fewer.isLoading)
        assertFalse(fewer.hasMore)
        assertEquals(1L, fewer.generation)

        val moreAgain = apply(fewer, results(1, 150))
        assertTrue(moreAgain.hasMore)
        assertFalse(moreAgain.failed)
    }

    @Test
    fun staleResultsAreIgnored() {
        // Loading "other" (generation 2): an answer for generation 1 arrives
        // late and must not finish the current load or set hasMore.
        val loading = apply(
            apply(HistorySearchStateDto(), query("first")),
            query("other"),
        )
        val stale = apply(loading, results(1, 101))
        assertEquals(loading, stale)
        assertTrue(stale.isLoading)
        assertFalse(stale.hasMore)

        // A future/unknown generation is ignored too.
        val future = apply(loading, results(3, 101))
        assertEquals(loading, future)
        // Generation 0 was never a request generation.
        val zero = apply(loading, results(0, 101))
        assertEquals(loading, zero)
    }

    @Test
    fun resultsAreIgnoredForABlankQuery() {
        val default = HistorySearchStateDto()
        assertEquals(default, apply(default, results(0, 101)))

        val blank = apply(apply(default, query("x")), query(""))
        assertFalse(blank.isLoading)
        assertEquals(blank, apply(blank, results(blank.generation, 101)))
    }

    @Test
    fun oldQueryResultsCannotOverwriteANewQuery() {
        val first = sampleFirstPage(100)
        val secondQuery = apply(first, query("second"))
        assertTrue(secondQuery.isLoading)
        assertEquals(2L, secondQuery.generation)

        // Old generation: ignored, new query keeps loading with no hasMore.
        assertEquals(secondQuery, apply(secondQuery, results(1, 101)))

        // Current generation: accepted under the new query.
        val answered = apply(secondQuery, results(2, 3))
        assertEquals("second", answered.query)
        assertFalse(answered.isLoading)
        assertFalse(answered.hasMore)
        assertEquals(2L, answered.generation)
    }

    @Test
    fun staleLoadMoreResultsCannotOverwriteANewQuery() {
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        assertEquals(200, paging.limit)
        assertEquals(2L, paging.generation)

        // User types a new keyword while the second page is in flight.
        val nextQuery = apply(paging, query("second"))
        assertEquals(100, nextQuery.limit)
        assertTrue(nextQuery.isLoading)
        assertEquals(3L, nextQuery.generation)

        // The old load-more answer (generation 2) arrives late: ignored.
        val late = apply(nextQuery, results(2, 250))
        assertEquals(nextQuery, late)
        assertEquals(100, late.limit)
        assertEquals("second", late.query)

        // The new query's own answer is accepted with its own page size.
        val answered = apply(late, results(3, 25))
        assertFalse(answered.isLoading)
        assertFalse(answered.hasMore)
        assertEquals("second", answered.query)
        assertEquals(100, answered.limit)
    }

    @Test
    fun staleLoadMoreResultsCannotOverwriteARestartedSearch() {
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        assertEquals(2L, paging.generation)

        // Options changed while the load-more was in flight: same query, reset
        // page, new generation. The limit stays where the user expanded it.
        val restarted = apply(paging, restart(false))
        assertEquals("needle", restarted.query)
        assertEquals(200, restarted.limit)
        assertTrue(restarted.isLoading)
        assertFalse(restarted.hasMore)
        assertEquals(3L, restarted.generation)

        // The old load-more answer (generation 2) must not flip the restart.
        assertEquals(restarted, apply(restarted, results(2, 250)))

        // The restarted request (generation 3) is accepted.
        val answered = apply(restarted, results(3, 150))
        assertFalse(answered.isLoading)
        assertFalse(answered.hasMore)
        assertEquals(200, answered.limit)
    }

    // ── failed ────────────────────────────────────────────────────────────────

    @Test
    fun failedFirstPageIsAPlainFailedPage() {
        val loading = apply(HistorySearchStateDto(), query("needle"))
        val plain = apply(loading, failed(1, false))
        assertEquals(
            """{"query":"needle","limit":100,"isLoading":false,"hasMore":false,"failed":true,"generation":1}""",
            save(plain),
        )
        assertTrue(plain.invariantsHold())

        // Omitting `keepHits` on the wire is the same as false.
        assertEquals(plain, on(loading, """{"type":"failed","generation":1}"""))
    }

    @Test
    fun failedLoadMoreKeepsHasMoreAndCanBeRetried() {
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        val kept = apply(paging, failed(2, true))
        assertFalse(kept.isLoading)
        assertTrue(kept.failed)
        assertTrue("the kept page can still be paginated / retried", kept.hasMore)
        assertEquals(200, kept.limit)
        assertEquals(2L, kept.generation)

        // Retry: allowed even though failed, because loading is done and
        // hasMore is still set. A new attempt clears the failure.
        val retried = apply(kept, HistorySearchEvent.LoadMore)
        assertEquals(300, retried.limit)
        assertTrue(retried.isLoading)
        assertFalse(retried.failed)
        assertTrue(retried.hasMore)
        assertEquals(3L, retried.generation)

        // Answer for the retry clears everything and ends paging.
        val answered = apply(retried, results(3, 120))
        assertFalse(answered.isLoading)
        assertFalse(answered.failed)
        assertFalse(answered.hasMore)
        assertEquals(300, answered.limit)
        assertEquals(3L, answered.generation)
    }

    @Test
    fun failedWithoutKeptHitsClearsHasMore() {
        // Even if a previous page had more, a failure that does not keep the
        // hits becomes a plain failed page (old `SearchPage(query, failed=true)`).
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        val plain = apply(paging, failed(2, false))
        assertFalse(plain.isLoading)
        assertTrue(plain.failed)
        assertFalse(plain.hasMore)
        assertEquals(200, plain.limit)

        // No load-more retry is offered from a plain failed page.
        assertEquals(plain, apply(plain, HistorySearchEvent.LoadMore))

        // The same holds for a failure on a refreshed page for the same
        // generation (first page had hasMore, a later emission failed).
        val refreshed = apply(first, failed(1, false))
        assertTrue(refreshed.failed)
        assertFalse(refreshed.hasMore)
    }

    @Test
    fun staleFailureIsIgnored() {
        // Old query failing after the user already typed a new one.
        val first = apply(HistorySearchStateDto(), query("first"))
        val second = apply(first, query("second"))
        assertEquals(second, apply(second, failed(1, false)))
        assertEquals(second, apply(second, failed(1, true)))
        assertTrue(second.isLoading)
        assertFalse(second.failed)

        // Old load-more failing after an options restart.
        val firstPage = sampleFirstPage(100)
        val paging = apply(firstPage, HistorySearchEvent.LoadMore)
        val restarted = apply(paging, restart(false))
        val stale = apply(restarted, failed(2, true))
        assertEquals(restarted, stale)
        assertTrue(stale.isLoading)
        assertFalse(stale.failed)
        assertFalse(stale.hasMore)

        // Unknown/future generation is ignored as well.
        assertEquals(restarted, apply(restarted, failed(99, false)))
    }

    @Test
    fun failureIsIgnoredForABlankQuery() {
        val default = HistorySearchStateDto()
        assertEquals(default, apply(default, failed(0, false)))

        val blank = apply(apply(default, query("x")), query(""))
        assertEquals(blank, apply(blank, failed(blank.generation, true)))
        assertFalse(blank.failed)
    }

    // ── restart / options re-search ───────────────────────────────────────────

    @Test
    fun restartClearsThePageButKeepsLimitAndQuery() {
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        val second = apply(paging, results(2, 150))
        assertEquals(200, second.limit)

        val restarted = apply(second, restart(false))
        assertEquals("needle", restarted.query)
        assertEquals(200, restarted.limit)
        assertTrue(restarted.isLoading)
        assertFalse(restarted.hasMore)
        assertFalse(restarted.failed)
        assertEquals(3L, restarted.generation)
    }

    @Test
    fun restartWithKeepHitsPreservesHasMore() {
        val paging = apply(sampleFirstPage(100), HistorySearchEvent.LoadMore)
        val kept = apply(paging, failed(2, true))

        val retried = apply(kept, restart(true))
        assertEquals("needle", retried.query)
        assertEquals(200, retried.limit)
        assertTrue(retried.isLoading)
        assertTrue("kept hits stay paginatable", retried.hasMore)
        assertFalse("a new attempt clears the previous failure", retried.failed)
        assertEquals(3L, retried.generation)

        // Answer for the retry is accepted and finishes the page.
        val answered = apply(retried, results(3, 120))
        assertFalse(answered.isLoading)
        assertFalse(answered.hasMore)
        assertFalse(answered.failed)
    }

    @Test
    fun restartRecoversFromAFailedFirstPage() {
        val loading = apply(HistorySearchStateDto(), query("needle"))
        val failedPage = apply(loading, failed(1, false))
        val retried = apply(failedPage, restart(false))
        assertTrue(retried.isLoading)
        assertFalse(retried.failed)
        assertFalse(retried.hasMore)
        assertEquals(100, retried.limit)
        assertEquals(2L, retried.generation)

        val answered = apply(retried, results(2, 101))
        assertFalse(answered.isLoading)
        assertTrue(answered.hasMore)
        assertFalse(answered.failed)
        assertEquals(2L, answered.generation)
    }

    @Test
    fun restartOnABlankQueryResetsToIdle() {
        val default = HistorySearchStateDto()
        val restarted = apply(default, restart(false))
        assertEquals("", restarted.query)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, restarted.limit)
        assertFalse(restarted.isLoading)
        assertFalse(restarted.hasMore)
        assertFalse(restarted.failed)
        assertEquals(1L, restarted.generation)

        val blank = apply(apply(default, query("x")), query("  "))
        val normalized = apply(blank, restart(true))
        assertEquals("  ", normalized.query)
        assertFalse(normalized.isLoading)
        assertFalse(normalized.hasMore)
        assertFalse(normalized.failed)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, normalized.limit)
        assertEquals(blank.generation + 1, normalized.generation)
    }

    @Test
    fun restartInvalidatesThePreviousGeneration() {
        val first = sampleFirstPage(100)
        assertTrue(first.hasMore)
        val restarted = apply(first, restart(false))
        assertEquals(2L, restarted.generation)

        // In-flight first-page refresh for generation 1 arrives late.
        assertEquals(restarted, apply(restarted, results(1, 101)))
        // The restarted attempt itself can answer.
        val answered = apply(restarted, results(2, 101))
        assertTrue(answered.hasMore)
        assertEquals("needle", answered.query)
    }

    // ── generation accounting ─────────────────────────────────────────────────

    @Test
    fun generationIsMonotonicAndIgnoredEventsDoNotBumpIt() {
        var current = HistorySearchStateDto()
        assertEquals(0L, current.generation)

        current = apply(current, query("a")) // 1
        current = apply(current, results(1, 101)) // unchanged
        assertEquals(1L, current.generation)

        // Rejected events: stale result, stale failure, loadMore while loading
        // (state is settled here, so force loading first).
        assertEquals(1L, apply(current, results(0, 10)).generation)
        assertEquals(1L, apply(current, failed(0, false)).generation)

        current = apply(current, HistorySearchEvent.LoadMore) // 2
        assertEquals(2L, current.generation)
        assertEquals(2L, apply(current, HistorySearchEvent.LoadMore).generation)

        current = apply(current, failed(2, true)) // unchanged
        current = apply(current, restart(false)) // 3
        assertEquals(3L, current.generation)
        current = apply(current, results(3, 10)) // unchanged
        current = apply(current, query("b")) // 4
        current = apply(current, query("")) // 5
        current = apply(current, restart(false)) // 6 (blank restart still bumps)
        assertEquals(6L, current.generation)
        current = apply(current, query("c")) // 7
        assertEquals(7L, current.generation)
        assertTrue(current.isLoading)
    }

    // ── restore ───────────────────────────────────────────────────────────────

    @Test
    fun restoreRoundTripsAMidSearchSnapshot() {
        val first = sampleFirstPage(100)
        val paging = apply(first, HistorySearchEvent.LoadMore)
        val snapshot = apply(paging, failed(2, true))
        val json = save(snapshot)

        val restored = state(json)
        assertEquals(snapshot, restored)
        assertTrue(restored.invariantsHold())
        // A restored snapshot is still a live state machine: its generation is
        // the one Kotlin would submit results for.
        assertEquals(2L, restored.generation)
        val retried = apply(restored, HistorySearchEvent.LoadMore)
        assertEquals(3L, retried.generation)
        assertEquals(300, retried.limit)
    }

    @Test
    fun restoreRejectsMalformedOrWrongShapedJson() {
        // Blank restores the default.
        assertEquals(HistorySearchStateDto(), state(""))
        assertEquals(HistorySearchStateDto(), state("   "))

        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "null",
            "\"needle\"",
            "100",
            """{"query":1}""",
            """{"limit":"100"}""",
            """{"isLoading":"yes"}""",
            """{"hasMore":1}""",
            """{"failed":null}""",
            """{"generation":-1}""",
            """{"generation":1.5}""",
            """{"limit":-100}""",
        )) {
            assertNull("expected restore to reject $bad", decodeHistorySearchState(bad))
        }
    }

    @Test
    fun restoreRepairsInconsistentSnapshots() {
        // Unknown fields are ignored, missing fields take defaults.
        val partial = state("""{"query":"needle","futureField":{"nested":true}}""")
        assertEquals(HistorySearchStateDto(query = "needle"), partial)

        // A blank query drops the limit and every active flag, but keeps the
        // generation.
        val blank = state(
            """{"query":"   ","limit":300,"isLoading":true,"hasMore":true,"failed":true,"generation":9}""",
        )
        assertEquals("   ", blank.query)
        assertEquals(HISTORY_SEARCH_PAGE_SIZE, blank.limit)
        assertFalse(blank.isLoading)
        assertFalse(blank.hasMore)
        assertFalse(blank.failed)
        assertEquals(9L, blank.generation)
        assertTrue(blank.invariantsHold())

        // A limit that is not a positive multiple of the page size falls back.
        for (badLimit in listOf(0, 1, 99, 101, 150, 250)) {
            val repaired = state("""{"query":"needle","limit":$badLimit}""")
            assertEquals(HISTORY_SEARCH_PAGE_SIZE, repaired.limit)
            assertTrue(repaired.invariantsHold())
        }

        // Loading and failed together: the in-flight attempt wins and the
        // stale failure is dropped.
        val both = state(
            """{"query":"needle","limit":200,"isLoading":true,"hasMore":true,"failed":true,"generation":4}""",
        )
        assertTrue(both.isLoading)
        assertFalse(both.failed)
        assertTrue(both.hasMore)
        assertEquals(200, both.limit)
        assertEquals(4L, both.generation)
        assertTrue(both.invariantsHold())

        // A consistent snapshot survives untouched.
        val active = state(
            """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":4}""",
        )
        assertFalse(active.isLoading)
        assertTrue(active.hasMore)
        assertTrue(active.failed)
        assertEquals(200, active.limit)
        assertEquals(4L, active.generation)
        assertTrue(active.invariantsHold())
    }

    @Test
    fun applyJsonRejectsMalformedEvents() {
        val current = sampleFirstPage(100)
        for (bad in listOf(
            "",
            "not json",
            "{}",
            "[]",
            "null",
            """{"type":"explode"}""",
            """{"type":"updateQuery"}""",
            """{"type":"updateQuery","value":1}""",
            """{"type":"update_query","value":"x"}""",
            """{"type":"results"}""",
            """{"type":"results","generation":1}""",
            """{"type":"results","generation":1,"received":-1}""",
            """{"type":"results","generation":1,"received":"101"}""",
            """{"type":"results","received":101}""",
            """{"type":"failed"}""",
            """{"type":"failed","generation":"1"}""",
            """{"type":"failed","generation":1,"keepHits":"yes"}""",
            """{"type":"restart","keepHits":1}""",
        )) {
            assertNull("bad event: $bad", parseHistorySearchEvent(bad))
            // Parsing fails before any transition, so the state is untouched.
            assertEquals(current, sampleFirstPage(100))
        }
    }

    // ══ Controller behaviour: former JNI-backed tests, now pure JVM ══════════

    @Test
    fun defaultDtoMatchesDefaultsAndEncodesByteForByte() {
        val dto = HistorySearchStateDto()
        assertEquals("", dto.query)
        assertEquals(100, dto.limit)
        assertFalse(dto.isLoading)
        assertFalse(dto.hasMore)
        assertFalse(dto.failed)
        assertEquals(0L, dto.generation)

        assertEquals(DEFAULT_JSON, HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), dto))
        assertEquals(dto, HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun dtoDecodesASearchingSnapshotAndUnknownFutureFields() {
        val decoded = HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), FAILED_KEPT_JSON)
        assertEquals("needle", decoded.query)
        assertEquals(200, decoded.limit)
        assertFalse(decoded.isLoading)
        assertTrue(decoded.hasMore)
        assertTrue(decoded.failed)
        assertEquals(2L, decoded.generation)
        assertEquals(FAILED_KEPT_JSON, HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), decoded))

        // A newer writer may add fields; an older reader must still read it.
        val future =
            """{"futureField":{"nested":true},"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2,"later":1}"""
        assertEquals(decoded, HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), future))
    }

    @Test
    fun freshControllerStartsFromDefaultAndSnapshotMatchesDto() {
        HistorySearchController().use { search ->
            assertEquals(HistorySearchStateDto(), search.state)
            assertEquals(HistorySearchStateDto(), search.stateFlow.value)
            assertEquals("", search.query)
            assertEquals(100, search.limit)
            assertFalse(search.isLoading)
            assertFalse(search.hasMore)
            assertFalse(search.failed)
            assertEquals(0L, search.generation)
            assertEquals(DEFAULT_JSON, search.saveJson())
            assertFalse(search.closed)
        }
    }

    @Test
    fun updateQueryStartsSearchingAndSameValueIsANoOp() {
        HistorySearchController().use { search ->
            val searching = search.updateQuery("needle")
            assertNotNull(searching)
            assertEquals(SEARCHING_JSON, search.saveJson())
            assertEquals("needle", search.query)
            assertEquals(100, search.limit)
            assertTrue(search.isLoading)
            assertFalse(search.hasMore)
            assertFalse(search.failed)
            assertEquals(1L, search.generation)
            assertEquals(searching, search.state)
            assertEquals(searching, search.stateFlow.value)

            // Same raw value: unchanged snapshot, same generation, still loading.
            val same = search.updateQuery("needle")
            assertEquals(searching, same)
            assertEquals(searching, search.state)
            assertEquals(1L, search.generation)

            // The raw value is compared, so trailing whitespace is a new query.
            val spaced = search.updateQuery("needle ")
            assertEquals("needle ", spaced?.query)
            assertEquals(2L, spaced?.generation)
            assertTrue(spaced?.isLoading == true)
            assertEquals(spaced, search.stateFlow.value)
            assertEquals(
                """{"query":"needle ","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":2}""",
                search.saveJson(),
            )
        }
    }

    @Test
    fun newQueryClearsThePreviousPageAndResetsLimit() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(200, paging.limit)
            search.results(paging.generation, received = 201)
            assertTrue(search.hasMore)
            assertEquals(
                """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":false,"generation":2}""",
                search.saveJson(),
            )

            val next = search.updateQuery("other")!!
            assertEquals("other", next.query)
            assertEquals(100, next.limit)
            assertTrue(next.isLoading)
            assertFalse(next.hasMore)
            assertFalse(next.failed)
            assertEquals(paging.generation + 1, next.generation)
            assertEquals(next, search.state)
            assertEquals(next, search.stateFlow.value)

            // An answer for the previous page is rejected and reports the
            // (different) current generation so the caller can skip its hits.
            val stale = search.results(paging.generation, received = 300)!!
            assertEquals(next, stale)
            assertEquals(next.generation, search.generation)
            assertTrue(search.isLoading)
            assertFalse(search.hasMore)

            // The new query's own answer is accepted.
            val answered = search.results(next.generation, received = 5)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.hasMore)
            assertFalse(answered.failed)
            assertEquals("other", answered.query)
            assertEquals(100, answered.limit)
            assertEquals(next.generation, answered.generation)
        }
    }

    @Test
    fun blankQueryResetsToAnIdleEmptyPageAndNoOpWhenAlreadyBlank() {
        HistorySearchController().use { search ->
            // Blanking an already blank page: same value, no-op.
            assertEquals(HistorySearchStateDto(), search.updateQuery(""))
            assertEquals(DEFAULT_JSON, search.saveJson())

            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(200, search.limit)

            val cleared = search.updateQuery("")!!
            assertEquals("", cleared.query)
            assertEquals(100, cleared.limit)
            assertFalse(cleared.isLoading)
            assertFalse(cleared.hasMore)
            assertFalse(cleared.failed)
            assertEquals(paging.generation + 1, cleared.generation)
            assertEquals(cleared, search.stateFlow.value)

            // Whitespace-only differs from "" and is stored as a raw, idle page.
            val spaces = search.updateQuery("   ")!!
            assertEquals("   ", spaces.query)
            assertEquals(100, spaces.limit)
            assertFalse(spaces.isLoading)
            assertFalse(spaces.hasMore)
            assertFalse(spaces.failed)
            assertEquals(cleared.generation + 1, spaces.generation)

            // A late answer for the old loaded page is ignored.
            assertEquals(spaces, search.results(paging.generation, received = 250)!!)
            assertFalse(search.isLoading)
            assertFalse(search.hasMore)
            assertEquals(spaces, search.failed(paging.generation, keepHits = true)!!)
            assertFalse(search.failed)
        }
    }

    @Test
    fun resultsAcceptTheCurrentGenerationAndComputeHasMoreThroughController() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            // limit + 1 rows fetched: the extra row becomes hasMore = true.
            val more = search.results(first.generation, received = 101)!!
            assertEquals(MORE_JSON, search.saveJson())
            assertFalse(more.isLoading)
            assertTrue(more.hasMore)
            assertFalse(more.failed)
            assertEquals(100, more.limit)
            assertEquals(1L, more.generation)

            // Exactly `limit` rows: nothing more.
            val exact = search.results(first.generation, received = 100)!!
            assertFalse(exact.isLoading)
            assertFalse(exact.hasMore)

            // Nothing found still finishes the load (no stuck spinner).
            val empty = search.results(first.generation, received = 0)!!
            assertFalse(empty.isLoading)
            assertFalse(empty.hasMore)
            assertFalse(empty.failed)

            // The boundary follows the current limit, not a hard-coded 100.
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(200, paging.limit)
            val atLimit = search.results(paging.generation, received = 200)!!
            assertFalse(atLimit.hasMore)
            assertFalse(atLimit.isLoading)
            val overLimit = search.results(paging.generation, received = 201)!!
            assertTrue(overLimit.hasMore)
            assertFalse(overLimit.isLoading)
        }
    }

    @Test
    fun resultsForTheSameGenerationCanRefreshThePageThroughController() {
        HistorySearchController().use { search ->
            // A Room flow can re-emit for the same in-flight search after a DB
            // change; each emission replaces the page, like the old collect.
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val fewer = search.results(first.generation, received = 50)!!
            assertFalse(fewer.isLoading)
            assertFalse(fewer.hasMore)
            assertEquals(1L, fewer.generation)
            val again = search.results(first.generation, received = 150)!!
            assertTrue(again.hasMore)
            assertFalse(again.failed)
            assertEquals(1L, again.generation)
        }
    }

    @Test
    fun staleResultsAreIgnoredCompletely() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("first")!!
            val second = search.updateQuery("second")!!
            val before = search.state

            // Old query's answer (generation 1), a future one and generation 0:
            // all return the unchanged snapshot and keep the page loading.
            for (staleGeneration in listOf(first.generation, second.generation + 1, 0L)) {
                val stale = search.results(staleGeneration, received = 101)!!
                assertEquals(before, stale)
                assertEquals(second, search.state)
                assertTrue(search.isLoading)
                assertFalse(search.hasMore)
                assertEquals(second.generation, search.generation)
            }

            // Only the current generation settles the page.
            val answered = search.results(second.generation, received = 3)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.hasMore)
            assertEquals("second", answered.query)
            assertEquals(second.generation, answered.generation)
        }
    }

    @Test
    fun loadMoreOnlyRunsWhenHasMoreAndIdle() {
        HistorySearchController().use { search ->
            // Fresh page: nothing more to load.
            val fresh = search.loadMore()!!
            assertEquals(HistorySearchStateDto(), fresh)
            assertEquals(DEFAULT_JSON, search.saveJson())

            // While the first page is loading: ignored.
            val first = search.updateQuery("needle")!!
            assertEquals(first, search.loadMore()!!)
            assertEquals(100, search.limit)
            assertEquals(1L, search.generation)
            assertTrue(search.isLoading)

            // Exhausted page (hasMore = false): ignored.
            search.results(first.generation, received = 100)
            val exhausted = search.loadMore()!!
            assertFalse(exhausted.hasMore)
            assertEquals(100, exhausted.limit)
            assertEquals(1L, exhausted.generation)
            assertFalse(exhausted.isLoading)

            // Page with a lookahead row: accepted.
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(PAGING_JSON, search.saveJson())
            assertEquals(200, paging.limit)
            assertEquals(2L, paging.generation)
            assertTrue(paging.isLoading)
            assertTrue(paging.hasMore)
            assertFalse(paging.failed)

            // Already loading the next page: ignored (must not add another 100).
            assertEquals(paging, search.loadMore()!!)
            assertEquals(200, search.limit)
            assertEquals(2L, search.generation)
        }
    }

    @Test
    fun loadMoreWalksAcrossSeveralPagesAndStopsAtTheLastOne() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)

            val secondLoading = search.loadMore()!!
            assertEquals(200, secondLoading.limit)
            assertEquals(2L, secondLoading.generation)
            val second = search.results(2L, received = 201)!!
            assertTrue(second.hasMore)
            assertEquals(200, second.limit)

            val thirdLoading = search.loadMore()!!
            assertEquals(300, thirdLoading.limit)
            assertEquals(3L, thirdLoading.generation)
            val third = search.results(3L, received = 300)!!
            assertFalse(third.hasMore)
            assertEquals(300, third.limit)
            assertFalse(third.isLoading)

            // No more after the last page: loadMore is ignored.
            assertEquals(third, search.loadMore()!!)
            assertEquals(300, search.limit)
            assertEquals(3L, search.generation)
        }
    }

    @Test
    fun staleLoadMoreResultsCannotOverwriteANewQueryThroughController() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(2L, paging.generation)

            // User types a new keyword while the second page is in flight.
            val next = search.updateQuery("second")!!
            assertEquals(3L, next.generation)
            assertEquals(100, next.limit)
            assertTrue(next.isLoading)

            // The old load-more answer (generation 2) arrives late: ignored.
            val late = search.results(paging.generation, received = 250)!!
            assertEquals(next, late)
            assertEquals("second", search.query)
            assertEquals(100, search.limit)
            assertEquals(3L, search.generation)
            assertTrue(search.isLoading)
            assertFalse(search.hasMore)

            // The new query's own answer is accepted with its own page size.
            val answered = search.results(next.generation, received = 25)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.hasMore)
            assertEquals("second", answered.query)
            assertEquals(100, answered.limit)
        }
    }

    @Test
    fun staleLoadMoreResultsCannotOverwriteARestartedSearchThroughController() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            assertEquals(2L, paging.generation)

            // Options changed while the load-more was in flight: same query,
            // reset page, new generation; the expanded limit is kept.
            val restarted = search.restart(keepHits = false)!!
            assertEquals("needle", restarted.query)
            assertEquals(200, restarted.limit)
            assertTrue(restarted.isLoading)
            assertFalse(restarted.hasMore)
            assertEquals(3L, restarted.generation)

            // A late answer for the old load-more must not flip the restart.
            assertEquals(restarted, search.results(paging.generation, received = 250)!!)
            assertTrue(search.isLoading)
            assertFalse(search.hasMore)

            // The restarted request (generation 3) is accepted.
            val answered = search.results(restarted.generation, received = 150)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.hasMore)
            assertEquals(200, answered.limit)
            assertEquals(3L, answered.generation)
        }
    }

    @Test
    fun failedFirstPageIsAPlainFailedPageThroughController() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            val plain = search.failed(first.generation)!! // keepHits defaults to false
            assertFalse(plain.isLoading)
            assertTrue(plain.failed)
            assertFalse(plain.hasMore)
            assertEquals(100, plain.limit)
            assertEquals(1L, plain.generation)
            assertEquals(
                """{"query":"needle","limit":100,"isLoading":false,"hasMore":false,"failed":true,"generation":1}""",
                search.saveJson(),
            )
            assertEquals(plain, search.stateFlow.value)

            // A plain failed page cannot be paged; retry is `restart`.
            assertEquals(plain, search.loadMore()!!)
            assertTrue(search.failed)

            // The wire form without keepHits is the same plain failed page.
            val other = search.updateQuery("other")!!
            val viaWire = search.dispatch("""{"type":"failed","generation":${other.generation}}""")
            assertNotNull(viaWire)
            assertTrue(viaWire!!.failed)
            assertFalse(viaWire.hasMore)
            assertFalse(viaWire.isLoading)
        }
    }

    @Test
    fun failedLoadMoreKeepsHitsAndHasMoreAndCanBeRetried() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            val kept = search.failed(paging.generation, keepHits = true)!!
            assertEquals(FAILED_KEPT_JSON, search.saveJson())
            assertFalse(kept.isLoading)
            assertTrue(kept.failed)
            assertTrue(kept.hasMore)
            assertEquals(200, kept.limit)
            assertEquals(2L, kept.generation)

            // Retry: allowed even though failed, because loading is done and
            // hasMore is still set. A new attempt clears the failure.
            val retried = search.loadMore()!!
            assertEquals(300, retried.limit)
            assertEquals(3L, retried.generation)
            assertTrue(retried.isLoading)
            assertFalse(retried.failed)
            assertTrue(retried.hasMore)

            // The retry's answer finishes the page and clears everything.
            val answered = search.results(retried.generation, received = 120)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.failed)
            assertFalse(answered.hasMore)
            assertEquals(300, answered.limit)
            assertEquals(3L, answered.generation)

            // A stale failure from the first failed load-more is ignored.
            assertEquals(answered, search.failed(paging.generation, keepHits = true)!!)
            assertFalse(search.failed)
        }
    }

    @Test
    fun failedLoadMoreWithoutKeptHitsClearsHasMore() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            val plain = search.failed(paging.generation, keepHits = false)!!
            assertFalse(plain.isLoading)
            assertTrue(plain.failed)
            assertFalse(plain.hasMore)
            assertEquals(200, plain.limit)

            // No load-more retry is offered from a plain failed page.
            assertEquals(plain, search.loadMore()!!)
            assertTrue(search.failed)
            assertEquals(200, search.limit)

            // But an options re-search / explicit retry can run again.
            val retried = search.restart(keepHits = false)!!
            assertEquals(3L, retried.generation)
            assertTrue(retried.isLoading)
            assertFalse(retried.failed)
            assertFalse(retried.hasMore)
        }
    }

    @Test
    fun staleFailureIsIgnoredThroughController() {
        HistorySearchController().use { search ->
            // Old query failing after the user already typed a new one.
            val first = search.updateQuery("first")!!
            val second = search.updateQuery("second")!!
            for (keepHits in listOf(false, true)) {
                val stale = search.failed(first.generation, keepHits)!!
                assertEquals(second, stale)
                assertEquals(second, search.state)
            }
            assertTrue(search.isLoading)
            assertFalse(search.failed)

            // Old load-more failing after an options restart.
            val firstPage = search.updateQuery("needle")!!
            search.results(firstPage.generation, received = 101)
            val paging = search.loadMore()!!
            val restarted = search.restart(keepHits = false)!!
            val late = search.failed(paging.generation, keepHits = true)!!
            assertEquals(restarted, late)
            assertTrue(search.isLoading)
            assertFalse(search.failed)
            assertFalse(search.hasMore)

            // Unknown/future generation is ignored too.
            assertEquals(restarted, search.failed(restarted.generation + 5, keepHits = false)!!)
            assertFalse(search.failed)
        }
    }

    @Test
    fun restartClearsThePageButKeepsQueryAndExpandedLimit() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            search.results(paging.generation, received = 201)
            assertTrue(search.hasMore)

            val restarted = search.restart()!! // keepHits defaults to false
            assertEquals("needle", restarted.query)
            assertEquals(200, restarted.limit)
            assertTrue(restarted.isLoading)
            assertFalse(restarted.hasMore)
            assertFalse(restarted.failed)
            assertEquals(3L, restarted.generation)
            assertEquals(restarted, search.stateFlow.value)

            // Old generation answers are rejected; the new one is accepted.
            assertEquals(restarted, search.results(paging.generation, received = 250)!!)
            val answered = search.results(restarted.generation, received = 150)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.hasMore)
            assertFalse(answered.failed)
            assertEquals(200, answered.limit)
            assertEquals(3L, answered.generation)
        }
    }

    @Test
    fun restartWithKeepHitsPreservesHasMoreForARetry() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            search.results(first.generation, received = 101)
            val paging = search.loadMore()!!
            val kept = search.failed(paging.generation, keepHits = true)!!
            assertTrue(kept.failed)
            assertTrue(kept.hasMore)

            val retried = search.restart(keepHits = true)!!
            assertEquals("needle", retried.query)
            assertEquals(200, retried.limit)
            assertEquals(3L, retried.generation)
            assertTrue(retried.isLoading)
            assertTrue(retried.hasMore)
            assertFalse(retried.failed)

            val answered = search.results(retried.generation, received = 120)!!
            assertFalse(answered.isLoading)
            assertFalse(answered.failed)
            assertFalse(answered.hasMore)
        }
    }

    @Test
    fun restartRecoversFromAFailedFirstPageAndBumpsGeneration() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            val failed = search.failed(first.generation)!!
            assertTrue(failed.failed)

            val retried = search.restart()!!
            assertEquals(2L, retried.generation)
            assertTrue(retried.isLoading)
            assertFalse(retried.failed)
            assertFalse(retried.hasMore)
            assertEquals(100, retried.limit)
            assertEquals("needle", retried.query)

            val answered = search.results(retried.generation, received = 101)!!
            assertFalse(answered.failed)
            assertTrue(answered.hasMore)
            assertEquals(2L, answered.generation)
        }
    }

    @Test
    fun restartOnABlankQueryNormalizesToIdle() {
        HistorySearchController().use { search ->
            // Fresh blank page: restart is a no-op search that still bumps the
            // generation so any older answer becomes stale.
            val fresh = search.restart()!!
            assertEquals("", fresh.query)
            assertEquals(100, fresh.limit)
            assertFalse(fresh.isLoading)
            assertFalse(fresh.hasMore)
            assertFalse(fresh.failed)
            assertEquals(1L, fresh.generation)

            search.updateQuery("needle") // generation 2
            search.updateQuery("   ") // generation 3
            val restarted = search.restart(keepHits = true)!!
            assertEquals("   ", restarted.query)
            assertEquals(100, restarted.limit)
            assertFalse(restarted.isLoading)
            assertFalse(restarted.hasMore)
            assertFalse(restarted.failed)
            assertEquals(4L, restarted.generation)
        }
    }

    @Test
    fun updateQueryWithTheSameValueAfterAFailureDoesNotRetry() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            val failed = search.failed(first.generation)!!
            assertTrue(failed.failed)

            // Same raw value: old `if (value == query) return`; no retry, no
            // loading flag, no generation bump.
            val same = search.updateQuery("needle")!!
            assertEquals(failed, same)
            assertTrue(search.failed)
            assertFalse(search.isLoading)
            assertEquals(1L, search.generation)

            // An explicit restart is what retries the failed query.
            val retried = search.restart()!!
            assertEquals(2L, retried.generation)
            assertTrue(retried.isLoading)
            assertFalse(retried.failed)
        }
    }

    @Test
    fun generationIsMonotonicAndIgnoredEventsDoNotBumpItThroughController() {
        HistorySearchController().use { search ->
            assertEquals(0L, search.generation)

            val q1 = search.updateQuery("a")!! // generation 1
            search.results(q1.generation, received = 101)
            assertEquals(1L, search.generation)

            // Rejected/stale events leave the generation where it is.
            search.results(0L, received = 10)
            search.failed(0L, keepHits = false)
            assertEquals(1L, search.generation)

            val paging = search.loadMore()!! // generation 2
            assertEquals(2L, search.generation)
            assertEquals(paging, search.loadMore()!!) // ignored while loading
            assertEquals(2L, search.generation)

            search.failed(paging.generation, keepHits = true) // no bump
            assertEquals(2L, search.generation)
            search.restart(keepHits = false) // generation 3
            assertEquals(3L, search.generation)
            search.results(3L, received = 10) // no bump
            assertEquals(3L, search.generation)
            search.updateQuery("b") // generation 4
            assertEquals(4L, search.generation)
            search.updateQuery("") // generation 5
            assertEquals(5L, search.generation)
            assertEquals(6L, search.restart(keepHits = false)!!.generation) // 6
            assertEquals(6L, search.generation)
            search.updateQuery("c") // generation 7
            assertEquals(7L, search.generation)
            assertTrue(search.isLoading)
        }
    }

    @Test
    fun restartRoundTripsThroughSaveJsonAndConstructor() {
        val saved = HistorySearchController().use { original ->
            val first = original.updateQuery("needle")!!
            original.results(first.generation, received = 101)
            val paging = original.loadMore()!!
            original.failed(paging.generation, keepHits = true)
            val json = original.saveJson()
            assertEquals(FAILED_KEPT_JSON, json)
            json
        }

        // Companion factory.
        HistorySearchController.restore(saved).use { restored ->
            assertEquals(FAILED_KEPT_JSON, restored.saveJson())
            assertTrue(restored.failed)
            assertTrue(restored.hasMore)
            assertFalse(restored.isLoading)
            assertEquals(200, restored.limit)
            assertEquals(2L, restored.generation)
            assertEquals("needle", restored.query)

            // The restored controller is a live state machine of its own.
            val retried = restored.loadMore()!!
            assertEquals(300, retried.limit)
            assertEquals(3L, retried.generation)
            assertFalse(retried.failed)
        }
        // Primary constructor.
        HistorySearchController(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
        }
        // Restoring from the saved JSON is a fresh, independent state machine.
        HistorySearchController.restore(saved).use { restored ->
            restored.restart()
            assertEquals(
                """{"query":"needle","limit":200,"isLoading":true,"hasMore":false,"failed":false,"generation":3}""",
                restored.saveJson(),
            )
            HistorySearchController.restore(saved).use { untouched ->
                assertEquals(saved, untouched.saveJson())
                assertTrue(untouched.failed)
            }
        }
    }

    @Test
    fun corruptOrMissingRestoreFallsBackToDefaults() {
        for (bad in listOf(
            null,
            "",
            "   ",
            "not json",
            "{",
            "[]",
            "null",
            """{"query":1}""",
            """{"limit":"100"}""",
            """{"isLoading":"yes"}""",
            """{"hasMore":1}""",
            """{"generation":-1}""",
            """{"generation":1.5}""",
        )) {
            HistorySearchController.restore(bad).use { search ->
                assertNotNull("restore must always produce a usable controller: $bad", search)
                assertEquals(HistorySearchStateDto(), search.state)
                assertEquals(HistorySearchStateDto(), search.stateFlow.value)
                assertEquals(DEFAULT_JSON, search.saveJson())
                assertFalse(search.closed)
            }
        }
    }

    @Test
    fun inconsistentRestoreIsNormalized() {
        // A blank query drops limit and every active flag, but keeps generation.
        HistorySearchController.restore(
            """{"query":"   ","limit":300,"isLoading":true,"hasMore":true,"failed":true,"generation":9}""",
        ).use { search ->
            assertEquals(
                """{"query":"   ","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":9}""",
                search.saveJson(),
            )
            assertFalse(search.isLoading)
            assertFalse(search.hasMore)
            assertFalse(search.failed)
            assertEquals(100, search.limit)
            assertEquals(9L, search.generation)
            // Still usable after the repaired restore.
            search.updateQuery("needle")
            assertEquals("needle", search.query)
            assertEquals(10L, search.generation)
        }

        // A bad limit falls back to 100; loading + failed keeps the attempt and
        // drops the stale failure; the hasMore flag survives.
        HistorySearchController.restore(
            """{"query":"needle","limit":150,"isLoading":true,"hasMore":true,"failed":true,"generation":4}""",
        ).use { search ->
            assertEquals(
                """{"query":"needle","limit":100,"isLoading":true,"hasMore":true,"failed":false,"generation":4}""",
                search.saveJson(),
            )
            assertTrue(search.isLoading)
            assertFalse(search.failed)
            assertTrue(search.hasMore)
        }

        // A consistent mid-failure snapshot survives untouched.
        HistorySearchController.restore(
            """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":4}""",
        ).use { search ->
            assertEquals(
                """{"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":4}""",
                search.saveJson(),
            )
            assertTrue(search.failed)
            assertTrue(search.hasMore)
        }

        // Missing fields take defaults; unknown fields are ignored.
        HistorySearchController.restore(
            """{"query":"needle","futureField":{"nested":true}}""",
        ).use { search ->
            assertEquals(
                """{"query":"needle","limit":100,"isLoading":false,"hasMore":false,"failed":false,"generation":0}""",
                search.saveJson(),
            )
        }
    }

    @Test
    fun rawDispatchAcceptsWireEventsAndRejectsInvalidOnes() {
        HistorySearchController().use { search ->
            // The exact event shapes locked in the former `history_search.rs`.
            assertNotNull(search.dispatch("""{"type":"updateQuery","value":"needle"}"""))
            assertEquals(SEARCHING_JSON, search.saveJson())
            assertNotNull(search.dispatch("""{"type":"results","generation":1,"received":101}"""))
            assertEquals(MORE_JSON, search.saveJson())
            assertNotNull(search.dispatch("""{"type":"loadMore"}"""))
            assertEquals(PAGING_JSON, search.saveJson())
            assertNotNull(search.dispatch("""{"type":"failed","generation":2,"keepHits":true}"""))
            assertEquals(FAILED_KEPT_JSON, search.saveJson())

            // `keepHits` is optional on failed/restart; omitted means false and
            // restart keeps the expanded limit / query.
            assertNotNull(search.dispatch("""{"type":"restart"}"""))
            assertEquals(
                """{"query":"needle","limit":200,"isLoading":true,"hasMore":false,"failed":false,"generation":3}""",
                search.saveJson(),
            )
            assertNotNull(search.dispatch("""{"type":"results","generation":3,"received":10}"""))
            val before = search.state
            val beforeJson = search.saveJson()
            assertEquals(
                """{"query":"needle","limit":200,"isLoading":false,"hasMore":false,"failed":false,"generation":3}""",
                beforeJson,
            )

            for (bad in listOf(
                "",
                "not json",
                "{}",
                "[]",
                "null",
                """{"type":"explode"}""",
                """{"type":"updateQuery"}""",
                """{"type":"updateQuery","value":1}""",
                """{"type":"update_query","value":"x"}""",
                """{"type":"results"}""",
                """{"type":"results","generation":3}""",
                """{"type":"results","generation":3,"received":-1}""",
                """{"type":"results","generation":3,"received":"1"}""",
                """{"type":"failed"}""",
                """{"type":"failed","generation":"3"}""",
                """{"type":"failed","generation":3,"keepHits":"yes"}""",
                """{"type":"restart","keepHits":1}""",
            )) {
                assertNull("event must be rejected: $bad", search.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, search.state)
                assertEquals("rejected event must not change saved state: $bad", beforeJson, search.saveJson())
                assertEquals(before, search.stateFlow.value)
            }
        }
    }

    @Test
    fun negativeUnsignedEventValuesAreRejectedByTypedMethods() {
        HistorySearchController().use { search ->
            val first = search.updateQuery("needle")!!
            val before = search.state
            val beforeJson = search.saveJson()
            assertNull(search.results(-1L, received = 10))
            assertNull(search.results(first.generation, received = -1))
            assertNull(search.failed(-1L, keepHits = true))
            assertNull(search.failed(-1L, keepHits = false))
            assertEquals(before, search.state)
            assertEquals(beforeJson, search.saveJson())
            // A stale-but-valid generation is still accepted as a no-op.
            assertEquals(before, search.results(0L, received = 10))
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        val search = HistorySearchController()
        val first = search.updateQuery("needle")!!
        search.results(first.generation, received = 101)
        val paging = search.loadMore()!!
        search.failed(paging.generation, keepHits = true)
        val before = search.state
        val beforeJson = search.saveJson()
        assertEquals(FAILED_KEPT_JSON, beforeJson)
        val hits = MutableStateFlow(rows(100))

        search.close()
        assertTrue(search.closed)
        assertNull("dispatch after close must be rejected", search.dispatch("""{"type":"updateQuery","value":"x"}"""))
        assertNull("semantic calls after close must be rejected", search.updateQuery("x"))
        assertNull(search.loadMore())
        assertNull(search.results(paging.generation, received = 250))
        assertNull(search.failed(paging.generation, keepHits = true))
        assertNull(search.restart())

        // The last published snapshot stays readable, saveable and on the flow.
        assertEquals(before, search.state)
        assertEquals(before, search.stateFlow.value)
        assertEquals(beforeJson, search.saveJson())
        assertEquals(2L, search.generation)

        // Late commits into a closed controller leave the page and hits alone.
        search.commitResults(hits, paging.generation, paging.limit, rows(109))
        assertEquals(100, hits.value.size)
        search.commitFailure(hits, paging.generation, keepHits = false)
        assertEquals(100, hits.value.size)
        assertEquals(before, search.state)

        search.close() // repeated close is safe
        search.close()
        assertTrue(search.closed)
        assertNull(search.loadMore())
        assertEquals(before, search.state)
        assertEquals(FAILED_KEPT_JSON, search.saveJson())
    }

    @Test
    fun controllersOwnIndependentState() {
        HistorySearchController().use { first ->
            HistorySearchController().use { second ->
                first.updateQuery("alpha")
                second.updateQuery("beta")
                assertEquals("alpha", first.query)
                assertEquals("beta", second.query)
                assertEquals(1L, first.generation)
                assertEquals(1L, second.generation)
                assertEquals(
                    """{"query":"alpha","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}""",
                    first.saveJson(),
                )
                assertEquals(
                    """{"query":"beta","limit":100,"isLoading":true,"hasMore":false,"failed":false,"generation":1}""",
                    second.saveJson(),
                )

                first.results(1L, received = 101)
                assertTrue(first.hasMore)
                assertFalse(first.isLoading)
                assertTrue(second.isLoading)
                assertFalse(second.hasMore)

                second.results(1L, received = 3)
                assertFalse(second.hasMore)
                assertFalse(second.isLoading)
                assertTrue(first.hasMore)

                // Closing one must not invalidate the other's state.
                first.close()
                assertTrue(first.closed)
                assertFalse(second.closed)
                assertNull(first.updateQuery("gamma"))
                assertEquals(1L, second.generation)
                val next = second.updateQuery("gamma")!!
                assertEquals("gamma", next.query)
                assertEquals(2L, next.generation)
                assertTrue(next.isLoading)
                assertEquals(next, second.stateFlow.value)
            }
        }
    }

    // ── searchPage projection + VM commit protocol (production helpers) ──────

    @Test
    fun pageFlowValueIsSynchronousWithTheStateMachineAndTheLocalHits() {
        HistorySearchController().use { search ->
            val hits = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
            val page = HistorySearchPageFlow(search.stateFlow, hits)

            assertEquals(SearchPage(), page.value)
            assertEquals(listOf(page.value), page.replayCache)

            // updateQuery: the state is loading and the caller cleared hits, so
            // even a synchronous `searchPage.value` read sees the new query, the
            // loading flag and the empty hits (HotfixRegression L257-258).
            val searching = search.updateQuery("needle")!!
            hits.value = emptyList()
            assertTrue("A new query must enter loading immediately", page.value.isLoading)
            assertTrue("Stale results must not appear for a new query", page.value.hits.isEmpty())
            assertEquals("needle", page.value.query)
            assertFalse(page.value.hasMore)
            assertFalse(page.value.failed)

            // First page: 101 fetched rows for limit 100 => 100 shown, hasMore.
            search.commitResults(hits, searching.generation, searching.limit, rows(101))
            assertEquals(MORE_JSON, search.saveJson())
            assertEquals(100, page.value.hits.size)
            assertTrue(page.value.hasMore)
            assertFalse(page.value.isLoading)
            assertFalse(page.value.failed)
            assertEquals("needle", page.value.query)
            assertEquals(100, page.value.hits.map { it.conversation.id }.distinct().size)

            // loadMore: state is loading while the existing 100 hits stay on
            // screen, with hasMore still set.
            val before = search.state
            val paging = search.loadMore()!!
            assertEquals(before.generation + 1, paging.generation)
            assertEquals(200, paging.limit)
            assertTrue(page.value.isLoading)
            assertEquals(100, page.value.hits.size)
            assertTrue(page.value.hasMore)

            // 109 rows fetched for limit 200 => all 109 shown, no more.
            search.commitResults(hits, paging.generation, paging.limit, rows(109))
            assertEquals(109, page.value.hits.size)
            assertFalse(page.value.hasMore)
            assertFalse(page.value.isLoading)
            assertFalse(page.value.failed)
            assertEquals(109, page.value.hits.map { it.messageId ?: it.conversation.id }.distinct().size)
            assertEquals("conv-0", page.value.hits.first().conversation.id)
            assertEquals("conv-108", page.value.hits.last().conversation.id)

            // New query: loading immediately with the stale hits gone.
            val notFound = search.updateQuery("not-present-keyword")!!
            hits.value = emptyList()
            assertTrue(page.value.isLoading)
            assertTrue(page.value.hits.isEmpty())
            assertEquals("not-present-keyword", page.value.query)
            assertFalse(page.value.hasMore)
            assertFalse(page.value.failed)

            // Empty answer finishes the load: the page is no longer loading and
            // has no hits (HotfixRegression L260).
            search.commitResults(hits, notFound.generation, notFound.limit, emptyList())
            assertFalse(page.value.isLoading)
            assertTrue(page.value.hits.isEmpty())
            assertFalse(page.value.failed)
            assertFalse(page.value.hasMore)
            assertEquals("not-present-keyword", page.value.query)
        }
    }

    @Test
    fun pageFlowCollectsTheOldPagingLifecycleThroughFirst() = runBlocking {
        HistorySearchController().use { search ->
            val hits = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
            val page = HistorySearchPageFlow(search.stateFlow, hits)

            // 1) First page: 101 fetched rows -> 100 shown under the query.
            val searching = search.updateQuery("needle")!!
            hits.value = emptyList()
            search.commitResults(hits, searching.generation, searching.limit, rows(101))
            val first = withTimeout(5_000) { page.first { it.hits.size == 100 } }
            assertEquals("needle", first.query)
            assertTrue(first.hasMore)
            assertFalse(first.isLoading)
            assertFalse(first.failed)
            assertEquals(100, first.hits.map { it.conversation.id }.distinct().size)

            // 2) loadMore while the first page stays visible, then 109 total.
            val paging = search.loadMore()!!
            val loadingMore = withTimeout(5_000) { page.first { it.isLoading && it.hits.size == 100 } }
            assertTrue(loadingMore.hasMore)
            assertEquals(200, search.limit)
            search.commitResults(hits, paging.generation, paging.limit, rows(109))
            val all = withTimeout(5_000) { page.first { it.hits.size == 109 } }
            assertEquals("needle", all.query)
            assertFalse(all.hasMore)
            assertFalse(all.isLoading)
            assertEquals(109, all.hits.map { it.messageId ?: it.conversation.id }.distinct().size)

            // 3) A stale first-page answer from generation 1 arriving after the
            //    load-more is rejected and must not shrink the 109-row page.
            search.commitResults(hits, searching.generation, searching.limit, rows(101))
            assertEquals(109, hits.value.size)
            assertEquals(109, page.value.hits.size)
            assertFalse(page.value.hasMore)

            // 4) A new query enters loading with stale hits cleared right away.
            val missing = search.updateQuery("not-present-keyword")!!
            hits.value = emptyList()
            check(page.value.isLoading) { "A new query must enter loading immediately" }
            check(page.value.hits.isEmpty()) { "Stale results must not appear for a new query" }

            // A late answer from the old query (generation 2) is ignored: it
            // cannot stop the load, set hasMore or put old hits on the page.
            search.commitResults(hits, paging.generation, 200, rows(109))
            assertTrue(page.value.isLoading)
            assertTrue(page.value.hits.isEmpty())
            assertFalse(page.value.hasMore)

            // The current generation's empty answer settles to an empty page.
            search.commitResults(hits, missing.generation, missing.limit, emptyList())
            val settled = withTimeout(5_000) { page.first { !it.isLoading && it.hits.isEmpty() } }
            assertEquals("not-present-keyword", settled.query)
            assertFalse(settled.failed)
            assertFalse(settled.hasMore)
            assertEquals(0, hits.value.size)

            // 5) A second search for 25 hits under a different keyword works the
            //    same way, and `query` is readable straight from the snapshot
            //    (SearchNavigationRegression L132/L176/L213).
            val nav = search.updateQuery("NAV_NEEDLE")!!
            hits.value = emptyList()
            assertEquals("NAV_NEEDLE", search.query)
            search.commitResults(hits, nav.generation, nav.limit, rows(25))
            val navPage = withTimeout(5_000) { page.first { it.hits.size == 25 } }
            assertEquals("NAV_NEEDLE", search.query)
            assertEquals("NAV_NEEDLE", navPage.query)
            assertFalse(navPage.hasMore)

            val navOther = search.updateQuery("NAV_NEEDLE other")!!
            hits.value = emptyList()
            search.commitResults(hits, navOther.generation, navOther.limit, rows(24))
            val navOtherPage = withTimeout(5_000) { page.first { it.hits.size == 24 } }
            assertEquals("NAV_NEEDLE other", navOtherPage.query)
            assertEquals("NAV_NEEDLE other", search.query)
            assertFalse(navOtherPage.hasMore)
        }
    }

    @Test
    fun pageFlowFailureRetainsOrClearsHitsLikeTheOldViewModel() {
        HistorySearchController().use { search ->
            val hits = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
            val page = HistorySearchPageFlow(search.stateFlow, hits)

            // First page loads, then a load-more fails while 100 hits are shown.
            val first = search.updateQuery("needle")!!
            hits.value = emptyList()
            search.commitResults(hits, first.generation, first.limit, rows(101))
            assertEquals(100, page.value.hits.size)

            val paging = search.loadMore()!!
            search.commitFailure(hits, paging.generation, keepHits = true)
            assertEquals(FAILED_KEPT_JSON, search.saveJson())
            assertEquals(100, hits.value.size)
            assertEquals(100, page.value.hits.size)
            assertTrue(page.value.failed)
            assertFalse(page.value.isLoading)
            assertTrue(page.value.hasMore)

            // Retry the failed load-more: hasMore + idle lets it through, the
            // limit grows and the failure clears; the fresh answer replaces
            // the page with its own first `limit` rows.
            val retry = search.loadMore()!!
            assertEquals(3L, retry.generation)
            assertEquals(300, retry.limit)
            assertTrue(page.value.isLoading)
            assertFalse(page.value.failed)
            assertEquals(100, page.value.hits.size)
            search.commitResults(hits, retry.generation, retry.limit, rows(120))
            assertEquals(120, hits.value.size)
            assertEquals(120, page.value.hits.size)
            assertFalse(page.value.failed)
            assertFalse(page.value.hasMore)
            assertFalse(page.value.isLoading)

            // A failure for a new query is a plain failed page: hits are empty,
            // hasMore is false, and no load-more retry is offered.
            val broken = search.updateQuery("broken")!!
            hits.value = emptyList()
            // First a stale failure from the previous generation: ignored.
            search.commitFailure(hits, paging.generation, keepHits = true)
            assertTrue(page.value.isLoading)
            assertFalse(page.value.failed)
            assertTrue(page.value.hits.isEmpty())
            // Then the current generation's failure.
            search.commitFailure(hits, broken.generation, keepHits = false)
            assertTrue(page.value.failed)
            assertFalse(page.value.isLoading)
            assertFalse(page.value.hasMore)
            assertTrue(page.value.hits.isEmpty())
            assertTrue(hits.value.isEmpty())
            val failedPage = search.state
            assertEquals(
                """{"query":"broken","limit":100,"isLoading":false,"hasMore":false,"failed":true,"generation":4}""",
                search.saveJson(),
            )
            assertEquals(failedPage, search.loadMore()!!)
            assertEquals(failedPage, search.state)

            // Restart recovers from the failed page: loading, no failure, and
            // the current generation's answer is accepted again.
            val retried = search.restart(keepHits = false)!!
            assertEquals(5L, retried.generation)
            assertTrue(page.value.isLoading)
            assertFalse(page.value.failed)
            assertFalse(page.value.hasMore)
            assertTrue(page.value.hits.isEmpty())
            search.commitResults(hits, retried.generation, retried.limit, rows(2))
            assertEquals(2, page.value.hits.size)
            assertFalse(page.value.isLoading)
            assertFalse(page.value.failed)
            assertFalse(page.value.hasMore)
        }
    }

    @Test
    fun pageFlowOptionsRestartClearsThePageAndIgnoresStaleAnswers() {
        HistorySearchController().use { search ->
            val hits = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
            val page = HistorySearchPageFlow(search.stateFlow, hits)

            // Load a first page and a second page (limit expanded to 200).
            val first = search.updateQuery("needle")!!
            hits.value = emptyList()
            search.commitResults(hits, first.generation, first.limit, rows(101))
            val paging = search.loadMore()!!
            search.commitResults(hits, paging.generation, paging.limit, rows(201))
            assertEquals(200, hits.value.size)
            assertTrue(page.value.hasMore)
            assertEquals(200, page.value.hits.size)

            // Search options changed: restart(keepHits = false). The caller
            // drops the hits; the state keeps query + expanded limit, clears
            // hasMore, and bumps the generation.
            val restarted = search.restart(keepHits = false)!!
            hits.value = emptyList()
            assertEquals("needle", restarted.query)
            assertEquals(200, restarted.limit)
            assertEquals(paging.generation + 1, restarted.generation)
            assertTrue(page.value.isLoading)
            assertTrue(page.value.hits.isEmpty())
            assertFalse(page.value.hasMore)
            assertFalse(page.value.failed)

            // The old load-more answer (generation 2) arrives late: ignored,
            // hits stay cleared and the restart keeps loading.
            search.commitResults(hits, paging.generation, paging.limit, rows(250))
            assertTrue(hits.value.isEmpty())
            assertTrue(page.value.isLoading)
            assertFalse(page.value.hasMore)

            // The restarted request's answer is accepted with the kept limit.
            search.commitResults(hits, restarted.generation, restarted.limit, rows(150))
            assertEquals(150, hits.value.size)
            assertEquals(150, page.value.hits.size)
            assertFalse(page.value.isLoading)
            assertFalse(page.value.hasMore)
            assertEquals("needle", page.value.query)
        }
    }
}
