package com.simplechat.app.ui.history

import com.simplechat.app.db.ConversationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DAY = 86_400_000L
private const val NOW = 1_700_000_000_000L

/**
 * Pure-JVM behaviour tests for the Kotlin history-drawer grouping (formerly
 * Rust `chat_ui::history_groups`, reached through stateless JNI).
 *
 * Two full suites live in this file:
 * - the 14 former Rust `history_groups.rs` tests (locked camelCase wire shape
 *   with screaming-snake group names, exact bucket-name decoding, empty input,
 *   pinned priority, strict one/two/seven-day boundaries, negative deltas and
 *   equal timestamps, enum order + input order, omitted empty buckets,
 *   duplicate ids in the total derivation, extreme timestamps without
 *   overflow, unknown-field tolerance and malformed-request rejection);
 * - the former controller tests (request DTO encoding, exact wire round trip,
 *   invalid request rejection, `groupConversations` mapping back to the exact
 *   input entities, strict boundaries, `defaultNow`, `now` as the only clock,
 *   stable-partition validation, duplicate-input rejection). The
 *   native-disabled failure test is obsolete: the derivation is pure Kotlin
 *   and has no native gate or fallback; its replacement asserts the function is
 *   pure/stateless and needs no platform availability.
 */
class HistoryGroupingTest {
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

    private fun lite(id: String, pinned: Boolean, updatedAt: Long) =
        HistoryConversationDto(id = id, pinned = pinned, updatedAt = updatedAt)

    private fun liteAt(id: String, updatedAt: Long) = lite(id, false, updatedAt)

    private fun liteAgo(id: String, delta: Long) = liteAt(id, NOW - delta)

    private fun run(
        conversations: List<HistoryConversationDto>,
        now: Long,
    ): HistoryGroupsResponseDto = historyGroupsResponse(HistoryGroupsRequestDto(conversations, now))

    /** `(wire group name, ids)` of every emitted bucket, for whole-response assertions. */
    private fun responseShape(response: HistoryGroupsResponseDto): List<Pair<String, List<String>>> =
        response.groups.map { it.group to it.ids }

    /** `(enum group, ids)` of grouped entities for compact entity-mapping assertions. */
    private fun groupShape(
        groups: List<Pair<HistoryGroup, List<ConversationEntity>>>,
    ): List<Pair<HistoryGroup, List<String>>> = groups.map { (group, items) ->
        group to items.map { it.id }
    }

    /** Production strict request decoder: malformed / wrong-typed input becomes `null`. */
    private fun tryDecodeRequest(json: String): HistoryGroupsRequestDto? = decodeHistoryGroupsRequest(json)

    // ══ Pure derivation: former Rust `history_groups` tests ══════════════════

    // ── Wire contract ─────────────────────────────────────────────────────────

    @Test
    fun wireShapeIsLockedCamelCaseWithScreamingSnakeGroupNames() {
        val request = HistoryGroupsRequestDto(
            conversations = listOf(
                lite("p1", true, 1_000),
                liteAt("t1", NOW - 1),
                liteAt("y1", NOW - DAY),
                liteAt("w1", NOW - 2 * DAY),
                liteAt("e1", NOW - 7 * DAY),
            ),
            now = NOW,
        )
        val requestJson = HistoryGroupingJson.encodeToString(HistoryGroupsRequestDto.serializer(), request)
        assertEquals(
            """{"conversations":[{"id":"p1","pinned":true,"updatedAt":1000},{"id":"t1","pinned":false,"updatedAt":1699999999999},{"id":"y1","pinned":false,"updatedAt":1699913600000},{"id":"w1","pinned":false,"updatedAt":1699827200000},{"id":"e1","pinned":false,"updatedAt":1699395200000}],"now":1700000000000}""",
            requestJson,
        )
        assertEquals(
            request,
            decodeHistoryGroupsRequest(requestJson),
        )

        val response = historyGroupsResponse(request)
        val responseJson = HistoryGroupingJson.encodeToString(HistoryGroupsResponseDto.serializer(), response)
        assertEquals(
            """{"groups":[{"group":"PINNED","ids":["p1"]},{"group":"TODAY","ids":["t1"]},{"group":"YESTERDAY","ids":["y1"]},{"group":"LAST_7_DAYS","ids":["w1"]},{"group":"EARLIER","ids":["e1"]}]}""",
            responseJson,
        )
        assertEquals(
            response,
            decodeHistoryGroupsResponse(responseJson),
        )
    }

