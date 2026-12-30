package com.simplechat.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for the chat share / multi-select
 * delete group-selection state machine (formerly Rust
 * `chat_ui::share_selection`, the 10th independent stateful UI registry).
 *
 * Ports:
 * - all 26 former Rust tests (`share_selection.rs`) one-for-one, against the
 *   pure [ShareSelectionMachine] + strict JSON readers;
 * - all 15 former JNI-backed controller/[MessageShareSelection] tests, now
 *   running on the plain JVM (pure Kotlin state, no assumptions).
 *
 * `MessageShareTest` (not gated by native) additionally drives
 * [MessageShareSelection] and the message-group derivation end-to-end.
 */
class ShareSelectionControllerTest {
    private companion object {
        // Byte-for-byte shapes locked by the former Rust tests
        // (`default_state_json_is_locked`). Field order, camelCase names and
        // the empty selection array must all stay stable.
        const val DEFAULT_JSON = """{"active":false,"selectedIds":[]}"""
        const val ACTIVE_JSON = """{"active":true,"selectedIds":["q1","q2"]}"""
    }

    private fun json(state: ShareSelectionStateDto): String =
        ShareSelectionJson.encodeToString(ShareSelectionStateDto.serializer(), state)

    private fun state(saved: String): ShareSelectionStateDto =
        ShareSelectionMachine.restoreStrict(saved)

    private fun event(eventJson: String): ShareSelectionEvent =
        checkNotNull(ShareSelectionMachine.parseEvent(eventJson)) { "valid event json: $eventJson" }

    private fun applyEvent(
        current: ShareSelectionStateDto,
        action: ShareSelectionEvent,
    ): ShareSelectionStateDto {
        val next = ShareSelectionMachine.apply(current, action)
        assertTrue(
            "invariant broken by $action: $next",
            ShareSelectionMachine.invariantsHold(next),
        )
        return next
    }

    private fun applyJson(
        current: ShareSelectionStateDto,
        eventJson: String,
    ): ShareSelectionStateDto? =
        ShareSelectionMachine.parseEvent(eventJson)?.let { applyEvent(current, it) }

    private fun group(id: String, available: Boolean, messageIds: List<String>) =
        ShareSelectionGroup(id = id, available = available, messageIds = messageIds)

    /** Two available groups (`g1`, `g2`) and one unavailable group (`g3`). */
    private fun standardGroups(): List<ShareSelectionGroup> = listOf(
        group("g1", true, listOf("m1", "a1")),
        group("g2", true, listOf("m2", "a2")),
        group("g3", false, listOf("m3", "a3")),
    )

    private fun begin(messageId: String): ShareSelectionEvent =
        beginIn(messageId, standardGroups())

    private fun beginIn(messageId: String, groups: List<ShareSelectionGroup>): ShareSelectionEvent =
        ShareSelectionEvent.Begin(messageId, groups)

    private fun toggle(groupId: String, available: Boolean): ShareSelectionEvent =
        ShareSelectionEvent.Toggle(groupId, available)

    private fun toggleAll(ids: List<String>): ShareSelectionEvent = ShareSelectionEvent.ToggleAll(ids)
    private fun reconcile(ids: List<String>): ShareSelectionEvent = ShareSelectionEvent.Reconcile(ids)
    private fun selected(ids: List<String>): ShareSelectionEvent = ShareSelectionEvent.SetSelected(ids)

    /** Opens the session on `g1`, then toggles every other listed id on. */
    private fun withSelected(ids: List<String>): ShareSelectionStateDto {
        var next = applyEvent(ShareSelectionStateDto(), begin("m1"))
        for (id in ids) {
            if (id != "g1") next = applyEvent(next, toggle(id, true))
        }
        return next
    }

    // ── Rust port: share_selection.rs (26 tests) ─────────────────────────────

