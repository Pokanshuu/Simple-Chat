package com.simplechat.app.ui.history

import com.simplechat.app.data.NativeCore
import com.simplechat.app.db.ConversationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val DAY = 86_400_000L
private const val NOW = 1_700_000_000_000L

/**
 * Contract + equivalence tests for the stateless Rust history-drawer grouping
 * (`chat_ui::history_groups`), reached through the real `android-bridge` JNI
 * function `NativeCore.historyGroups`.
 *
 * The DTO/wire and mapping tests run everywhere; the derivation tests require
 * `NativeCore.enabled` (`:android-app` always builds with `RUST_ENABLED=true`)
 * and skip via JUnit assumptions otherwise. The time rules themselves are
 * unit-tested exhaustively in `crates/chat-ui/src/history_groups.rs`; these
 * tests lock the Kotlin boundary, the camelCase wire shape, the mapping back to
 * the original `ConversationEntity` objects, the rejection of broken native
 * answers and the loud failure policy (never a silent empty result and no
 * Kotlin fallback algorithm).
 */
class HistoryGroupingTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; history grouping tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun conversation(
        id: String,
        updatedAt: Long,
        pinned: Boolean = false,
    ) = ConversationEntity(
        id = id,
        title = "Title $id",
        mode = "CREATIVE",
        provider = "DEEPSEEK",
        model = "deepseek-flash",
        createdAt = updatedAt,
        updatedAt = updatedAt,
        pinned = pinned,
    )

    private fun at(id: String, updatedAt: Long) = conversation(id, updatedAt)

    /** A non-pinned conversation updated `delta` milliseconds before [NOW]. */
    private fun ago(id: String, delta: Long) = conversation(id, NOW - delta)

    private fun shape(
        groups: List<Pair<HistoryGroup, List<ConversationEntity>>>,
    ): List<Pair<HistoryGroup, List<String>>> = groups.map { (group, items) ->
        group to items.map { it.id }
    }

    // ── Request DTO / wire contract (pure Kotlin, no native library) ─────────

    @Test
    fun requestMatchesTheRustCamelCaseContract() {
        val conversations = listOf(
            conversation("p1", 1_000, pinned = true),
            conversation("t1", NOW - 1),
        )
        // Field order and camelCase names mirror Rust `HistoryGroupsRequest` /
        // `HistoryConversationLite`; only id, pinned and updatedAt cross the
        // bridge (title, mode, createdAt etc. stay in Kotlin).
        assertEquals(
            """{"conversations":[{"id":"p1","pinned":true,"updatedAt":1000},{"id":"t1","pinned":false,"updatedAt":1699999999999}],"now":1700000000000}""",
            HistoryGroupingJson.encodeToString(
                HistoryGroupsRequestDto.serializer(),
                historyGroupsRequest(conversations, NOW),
            ),
        )
    }

    // ── Raw JNI boundary: exact wire JSON, invalid requests → null ────────────

    @Test
    fun rawJniFunctionRoundTripsTheExactWireJson() {
        requireNative()
        val request = """{"conversations":[{"id":"p1","pinned":true,"updatedAt":1000},{"id":"t1","pinned":false,"updatedAt":1699999999999},{"id":"y1","pinned":false,"updatedAt":1699913600000}],"now":1700000000000}"""
        assertEquals(
            """{"groups":[{"group":"PINNED","ids":["p1"]},{"group":"TODAY","ids":["t1"]},{"group":"YESTERDAY","ids":["y1"]}]}""",
            NativeCore.historyGroups(request),
        )
        // An empty conversation list is a valid request and answers no groups.
        assertEquals(
            """{"groups":[]}""",
            NativeCore.historyGroups("""{"conversations":[],"now":0}"""),
        )
    }

    @Test
    fun invalidRequestsReturnNullFromTheRawJniFunction() {
        requireNative()
        for (bad in listOf("", "   ", "not json", "{}", "[]", "null")) {
            assertNull("historyGroups($bad)", NativeCore.historyGroups(bad))
        }
        // Missing required fields / wrong field types are rejected.
        assertNull(NativeCore.historyGroups("""{"conversations":[]}"""))
        assertNull(NativeCore.historyGroups("""{"now":0}"""))
        assertNull(
            NativeCore.historyGroups("""{"conversations":[{"id":"a","pinned":false}],"now":0}"""),
        )
        assertNull(
            NativeCore.historyGroups(
                """{"conversations":[{"id":"a","pinned":"false","updatedAt":0}],"now":0}""",
            ),
        )
        assertNull(NativeCore.historyGroups("""{"conversations":[],"now":"0"}"""))
    }

    // ── groupConversations through real JNI ───────────────────────────────────

    @Test
    fun groupConversationsUsesRealJniForAllFiveGroupsInEnumOrderAndInputOrder() {
        requireNative()
        val conversations = listOf(
            ago("old-first", 8 * DAY),
            ago("today-second-in-input", DAY / 2),
            conversation("pinned-first", 100 * DAY, pinned = true),
            ago("week-first", 3 * DAY),
            ago("today-first-in-input", 0),
            ago("yesterday-only", DAY),
            conversation("pinned-second", 0, pinned = true),
            ago("week-second", 6 * DAY),
            ago("old-second", 7 * DAY),
            ago("today-last-in-input", DAY - 1),
        )
        val grouped = groupConversations(conversations, NOW)
        // Enum order: PINNED, TODAY, YESTERDAY, LAST_7_DAYS, EARLIER. Inside a
        // group the caller's input order is kept, not timestamp-sorted.
        assertEquals(
            listOf(
                HistoryGroup.PINNED to listOf("pinned-first", "pinned-second"),
                HistoryGroup.TODAY to listOf(
                    "today-second-in-input",
                    "today-first-in-input",
                    "today-last-in-input",
                ),
                HistoryGroup.YESTERDAY to listOf("yesterday-only"),
                HistoryGroup.LAST_7_DAYS to listOf("week-first", "week-second"),
                HistoryGroup.EARLIER to listOf("old-first", "old-second"),
            ),
            shape(grouped),
        )
        // The mapping returns the exact input ConversationEntity instances.
        assertSame(conversations[2], grouped[0].second[0])
        assertSame(conversations[6], grouped[0].second[1])
        assertSame(conversations[1], grouped[1].second[0])
        assertSame(conversations[4], grouped[1].second[1])
        assertSame(conversations[9], grouped[1].second[2])
        assertSame(conversations[5], grouped[2].second.single())
        assertSame(conversations[3], grouped[3].second[0])
        assertSame(conversations[7], grouped[3].second[1])
        assertSame(conversations[0], grouped[4].second[0])
        assertSame(conversations[8], grouped[4].second[1])
    }

    @Test
    fun boundariesAreStrictAtOneTwoAndSevenDaysThroughRealJni() {
        requireNative()
        val conversations = listOf(
            ago("day-minus-1", DAY - 1),
            ago("exact-day", DAY),
            ago("two-days-minus-1", 2 * DAY - 1),
            ago("exact-two-days", 2 * DAY),
            ago("seven-days-minus-1", 7 * DAY - 1),
            ago("exact-seven-days", 7 * DAY),
        )
        assertEquals(
            listOf(
                HistoryGroup.TODAY to listOf("day-minus-1"),
                HistoryGroup.YESTERDAY to listOf("exact-day", "two-days-minus-1"),
                HistoryGroup.LAST_7_DAYS to listOf("exact-two-days", "seven-days-minus-1"),
                HistoryGroup.EARLIER to listOf("exact-seven-days"),
            ),
            shape(groupConversations(conversations, NOW)),
        )
    }

    @Test
    fun pinnedWinsAndNegativeDeltasAndEqualTimestampsLandInToday() {
        requireNative()
        val conversations = listOf(
            conversation("pinned-old", 0, pinned = true),
            conversation("pinned-future", NOW + 30 * DAY, pinned = true),
            conversation("same-time", NOW),
            conversation("future-1ms", NOW + 1),
            conversation("future-whole-day", NOW + DAY),
        )
        assertEquals(
            listOf(
                HistoryGroup.PINNED to listOf("pinned-old", "pinned-future"),
                HistoryGroup.TODAY to listOf("same-time", "future-1ms", "future-whole-day"),
            ),
            shape(groupConversations(conversations, NOW)),
        )
    }

    @Test
    fun emptyInputYieldsEmptyGroupsThroughRealJni() {
        requireNative()
        assertTrue(groupConversations(emptyList(), NOW).isEmpty())
    }

    @Test
    fun defaultNowGroupsByTheCurrentWallClock() {
        requireNative()
        val before = System.currentTimeMillis()
        val conversations = listOf(
            at("just-now", before),
            at("long-ago", before - 8 * DAY),
        )
        // `now` is sampled after `before`, so "just now" is still TODAY and the
        // conversation from 8 days ago is EARLIER.
        assertEquals(
            listOf(
                HistoryGroup.TODAY to listOf("just-now"),
                HistoryGroup.EARLIER to listOf("long-ago"),
            ),
            shape(groupConversations(conversations)),
        )
    }

    @Test
    fun groupConversationsUsesTheProvidedNowAndRetainsNoStateBetweenCalls() {
        requireNative()
        val conversation = at("c", NOW - DAY)
        assertEquals(
            listOf(HistoryGroup.YESTERDAY to listOf("c")),
            shape(groupConversations(listOf(conversation), NOW)),
        )
        // Same input, one day later: the boundary moves from YESTERDAY to
        // LAST_7_DAYS. The `now` argument is the only clock.
        assertEquals(
            listOf(HistoryGroup.LAST_7_DAYS to listOf("c")),
            shape(groupConversations(listOf(conversation), NOW + DAY)),
        )
        assertTrue(groupConversations(emptyList(), NOW).isEmpty())
        // Repeating the first call gives the same answer: no state leaked
        // between calls (the JNI function is stateless, no handle/registry).
        assertEquals(
            listOf(HistoryGroup.YESTERDAY to listOf("c")),
            shape(groupConversations(listOf(conversation), NOW)),
        )
    }

    // ── Mapping validation: broken native answers fail loudly ─────────────────

    @Test
    fun mappingResolvesIdsToOriginalEntitiesAndChecksTheStablePartitionShape() {
        val first = conversation("today-a", NOW)
        val second = conversation("pinned-a", 0, pinned = true)
        val third = conversation("today-b", NOW - 1)
        val conversations = listOf(first, second, third)
        // Group order differs from input order (PINNED comes first); ids keep
        // the relative input order inside each group.
        val grouped = mapHistoryGroupsResponse(
            """{"groups":[{"group":"PINNED","ids":["pinned-a"]},{"group":"TODAY","ids":["today-a","today-b"]}]}""",
            conversations,
        )
        assertEquals(listOf("pinned-a"), grouped[0].second.map { it.id })
        assertEquals(listOf("today-a", "today-b"), grouped[1].second.map { it.id })
        assertSame(second, grouped[0].second.single())
        assertSame(first, grouped[1].second[0])
        assertSame(third, grouped[1].second[1])
    }

    @Test
    fun mappingRejectsBrokenNativeAnswers() {
        val conversations = listOf(
            conversation("a", NOW),
            conversation("b", NOW),
            conversation("c", NOW),
        )

        val nullFailure = assertThrows(IllegalStateException::class.java) {
            mapHistoryGroupsResponse(null, conversations)
        }
        assertTrue(nullFailure.message!!.contains("returned null"))
        assertTrue(nullFailure.message!!.contains("historyGroups"))

        for (bad in listOf(
            "",
            "not json",
            "{}",
            """{"groups":"nope"}""",
            """{"groups":[{"group":"TODAY"}]}""",
        )) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapHistoryGroupsResponse(bad, conversations)
            }
            assertTrue(failure.message!!.contains("historyGroups"))
            assertTrue(failure.message!!.contains("could not decode"))
        }

        fun rejection(json: String, vararg expected: String) {
            val failure = assertThrows(IllegalStateException::class.java) {
                mapHistoryGroupsResponse(json, conversations)
            }
            assertTrue(failure.message!!.contains("historyGroups"))
            for (fragment in expected) {
                assertTrue(
                    "expected \"$fragment\" in ${failure.message} for $json",
                    failure.message!!.contains(fragment),
                )
            }
        }

        // Unknown / wrong-case group names.
        rejection("""{"groups":[{"group":"SOMEWHERE","ids":["a"]}]}""", "unknown group", "SOMEWHERE")
        rejection("""{"groups":[{"group":"today","ids":["a"]}]}""", "unknown group", "today")
        // Empty groups are never part of the contract.
        rejection("""{"groups":[{"group":"TODAY","ids":[]}]}""", "has no ids", "TODAY")
        // Unknown input id.
        rejection("""{"groups":[{"group":"TODAY","ids":["a","ghost"]}]}""", "unknown conversation id", "ghost")
        // Inside a group: reversed order, and a repeated id.
        rejection(
            """{"groups":[{"group":"TODAY","ids":["b","a","c"]}]}""",
            "in input order", "\"a\"",
        )
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a","a","b","c"]}]}""",
            "in input order", "\"a\"",
        )
        // Buckets out of enum order or repeated.
        rejection(
            """{"groups":[{"group":"YESTERDAY","ids":["a"]},{"group":"TODAY","ids":["b","c"]}]}""",
            "enum order", "YESTERDAY", "TODAY",
        )
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a"]},{"group":"TODAY","ids":["b","c"]}]}""",
            "enum order",
        )
        // A conversation returned in more than one group.
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a"]},{"group":"YESTERDAY","ids":["a","b","c"]}]}""",
            "more than once", "\"a\"",
        )
        // Omitted conversations: coverage must be exact.
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a","c"]}]}""",
            "exactly once", "2 ids returned for 3 conversations",
        )
        rejection("""{"groups":[]}""", "exactly once", "0 ids returned for 3 conversations")
        // Duplicate input ids cannot be mapped back unambiguously by an
        // id-only wire; this never happens for Room-derived conversations.
        val duplicateInput = listOf(conversation("dup", NOW), conversation("dup", NOW - DAY))
        val duplicateFailure = assertThrows(IllegalStateException::class.java) {
            mapHistoryGroupsResponse(
                """{"groups":[{"group":"TODAY","ids":["dup"]},{"group":"YESTERDAY","ids":["dup"]}]}""",
                duplicateInput,
            )
        }
        assertTrue(duplicateFailure.message!!.contains("duplicate id"))
        assertTrue(duplicateFailure.message!!.contains("dup"))
    }

    // ── Failure policy ────────────────────────────────────────────────────────

    @Test
    fun nativeDisabledFailsLoudlyInsteadOfReturningAnEmptyResult() {
        requireNative()
        // The production helpers read NativeCore.enabled (true in :android-app)
        // and pass; the test seam locks the disabled branch's message.
        requireHistoryGroupingNative("historyGroups", enabled = true)
        val failure = assertThrows(IllegalStateException::class.java) {
            requireHistoryGroupingNative("historyGroups", enabled = false)
        }
        assertTrue(failure.message!!.contains("historyGroups"))
        assertTrue(failure.message!!.contains("NativeCore.enabled is false"))
        assertTrue(failure.message!!.contains("RUST_ENABLED=false"))
    }
}