    @Test
    fun responseGroupNamesAreExactAndOnlyTheFiveKnownBucketsDecode() {
        for (bad in listOf(
            """{"groups":[{"group":"today","ids":["a"]}]}""",
            """{"groups":[{"group":"LAST7_DAYS","ids":["a"]}]}""",
            """{"groups":[{"group":"SOMEWHERE","ids":["a"]}]}""",
            """{"groups":[{"ids":["a"]}]}""",
            """{"groups":[{"group":"TODAY","ids":"a"}]}""",
            """{"groups":[{"group":"TODAY"}]}""",
        )) {
            val parsed = decodeHistoryGroupsResponse(bad)
            // Either the DTO decode rejects the shape, or the bucket-name
            // mapping rejects the non-exact name.
            val accepted = parsed != null && parsed.groups.all { historyGroupFromWire(it.group) != null }
            assertFalse("bad response must be rejected: $bad", accepted)
        }
        for ((name, expected) in listOf(
            "PINNED" to HistoryGroup.PINNED,
            "TODAY" to HistoryGroup.TODAY,
            "YESTERDAY" to HistoryGroup.YESTERDAY,
            "LAST_7_DAYS" to HistoryGroup.LAST_7_DAYS,
            "EARLIER" to HistoryGroup.EARLIER,
        )) {
            val parsed = checkNotNull(
                decodeHistoryGroupsResponse("""{"groups":[{"group":"$name","ids":["a"]}]}"""),
            )
            assertEquals(expected, historyGroupFromWire(parsed.groups[0].group))
            assertEquals(name, historyGroupToWire(expected))
        }
    }

    // ── Grouping rules ────────────────────────────────────────────────────────

    @Test
    fun emptyInputYieldsNoGroups() {
        val response = run(emptyList(), NOW)
        assertTrue(response.groups.isEmpty())
        assertEquals(
            """{"groups":[]}""",
            HistoryGroupingJson.encodeToString(HistoryGroupsResponseDto.serializer(), response),
        )
    }

    @Test
    fun pinnedWinsOverEveryTimestampBucket() {
        val response = run(
            listOf(
                lite("pinned-old", true, 0),
                lite("pinned-future", true, NOW + 30 * DAY),
                lite("pinned-boundary", true, NOW - 7 * DAY),
                liteAt("plain-today", NOW),
            ),
            NOW,
        )
        // All three pinned conversations are PINNED — none leaks into a time
        // bucket — and keep their input order.
        assertEquals(
            listOf(
                "PINNED" to listOf("pinned-old", "pinned-future", "pinned-boundary"),
                "TODAY" to listOf("plain-today"),
            ),
            responseShape(response),
        )
    }

    @Test
    fun todayCoversZeroNegativeAndJustUnderOneDay() {
        val response = run(
            listOf(
                liteAt("same-time", NOW),
                liteAt("just-before-day", NOW - (DAY - 1)),
                liteAt("future-1ms", NOW + 1),
                liteAt("future-whole-day", NOW + DAY),
                liteAt("future-many-days", NOW + 30 * DAY),
            ),
            NOW,
        )
        // delta == 0 and every negative delta (updatedAt in the future) are
        // below one day, so they all land in TODAY.
        assertEquals(
            listOf(
                "TODAY" to listOf(
                    "same-time",
                    "just-before-day",
                    "future-1ms",
                    "future-whole-day",
                    "future-many-days",
                ),
            ),
            responseShape(response),
        )
    }

