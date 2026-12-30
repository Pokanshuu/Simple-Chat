package com.simplechat.app.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for one-shot path-scroll anchoring
 * (formerly Rust `chat_ui::path_scroll`, the 14th independent stateful UI
 * registry).
 *
 * Ports all 11 former Rust tests (`path_scroll.rs`) one-for-one plus all 7
 * former JNI-backed controller tests, now running on the plain JVM (pure
 * Kotlin state, no assumptions).
 */
class PathScrollControllerTest {
    private companion object {
        const val DEFAULT_JSON = """{"pending":null,"request":null}"""
        const val PENDING_JSON =
            """{"pending":[{"key":"branch-footer:root","offset":120},{"key":"m1-new","offset":40},{"key":"m0","offset":-100},{"key":"m2","offset":200}],"request":null}"""
        const val REQUEST_JSON =
            """{"pending":null,"request":{"rowKey":"branch-footer:root","scrollOffset":-120}}"""
    }

    private fun json(state: PathScrollStateDto): String =
        PathScrollJson.encodeToString(PathScrollStateDto.serializer(), state)

    private fun state(saved: String): PathScrollStateDto = PathScrollMachine.restoreStrict(saved)

    private fun event(eventJson: String): PathScrollEvent =
        checkNotNull(PathScrollMachine.parseEvent(eventJson)) { "valid event json: $eventJson" }

    private fun applyEvent(
        current: PathScrollStateDto,
        action: PathScrollEvent,
    ): PathScrollStateDto {
        val next = PathScrollMachine.apply(current, action)
        assertTrue("invariant broken by $action: $next", PathScrollMachine.invariantsHold(next))
        return next
    }

    private fun applyJson(current: PathScrollStateDto, eventJson: String): PathScrollStateDto? =
        PathScrollMachine.parseEvent(eventJson)?.let { applyEvent(current, it) }

    private fun anchors(rows: List<Pair<String, Int>>): List<PathRowAnchorDto> =
        rows.map { (key, offset) -> PathRowAnchorDto(key, offset) }

    private fun rowsJson(rows: List<PathRowAnchorDto>): JsonArray = buildJsonArray {
        rows.forEach { row ->
            add(
                buildJsonObject {
                    put("key", row.key)
                    put("offset", row.offset)
                },
            )
        }
    }

    private fun queueReplacement(
        current: PathScrollStateDto,
        message: String,
        branch: String,
        replacement: String,
        rows: List<PathRowAnchorDto>,
    ): PathScrollStateDto {
        val eventJson = buildJsonObject {
            put("type", "queueReplacement")
            put("messageId", message)
            put("branchKey", branch)
            put("replacementId", replacement)
            put("visibleRows", rowsJson(rows))
        }.toString()
        return applyEvent(current, event(eventJson))
    }

    private fun queueVisible(current: PathScrollStateDto, rows: List<PathRowAnchorDto>): PathScrollStateDto {
        val eventJson = buildJsonObject {
            put("type", "queueVisible")
            put("visibleRows", rowsJson(rows))
        }.toString()
        return applyEvent(current, event(eventJson))
    }

    private fun resolve(current: PathScrollStateDto, keys: List<String>): PathScrollStateDto {
        val eventJson = buildJsonObject {
            put("type", "resolve")
            put("rowKeys", buildJsonArray { keys.forEach { add(JsonPrimitive(it)) } })
        }.toString()
        return applyEvent(current, event(eventJson))
    }

    private fun pendingKeys(current: PathScrollStateDto): List<String> =
        current.pending?.map { it.key } ?: emptyList()

    // ── Rust port: path_scroll.rs (11 tests) ─────────────────────────────────

    @Test
    fun defaultWireShapeAndExactSnapshot() {
        val initial = PathScrollStateDto()
        assertEquals(DEFAULT_JSON, json(initial))
        assertTrue(PathScrollMachine.invariantsHold(initial))
        val queued = queueVisible(initial, anchors(listOf("m1" to 40)))
        assertEquals(
            """{"pending":[{"key":"m1","offset":40}],"request":null}""",
            json(queued),
        )
        val resolved = resolve(queued, listOf("m1"))
        assertEquals(
            """{"pending":null,"request":{"rowKey":"m1","scrollOffset":-40}}""",
            json(resolved),
        )
    }

