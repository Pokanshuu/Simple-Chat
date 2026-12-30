package com.simplechat.app.ui.selection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behaviour tests for the Kotlin multi-select state machine
 * (`SelectionState.kt`) and its Compose-facing controller (formerly Rust
 * `chat_ui::selection`, registry 36).
 *
 * Two suites live in this file so no assertion was dropped with the JNI
 * boundary:
 * - the 24 former Rust `selection.rs` tests (wire shapes, enter/toggle/exit/
 *   setSelected/prune transitions, restore normalization, invariant closure over
 *   the reachable state space), ported one-for-one;
 * - the 15 former JNI-backed controller tests (DTO encoding, controller
 *   getters, raw event dispatch, save/restore, corrupt restore, closed
 *   controller and independent controllers), now plain JUnit with no `Assume`
 *   gates.
 */
class SelectionControllerTest {
    private companion object {
        // Byte-for-byte shape locked in the former `selection.rs`
        // (`default_state_json_is_locked`). Field order, camelCase names and
        // the empty selection array must all match.
        const val DEFAULT_JSON = """{"owner":"","active":false,"selectedIds":[]}"""
        const val ACTIVE_JSON = """{"owner":"history","active":true,"selectedIds":["a","b"]}"""
    }

    private fun state(json: String): SelectionStateDto =
        decodeSelectionState(json) ?: error("expected valid state json: $json")

    private fun save(state: SelectionStateDto): String =
        SelectionJson.encodeToString(SelectionStateDto.serializer(), state)

    private fun event(json: String): SelectionEvent =
        parseSelectionEvent(json) ?: error("expected valid event json: $json")

    private fun apply(state: SelectionStateDto, event: SelectionEvent): SelectionStateDto {
        val next = state.apply(event)
        assertTrue("invariant broken by $event: $next", next.invariantsHold())
        return next
    }

    /** Applies one wire-shape event to [state] and checks the invariants. */
    private fun on(state: SelectionStateDto, json: String): SelectionStateDto =
        apply(state, event(json))

    private fun enter(owner: String): SelectionEvent = SelectionEvent.Enter(owner)

    private fun enterWith(owner: String, initial: String): SelectionEvent =
        SelectionEvent.Enter(owner, initial)

    private fun toggle(id: String): SelectionEvent = SelectionEvent.Toggle(id)

    private fun selected(ids: List<String>): SelectionEvent = SelectionEvent.SetSelected(ids)

    private fun prune(ids: List<String>): SelectionEvent = SelectionEvent.Prune(ids)

    private fun historyWith(vararg ids: String): SelectionStateDto {
        var next = apply(SelectionStateDto(), enter("history"))
        for (id in ids) {
            next = apply(next, toggle(id))
        }
        return next
    }

    // ══ Pure state machine: former Rust `selection` tests ═══════════════════

    // ── Wire shape ───────────────────────────────────────────────────────────