    @Test
    fun oneDayBoundaryIsStrict() {
        val response = run(
            listOf(
                liteAgo("day-minus-1", DAY - 1),
                liteAgo("exact-day", DAY),
                liteAgo("day-plus-1", DAY + 1),
            ),
            NOW,
        )
        assertEquals(
            listOf(
                "TODAY" to listOf("day-minus-1"),
                "YESTERDAY" to listOf("exact-day", "day-plus-1"),
            ),
            responseShape(response),
        )
    }

    @Test
    fun twoDayBoundaryIsStrict() {
        val response = run(
            listOf(
                liteAgo("two-days-minus-1", 2 * DAY - 1),
                liteAgo("exact-two-days", 2 * DAY),
                liteAgo("two-days-plus-1", 2 * DAY + 1),
            ),
            NOW,
        )
        assertEquals(
            listOf(
                "YESTERDAY" to listOf("two-days-minus-1"),
                "LAST_7_DAYS" to listOf("exact-two-days", "two-days-plus-1"),
            ),
            responseShape(response),
        )
    }

    @Test
    fun sevenDayBoundaryIsStrict() {
        val response = run(
            listOf(
                liteAgo("seven-days-minus-1", 7 * DAY - 1),
                liteAgo("exact-seven-days", 7 * DAY),
                liteAgo("seven-days-plus-1", 7 * DAY + 1),
                liteAgo("very-old", 365 * DAY),
            ),
            NOW,
        )
        assertEquals(
            listOf(
                "LAST_7_DAYS" to listOf("seven-days-minus-1"),
                "EARLIER" to listOf("exact-seven-days", "seven-days-plus-1", "very-old"),
            ),
            responseShape(response),
        )
    }

    @Test
    fun groupsFollowEnumOrderAndKeepInputOrderInsideEachGroup() {
        val response = run(
            listOf(
                liteAgo("old-first", 8 * DAY),
                liteAgo("today-second-in-input", DAY / 2),
                lite("pinned-first", true, 100 * DAY),
                liteAgo("week-first", 3 * DAY),
                liteAgo("today-first-in-input", 0),
                liteAgo("yesterday-only", DAY),
                lite("pinned-second", true, 0),
                liteAgo("week-second", 6 * DAY),
                liteAgo("old-second", 7 * DAY),
                liteAgo("today-last-in-input", DAY - 1),
            ),
            NOW,
        )
        // Enum order: PINNED, TODAY, YESTERDAY, LAST_7_DAYS, EARLIER. Inside
        // each group the caller's order is kept, not timestamp-sorted.
        assertEquals(
            listOf(
                "PINNED" to listOf("pinned-first", "pinned-second"),
                "TODAY" to listOf(
                    "today-second-in-input",
                    "today-first-in-input",
                    "today-last-in-input",
                ),
                "YESTERDAY" to listOf("yesterday-only"),
                "LAST_7_DAYS" to listOf("week-first", "week-second"),
                "EARLIER" to listOf("old-first", "old-second"),
            ),
            responseShape(response),
        )
    }

    @Test
    fun emptyBucketsAreOmitted() {
        // Only YESTERDAY and EARLIER are present: the three buckets before
        // them and LAST_7_DAYS between them must not appear.
        assertEquals(
            listOf("YESTERDAY" to listOf("y"), "EARLIER" to listOf("e")),
            responseShape(run(listOf(liteAgo("y", DAY), liteAgo("e", 7 * DAY)), NOW)),
        )
        // Only the pinned bucket.
        assertEquals(
            listOf("PINNED" to listOf("p")),
            responseShape(run(listOf(lite("p", true, 0)), NOW)),
        )
        // Only TODAY.
        assertEquals(
            listOf("TODAY" to listOf("t")),
            responseShape(run(listOf(liteAt("t", NOW - DAY + 1)), NOW)),
        )
        // LAST_7_DAYS and EARLIER, with no earlier time bucket.
        assertEquals(
            listOf("LAST_7_DAYS" to listOf("w"), "EARLIER" to listOf("e")),
            responseShape(run(listOf(liteAgo("w", 2 * DAY), liteAgo("e", 7 * DAY)), NOW)),
        )
    }