    @Test
    fun defaultStateJsonIsLocked() {
        val default = ShareSelectionStateDto()
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, json(default))
        assertTrue(ShareSelectionMachine.invariantsHold(default))
    }

    @Test
    fun activeStateJsonIsLockedAndCamelCase() {
        val next = applyEvent(withSelected(listOf("g1", "g2")), toggle("g3", true))
        assertEquals("""{"active":true,"selectedIds":["g1","g2","g3"]}""", json(next))
        // The serialized snapshot restores to the exact same value.
        assertEquals(next, state(json(next)))
    }

    @Test
    fun eventJsonShapesAreLocked() {
        val cases = listOf(
            ShareSelectionEvent.Begin(
                "m1",
                listOf(group("g1", true, listOf("m1", "a1")), group("g2", false, emptyList())),
            ) to
                """{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true,"messageIds":["m1","a1"]},{"id":"g2","available":false,"messageIds":[]}]}""",
            ShareSelectionEvent.Toggle("g1", true) to
                """{"type":"toggle","groupId":"g1","available":true}""",
            ShareSelectionEvent.ToggleAll(listOf("g1", "g2")) to
                """{"type":"toggleAll","availableIds":["g1","g2"]}""",
            ShareSelectionEvent.Reconcile(listOf("g2")) to
                """{"type":"reconcile","availableIds":["g2"]}""",
            ShareSelectionEvent.Close to """{"type":"close"}""",
            ShareSelectionEvent.SetSelected(listOf("g1", "g2")) to
                """{"type":"setSelected","ids":["g1","g2"]}""",
        )
        for ((value, eventJson) in cases) {
            assertEquals(value, event(eventJson))
            assertEquals(
                "raw event $eventJson must match the typed transition",
                applyEvent(withSelected(listOf("g1", "g2")), value),
                applyEvent(withSelected(listOf("g1", "g2")), event(eventJson)),
            )
        }
    }

    @Test
    fun malformedEventsAreRejectedWithoutChangingTheState() {
        val active = withSelected(listOf("g1", "g2"))
        for (bad in listOf(
            "",
            "not json",
            "[]",
            "null",
            "\"close\"",
            """{"type":"explode"}""",
            """{"type":"begin"}""",
            """{"type":"begin","messageId":"m1"}""",
            """{"type":"begin","messageId":1,"groups":[]}""",
            """{"type":"begin","messageId":"m1","groups":"g"}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true}]}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":"g1","messageIds":["m1"]}]}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true,"messageIds":"m1"}]}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":1,"available":true,"messageIds":[]}]}""",
            """{"type":"begin","message_id":"m1","groups":[]}""",
            """{"type":"toggle"}""",
            """{"type":"toggle","groupId":"g1"}""",
            """{"type":"toggle","available":true}""",
            """{"type":"toggle","groupId":"g1","available":"yes"}""",
            """{"type":"toggle","id":"g1","available":true}""",
            """{"type":"toggle","group_id":"g1","available":true}""",
            """{"type":"toggleAll"}""",
            """{"type":"toggleAll","availableIds":"g1"}""",
            """{"type":"toggleAll","available_ids":["g1"]}""",
            """{"type":"reconcile"}""",
            """{"type":"reconcile","validIds":["g1"]}""",
            """{"type":"reconcile","available_ids":["g1"]}""",
            """{"type":"setSelected"}""",
            """{"type":"setSelected","ids":"g1"}""",
            """{"type":"set_selected","ids":["g1"]}""",
        )) {
            assertNull("bad event accepted: $bad", applyJson(active, bad))
        }
        // Rejected events never mutate the caller's snapshot.
        assertEquals(active, withSelected(listOf("g1", "g2")))
        assertTrue(
            ShareSelectionMachine.invariantsHold(
                checkNotNull(applyJson(active, """{"type":"close"}""")),
            ),
        )
    }

    @Test
    fun beginSelectsTheGroupContainingThePressedMessage() {
        val opened = applyEvent(ShareSelectionStateDto(), begin("m1"))
        assertTrue(opened.active)
        assertEquals(listOf("g1"), opened.selectedIds)
        assertEquals("""{"active":true,"selectedIds":["g1"]}""", json(opened))

        // A reply in another group selects that group instead.
        val other = applyEvent(ShareSelectionStateDto(), begin("a2"))
        assertTrue(other.active)
        assertEquals(listOf("g2"), other.selectedIds)
    }

    @Test
    fun beginReplacesAnyPreviousSelection() {
        val previous = withSelected(listOf("g1", "g2"))
        val next = applyEvent(previous, begin("a2"))
        assertTrue(next.active)
        assertEquals(listOf("g2"), next.selectedIds)
        // Re-entering on the same group resets to that single id as well.
        val again = applyEvent(next, begin("m1"))
        assertEquals(listOf("g1"), again.selectedIds)
    }

    @Test
    fun beginSkipsUnavailableGroupsAndUsesTheFirstAvailableMatch() {
        val groups = listOf(
            group("stale", false, listOf("m")),
            group("other", true, listOf("x")),
            group("first", true, listOf("m", "a")),
            group("second", true, listOf("m")),
        )
        val next = applyEvent(ShareSelectionStateDto(), beginIn("m", groups))
        assertTrue(next.active)
        assertEquals(listOf("first"), next.selectedIds)

        // A message that only appears in unavailable groups never activates;
        // the previous selection survives.
        val previous = withSelected(listOf("g1", "g2"))
        val onlyUnavailable = listOf(
            group("stale", false, listOf("only")),
            group("other", true, listOf("x")),
        )
        val nextNoMatch = applyEvent(previous, beginIn("only", onlyUnavailable))
        assertEquals(previous, nextNoMatch)
    }

    @Test
    fun beginWithoutAnAvailableMatchLeavesTheStateUnchanged() {
        // Inactive default: a streaming group's message cannot open the mode.
        val untouched = applyEvent(ShareSelectionStateDto(), begin("m3"))
        assertEquals(ShareSelectionStateDto(), untouched)
        assertFalse(untouched.active)

        // Active with several ids: a missing message is the old `?: return`.
        val previous = withSelected(listOf("g1", "g2"))
        for (missing in listOf("missing", "m3", "")) {
            val next = applyEvent(previous, begin(missing))
            assertEquals("begin on $missing must be a no-op", previous, next)
        }
        // No groups at all is also a no-op.
        val none = applyEvent(previous, beginIn("m1", emptyList()))
        assertEquals(previous, none)
        val noneFromDefault = applyEvent(ShareSelectionStateDto(), beginIn("m1", emptyList()))
        assertEquals(ShareSelectionStateDto(), noneFromDefault)
    }

    @Test
    fun toggleAddsAndRemovesWhilePreservingInsertionOrder() {
        var current = applyEvent(ShareSelectionStateDto(), begin("m1"))
        current = applyEvent(current, toggle("g2", true))
        current = applyEvent(current, toggle("g3", true))
        assertEquals(listOf("g1", "g2", "g3"), current.selectedIds)

        // Removing the middle id keeps the order of the rest.
        current = applyEvent(current, toggle("g2", true))
        assertEquals(listOf("g1", "g3"), current.selectedIds)
        // Toggling it on again appends it at the end.
        current = applyEvent(current, toggle("g2", true))
        assertEquals(listOf("g1", "g3", "g2"), current.selectedIds)

        // Toggling off then on moves an id to the end.
        current = applyEvent(current, toggle("g1", true))
        assertEquals(listOf("g3", "g2"), current.selectedIds)
        current = applyEvent(current, toggle("g1", true))
        assertEquals(listOf("g3", "g2", "g1"), current.selectedIds)
        assertTrue(current.active)
    }

    @Test
    fun toggleCanEmptyAnActiveSessionWithoutClosingIt() {
        val current = applyEvent(withSelected(listOf("g1")), toggle("g1", true))
        assertTrue("deselecting the last group keeps the mode open", current.active)
        assertTrue(current.selectedIds.isEmpty())
    }

    @Test
    fun toggleIgnoresUnavailableGroups() {
        val active = withSelected(listOf("g1"))
        // Toggling an unavailable group on is ignored.
        assertEquals(active, applyEvent(active, toggle("g3", false)))
        // Toggling an unavailable group that is already selected does not remove it.
        val next = applyEvent(active, toggle("g1", false))
        assertEquals(active, next)
        assertEquals(listOf("g1"), next.selectedIds)
    }

    @Test
    fun toggleIsIgnoredWhileInactive() {
        val current = applyEvent(ShareSelectionStateDto(), toggle("g1", true))
        assertEquals(ShareSelectionStateDto(), current)
        // After the close event the old ids cannot be toggled back into existence.
        val exited = applyEvent(withSelected(listOf("g1", "g2")), ShareSelectionEvent.Close)
        val toggled = applyEvent(exited, toggle("g1", true))
        assertEquals(ShareSelectionStateDto(), toggled)
    }

    @Test
    fun toggleAllSelectsEveryAvailableIdOrClearsWhenAllAreSelected() {
        var current = applyEvent(ShareSelectionStateDto(), begin("m1"))
        // Partial selection: "select all" fills in the rest.
        current = applyEvent(current, toggleAll(listOf("g1", "g2")))
        assertEquals(listOf("g1", "g2"), current.selectedIds)
        assertTrue(current.active)
        // Everything available is already selected: clear, but stay active.
        current = applyEvent(current, toggleAll(listOf("g1", "g2")))
        assertTrue(current.active)
        assertTrue(current.selectedIds.isEmpty())
        // Empty selection is not "all selected": fill again.
        current = applyEvent(current, toggleAll(listOf("g2", "g1")))
        assertEquals(listOf("g2", "g1"), current.selectedIds)
        assertEquals(2, current.selectedIds.size)
    }

    @Test
    fun toggleAllReplacesStaleSelectionAndDedupesAvailableIds() {
        // `g1` is stale (no longer available): not all available ids are
        // selected, so the result becomes exactly `availableIds`.
        var current = applyEvent(withSelected(listOf("g1")), toggleAll(listOf("g2")))
        assertEquals(listOf("g2"), current.selectedIds)
        // Duplicates in the event do not leak into the snapshot.
        current = applyEvent(current, toggleAll(listOf("g1", "g1", "g2", "g2")))
        assertEquals(listOf("g1", "g2"), current.selectedIds)
        // The selection now contains every available id, so the next toggleAll
        // clears it even if the available list repeats ids.
        current = applyEvent(current, toggleAll(listOf("g2", "g1", "g2")))
        assertTrue(current.active)
        assertTrue(current.selectedIds.isEmpty())
        // A selection that misses an available id is replaced, not merged:
        // stale `g1` is dropped, `g2` stays and newly available `g3` is added.
        current = applyEvent(withSelected(listOf("g1", "g2")), toggleAll(listOf("g2", "g3")))
        assertEquals(listOf("g2", "g3"), current.selectedIds)
    }

    @Test
    fun toggleAllWithEmptyAvailableIdsClearsSelectionButKeepsModeActive() {
        // Old code: selectedIds.containsAll(emptySet()) == true -> emptySet().
        val current = applyEvent(withSelected(listOf("g1", "g2")), toggleAll(emptyList()))
        assertTrue(current.active)
        assertTrue(current.selectedIds.isEmpty())
        // Already empty and active: stays active and empty.
        val again = applyEvent(current, toggleAll(emptyList()))
        assertTrue(again.active)
        assertTrue(again.selectedIds.isEmpty())
    }

    @Test
    fun toggleAllIsIgnoredWhileInactive() {
        val current = applyEvent(ShareSelectionStateDto(), toggleAll(listOf("g1")))
        assertEquals(ShareSelectionStateDto(), current)
        val exited = applyEvent(withSelected(listOf("g1")), ShareSelectionEvent.Close)
        assertEquals(
            ShareSelectionStateDto(),
            applyEvent(exited, toggleAll(listOf("g1"))),
        )
    }

    @Test
    fun reconcileKeepsOnlyAvailableIdsInTheirExistingOrder() {
        // Selected in order g2, g1, g3.
        var current = applyEvent(ShareSelectionStateDto(), begin("m2"))
        current = applyEvent(current, toggle("g1", true))
        current = applyEvent(current, toggle("g3", true))
        assertEquals(listOf("g2", "g1", "g3"), current.selectedIds)

        // The valid list's order is irrelevant; the existing selection order wins.
        val next = applyEvent(current, reconcile(listOf("g3", "g1", "g1")))
        assertEquals(listOf("g1", "g3"), next.selectedIds)
        assertTrue(next.active)
        // A valid set disjoint from the selection clears ids but keeps the mode.
        val none = applyEvent(next, reconcile(listOf("g2")))
        assertTrue(none.active)
        assertTrue(none.selectedIds.isEmpty())
        // Pruning to an empty valid set behaves the same way.
        val empty = applyEvent(withSelected(listOf("g1")), reconcile(emptyList()))
        assertTrue(empty.active)
        assertTrue(empty.selectedIds.isEmpty())
    }

    @Test
    fun reconcileNeverActivatesOrExits() {
        val current = applyEvent(ShareSelectionStateDto(), reconcile(listOf("g1")))
        assertEquals(ShareSelectionStateDto(), current)
        val exited = applyEvent(withSelected(listOf("g1")), ShareSelectionEvent.Close)
        assertEquals(
            ShareSelectionStateDto(),
            applyEvent(exited, reconcile(listOf("g1"))),
        )
        // Pruning every id does not exit; the UI sends Close explicitly.
        val pruned = applyEvent(withSelected(listOf("g1")), reconcile(emptyList()))
        assertTrue(pruned.active)
    }

    @Test
    fun closeClearsTheSessionAndIsIdempotent() {
        val current = applyEvent(withSelected(listOf("g1", "g2")), ShareSelectionEvent.Close)
        assertEquals(ShareSelectionStateDto(), current)
        assertEquals(DEFAULT_JSON, json(current))
        // Close is idempotent.
        assertEquals(
            ShareSelectionStateDto(),
            applyEvent(current, ShareSelectionEvent.Close),
        )
        // Closing an active-but-empty session is the same default state.
        val empty = applyEvent(withSelected(listOf("g1")), toggle("g1", true))
        assertTrue(empty.active)
        assertEquals(
            ShareSelectionStateDto(),
            applyEvent(empty, ShareSelectionEvent.Close),
        )
        // Close then Begin starts clean, regardless of the previous ids.
        val reopened = applyEvent(current, begin("a2"))
        assertEquals(listOf("g2"), reopened.selectedIds)
        assertTrue(reopened.active)
    }

    @Test
    fun setSelectedDedupesAndPreservesFirstSeenOrder() {
        val current = applyEvent(
            withSelected(listOf("g1")),
            selected(listOf("g2", "g1", "g3", "g2", "g1")),
        )
        assertEquals(listOf("g2", "g1", "g3"), current.selectedIds)
        assertTrue(current.active)
        // Replacing with an empty list keeps the session (mode) active.
        val cleared = applyEvent(current, selected(emptyList()))
        assertTrue(cleared.active)
        assertTrue(cleared.selectedIds.isEmpty())
    }

    @Test
    fun setSelectedIsIgnoredWhileInactive() {
        // It carries no intent to open a session.
        val current = applyEvent(ShareSelectionStateDto(), selected(listOf("g1", "g2")))
        assertEquals(ShareSelectionStateDto(), current)
        val exited = applyEvent(withSelected(listOf("g1")), ShareSelectionEvent.Close)
        assertEquals(
            ShareSelectionStateDto(),
            applyEvent(exited, selected(listOf("g1", "g2"))),
        )
    }

    @Test
    fun restoreRoundTripsValidSnapshots() {
        val saved = """{"active":true,"selectedIds":["g2","g1"]}"""
        val restored = state(saved)
        assertTrue(restored.active)
        assertEquals(listOf("g2", "g1"), restored.selectedIds)
        assertEquals(saved, json(restored))

        // An active empty snapshot is valid and survives a round trip.
        val empty = state("""{"active":true,"selectedIds":[]}""")
        assertTrue(empty.active)
        assertEquals("""{"active":true,"selectedIds":[]}""", json(empty))
    }

    @Test
    fun restoreRepairsInconsistentButWellTypedSnapshots() {
        // Inactive with leftovers: the ids are dropped.
        val dangling = state("""{"active":false,"selectedIds":["g1"]}""")
        assertEquals(ShareSelectionStateDto(), dangling)
        assertEquals(DEFAULT_JSON, json(dangling))
        // Duplicates are removed while keeping first-seen order.
        val deduped = state("""{"active":true,"selectedIds":["g2","g1","g2","g3","g1"]}""")
        assertTrue(deduped.active)
        assertEquals(listOf("g2", "g1", "g3"), deduped.selectedIds)
        assertTrue(ShareSelectionMachine.invariantsHold(deduped))
    }

    @Test
    fun restoreToleratesMissingAndUnknownFieldsButRejectsWrongShapes() {
        // Missing fields take their defaults; unknown fields are ignored.
        assertEquals(ShareSelectionStateDto(), state("{}"))
        assertEquals(ShareSelectionStateDto(active = true, selectedIds = emptyList()), state("""{"active":true}"""))
        assertEquals(
            ShareSelectionStateDto(active = true, selectedIds = listOf("g1")),
            state("""{"futureField":{"nested":true},"active":true,"selectedIds":["g1"],"later":1}"""),
        )
        // Blank input restores the default.
        assertEquals(ShareSelectionStateDto(), state(""))
        assertEquals(ShareSelectionStateDto(), state("   \n"))
        // Malformed JSON, non-object shapes and wrong field types are errors.
        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "[true]",
            """{"selectedIds":"g1"}""",
            """{"selectedIds":[1]}""",
            """{"active":"yes"}""",
            """{"active":true,"selectedIds":["g1",2]}""",
            "null",
        )) {
            assertThrows("bad snapshot accepted: $bad", ChatUiWireException::class.java) {
                ShareSelectionMachine.restoreStrict(bad)
            }
            assertEquals(
                "lenient restore must start from defaults: $bad",
                ShareSelectionStateDto(),
                ShareSelectionMachine.restore(bad),
            )
        }
    }

    @Test
    fun everyEventFromEveryReachableStatePreservesTheInvariants() {
        val states = listOf(
            ShareSelectionStateDto(),
            applyEvent(ShareSelectionStateDto(), begin("m1")),
            withSelected(listOf("g1", "g2")),
            applyEvent(
                withSelected(listOf("g1", "g2", "g3")),
                toggleAll(listOf("g1", "g2", "g3", "g1")),
            ),
            applyEvent(withSelected(listOf("g1")), ShareSelectionEvent.Close),
        )
        val events = listOf(
            begin("m1"),
            begin("a2"),
            begin("m3"),
            begin("missing"),
            beginIn("m1", emptyList()),
            toggle("g1", true),
            toggle("g2", true),
            toggle("g3", true),
            toggle("g3", false),
            toggle("", true),
            toggleAll(emptyList()),
            toggleAll(listOf("g1")),
            toggleAll(listOf("g1", "g2")),
            toggleAll(listOf("g2", "g2", "g1")),
            reconcile(emptyList()),
            reconcile(listOf("g1")),
            reconcile(listOf("g2", "g3", "g1")),
            selected(emptyList()),
            selected(listOf("g1")),
            selected(listOf("g1", "g2", "g1")),
            ShareSelectionEvent.Close,
        )
        for (current in states) {
            assertTrue("initial state invalid: $current", ShareSelectionMachine.invariantsHold(current))
            for (action in events) {
                val next = ShareSelectionMachine.apply(current, action)
                assertTrue(
                    "invariant broken by $action on $current: $next",
                    ShareSelectionMachine.invariantsHold(next),
                )
                // normalized is idempotent and canonical: re-applying
                // normalization (through restore of its wire form) changes nothing.
                val roundTrip = ShareSelectionMachine.restoreStrict(json(next))
                assertEquals("not canonical after $action", next, roundTrip)
            }
        }
    }

    @Test
    fun jsonRoundTripNeverBreaksInvariantsForInconsistentInputs() {
        for (raw in listOf(
            DEFAULT_JSON,
            """{"active":false,"selectedIds":["g1","g1"]}""",
            """{"active":true,"selectedIds":["g1","g1","g2"]}""",
            """{"active":true,"selectedIds":[]}""",
            """{"active":true}""",
        )) {
            val parsed = state(raw)
            assertTrue("restore produced invalid state for $raw", ShareSelectionMachine.invariantsHold(parsed))
            assertEquals(parsed, state(json(parsed)))
        }
    }

    // ── Strict JSON decoding + R `active` semantics ──────────────────────────

    @Test
    fun strictJsonRejectsWrongTypesAndQuotedLiterals() {
        for (bad in listOf(
            """{"type":"toggle","groupId":"g1","available":"true"}""",
            """{"type":"toggle","groupId":"g1","available":1}""",
            """{"type":"toggle","groupId":"g1","available":null}""",
            """{"type":"toggle","groupId":1,"available":true}""",
            """{"type":"toggleAll","availableIds":["g1",1]}""",
            """{"type":"toggleAll","availableIds":[null]}""",
            """{"type":"reconcile","availableIds":null}""",
            """{"type":"setSelected","ids":[true]}""",
            """{"type":"begin","messageId":"m1","groups":[null]}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":"true","messageIds":[]}]}""",
            """{"type":"begin","messageId":"m1","groups":[{"id":"g1","available":true,"messageIds":[1]}]}""",
            """{"type":"begin","messageId":"m1","groups":null}""",
        )) {
            assertNull("bad event accepted: $bad", ShareSelectionMachine.parseEvent(bad))
        }
        for (bad in listOf(
            """{"active":"true"}""",
            """{"active":1}""",
            """{"active":null}""",
            """{"selectedIds":null}""",
            """{"selectedIds":"g1"}""",
            """{"selectedIds":[1]}""",
            """{"selectedIds":[null]}""",
        )) {
            assertThrows("bad snapshot accepted: $bad", ChatUiWireException::class.java) {
                ShareSelectionMachine.restoreStrict(bad)
            }
        }
    }

    @Test
    fun activeIsAnIndependentFlagNotDerivedFromSelectedIds() {
        // R (2.0.0-r) semantics, deliberately kept instead of main e49c4a2's
        // derived `active = selectedIds.isNotEmpty()`:
        // 1. toggleAll clearing everything keeps the delete mode open (bar with
        //    count 0, cancel still available);
        val opened = applyEvent(ShareSelectionStateDto(), begin("m1"))
        val cleared = applyEvent(opened, toggleAll(listOf("g1")))
        assertTrue(cleared.active)
        assertTrue(cleared.selectedIds.isEmpty())
        // 2. deselecting the last group keeps the mode open;
        val toggledOff = applyEvent(opened, toggle("g1", true))
        assertTrue(toggledOff.active)
        assertTrue(toggledOff.selectedIds.isEmpty())
        // 3. an inactive snapshot still never carries ids (invariant 1);
        // 4. only an explicit close leaves the mode.
        assertEquals(ShareSelectionStateDto(), applyEvent(toggledOff, ShareSelectionEvent.Close))
        // The facade exposes the same independent flag.
        val facade = MessageShareSelection()
        try {
            facade.begin("a1", messageGroupsForFlagTest())
            facade.toggleAll(messageGroupsForFlagTest())
            assertTrue(facade.active)
            assertTrue(facade.selectedIds.isEmpty())
            facade.close()
            assertFalse(facade.active)
        } finally {
            facade.release()
        }
    }

    private fun messageGroupsForFlagTest(): List<MessageShareGroup> = messageShareGroups(
        listOf(
            UiMessage("q1", MessageRole.USER, "q1"),
            UiMessage("a1", MessageRole.ASSISTANT, "a1"),
        ),
    )

    // ── Former controller tests (15, now pure JVM) ───────────────────────────

    private fun user(id: String, body: String = id) = UiMessage(id, MessageRole.USER, body)
    private fun answer(id: String, body: String = id) = UiMessage(id, MessageRole.ASSISTANT, body)

    /**
     * Real `messageShareGroups` output:
     * - `q1` = question `q1` + answer `a1` → available;
     * - `q2` = question `q2` + answer `a2` → available;
     * - `q3` = question `q3` + streaming answer `a3` → unavailable.
     */
    private fun groups(): List<MessageShareGroup> = messageShareGroups(
        listOf(
            user("q1"), answer("a1"),
            user("q2"), answer("a2"),
            user("q3"), answer("a3").copy(status = MessageStatus.STREAMING),
        ),
    )

    @Test
    fun defaultDtoMatchesDefaultsAndEncodesByteForByte() {
        val dto = ShareSelectionStateDto()
        assertFalse(dto.active)
        assertTrue(dto.selectedIds.isEmpty())

        assertEquals(DEFAULT_JSON, json(dto))
        assertEquals(dto, ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), DEFAULT_JSON))

        // A newer producer may add fields; an older reader must still read it.
        val future = """{"futureField":{"nested":true},"active":true,"selectedIds":["q1"],"later":1}"""
        assertEquals(
            ShareSelectionStateDto(active = true, selectedIds = listOf("q1")),
            ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), future),
        )
    }

    @Test
    fun freshControllerStartsFromDefaultAndSnapshotMatchesDto() {
        ShareSelectionController().use { selection ->
            assertEquals(ShareSelectionStateDto(), selection.state)
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(0, selection.count)
            assertEquals(DEFAULT_JSON, selection.saveJson())
            assertFalse(selection.closed)
        }
    }

    @Test
    fun beginSelectsOnlyAnAvailableGroupContainingTheMessage() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            // A streaming group's message cannot open selection mode and changes nothing.
            assertNotNull(selection.begin("a3", groups))
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(DEFAULT_JSON, selection.saveJson())

            // Pressing a reply selects its whole exchange group (the group id).
            assertNotNull(selection.begin("a2", groups))
            assertTrue(selection.active)
            assertEquals(listOf("q2"), selection.selectedIds)
            assertEquals("""{"active":true,"selectedIds":["q2"]}""", selection.saveJson())

            // Missing/unavailable messages leave an already active selection untouched.
            assertNotNull(selection.begin("missing", groups))
            assertEquals(listOf("q2"), selection.selectedIds)
            assertTrue(selection.active)
            assertNotNull(selection.begin("a3", groups))
            assertEquals(listOf("q2"), selection.selectedIds)

            // Re-entering on another group replaces the selection with that one group.
            assertNotNull(selection.begin("q1", groups))
            assertEquals(listOf("q1"), selection.selectedIds)
            assertTrue(selection.active)
            assertEquals("""{"active":true,"selectedIds":["q1"]}""", selection.saveJson())
        }
    }

    @Test
    fun toggleAddsRemovesAndIgnoresUnavailableGroups() {
        val groups = groups()
        val q1 = groups[0]
        val q2 = groups[1]
        val q3 = groups[2]
        assertEquals(listOf("q1", "q2", "q3"), groups.map { it.id })
        assertFalse(q3.available)

        ShareSelectionController().use { selection ->
            selection.begin("q1", groups)
            assertNotNull(selection.toggle(q2))
            assertEquals(listOf("q1", "q2"), selection.selectedIds)
            selection.toggle(q1)
            assertEquals(listOf("q2"), selection.selectedIds)
            // Toggling an id off and on again appends it at the end.
            selection.toggle(q1)
            assertEquals(listOf("q2", "q1"), selection.selectedIds)
            // An unavailable group is neither added nor removed.
            selection.toggle(q3)
            assertEquals(listOf("q2", "q1"), selection.selectedIds)
            selection.toggle(q1)
            assertEquals(listOf("q2"), selection.selectedIds)
            // Deselecting the last group keeps the session active and empty.
            selection.toggle(q2)
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals("""{"active":true,"selectedIds":[]}""", selection.saveJson())
        }
    }

    @Test
    fun toggleAllSelectsAllAvailableClearsAndTreatsNoAvailableAsAllSelected() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            selection.begin("q1", groups)
            assertEquals(listOf("q1"), selection.selectedIds)

            // Partial selection: "select all" fills in the available groups.
            assertNotNull(selection.toggleAll(groups))
            assertEquals(listOf("q1", "q2"), selection.selectedIds)
            assertTrue(selection.active)

            // Everything available already selected: clear, but stay active.
            selection.toggleAll(groups)
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // Empty selection is not "all selected": fill again.
            selection.toggleAll(groups)
            assertEquals(listOf("q1", "q2"), selection.selectedIds)

            // Only an unavailable group -> no available ids. `containsAll(empty)`
            // is true, so the selection is cleared while the mode stays open.
            selection.toggleAll(listOf(groups[2]))
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // A literally empty group list behaves the same way.
            selection.toggleAll(groups)
            assertEquals(listOf("q1", "q2"), selection.selectedIds)
            assertNotNull(selection.toggleAll(emptyList()))
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
        }
    }

    @Test
    fun toggleAllReplacesAStaleRestoredSelection() {
        val groups = groups()
        // Restored state may still name a group that has since become unavailable.
        ShareSelectionController("""{"active":true,"selectedIds":["q3"]}""").use { selection ->
            assertEquals(listOf("q3"), selection.selectedIds)
            selection.toggleAll(groups)
            assertEquals(listOf("q1", "q2"), selection.selectedIds)
            assertTrue(selection.active)
        }
    }

    @Test
    fun reconcileKeepsOnlyAvailableGroupsInExistingOrder() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            // Insert q2 first, then q1: selection order differs from group order.
            selection.begin("q2", groups)
            selection.toggle(groups[0])
            assertEquals(listOf("q2", "q1"), selection.selectedIds)

            // Still available -> keep the existing selection order, not group order.
            assertNotNull(selection.reconcile(groups))
            assertEquals(listOf("q2", "q1"), selection.selectedIds)
            assertTrue(selection.active)

            // Only q1 remains available -> q2 is dropped.
            selection.reconcile(listOf(groups[0]))
            assertEquals(listOf("q1"), selection.selectedIds)
            assertTrue(selection.active)

            // Nothing available -> cleared, but the mode stays open.
            selection.reconcile(emptyList())
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // Reconciling never adds previously dropped ids back.
            selection.reconcile(groups)
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // An unavailable group's id is never kept by reconcile.
            selection.setSelected(listOf("q1", "q3"))
            selection.reconcile(listOf(groups[0], groups[2]))
            assertEquals(listOf("q1"), selection.selectedIds)
        }
    }

    @Test
    fun exitLeavesSelectionModeButKeepsTheControllerReusable() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            selection.begin("q1", groups)
            selection.toggle(groups[1])
            assertEquals(listOf("q1", "q2"), selection.selectedIds)

            val exited = selection.exit()
            assertNotNull(exited)
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(DEFAULT_JSON, selection.saveJson())
            assertFalse("exit() only leaves selection mode; the controller stays open", selection.closed)

            // Toggling after exit is ignored because the session is inactive.
            selection.toggle(groups[0])
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // The same controller reopens on the next long-press.
            assertNotNull(selection.begin("q2", groups))
            assertTrue(selection.active)
            assertEquals(listOf("q2"), selection.selectedIds)

            // exit is idempotent.
            selection.exit()
            selection.exit()
            assertFalse(selection.active)
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun closeResetsTheControllerAndRejectsFurtherWork() {
        val groups = groups()
        val selection = ShareSelectionController()
        selection.begin("q1", groups)
        selection.toggle(groups[1])
        assertTrue(selection.active)

        selection.close()
        assertTrue(selection.closed)
        assertFalse(selection.active)
        assertTrue(selection.selectedIds.isEmpty())
        assertEquals(DEFAULT_JSON, selection.saveJson())

        // A closed controller dispatches nothing and stays inactive.
        assertNull(selection.dispatch("""{"type":"begin","messageId":"q1","groups":[]}"""))
        assertNull(selection.begin("q1", groups))
        assertNull(selection.toggle(groups[0]))
        assertNull(selection.exit())
        assertFalse(selection.active)
        assertTrue(selection.selectedIds.isEmpty())

        // close is idempotent.
        selection.close()
        assertTrue(selection.closed)
    }

    @Test
    fun closingOneControllerDoesNotAffectAnother() {
        val groups = groups()
        val first = ShareSelectionController()
        val second = ShareSelectionController()
        try {
            assertNotNull(first.begin("q1", groups))
            assertNotNull(second.begin("q2", groups))
            first.close()
            assertTrue(first.closed)
            assertFalse(first.active)

            assertNotNull(second.toggle(groups[0]))
            assertTrue(second.active)
            assertEquals(listOf("q2", "q1"), second.selectedIds)
            assertFalse(second.closed)
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun restoreRepairsDirtySnapshotsAndFallsBackToDefault() {
        // Duplicates are removed and inactive leftovers cleared by restore.
        ShareSelectionController("""{"active":true,"selectedIds":["q2","q1","q2"]}""").use { selection ->
            assertTrue(selection.active)
            assertEquals(listOf("q2", "q1"), selection.selectedIds)
            assertEquals("""{"active":true,"selectedIds":["q2","q1"]}""", selection.saveJson())
        }
        ShareSelectionController("""{"active":false,"selectedIds":["q1"]}""").use { selection ->
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }

        // Corrupt / wrong-shape restore JSON never blocks startup: starts clean.
        for (bad in listOf(
            "", "   ", "not json", "{", "[]",
            """{"active":"yes"}""", """{"selectedIds":[1]}""", """{"selectedIds":"q1"}""",
        )) {
            ShareSelectionController(bad).use { selection ->
                assertFalse("bad restore must stay inactive: $bad", selection.active)
                assertTrue(selection.selectedIds.isEmpty())
                assertEquals("bad restore must start from the default: $bad", DEFAULT_JSON, selection.saveJson())
            }
        }
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            selection.begin("q1", groups)
            selection.toggle(groups[1])
            assertEquals(ACTIVE_JSON, selection.saveJson())

            for (bad in listOf(
                "", "not json", "[]",
                """{"type":"explode"}""",
                """{"type":"begin"}""",
                """{"type":"begin","messageId":"q1"}""",
                """{"type":"begin","messageId":"q1","groups":[{"id":"q1","available":true}]}""",
                """{"type":"begin","message_id":"q1","groups":[]}""",
                """{"type":"toggle"}""",
                """{"type":"toggle","groupId":"q1"}""",
                """{"type":"toggle","groupId":"q1","available":"yes"}""",
                """{"type":"toggle","group_id":"q1","available":true}""",
                """{"type":"toggleAll"}""",
                """{"type":"toggleAll","available_ids":["q1"]}""",
                """{"type":"reconcile","validIds":["q1"]}""",
                """{"type":"setSelected"}""",
                """{"type":"set_selected","ids":["q1"]}""",
            )) {
                assertNull("event must be rejected: $bad", selection.dispatch(bad))
                assertEquals(ACTIVE_JSON, selection.saveJson())
                assertTrue(selection.active)
                assertEquals(listOf("q1", "q2"), selection.selectedIds)
            }
        }
    }

    @Test
    fun setSelectedDedupesAndKeepsTheActiveModeOpen() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            // Ignored while inactive: setSelected carries no intent to enter the mode.
            assertNotNull(selection.setSelected(listOf("q1")))
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            selection.begin("q1", groups)
            assertNotNull(selection.setSelected(listOf("q2", "q1", "q2", "q1")))
            assertEquals(listOf("q2", "q1"), selection.selectedIds)
            assertTrue(selection.active)

            // Replacing with an empty list keeps the session open.
            assertNotNull(selection.setSelected(emptyList()))
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
        }
    }

    // ── MessageShareSelection facade (ChatScreen's existing API) ─────────────

    @Test
    fun facadeDelegatesToControllerAndStaysReusableAfterClose() {
        val groups = groups()
        val selection = MessageShareSelection()
        try {
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            selection.begin("a2", groups)
            assertTrue(selection.active)
            assertEquals(setOf("q2"), selection.selectedIds)

            // Insertion order is q2 then q1, but selected(groups) follows group order.
            selection.toggle(groups[0])
            selection.toggle(groups[2]) // unavailable -> ignored
            assertEquals(setOf("q1", "q2"), selection.selectedIds)
            assertEquals(listOf("q1", "q2"), selection.selected(groups).map { it.id })

            selection.toggleAll(groups)
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            selection.toggleAll(groups)
            assertEquals(setOf("q1", "q2"), selection.selectedIds)

            selection.reconcile(groups.take(1))
            assertEquals(setOf("q1"), selection.selectedIds)
            assertTrue(selection.active)

            // close() only leaves selection mode; the remembered facade stays reusable.
            selection.close()
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            selection.begin("q1", groups)
            assertTrue(selection.active)
            assertEquals(setOf("q1"), selection.selectedIds)
        } finally {
            selection.release()
        }
        // release() resets what Compose reads and is safe to call again.
        assertFalse(selection.active)
        assertTrue(selection.selectedIds.isEmpty())
        selection.release()
    }

    @Test
    fun facadeFiltersUnavailableGroupsAndRestoresSnapshots() {
        val groups = groups()
        // Restored state names q3 (now streaming/unavailable) as selected.
        val restored = MessageShareSelection("""{"active":true,"selectedIds":["q3","q2"]}""")
        try {
            assertEquals(setOf("q3", "q2"), restored.selectedIds)
            // selected() never surfaces an unavailable group, even if its id is selected.
            assertEquals(listOf("q2"), restored.selected(groups).map { it.id })
            restored.toggle(groups[1]) // remove q2, leaving only the unavailable q3 id
            assertEquals(setOf("q3"), restored.selectedIds)
            assertTrue(restored.active)
            assertTrue(restored.selected(groups).isEmpty())
        } finally {
            restored.release()
        }

        // Corrupt restore JSON starts clean instead of failing construction.
        val dirty = MessageShareSelection("not json")
        try {
            assertFalse(dirty.active)
            assertTrue(dirty.selectedIds.isEmpty())
            assertTrue(dirty.selected(groups).isEmpty())
        } finally {
            dirty.release()
        }
    }

    // ── Extra controller coverage ────────────────────────────────────────────

    @Test
    fun rawDispatchMatchesSemanticHelpersAndUnaffectedByClose() {
        val groups = groups()
        ShareSelectionController().use { selection ->
            assertEquals(
                ShareSelectionStateDto(active = true, selectedIds = listOf("q2")),
                selection.dispatch("""{"type":"begin","messageId":"a2","groups":[{"id":"q1","available":true,"messageIds":["q1","a1"]},{"id":"q2","available":true,"messageIds":["q2","a2"]}]}"""),
            )
            assertEquals(
                ShareSelectionStateDto(active = true, selectedIds = listOf("q2", "q1")),
                selection.dispatch("""{"type":"toggle","groupId":"q1","available":true}"""),
            )
            assertEquals(
                ShareSelectionStateDto(active = true, selectedIds = listOf("q2", "q1")),
                selection.dispatch("""{"type":"reconcile","availableIds":["q1","q2"]}"""),
            )
            assertEquals(
                ShareSelectionStateDto(active = true, selectedIds = listOf("q1", "q3")),
                selection.dispatch("""{"type":"setSelected","ids":["q1","q1","q3"]}"""),
            )
            assertEquals(
                ShareSelectionStateDto(active = false, selectedIds = emptyList()),
                selection.dispatch("""{"type":"close"}"""),
            )
            assertEquals(DEFAULT_JSON, selection.saveJson())
            assertFalse(selection.closed)
            // Semantic helpers still work after a raw close event.
            assertNotNull(selection.begin("q1", groups))
            assertTrue(selection.active)
        }

        // Raw events and semantic helpers drive identical transitions.
        val semanticController = ShareSelectionController()
        val rawController = ShareSelectionController()
        try {
            semanticController.begin("q1", groups)
            rawController.begin("q1", groups)
            assertEquals(
                rawController.dispatch("""{"type":"toggleAll","availableIds":["q1","q2"]}"""),
                semanticController.toggleAll(groups),
            )
            assertEquals(rawController.saveJson(), semanticController.saveJson())
            assertEquals(
                rawController.dispatch("""{"type":"toggle","groupId":"q2","available":true}"""),
                semanticController.toggle(groups[1]),
            )
            assertEquals(rawController.saveJson(), semanticController.saveJson())
        } finally {
            semanticController.close()
            rawController.close()
        }
    }
}