    @Test
    fun replacementPrefersFooterThenMappedMessageThenRemainingRows() {
        val visible = anchors(
            listOf(
                "m0" to -100,
                "m1" to 40,
                "branch-footer:root" to 120,
                "m2" to 200,
            ),
        )
        val queued = queueReplacement(
            PathScrollStateDto(),
            "m1",
            "branch-footer:root",
            "m1-new",
            visible,
        )
        assertEquals(
            listOf("branch-footer:root", "m1-new", "m0", "m2"),
            pendingKeys(queued),
        )
        val rows = queued.pending!!
        assertEquals(120, rows[0].offset)
        assertEquals(40, rows[1].offset)
        assertEquals(-100, rows[2].offset)
        assertEquals(200, rows[3].offset)
        assertNull(queued.request)
        assertTrue(PathScrollMachine.invariantsHold(queued))

        // Footer row first even when it appears after the message row.
        val resolved = resolve(queued, listOf("m0", "m1-new", "branch-footer:root", "m2"))
        assertEquals(
            PathScrollRequestDto("branch-footer:root", -120),
            resolved.request,
        )
        assertNull(resolved.pending)
        assertTrue(PathScrollMachine.invariantsHold(resolved))
    }

    @Test
    fun replacementFallsBackToMappedMessageAndThenOtherRows() {
        val visible = anchors(listOf("m0" to -30, "m1" to 55, "m2" to 160))
        val queued = queueReplacement(PathScrollStateDto(), "m1", "footer:root", "m1-b", visible)
        // No footer in the visible rows, so the mapped replacement row comes first.
        assertEquals(listOf("m1-b", "m0", "m2"), pendingKeys(queued))
        val mapped = resolve(queued, listOf("m0", "m1-b", "m2"))
        assertEquals(PathScrollRequestDto("m1-b", -55), mapped.request)
        // If the replacement key is absent too, the next visible row anchors.
        val fallback = resolve(queued, listOf("m0", "m2"))
        assertEquals(PathScrollRequestDto("m0", 30), fallback.request)
    }

    @Test
    fun replacementHandlesBlankAndDuplicateInputRows() {
        val visible = anchors(
            listOf(
                "" to 10,
                "m1" to 40,
                "m1" to 999,
                "branch" to 80,
                "m2" to 120,
                "m2" to -5,
            ),
        )
        val queued = queueReplacement(PathScrollStateDto(), "m1", "branch", "m1-new", visible)
        assertEquals(listOf("branch", "m1-new", "m2"), pendingKeys(queued))
        // Duplicate inputs keep their first occurrence, including offset.
        assertEquals(40, queued.pending!![1].offset)
        assertEquals(120, queued.pending!![2].offset)

        // Blank replacement id skips the mapped candidate; absent branch row
        // leaves only the remaining non-replaced visible rows.
        val noReplacement = queueReplacement(
            PathScrollStateDto(),
            "m1",
            "branch",
            "  ",
            anchors(listOf("m1" to 40, "m2" to 80)),
        )
        assertEquals(listOf("m2"), pendingKeys(noReplacement))
        val blankMessage = queueReplacement(
            PathScrollStateDto(),
            "",
            "",
            "m-new",
            anchors(listOf("m1" to 40, "m2" to 80)),
        )
        assertEquals(listOf("m1", "m2"), pendingKeys(blankMessage))
        assertTrue(PathScrollMachine.invariantsHold(blankMessage))
    }

    @Test
    fun visibleAnchorsDedupeAndConsumeOnlyOnce() {
        val queued = queueVisible(
            PathScrollStateDto(),
            anchors(listOf("m0" to -50, "m0" to 20, " " to 35, "m2" to 30, "m3" to 70)),
        )
        assertEquals(listOf("m0", "m2", "m3"), pendingKeys(queued))
        assertEquals(-50, queued.pending!![0].offset)

        val resolved = resolve(queued, listOf("m2", "m3"))
        assertEquals(PathScrollRequestDto("m2", -30), resolved.request)
        assertNull(resolved.pending)
        assertTrue(PathScrollMachine.invariantsHold(resolved))

        // A second resolve without a new queue never replays the old request.
        val again = resolve(resolved, listOf("m2", "m3"))
        assertNull(again.request)
        assertNull(again.pending)

        // Empty or all-blank visible rows leave nothing pending.
        val empty = queueVisible(resolved, emptyList())
        assertNull(empty.pending)
        assertNull(resolve(empty, listOf("m2")).request)
        val blanks = queueVisible(empty, anchors(listOf(" " to 1, "" to 2)))
        assertNull(blanks.pending)
    }