    @Test
    fun defaultStateJsonIsLocked() {
        val default = SelectionStateDto()
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, save(default))
        assertTrue(default.invariantsHold())
    }

    @Test
    fun activeStateJsonIsLockedAndCamelCase() {
        val next = apply(historyWith("b", "a"), toggle("c"))
        assertEquals(
            """{"owner":"history","active":true,"selectedIds":["b","a","c"]}""",
            save(next),
        )
        // The serialized snapshot restores to the exact same value.
        assertEquals(next, state(save(next)))
    }

    @Test
    fun eventJsonShapesAreLocked() {
        val cases = listOf(
            SelectionEvent.Enter("history", "id") to
                """{"type":"enter","owner":"history","initial":"id"}""",
            SelectionEvent.Enter("favorites", null) to
                """{"type":"enter","owner":"favorites","initial":null}""",
            SelectionEvent.Toggle("id") to """{"type":"toggle","id":"id"}""",
            SelectionEvent.Exit to """{"type":"exit"}""",
            SelectionEvent.SetSelected(listOf("a", "b")) to
                """{"type":"setSelected","ids":["a","b"]}""",
            SelectionEvent.Prune(listOf("a", "b")) to
                """{"type":"prune","validIds":["a","b"]}""",
        )
        for ((value, json) in cases) {
            assertEquals(json, value.toJson())
            assertEquals(value, event(json))
        }
    }

    @Test
    fun enterInitialIsOptionalAndSnakeCaseIsNotAccepted() {
        // `initial` may be omitted; it defaults to null.
        assertEquals(
            SelectionEvent.Enter("history", null),
            event("""{"type":"enter","owner":"history"}"""),
        )
        assertEquals(
            SelectionEvent.Enter("history", null),
            event("""{"type":"enter","owner":"history","initial":null}"""),
        )
        // Wire names are camelCase only.
        assertNotNull(parseSelectionEvent("""{"type":"enter","owner":"history","initial":"id"}"""))
        assertNotNull(parseSelectionEvent("""{"type":"setSelected","ids":["a"]}"""))
        assertNull(parseSelectionEvent("""{"type":"set_selected","ids":["a"]}"""))
        assertNull(parseSelectionEvent("""{"type":"prune","valid_ids":["a"]}"""))
        assertNotNull(parseSelectionEvent("""{"type":"toggle","id":"a"}"""))
        assertNull(parseSelectionEvent("""{"type":"toggle","key":"a"}"""))
    }

    @Test
    fun malformedEventsAreRejectedWithoutChangingTheState() {
        val active = historyWith("a")
        for (bad in listOf(
            "",
            "not json",
            "[]",
            """{"type":"explode"}""",
            """{"type":"enter"}""",
            """{"type":"enter","owner":1}""",
            """{"type":"enter","owner":"history","initial":7}""",
            """{"type":"toggle"}""",
            """{"type":"toggle","id":null}""",
            """{"type":"setSelected"}""",
            """{"type":"setSelected","ids":"a"}""",
            """{"type":"prune"}""",
            """{"type":"prune","validIds":"a"}""",
        )) {
            assertNull("bad event accepted: $bad", parseSelectionEvent(bad))
        }
        // Rejected events never mutate the caller's snapshot.
        assertEquals(historyWith("a"), active)
        assertTrue(active.apply(event("""{"type":"exit"}""")).invariantsHold())
    }

    // ── Enter ────────────────────────────────────────────────────────────────

    @Test
    fun enterWithInitialOpensASessionWithThatId() {
        val next = apply(SelectionStateDto(), enterWith("history", "id"))
        assertEquals("history", next.owner)
        assertTrue(next.active)
        assertEquals(listOf("id"), next.selectedIds)
        assertEquals(
            """{"owner":"history","active":true,"selectedIds":["id"]}""",
            save(next),
        )
    }

    @Test
    fun enterWithoutInitialOpensAnEmptySession() {
        // "Manage selection" opens the mode with nothing selected: active does
        // not imply a non-empty selection.
        val next = apply(SelectionStateDto(), enter("favorites"))
        assertEquals("favorites", next.owner)
        assertTrue(next.active)
        assertTrue(next.selectedIds.isEmpty())
        assertTrue(next.invariantsHold())
    }

    @Test
    fun enterAlwaysResetsThePreviousSession() {
        val previous = historyWith("a", "b")
        val next = apply(previous, enterWith("favorites", "x"))
        assertEquals("favorites", next.owner)
        assertTrue(next.active)
        assertEquals(listOf("x"), next.selectedIds)
        // The previous ids are gone even when re-entering the same owner.
        val sameOwner = apply(previous, enterWith("history", "z"))
        assertEquals(listOf("z"), sameOwner.selectedIds)
        // A fresh Enter with no initial clears ids but keeps the session open.
        val empty = apply(previous, enter("history"))
        assertEquals("history", empty.owner)
        assertTrue(empty.active)
        assertTrue(empty.selectedIds.isEmpty())
        // Re-entering from a favorite session does not keep the old owner.
        val again = apply(next, enter("history"))
        assertEquals("history", again.owner)
    }

    @Test
    fun enterWithABlankOwnerDoesNotOpenASession() {
        for (owner in listOf("", " ", "\t\n")) {
            val next = apply(SelectionStateDto(), enterWith(owner, "a"))
            assertEquals("owner $owner", SelectionStateDto(), next)
            assertTrue(next.invariantsHold())
            // Entering with a blank owner from an active session closes it.
            val closed = apply(historyWith("a"), enterWith(owner, "b"))
            assertEquals("owner $owner", SelectionStateDto(), closed)
        }
    }

    @Test
    fun enteringAnAlreadySelectedInitialIdYieldsASingleId() {
        val previous = historyWith("a")
        val next = apply(previous, enterWith("history", "a"))
        assertEquals(listOf("a"), next.selectedIds)
        assertTrue(next.invariantsHold())
    }

    // ── Toggle ───────────────────────────────────────────────────────────────

    @Test
    fun toggleAddsAndRemovesWhilePreservingInsertionOrder() {
        var current = apply(SelectionStateDto(), enter("history"))
        current = apply(current, toggle("a"))
        current = apply(current, toggle("b"))
        current = apply(current, toggle("c"))
        assertEquals(listOf("a", "b", "c"), current.selectedIds)
        // Removing the middle id keeps the order of the rest.
        current = apply(current, toggle("b"))
        assertEquals(listOf("a", "c"), current.selectedIds)
        // Toggling it on again appends it at the end (insertion order).
        current = apply(current, toggle("b"))
        assertEquals(listOf("a", "c", "b"), current.selectedIds)
        // Toggling off then on moves an id to the end: removing "a" leaves
        // ["c", "b"] and re-adding it appends, yielding ["c", "b", "a"].
        current = apply(current, toggle("a"))
        current = apply(current, toggle("a"))
        assertEquals(listOf("c", "b", "a"), current.selectedIds)
        assertEquals("history", current.owner)
        assertTrue(current.active)
    }

    @Test
    fun toggleCanEmptyAnActiveSessionWithoutClosingIt() {
        val next = apply(historyWith("a"), toggle("a"))
        assertTrue("deselecting the last id keeps the mode open", next.active)
        assertEquals("history", next.owner)
        assertTrue(next.selectedIds.isEmpty())
    }

    @Test
    fun toggleIsIgnoredWhileInactive() {
        val next = apply(SelectionStateDto(), toggle("a"))
        assertEquals(SelectionStateDto(), next)
        // After Exit the old ids cannot be toggled back into existence.
        val exited = apply(historyWith("a", "b"), SelectionEvent.Exit)
        val toggled = apply(exited, toggle("a"))
        assertEquals(SelectionStateDto(), toggled)
    }

    @Test
    fun toggleAcceptsIdsThatLookLikeOtherOwners() {
        // The state machine does not validate ids against any catalog; Prune is
        // how callers drop stale ids.
        val next = historyWith("favorites", "history", "")
        assertEquals(listOf("favorites", "history", ""), next.selectedIds)
        assertTrue(next.invariantsHold())
        val pruned = apply(next, prune(listOf("history")))
        assertEquals(listOf("history"), pruned.selectedIds)
    }

    // ── Exit ─────────────────────────────────────────────────────────────────

    @Test
    fun exitClosesTheSessionAndClearsOwnerAndIds() {
        val next = apply(historyWith("a", "b"), SelectionEvent.Exit)
        assertEquals(SelectionStateDto(), next)
        assertEquals(DEFAULT_JSON, save(next))
        // Exit is idempotent.
        assertEquals(SelectionStateDto(), apply(next, SelectionEvent.Exit))
        // Exit after an empty active session is the same default state.
        val empty = apply(SelectionStateDto(), enter("favorites"))
        assertEquals(SelectionStateDto(), apply(empty, SelectionEvent.Exit))
        // Exit then Enter starts clean, regardless of the previous ids.
        val reopened = apply(next, enterWith("favorites", "z"))
        assertEquals(listOf("z"), reopened.selectedIds)
        assertEquals("favorites", reopened.owner)
    }

    // ── SetSelected ──────────────────────────────────────────────────────────

    @Test
    fun setSelectedDedupesAndPreservesFirstSeenOrder() {
        val current = historyWith("a")
        val next = apply(current, selected(listOf("c", "a", "b", "a", "c")))
        assertEquals(listOf("c", "a", "b"), next.selectedIds)
        assertTrue(next.active)
        assertEquals("history", next.owner)
        // Replacing with an empty list keeps the session (mode) active.
        val cleared = apply(next, selected(emptyList()))
        assertTrue(cleared.active)
        assertEquals("history", cleared.owner)
        assertTrue(cleared.selectedIds.isEmpty())
    }

    @Test
    fun setSelectedIsIgnoredWhileInactive() {
        // It carries no owner, so it cannot implicitly open a session.
        val next = apply(SelectionStateDto(), selected(listOf("a", "b")))
        assertEquals(SelectionStateDto(), next)
        val exited = apply(historyWith("a"), SelectionEvent.Exit)
        assertEquals(SelectionStateDto(), apply(exited, selected(listOf("a", "b"))))
    }

    // ── Prune ────────────────────────────────────────────────────────────────

    @Test
    fun pruneKeepsValidIdsInTheirExistingOrder() {
        val current = historyWith("a", "b", "c", "d")
        // The valid list's order is irrelevant; the selection order wins.
        val next = apply(current, prune(listOf("d", "b", "z", "d", "c")))
        assertEquals(listOf("b", "c", "d"), next.selectedIds)
        assertEquals("history", next.owner)
        assertTrue(next.active)
        // A valid set disjoint from the selection clears ids but keeps the mode.
        val none = apply(next, prune(listOf("x", "y")))
        assertTrue(none.active)
        assertEquals("history", none.owner)
        assertTrue(none.selectedIds.isEmpty())
        // Pruning to an empty valid set behaves the same way.
        val empty = apply(next, prune(emptyList()))
        assertTrue(empty.active)
        assertTrue(empty.selectedIds.isEmpty())
    }

    @Test
    fun pruneIsIgnoredWhileInactiveAndNeverActivatesOrExits() {
        val next = apply(SelectionStateDto(), prune(listOf("a")))
        assertEquals(SelectionStateDto(), next)
        val exited = apply(historyWith("a"), SelectionEvent.Exit)
        assertEquals(SelectionStateDto(), apply(exited, prune(listOf("a"))))
        // Pruning every id does not exit; the UI calls Exit explicitly.
        val current = historyWith("a")
        val pruned = apply(current, prune(emptyList()))
        assertTrue(pruned.active)
        assertEquals("history", pruned.owner)
    }

    // ── Restore / normalization ──────────────────────────────────────────────

    @Test
    fun restoreRoundTripsValidSnapshots() {
        val saved = """{"owner":"favorites","active":true,"selectedIds":["a","b"]}"""
        val decoded = state(saved)
        assertEquals("favorites", decoded.owner)
        assertTrue(decoded.active)
        assertEquals(listOf("a", "b"), decoded.selectedIds)
        assertEquals(saved, save(decoded))
    }

    @Test
    fun restoreRepairsInconsistentButWellTypedSnapshots() {
        // Inactive with leftovers: both owner and ids are dropped.
        val dangling = state("""{"owner":"history","active":false,"selectedIds":["a"]}""")
        assertEquals(SelectionStateDto(), dangling)
        assertEquals(DEFAULT_JSON, save(dangling))
        // Inactive with only an owner is already exited.
        assertEquals(
            SelectionStateDto(),
            state("""{"owner":"history","active":false,"selectedIds":[]}"""),
        )
        // Selected ids without an active session are cleared.
        assertEquals(
            SelectionStateDto(),
            state("""{"owner":"","active":false,"selectedIds":["a","b"]}"""),
        )
        // Active without an owner is not a session.
        assertEquals(
            SelectionStateDto(),
            state("""{"owner":"","active":true,"selectedIds":["a"]}"""),
        )
        assertEquals(
            SelectionStateDto(),
            state("""{"owner":"   ","active":true,"selectedIds":["a"]}"""),
        )
        // Duplicates are removed while keeping first-seen order.
        val deduped = state("""{"owner":"history","active":true,"selectedIds":["b","a","b","c","a"]}""")
        assertEquals("history", deduped.owner)
        assertTrue(deduped.active)
        assertEquals(listOf("b", "a", "c"), deduped.selectedIds)
        assertTrue(deduped.invariantsHold())
        // An active empty session is valid and survives a round trip.
        val empty = state("""{"owner":"favorites","active":true,"selectedIds":[]}""")
        assertTrue(empty.active)
        assertEquals("favorites", empty.owner)
        assertEquals(
            """{"owner":"favorites","active":true,"selectedIds":[]}""",
            save(empty),
        )
    }

    @Test
    fun restoreToleratesMissingAndUnknownFieldsButRejectsWrongShapes() {
        // Missing fields take their defaults; unknown fields are ignored.
        assertEquals(SelectionStateDto(), state("{}"))
        assertEquals(
            SelectionStateDto(owner = "history", active = true, selectedIds = emptyList()),
            state("""{"owner":"history","active":true}"""),
        )
        assertEquals(
            SelectionStateDto(owner = "history", active = true, selectedIds = listOf("a")),
            state("""{"futureField":{"nested":true},"owner":"history","active":true,"selectedIds":["a"],"later":1}"""),
        )
        // Blank input restores the default, matching the other UI snapshots.
        assertEquals(SelectionStateDto(), state(""))
        assertEquals(SelectionStateDto(), state("   \n"))
        // Malformed JSON, non-object shapes and wrong field types are rejected.
        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "[true]",
            """{"selectedIds":"a"}""",
            """{"selectedIds":[1]}""",
            """{"owner":1}""",
            """{"active":"yes"}""",
            "null",
        )) {
            assertNull("bad snapshot accepted: $bad", decodeSelectionState(bad))
        }
    }

    // ── Invariants across the event space ────────────────────────────────────

    @Test
    fun everyEventFromEveryReachableStatePreservesTheInvariants() {
        val states = listOf(
            SelectionStateDto(),
            apply(SelectionStateDto(), enter("history")),
            historyWith("a", "b", "c"),
            apply(historyWith("a", "b"), SelectionEvent.Exit),
        )
        val events = listOf(
            enter("history"),
            enter("favorites"),
            enterWith("history", "a"),
            enterWith("favorites", "x"),
            enterWith("", "a"),
            enterWith("   ", "a"),
            toggle("a"),
            toggle("b"),
            toggle("x"),
            toggle(""),
            selected(emptyList()),
            selected(listOf("a")),
            selected(listOf("a", "b", "a")),
            prune(emptyList()),
            prune(listOf("a")),
            prune(listOf("a", "c", "z")),
            SelectionEvent.Exit,
        )
        for (current in states) {
            assertTrue("initial state invalid: $current", current.invariantsHold())
            for (action in events) {
                val next = current.apply(action)
                assertTrue(
                    "invariant broken by $action on $current: $next",
                    next.invariantsHold(),
                )
                // normalized is idempotent and canonical: re-applying
                // normalization (through restore of its wire form) changes nothing.
                val roundTrip = state(save(next))
                assertEquals("not canonical after $action", next, roundTrip)
            }
        }
    }

    @Test
    fun jsonRoundTripNeverBreaksInvariantsForInconsistentInputs() {
        for (raw in listOf(
            DEFAULT_JSON,
            """{"owner":"history","active":false,"selectedIds":["a","a"]}""",
            """{"owner":"history","active":true,"selectedIds":["a","a","b"]}""",
            """{"owner":"","active":true,"selectedIds":[]}""",
            """{"owner":"favorites","active":true,"selectedIds":[]}""",
        )) {
            val parsed = state(raw)
            assertTrue("restore produced invalid state for $raw", parsed.invariantsHold())
            assertEquals(parsed, state(save(parsed)))
        }
    }

    // ══ Controller behaviour: former JNI-backed tests, now pure JVM ══════════

    @Test
    fun defaultDtoMatchesDefaultsAndEncodesByteForByte() {
        val dto = SelectionStateDto()
        assertEquals("", dto.owner)
        assertFalse(dto.active)
        assertTrue(dto.selectedIds.isEmpty())

        assertEquals(DEFAULT_JSON, SelectionJson.encodeToString(SelectionStateDto.serializer(), dto))
        assertEquals(dto, SelectionJson.decodeFromString(SelectionStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun dtoDecodesActiveSnapshotAndUnknownFutureFields() {
        val decoded = SelectionJson.decodeFromString(SelectionStateDto.serializer(), ACTIVE_JSON)
        assertEquals("history", decoded.owner)
        assertTrue(decoded.active)
        assertEquals(listOf("a", "b"), decoded.selectedIds)
        assertEquals(ACTIVE_JSON, SelectionJson.encodeToString(SelectionStateDto.serializer(), decoded))

        // A newer writer may add fields; an older reader must still read it.
        val future =
            """{"futureField":{"nested":true},"owner":"history","active":true,"selectedIds":["a","b"],"later":1}"""
        assertEquals(decoded, SelectionJson.decodeFromString(SelectionStateDto.serializer(), future))
    }

    @Test
    fun freshControllerStartsFromDefaultAndSnapshotMatchesDto() {
        SelectionController().use { selection ->
            assertEquals(SelectionStateDto(), selection.state)
            assertEquals("", selection.owner)
            assertFalse(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(0, selection.count)
            assertEquals(DEFAULT_JSON, selection.saveJson())
            assertFalse(selection.closed)
        }
    }

    @Test
    fun enterWithInitialOpensASessionAndEnterWithoutItResetsToManageMode() {
        SelectionController().use { selection ->
            // Long-pressing a row: enter with that row selected.
            val entered = selection.enter(SelectionController.OWNER_HISTORY, "a")
            assertNotNull(entered)
            assertEquals("history", selection.owner)
            assertTrue(selection.active)
            assertEquals(listOf("a"), selection.selectedIds)
            assertEquals(1, selection.count)
            assertEquals(entered, selection.state)
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["a"]}""",
                selection.saveJson(),
            )

            // "Manage selection" / select-all entry: active, but nothing selected.
            val manage = selection.enter(SelectionController.OWNER_HISTORY)
            assertNotNull(manage)
            assertEquals("history", selection.owner)
            assertTrue("enter without an initial id still opens the session", selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )

            // Same shape after switching owner: the previous owner/ids are gone.
            selection.enter(SelectionController.OWNER_FAVORITES, "x")
            assertEquals(
                """{"owner":"favorites","active":true,"selectedIds":["x"]}""",
                selection.saveJson(),
            )
            assertEquals("favorites", selection.owner)

            // Enter always resets the previous session, even for the same owner.
            selection.toggle("a")
            selection.enter(SelectionController.OWNER_FAVORITES, "y")
            assertEquals("favorites", selection.owner)
            assertEquals(listOf("y"), selection.selectedIds)
            selection.enter(SelectionController.OWNER_HISTORY)
            assertEquals("history", selection.owner)
            assertTrue(selection.selectedIds.isEmpty())
        }
    }

    @Test
    fun enterWithBlankOwnerNormalizesToAnInactiveSession() {
        SelectionController().use { selection ->
            selection.enter(SelectionController.OWNER_HISTORY, "a")
            assertTrue(selection.active)

            // A blank owner cannot own a session; the state machine normalizes it.
            val result = selection.enter("", "b")
            assertEquals(SelectionStateDto(), result)
            assertEquals(SelectionStateDto(), selection.state)
            assertFalse(selection.active)
            assertEquals("", selection.owner)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(DEFAULT_JSON, selection.saveJson())

            assertEquals(SelectionStateDto(), selection.enter("   ", "c"))
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun toggleAddsRemovesAndKeepsInsertionOrder() {
        SelectionController().use { selection ->
            selection.enter(SelectionController.OWNER_HISTORY)
            assertEquals(listOf("a"), selection.toggle("a")?.selectedIds)
            selection.toggle("b")
            selection.toggle("c")
            assertEquals(listOf("a", "b", "c"), selection.selectedIds)

            // Removing the middle id keeps the order of the rest.
            selection.toggle("b")
            assertEquals(listOf("a", "c"), selection.selectedIds)
            assertEquals("history", selection.owner)
            assertTrue(selection.active)

            // Toggling it on again appends it at the end (insertion order).
            selection.toggle("b")
            assertEquals(listOf("a", "c", "b"), selection.selectedIds)

            // Toggling off then on moves an id to the end.
            selection.toggle("a")
            selection.toggle("a")
            assertEquals(listOf("c", "b", "a"), selection.selectedIds)

            // Deselecting everything keeps the mode open with its owner.
            selection.toggle("c")
            selection.toggle("b")
            selection.toggle("a")
            assertTrue(selection.active)
            assertEquals("history", selection.owner)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(0, selection.count)
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )
        }
    }

    @Test
    fun exitClearsOwnerAndIdsAndIsIdempotent() {
        SelectionController().use { selection ->
            selection.enter(SelectionController.OWNER_HISTORY, "a")
            selection.toggle("b")
            assertEquals(ACTIVE_JSON, selection.saveJson())

            val exited = selection.exit()
            assertEquals(SelectionStateDto(), exited)
            assertEquals(SelectionStateDto(), selection.state)
            assertFalse(selection.active)
            assertEquals("", selection.owner)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(DEFAULT_JSON, selection.saveJson())

            // Repeated exit is safe and leaves the same snapshot.
            assertEquals(SelectionStateDto(), selection.exit())
            assertEquals(DEFAULT_JSON, selection.saveJson())

            // A fresh Enter after exit starts clean, regardless of old ids.
            selection.enter(SelectionController.OWNER_FAVORITES, "z")
            assertEquals("favorites", selection.owner)
            assertTrue(selection.active)
            assertEquals(listOf("z"), selection.selectedIds)
        }
    }

    @Test
    fun setSelectedDedupesInFirstSeenOrderAndIsIgnoredWhileInactive() {
        SelectionController().use { selection ->
            // Inactive: valid event, but it carries no owner so it cannot open a
            // session. The result is the unchanged default snapshot.
            assertEquals(SelectionStateDto(), selection.setSelected(listOf("a", "b")))
            assertEquals(DEFAULT_JSON, selection.saveJson())

            selection.enter(SelectionController.OWNER_HISTORY, "a")
            val selected = selection.setSelected(listOf("c", "a", "b", "a", "c"))
            assertNotNull(selected)
            assertTrue(selection.active)
            assertEquals("history", selection.owner)
            assertEquals(listOf("c", "a", "b"), selection.selectedIds)
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["c","a","b"]}""",
                selection.saveJson(),
            )

            // Select-none still belongs to the active session.
            assertEquals(listOf<String>(), selection.setSelected(emptyList())?.selectedIds)
            assertTrue(selection.active)
            assertEquals("history", selection.owner)
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )

            // After exit, setSelected cannot resurrect ids or the mode.
            selection.exit()
            assertEquals(SelectionStateDto(), selection.setSelected(listOf("a")))
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun pruneKeepsValidIdsInExistingOrderAndLeavesTheModeOpen() {
        SelectionController().use { selection ->
            // Inactive: valid event, no effect.
            assertEquals(SelectionStateDto(), selection.prune(listOf("a")))
            assertEquals(DEFAULT_JSON, selection.saveJson())

            selection.enter(SelectionController.OWNER_HISTORY)
            listOf("a", "b", "c", "d").forEach { selection.toggle(it) }
            assertEquals(listOf("a", "b", "c", "d"), selection.selectedIds)

            // The valid list's order is irrelevant; selection order wins.
            val pruned = selection.prune(listOf("d", "b", "z", "d", "c"))
            assertNotNull(pruned)
            assertEquals(listOf("b", "c", "d"), selection.selectedIds)
            assertEquals("history", selection.owner)
            assertTrue(selection.active)

            // A valid set disjoint from the selection clears ids but keeps mode.
            selection.prune(listOf("x", "y"))
            assertTrue(selection.active)
            assertEquals("history", selection.owner)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )

            // Pruning to an empty valid set behaves the same way.
            selection.toggle("a")
            selection.prune(emptyList())
            assertTrue("prune never exits; the UI calls exit explicitly", selection.active)
            assertTrue(selection.selectedIds.isEmpty())

            // Exit clears the owner, and prune stays a no-op afterwards.
            selection.exit()
            assertEquals(SelectionStateDto(), selection.prune(listOf("a")))
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun rawDispatchAcceptsWireEventsAndRejectsInvalidOnes() {
        SelectionController().use { selection ->
            // The exact event shapes locked in the former `selection.rs`.
            assertNotNull(selection.dispatch("""{"type":"enter","owner":"history","initial":"a"}"""))
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["a"]}""",
                selection.saveJson(),
            )
            assertNotNull(selection.dispatch("""{"type":"toggle","id":"b"}"""))
            assertEquals(ACTIVE_JSON, selection.saveJson())
            assertNotNull(selection.dispatch("""{"type":"setSelected","ids":["c","b","c","a"]}"""))
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["c","b","a"]}""",
                selection.saveJson(),
            )
            assertNotNull(selection.dispatch("""{"type":"prune","validIds":["a","c"]}"""))
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["c","a"]}""",
                selection.saveJson(),
            )

            // `initial` is optional and explicit null is accepted.
            assertNotNull(selection.dispatch("""{"type":"enter","owner":"favorites","initial":null}"""))
            assertEquals(
                """{"owner":"favorites","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )
            assertNotNull(selection.dispatch("""{"type":"enter","owner":"favorites"}"""))
            assertEquals("favorites", selection.owner)
            assertTrue(selection.active)

            val before = selection.state
            val beforeJson = selection.saveJson()
            for (bad in listOf(
                "",
                "not json",
                "{}",
                "[]",
                "null",
                """{"type":"explode"}""",
                """{"type":"enter"}""",
                """{"type":"enter","owner":1}""",
                """{"type":"enter","owner":"history","initial":7}""",
                """{"type":"toggle"}""",
                """{"type":"toggle","id":null}""",
                """{"type":"setSelected"}""",
                """{"type":"setSelected","ids":"a"}""",
                """{"type":"prune"}""",
                """{"type":"prune","valid_ids":["a"]}""", // snake_case is not the wire dialect
                """{"type":"set_selected","ids":["a"]}""",
            )) {
                assertNull("event must be rejected: $bad", selection.dispatch(bad))
                assertEquals("rejected event must not change state: $bad", before, selection.state)
                assertEquals("rejected event must not change saved state: $bad", beforeJson, selection.saveJson())
            }

            // Exit returns the default snapshot and is accepted on the wire.
            assertNotNull(selection.dispatch("""{"type":"exit"}"""))
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        val saved = SelectionController().use { original ->
            original.enter(SelectionController.OWNER_HISTORY, "a")
            original.toggle("b")
            original.toggle("c")
            original.toggle("b")
            val json = original.saveJson()
            assertEquals("""{"owner":"history","active":true,"selectedIds":["a","c"]}""", json)
            json
        }

        // Companion factory.
        SelectionController.restore(saved).use { restored ->
            assertEquals("history", restored.owner)
            assertTrue(restored.active)
            assertEquals(listOf("a", "c"), restored.selectedIds)
            assertEquals(2, restored.count)
            assertEquals(
                saved,
                SelectionJson.encodeToString(SelectionStateDto.serializer(), restored.state),
            )
            assertEquals(saved, restored.saveJson())
            // The restored controller is a live state machine of its own.
            restored.toggle("d")
            assertEquals(listOf("a", "c", "d"), restored.selectedIds)
        }
        // Primary constructor.
        SelectionController(saved).use { restored ->
            assertEquals(saved, restored.saveJson())
        }
        // Restoring from the saved JSON is a fresh, independent state machine.
        SelectionController.restore(saved).use { restored ->
            restored.exit()
            assertEquals(DEFAULT_JSON, restored.saveJson())
            SelectionController.restore(saved).use { untouched ->
                assertEquals(saved, untouched.saveJson())
                assertEquals(listOf("a", "c"), untouched.selectedIds)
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
            """{"selectedIds":"a"}""",
            """{"selectedIds":[1]}""",
            """{"owner":1}""",
            """{"active":"yes"}""",
            """{"owner":"history","active":false,"selectedIds":["a"]}""",
            """{"owner":"","active":true,"selectedIds":["a"]}""",
        )) {
            SelectionController.restore(bad).use { selection ->
                assertNotNull("restore must always produce a usable controller: $bad", selection)
                assertEquals(SelectionStateDto(), selection.state)
                assertFalse(selection.active)
                assertEquals("", selection.owner)
                assertTrue(selection.selectedIds.isEmpty())
                assertEquals(DEFAULT_JSON, selection.saveJson())
            }
        }
    }

    @Test
    fun inconsistentRestoreIsNormalized() {
        // Inactive with leftover ids/owner: the whole residue is dropped.
        SelectionController.restore(
            """{"owner":"history","active":false,"selectedIds":["a","b"]}""",
        ).use { selection ->
            assertEquals(SelectionStateDto(), selection.state)
            assertEquals(DEFAULT_JSON, selection.saveJson())
            // The controller is still usable after a repaired restore.
            selection.enter(SelectionController.OWNER_HISTORY, "x")
            assertEquals(listOf("x"), selection.selectedIds)
        }
        // Duplicate ids are removed while keeping first-seen order.
        SelectionController.restore(
            """{"owner":"history","active":true,"selectedIds":["b","a","b","c","a"]}""",
        ).use { selection ->
            assertEquals("history", selection.owner)
            assertTrue(selection.active)
            assertEquals(listOf("b", "a", "c"), selection.selectedIds)
            assertEquals(
                """{"owner":"history","active":true,"selectedIds":["b","a","c"]}""",
                selection.saveJson(),
            )
        }
        // Missing fields take their defaults; an active empty session survives.
        SelectionController.restore("""{"owner":"favorites","active":true}""").use { selection ->
            assertEquals("favorites", selection.owner)
            assertTrue(selection.active)
            assertTrue(selection.selectedIds.isEmpty())
            assertEquals(
                """{"owner":"favorites","active":true,"selectedIds":[]}""",
                selection.saveJson(),
            )
        }
        // An active snapshot without an owner is not a session.
        SelectionController.restore(
            """{"owner":"   ","active":true,"selectedIds":["a"]}""",
        ).use { selection ->
            assertEquals(SelectionStateDto(), selection.state)
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun closeIsIdempotentAndRejectsLaterDispatchesWithoutLosingLastState() {
        val selection = SelectionController()
        selection.enter(SelectionController.OWNER_FAVORITES, "f-1")
        selection.toggle("f-2")
        val before = selection.state
        val beforeJson = selection.saveJson()
        assertEquals(
            """{"owner":"favorites","active":true,"selectedIds":["f-1","f-2"]}""",
            beforeJson,
        )

        selection.close()
        assertTrue(selection.closed)
        assertNull("dispatch after close must be rejected", selection.dispatch("""{"type":"exit"}"""))
        assertNull("semantic calls after close must be rejected", selection.exit())
        assertNull(selection.toggle("f-3"))
        assertNull(selection.enter(SelectionController.OWNER_HISTORY, "c-1"))
        assertNull(selection.setSelected(listOf("x")))
        assertNull(selection.prune(listOf("f-1")))

        // The last published snapshot stays readable and saveable after close.
        assertEquals(before, selection.state)
        assertEquals("favorites", selection.owner)
        assertTrue(selection.active)
        assertEquals(listOf("f-1", "f-2"), selection.selectedIds)
        assertEquals(2, selection.count)
        assertEquals("saveJson after close re-encodes the last state", beforeJson, selection.saveJson())
        assertEquals(
            before,
            SelectionJson.decodeFromString(SelectionStateDto.serializer(), selection.saveJson()),
        )

        selection.close() // repeated close is safe
        selection.close()
        assertTrue(selection.closed)
        assertNull(selection.toggle("f-3"))
        assertEquals(before, selection.state)
    }

    @Test
    fun controllersOwnIndependentState() {
        SelectionController().use { first ->
            SelectionController().use { second ->
                first.enter(SelectionController.OWNER_HISTORY, "c-1")
                second.enter(SelectionController.OWNER_FAVORITES, "f-1")
                assertEquals("history", first.owner)
                assertEquals("favorites", second.owner)
                assertEquals(listOf("c-1"), first.selectedIds)
                assertEquals(listOf("f-1"), second.selectedIds)
                assertNotEquals(first.saveJson(), second.saveJson())

                second.toggle("f-2")
                first.toggle("c-2")
                assertEquals(listOf("c-1", "c-2"), first.selectedIds)
                assertEquals(listOf("f-1", "f-2"), second.selectedIds)

                // Closing one must not invalidate the other's state.
                first.close()
                second.toggle("f-1")
                assertEquals(listOf("f-2"), second.selectedIds)
                assertEquals("favorites", second.owner)
                assertFalse(second.closed)
                assertNull(first.toggle("c-3"))
            }
        }
    }
}
