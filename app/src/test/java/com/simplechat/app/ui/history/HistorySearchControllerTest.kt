package com.simplechat.app.ui.history

import com.simplechat.app.data.NativeCore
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
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust history-search
 * page lifecycle (`chat_ui::history_search::HistorySearchState`), and the
 * compatibility projection the `HistoryViewModel` publishes as `searchPage`.
 *
 * The DTO/wire tests run everywhere. The controller and page-flow tests exercise
 * the real `android-bridge` JNI library and therefore only run where NativeCore
 * is enabled (the `:android-app` module); a module with `RUST_ENABLED=false`
 * skips them via JUnit assumptions.
 *
 * `HistoryViewModel` itself needs Android's `Main` dispatcher, `android.util.Log`
 * and a Room-backed `ChatRepository`, none of which are available in this plain
 * JUnit setup. The last group therefore drives the production
 * [HistorySearchPageFlow] and the production commit helpers
 * (`HistorySearchController.commitResults` / `commitFailure`, shared with the
 * ViewModel) through the same sequences the device regressions use
 * (`HotfixRegression` 100→109, immediate loading/cleared hits, empty result;
 * `SearchNavigationRegression` 25/24-hit pages and `history.query`).
 */
class HistorySearchControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/history_search.rs`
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

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native history-search tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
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

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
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
        val state = HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), FAILED_KEPT_JSON)
        assertEquals("needle", state.query)
        assertEquals(200, state.limit)
        assertFalse(state.isLoading)
        assertTrue(state.hasMore)
        assertTrue(state.failed)
        assertEquals(2L, state.generation)
        assertEquals(FAILED_KEPT_JSON, HistorySearchJson.encodeToString(HistorySearchStateDto.serializer(), state))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future =
            """{"futureField":{"nested":true},"query":"needle","limit":200,"isLoading":false,"hasMore":true,"failed":true,"generation":2,"later":1}"""
        assertEquals(state, HistorySearchJson.decodeFromString(HistorySearchStateDto.serializer(), future))
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
    fun resultsAcceptTheCurrentGenerationAndComputeHasMore() {
        requireNative()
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
    fun resultsForTheSameGenerationCanRefreshThePage() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
    fun staleLoadMoreResultsCannotOverwriteANewQuery() {
        requireNative()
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
    fun staleLoadMoreResultsCannotOverwriteARestartedSearch() {
        requireNative()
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
    fun failedFirstPageIsAPlainFailedPage() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
    fun staleFailureIsIgnored() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
    fun generationIsMonotonicAndIgnoredEventsDoNotBumpIt() {
        requireNative()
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
        requireNative()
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

            // The restored controller is a live state machine on its own handle.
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
    fun corruptOrMissingRestoreFallsBackToRustDefaults() {
        requireNative()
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
    fun inconsistentRestoreIsNormalizedByRust() {
        requireNative()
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
    fun rawDispatchAcceptsRustWireEventsAndRejectsInvalidOnes() {
        requireNative()
        HistorySearchController().use { search ->
            // The exact event shapes locked in `history_search.rs`.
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
                assertEquals("rejected event must not change native state: $bad", beforeJson, search.saveJson())
                assertEquals(before, search.stateFlow.value)
            }
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        requireNative()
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
    fun controllersOwnIndependentNativeHandles() {
        requireNative()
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

                // Closing one must not invalidate the other's handle or state.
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
    fun pageFlowValueIsSynchronousWithRustAndTheLocalHits() {
        requireNative()
        HistorySearchController().use { search ->
            val hits = MutableStateFlow<List<ConversationSearchHit>>(emptyList())
            val page = HistorySearchPageFlow(search.stateFlow, hits)

            assertEquals(SearchPage(), page.value)
            assertEquals(listOf(page.value), page.replayCache)

            // updateQuery: Rust is loading and the caller cleared hits, so even a
            // synchronous `searchPage.value` read sees the new query, the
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
            // drops the hits; Rust keeps query + expanded limit, clears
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