    @Test
    fun resolveWithoutMatchOrWithoutPendingYieldsNoRequest() {
        val queued = queueVisible(PathScrollStateDto(), anchors(listOf("a" to 10, "b" to 20)))
        val missing = resolve(queued, listOf("c", "d"))
        assertNull(missing.pending)
        assertNull(missing.request)
        // No match consumed the pending list, so the next resolve stays empty.
        assertNull(resolve(missing, listOf("a")).request)
        assertNull(resolve(PathScrollStateDto(), listOf("a")).request)
    }

    @Test
    fun queueingReplacesPreviousRequestAndClearResetsEverything() {
        val resolved = resolve(
            queueVisible(PathScrollStateDto(), anchors(listOf("a" to 10))),
            listOf("a"),
        )
        assertNotNull(resolved.request)
        val queuedAgain = queueVisible(resolved, anchors(listOf("b" to -20)))
        assertNull(queuedAgain.request)
        assertEquals(listOf("b"), pendingKeys(queuedAgain))
        val replacement = queueReplacement(queuedAgain, "m", "br", "m2", anchors(listOf("m" to 5)))
        assertNull(replacement.request)
        assertEquals(listOf("m2"), pendingKeys(replacement))

        val cleared = applyEvent(replacement, event("""{"type":"clear"}"""))
        assertEquals(PathScrollStateDto(), cleared)
        assertEquals(DEFAULT_JSON, json(cleared))
        // Clearing an already-empty state is idempotent.
        assertEquals(cleared, applyEvent(cleared, event("""{"type":"clear"}""")))
        assertTrue(PathScrollMachine.invariantsHold(cleared))
    }

    @Test
    fun offsetsAreNegatedWithSaturation() {
        val queued = queueVisible(
            PathScrollStateDto(),
            anchors(listOf("neg" to -123, "zero" to 0, "min" to Int.MIN_VALUE)),
        )
        assertEquals(123, resolve(queued, listOf("neg")).request!!.scrollOffset)
        assertEquals(0, resolve(queued, listOf("zero")).request!!.scrollOffset)
        assertEquals(Int.MAX_VALUE, resolve(queued, listOf("min")).request!!.scrollOffset)
    }

    @Test
    fun malformedEventsAreRejectedWithoutMutatingState() {
        val current = queueVisible(PathScrollStateDto(), anchors(listOf("m1" to 40)))
        for (bad in listOf(
            """{"type":"resolve","rowKeys":"m1"}""",
            """{"type":"queueVisible","visibleRows":[{"key":"m1","offset":"40"}]}""",
            """{"type":"unknown"}""",
            """{"type":"resolve","rowKeys":[1]}""",
            "[]",
        )) {
            assertNull("should reject $bad", applyJson(current, bad))
        }
        // Missing optional event fields are valid and resolve nothing.
        assertNull(checkNotNull(applyJson(current, """{"type":"resolve"}""")).request)
        val unchanged = checkNotNull(applyJson(current, """{"type":"resolve","rowKeys":["m1","extra"]}"""))
        assertEquals("m1", unchanged.request!!.rowKey)
    }