    @Test
    fun duplicateIdsAreGroupedInInputOrderLikeTheOldFilter() {
        // ConversationEntity.id is a Room primary key, so real input never has
        // duplicates; the total derivation still behaves like the old filter if
        // it ever does (the entity-mapping path rejects such input below).
        val response = run(listOf(liteAgo("dup", DAY), liteAt("dup", NOW), liteAt("other", NOW)), NOW)
        assertEquals(
            listOf("TODAY" to listOf("dup", "other"), "YESTERDAY" to listOf("dup")),
            responseShape(response),
        )
    }

    @Test
    fun extremeTimestampsUseBigIntegerDifferenceAndNeverOverflow() {
        val cases: List<Triple<Long, Long, String>> = listOf(
            Triple(Long.MAX_VALUE, Long.MIN_VALUE, "EARLIER"), // huge positive delta
            Triple(Long.MIN_VALUE, Long.MAX_VALUE, "TODAY"), // huge negative delta
            Triple(Long.MAX_VALUE, Long.MAX_VALUE, "TODAY"),
            Triple(Long.MIN_VALUE, Long.MIN_VALUE, "TODAY"),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE - (DAY - 1), "TODAY"),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE - DAY, "YESTERDAY"),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE - 2 * DAY, "LAST_7_DAYS"),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE - 7 * DAY, "EARLIER"),
            Triple(Long.MIN_VALUE, Long.MIN_VALUE + DAY, "TODAY"), // negative delta
        )
        for ((now, updatedAt, expected) in cases) {
            val response = run(listOf(liteAt("x", updatedAt)), now)
            assertEquals(
                "now=$now, updatedAt=$updatedAt",
                listOf(expected to listOf("x")),
                responseShape(response),
            )
        }
    }

    // ── Request robustness ────────────────────────────────────────────────────

    @Test
    fun unknownFieldsAreIgnoredAtEveryLevel() {
        val parsed = tryDecodeRequest(
            """{"futureTop":{"x":1},"conversations":[{"id":"p1","pinned":true,"updatedAt":0,"futureConversation":true},{"id":"t1","pinned":false,"updatedAt":1699999999999,"futureConversation":[1,2]}],"now":1700000000000,"futureNow":"ignored"}""",
        )
        assertEquals(
            listOf("PINNED" to listOf("p1"), "TODAY" to listOf("t1")),
            responseShape(historyGroupsResponse(checkNotNull(parsed))),
        )
    }

    @Test
    fun malformedRequestsAreRejected() {
        for (bad in listOf(
            "",
            "   ",
            "not json",
            "null",
            "[]",
            "{}",
            // conversations / now missing or wrong type.
            """{"conversations":[]}""",
            """{"now":1700000000000}""",
            """{"conversations":{},"now":1700000000000}""",
            """{"conversations":null,"now":1700000000000}""",
            """{"conversations":[],"now":"1700000000000"}""",
            """{"conversations":[],"now":1.5}""",
            """{"conversations":[],"now":null}""",
            """{"conversations":[null],"now":1700000000000}""",
            // Every conversation field is required.
            """{"conversations":[{"pinned":false,"updatedAt":0}],"now":0}""",
            """{"conversations":[{"id":"a","updatedAt":0}],"now":0}""",
            """{"conversations":[{"id":"a","pinned":false}],"now":0}""",
            // Wrong conversation field types.
            """{"conversations":[{"id":1,"pinned":false,"updatedAt":0}],"now":0}""",
            """{"conversations":[{"id":"a","pinned":"false","updatedAt":0}],"now":0}""",
            """{"conversations":[{"id":"a","pinned":0,"updatedAt":0}],"now":0}""",
            """{"conversations":[{"id":"a","pinned":false,"updatedAt":"0"}],"now":0}""",
            """{"conversations":[{"id":"a","pinned":false,"updatedAt":null}],"now":0}""",
        )) {
            assertNull("bad request must be rejected: $bad", tryDecodeRequest(bad))
        }
    }

    // ══ Pure derivation + entity mapping: former controller tests ════════════

    /** Old `requestMatchesTheRustCamelCaseContract`. */
    @Test
    fun requestMatchesTheCamelCaseContract() {
        val conversations = listOf(
            conversation("p1", 1_000, pinned = true),
            conversation("t1", NOW - 1),
        )
        // Field order and camelCase names mirror the former request DTOs; only
        // id, pinned and updatedAt are derived from the entity (title, mode,
        // createdAt etc. stay in Kotlin).
        assertEquals(
            """{"conversations":[{"id":"p1","pinned":true,"updatedAt":1000},{"id":"t1","pinned":false,"updatedAt":1699999999999}],"now":1700000000000}""",
            HistoryGroupingJson.encodeToString(
                HistoryGroupsRequestDto.serializer(),
                historyGroupsRequest(conversations, NOW),
            ),
        )
    }

    /** Old `rawJniFunctionRoundTripsTheExactWireJson`, now a pure wire round trip. */
    @Test
    fun rawWireRoundTripMatchesTheExactWireJson() {
        val request = """{"conversations":[{"id":"p1","pinned":true,"updatedAt":1000},{"id":"t1","pinned":false,"updatedAt":1699999999999},{"id":"y1","pinned":false,"updatedAt":1699913600000}],"now":1700000000000}"""
        val decoded = checkNotNull(tryDecodeRequest(request))
        assertEquals(
            """{"groups":[{"group":"PINNED","ids":["p1"]},{"group":"TODAY","ids":["t1"]},{"group":"YESTERDAY","ids":["y1"]}]}""",
            HistoryGroupingJson.encodeToString(HistoryGroupsResponseDto.serializer(), historyGroupsResponse(decoded)),
        )
        // An empty conversation list is a valid request and answers no groups.
        val empty = checkNotNull(tryDecodeRequest("""{"conversations":[],"now":0}"""))
        assertEquals(
            """{"groups":[]}""",
            HistoryGroupingJson.encodeToString(HistoryGroupsResponseDto.serializer(), historyGroupsResponse(empty)),
        )
    }

    /** Old `invalidRequestsReturnNullFromTheRawJniFunction`. */
    @Test
    fun invalidRequestsAreRejectedByTheDecoder() {
        for (bad in listOf("", "   ", "not json", "{}", "[]", "null")) {
            assertNull("historyGroups($bad)", tryDecodeRequest(bad))
        }
        // Missing required fields / wrong field types are rejected.
        assertNull(tryDecodeRequest("""{"conversations":[]}"""))
        assertNull(tryDecodeRequest("""{"now":0}"""))
        assertNull(tryDecodeRequest("""{"conversations":[{"id":"a","pinned":false}],"now":0}"""))
        assertNull(tryDecodeRequest("""{"conversations":[{"id":"a","pinned":"false","updatedAt":0}],"now":0}"""))
        assertNull(tryDecodeRequest("""{"conversations":[],"now":"0"}"""))
    }

    /** Old `groupConversationsUsesRealJniForAllFiveGroupsInEnumOrderAndInputOrder`, now pure JVM. */
    @Test
    fun groupConversationsUsesPureDerivationForAllFiveGroupsInEnumOrderAndInputOrder() {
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
            groupShape(grouped),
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

    /** Old `boundariesAreStrictAtOneTwoAndSevenDaysThroughRealJni`. */
    @Test
    fun boundariesAreStrictAtOneTwoAndSevenDays() {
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
            groupShape(groupConversations(conversations, NOW)),
        )
    }

    /** Old `pinnedWinsAndNegativeDeltasAndEqualTimestampsLandInToday`. */
    @Test
    fun pinnedWinsAndNegativeDeltasAndEqualTimestampsLandInToday() {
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
            groupShape(groupConversations(conversations, NOW)),
        )
    }

    /** Old `emptyInputYieldsEmptyGroupsThroughRealJni`. */
    @Test
    fun emptyInputYieldsEmptyGroups() {
        assertTrue(groupConversations(emptyList(), NOW).isEmpty())
    }

    /** Old `defaultNowGroupsByTheCurrentWallClock`. */
    @Test
    fun defaultNowGroupsByTheCurrentWallClock() {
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
            groupShape(groupConversations(conversations)),
        )
    }

    /** Old `groupConversationsUsesTheProvidedNowAndRetainsNoStateBetweenCalls`. */
    @Test
    fun groupConversationsUsesTheProvidedNowAndRetainsNoStateBetweenCalls() {
        val conversation = at("c", NOW - DAY)
        assertEquals(
            listOf(HistoryGroup.YESTERDAY to listOf("c")),
            groupShape(groupConversations(listOf(conversation), NOW)),
        )
        // Same input, one day later: the boundary moves from YESTERDAY to
        // LAST_7_DAYS. The `now` argument is the only clock.
        assertEquals(
            listOf(HistoryGroup.LAST_7_DAYS to listOf("c")),
            groupShape(groupConversations(listOf(conversation), NOW + DAY)),
        )
        assertTrue(groupConversations(emptyList(), NOW).isEmpty())
        // Repeating the first call gives the same answer: no state leaked
        // between calls (the derivation is stateless).
        assertEquals(
            listOf(HistoryGroup.YESTERDAY to listOf("c")),
            groupShape(groupConversations(listOf(conversation), NOW)),
        )
    }

    /** Old `mappingResolvesIdsToOriginalEntitiesAndChecksTheStablePartitionShape`. */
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

    /** Old `mappingRejectsBrokenNativeAnswers`, all rejection cases preserved. */
    @Test
    fun mappingRejectsBrokenAnswers() {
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
            "in input order",
            "\"a\"",
        )
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a","a","b","c"]}]}""",
            "in input order",
            "\"a\"",
        )
        // Buckets out of enum order or repeated.
        rejection(
            """{"groups":[{"group":"YESTERDAY","ids":["a"]},{"group":"TODAY","ids":["b","c"]}]}""",
            "enum order",
            "YESTERDAY",
            "TODAY",
        )
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a"]},{"group":"TODAY","ids":["b","c"]}]}""",
            "enum order",
        )
        // A conversation returned in more than one group.
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a"]},{"group":"YESTERDAY","ids":["a","b","c"]}]}""",
            "more than once",
            "\"a\"",
        )
        // Omitted conversations: coverage must be exact.
        rejection(
            """{"groups":[{"group":"TODAY","ids":["a","c"]}]}""",
            "exactly once",
            "2 ids returned for 3 conversations",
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

    /** Duplicate input ids are also rejected by the production entry point. */
    @Test
    fun groupConversationsRejectsDuplicateInputIds() {
        val duplicateInput = listOf(conversation("dup", NOW), conversation("dup", NOW - DAY))
        val failure = assertThrows(IllegalStateException::class.java) {
            groupConversations(duplicateInput, NOW)
        }
        assertTrue(failure.message!!.contains("historyGroups"))
        assertTrue(failure.message!!.contains("duplicate id"))
        assertTrue(failure.message!!.contains("dup"))
    }

    /**
     * Replacement for the former `nativeDisabledFailsLoudly...` test: grouping
     * is now pure Kotlin with no native gate and no fallback branch, so it
     * works the same regardless of platform flags and never returns a silent
     * empty result for non-empty input.
     */
    @Test
    fun historyGroupsIsPureAndNeedsNoNativeAvailability() {
        assertTrue(historyGroups(emptyList(), NOW).isEmpty())
        assertEquals(
            listOf(HistoryGroup.YESTERDAY to listOf("c")),
            groupShape(historyGroups(listOf(at("c", NOW - DAY)), NOW)),
        )
        repeat(3) {
            assertEquals(
                listOf(
                    HistoryGroup.PINNED to listOf("p1"),
                    HistoryGroup.EARLIER to listOf("old"),
                ),
                groupShape(
                    historyGroups(
                        listOf(conversation("p1", 1_000, pinned = true), at("old", NOW - 8 * DAY)),
                        NOW,
                    ),
                ),
            )
        }
    }
}