    @Test
    fun restoreNormalizesBlankDuplicatesAndMutualExclusion() {
        assertEquals(PathScrollStateDto(), state("  "))
        assertThrows(ChatUiWireException::class.java) { state("[]") }
        assertThrows(ChatUiWireException::class.java) { state("{bad") }
        assertThrows(ChatUiWireException::class.java) { state("""{"pending":[{"key":7,"offset":0}]}""") }

        val restored = state(
            """{"pending":[{"key":"","offset":1},{"key":"m","offset":3},{"key":"m","offset":9},{"key":"m2","offset":-4}],"request":{"rowKey":"old","scrollOffset":7}}""",
        )
        assertEquals(anchors(listOf("m" to 3, "m2" to -4)), restored.pending)
        assertNull("pending wins over a stale request on restore", restored.request)
        assertTrue(PathScrollMachine.invariantsHold(restored))

        val onlyBlankPending = state(
            """{"pending":[{"key":" ","offset":1}],"request":{"rowKey":"m","scrollOffset":7}}""",
        )
        assertNull(onlyBlankPending.pending)
        assertEquals(PathScrollRequestDto("m", 7), onlyBlankPending.request)

        val blankRequest = state("""{"request":{"rowKey":"  ","scrollOffset":7}}""")
        assertNull(blankRequest.request)

        val onlyRequest = state("""{"request":{"rowKey":"m","scrollOffset":-9}}""")
        assertEquals(PathScrollRequestDto("m", -9), onlyRequest.request)
        assertTrue(PathScrollMachine.invariantsHold(onlyRequest))

        // Unknown fields stay forward-compatible.
        val unknown = state("""{"pending":null,"request":null,"future":true}""")
        assertEquals(PathScrollStateDto(), unknown)
    }

    @Test
    fun missingOptionalFieldsDefaultSafely() {
        val initial = PathScrollStateDto()
        val queued = applyEvent(initial, event("""{"type":"queueVisible"}"""))
        assertNull(queued.pending)
        val replacement = applyEvent(initial, event("""{"type":"queueReplacement"}"""))
        assertNull(replacement.pending)
        assertNull(replacement.request)
        val resolved = applyEvent(initial, event("""{"type":"resolve"}"""))
        assertNull(resolved.request)
        assertNull(resolved.pending)
    }

    // ── Strict JSON decoding (beyond the Rust suite) ─────────────────────────

    @Test
    fun strictJsonRejectsQuotedNumbersAndWrongTypes() {
        for (bad in listOf(
            """{"type":"queueVisible","visibleRows":[{"key":"m1","offset":"40"}]}""",
            """{"type":"queueVisible","visibleRows":[{"key":"m1","offset":40.0}]}""",
            """{"type":"queueVisible","visibleRows":[{"key":"m1","offset":null}]}""",
            """{"type":"queueVisible","visibleRows":[{"key":"m1"}]}""",
            """{"type":"queueVisible","visibleRows":[{"offset":40}]}""",
            """{"type":"queueVisible","visibleRows":[{"key":1,"offset":40}]}""",
            """{"type":"queueVisible","visibleRows":[1]}""",
            """{"type":"queueVisible","visibleRows":null}""",
            """{"type":"queueVisible","visibleRows":{}}""",
            """{"type":"resolve","rowKeys":[1]}""",
            """{"type":"resolve","rowKeys":[null]}""",
            """{"type":"resolve","rowKeys":"m1"}""",
            """{"type":"resolve","rowKeys":null}""",
            """{"type":"queueReplacement","messageId":1}""",
            """{"type":"queueReplacement","branchKey":true}""",
            """{"type":"queueReplacement","replacementId":[]}""",
            "not json",
            "null",
            "[]",
        )) {
            assertNull("bad event accepted: $bad", PathScrollMachine.parseEvent(bad))
        }
        for (bad in listOf(
            """{"pending":"m1"}""",
            """{"pending":[1]}""",
            """{"pending":[null]}""",
            """{"pending":[{"key":"m","offset":"0"}]}""",
            """{"pending":[{"key":"m","offset":0.5}]}""",
            """{"pending":[{"key":"m"}]}""",
            """{"pending":[{"offset":0}]}""",
            """{"request":"m"}""",
            """{"request":{"rowKey":"m"}}""",
            """{"request":{"rowKey":1,"scrollOffset":0}}""",
            """{"request":{"rowKey":"m","scrollOffset":"0"}}""",
            """{"request":{"rowKey":"m","scrollOffset":null}}""",
            """{"request":{"rowKey":null,"scrollOffset":0}}""",
            "null",
            "[]",
            "42",
        )) {
            assertThrows("bad snapshot accepted: $bad", ChatUiWireException::class.java) {
                PathScrollMachine.restoreStrict(bad)
            }
            assertEquals(
                "lenient restore must start from defaults: $bad",
                PathScrollStateDto(),
                PathScrollMachine.restore(bad),
            )
        }
        // Valid edge values: extremes and negative offsets round-trip.
        val extremes = state(
            """{"pending":[{"key":"min","offset":-2147483648},{"key":"max","offset":2147483647}]}""",
        )
        assertEquals(
            anchors(listOf("min" to Int.MIN_VALUE, "max" to Int.MAX_VALUE)),
            extremes.pending,
        )
        assertEquals(Int.MAX_VALUE, resolve(extremes, listOf("min")).request!!.scrollOffset)
        assertEquals(-Int.MAX_VALUE, resolve(extremes, listOf("max")).request!!.scrollOffset)
    }

    // ── Former controller tests (7, now pure JVM) ────────────────────────────

    @Test
    fun defaultAndSnapshotDtoMatchWireShape() {
        val empty = PathScrollStateDto()
        assertEquals(DEFAULT_JSON, json(empty))
        assertEquals(empty, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), DEFAULT_JSON))
        assertEquals(empty, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), "{}"))

        val pending = PathScrollStateDto(
            pending = listOf(
                PathRowAnchorDto("branch-footer:root", 120),
                PathRowAnchorDto("m1-new", 40),
                PathRowAnchorDto("m0", -100),
                PathRowAnchorDto("m2", 200),
            ),
        )
        assertEquals(PENDING_JSON, json(pending))
        assertEquals(pending, PathScrollJson.decodeFromString(PathScrollStateDto.serializer(), PENDING_JSON))

        val request = PathScrollStateDto(request = PathScrollRequestDto("branch-footer:root", -120))
        assertEquals(REQUEST_JSON, json(request))
        // Forward-compatible: unknown fields ignored, missing nested fields default.
        val future = PathScrollJson.decodeFromString(
            PathScrollStateDto.serializer(),
            """{"future":1,"request":{"rowKey":"m9","scrollOffset":-9}}""",
        )
        assertEquals(PathScrollRequestDto("m9", -9), future.request)
        assertNull(future.pending)
    }

    @Test
    fun replacementPriorityAndSignedResolve() {
        val controller = PathScrollController()
        try {
            assertNull(controller.pending)
            assertNull(controller.request)

            val queued = controller.queueReplacement(
                messageId = "m1",
                branchKey = "branch-footer:root",
                replacementId = "m1-new",
                visibleRows = listOf(
                    PathRowAnchorDto("m0", -100),
                    PathRowAnchorDto("m1", 40),
                    PathRowAnchorDto("branch-footer:root", 120),
                    PathRowAnchorDto("m2", 200),
                ),
            )
            assertEquals(PENDING_JSON, json(checkNotNull(queued)))
            assertEquals(listOf("branch-footer:root", "m1-new", "m0", "m2"), controller.pending?.map { it.key })
            assertEquals(listOf(120, 40, -100, 200), controller.pending?.map { it.offset })
            assertNull(controller.request)

            // Footer row wins when it exists after the rebuild; scroll offset is negated.
            val resolved = checkNotNull(controller.resolve(listOf("m0", "m1-new", "branch-footer:root", "m2")))
            assertEquals(REQUEST_JSON, json(resolved))
            assertEquals(PathScrollRequestDto("branch-footer:root", -120), controller.request)
            assertNull(controller.pending)

            // One-shot: resolving again never replays the request.
            val again = checkNotNull(controller.resolve(listOf("branch-footer:root")))
            assertEquals(DEFAULT_JSON, json(again))
            assertNull(controller.request)
        } finally {
            controller.close()
        }
    }

    @Test
    fun replacementFallsBackToMappedMessageThenOtherRowsAndBlanksAreIgnored() {
        val controller = PathScrollController()
        try {
            val queued = checkNotNull(
                controller.queueReplacement(
                    messageId = "m1",
                    branchKey = "footer:root",
                    replacementId = "m1-b",
                    visibleRows = listOf(
                        PathRowAnchorDto("", 5),
                        PathRowAnchorDto("m0", -30),
                        PathRowAnchorDto("m1", 55),
                        PathRowAnchorDto("m1", 999),
                        PathRowAnchorDto("m2", 160),
                    ),
                ),
            )
            assertEquals(listOf("m1-b", "m0", "m2"), queued.pending?.map { it.key })
            assertEquals(listOf(55, -30, 160), queued.pending?.map { it.offset })

            // No footer row survived: the mapped replacement row is next.
            controller.resolve(listOf("m0", "m1-b", "m2"))
            assertEquals(PathScrollRequestDto("m1-b", -55), controller.request)

            // Re-queue and resolve without either footer or replacement: next row anchors.
            controller.queueReplacement("m1", "footer:root", "m1-b", listOf(PathRowAnchorDto("m0", -30), PathRowAnchorDto("m2", 160)))
            controller.resolve(listOf("m0", "m2"))
            assertEquals(PathScrollRequestDto("m0", 30), controller.request)

            // No surviving candidate: pending is consumed and nothing resolves.
            controller.queueVisible(listOf(PathRowAnchorDto("a", 10), PathRowAnchorDto("b", 20)))
            val missing = checkNotNull(controller.resolve(listOf("c")))
            assertNull(missing.pending)
            assertNull(missing.request)
            assertNull(controller.request)
        } finally {
            controller.close()
        }
    }

    @Test
    fun deletionAnchorsFirstSurvivingVisibleRowAndQueueClearsPriorRequest() {
        val controller = PathScrollController()
        try {
            controller.queueReplacement("m1", "footer:root", "m1-new", listOf(PathRowAnchorDto("m1-new", 40)))
            controller.resolve(listOf("m1-new"))
            assertNotNull(controller.request)

            val queued = checkNotNull(
                controller.queueVisible(
                    listOf(
                        PathRowAnchorDto("m0", -50),
                        PathRowAnchorDto("m0", 20),
                        PathRowAnchorDto(" ", 35),
                        PathRowAnchorDto("m2", 80),
                        PathRowAnchorDto("m3", 150),
                    ),
                ),
            )
            assertNull("Queueing a new path anchor clears the old request", queued.request)
            assertEquals(listOf("m0", "m2", "m3"), queued.pending?.map { it.key })
            assertEquals(listOf(-50, 80, 150), queued.pending?.map { it.offset })

            // m0 was deleted; the first still-visible row (m2) anchors at its old offset.
            val resolved = checkNotNull(controller.resolve(listOf("m2", "m3")))
            assertEquals(PathScrollRequestDto("m2", -80), resolved.request)
            assertNull(resolved.pending)
            assertEquals(-80, checkNotNull(controller.request).scrollOffset)

            val cleared = checkNotNull(controller.clear())
            assertEquals(DEFAULT_JSON, json(cleared))
            assertNull(controller.pending)
            assertNull(controller.request)
            // Clearing an already-idle controller is idempotent.
            assertEquals(DEFAULT_JSON, controller.clear()?.let { json(it) })
        } finally {
            controller.close()
        }
    }

    @Test
    fun invalidEventsAreRejectedWithoutChangingState() {
        val controller = PathScrollController()
        try {
            controller.queueVisible(listOf(PathRowAnchorDto("m1", 40)))
            val before = controller.state
            assertNull(controller.dispatch("not json"))
            assertNull(controller.dispatch("""{"type":"resolve","rowKeys":"m1"}"""))
            assertNull(controller.dispatch("""{"type":"queueVisible","visibleRows":[{"key":"m1","offset":"40"}]}"""))
            assertNull(controller.dispatch("""{"type":"unknown"}"""))
            assertNull(controller.dispatch("[]"))
            assertEquals(before, controller.state)
        } finally {
            controller.close()
        }
    }

    @Test
    fun restoreNormalizesAndSaverRoundTripAfterClose() {
        val normalized = PathScrollController(
            """{"pending":[{"key":"","offset":1},{"key":"m","offset":-7},{"key":"m","offset":9}],"request":{"rowKey":"old","scrollOffset":5}}""",
        )
        try {
            assertEquals(listOf(PathRowAnchorDto("m", -7)), normalized.pending)
            assertNull("Pending wins over a stale request on restore", normalized.request)
            normalized.resolve(listOf("m"))
            assertEquals(PathScrollRequestDto("m", 7), normalized.request)
            assertEquals("""{"pending":null,"request":{"rowKey":"m","scrollOffset":7}}""", normalized.saveJson())
        } finally {
            normalized.close()
        }

        val corrupt = PathScrollController("{not json")
        try {
            assertNull(corrupt.pending)
            assertNull(corrupt.request)
            assertEquals(DEFAULT_JSON, corrupt.saveJson())
        } finally {
            corrupt.close()
        }

        val saved = PathScrollController(
            """{"pending":null,"request":{"rowKey":"m","scrollOffset":-9}}""",
        )
        val encoded = saved.saveJson()
        val restored = checkNotNull(PathScrollController.saver.restore(encoded))
        try {
            assertEquals(PathScrollRequestDto("m", -9), restored.request)
            assertNull(restored.pending)
        } finally {
            restored.close()
        }
        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        saved.close()
        val afterClose = with(PathScrollController.saver) { with(saverScope) { save(saved) } }
        assertEquals(DEFAULT_JSON, afterClose)
    }

    @Test
    fun controllersAreIndependentAndClosedControllerRejectsEvents() {
        val a = PathScrollController()
        val b = PathScrollController()
        try {
            a.queueVisible(listOf(PathRowAnchorDto("a1", 10)))
            b.queueVisible(listOf(PathRowAnchorDto("b1", -20)))
            a.resolve(listOf("a1"))
            assertEquals("a1", a.request?.rowKey)
            assertEquals(-10, a.request?.scrollOffset)
            assertNull("Resolving controller a must not touch b's pending candidates", b.request)
            assertEquals("b1", b.pending?.first()?.key)

            a.close()
            assertTrue(a.closed)
            assertFalse(b.closed)
            assertNull(a.pending)
            assertNull(a.queueVisible(listOf(PathRowAnchorDto("late", 1))))
            assertNull(a.resolve(listOf("late")))

            b.resolve(listOf("b1"))
            assertEquals(PathScrollRequestDto("b1", 20), b.request)
            b.queueVisible(listOf(PathRowAnchorDto("b2", 30)))
            b.resolve(listOf("b2"))
            assertEquals(PathScrollRequestDto("b2", -30), b.request)
        } finally {
            a.close()
            b.close()
        }
    }

    // ── Extra controller coverage ────────────────────────────────────────────

    @Test
    fun rawDispatchMatchesSemanticHelpersForEveryEvent() {
        val semantic = PathScrollController()
        val raw = PathScrollController()
        try {
            val rows = listOf(PathRowAnchorDto("m1", 40), PathRowAnchorDto("m2", -10))
            assertEquals(
                raw.dispatch(
                    """{"type":"queueReplacement","messageId":"m1","branchKey":"br","replacementId":"m1-new","visibleRows":[{"key":"m1","offset":40},{"key":"m2","offset":-10}]}""",
                ),
                semantic.queueReplacement("m1", "br", "m1-new", rows),
            )
            assertEquals(raw.saveJson(), semantic.saveJson())
            assertEquals(
                raw.dispatch("""{"type":"resolve","rowKeys":["m2","m1-new"]}"""),
                semantic.resolve(listOf("m2", "m1-new")),
            )
            assertEquals(raw.saveJson(), semantic.saveJson())
            assertEquals(
                raw.dispatch("""{"type":"queueVisible","visibleRows":[{"key":"m1","offset":-5}]}"""),
                semantic.queueVisible(listOf(PathRowAnchorDto("m1", -5))),
            )
            assertEquals(raw.saveJson(), semantic.saveJson())
            assertEquals(
                raw.dispatch("""{"type":"resolve","rowKeys":["m1"]}"""),
                semantic.resolve(listOf("m1")),
            )
            assertEquals(
                """{"pending":null,"request":{"rowKey":"m1","scrollOffset":5}}""",
                raw.saveJson(),
            )
            assertEquals(raw.dispatch("""{"type":"clear"}"""), semantic.clear())
            assertEquals(DEFAULT_JSON, semantic.saveJson())
        } finally {
            semantic.close()
            raw.close()
        }
    }
}
