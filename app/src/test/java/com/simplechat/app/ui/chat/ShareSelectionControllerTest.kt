package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust chat share /
 * multi-select delete group-selection state machine
 * (`chat_ui::share_selection::ShareSelectionState`).
 *
 * The DTO/wire tests run everywhere. The controller and facade tests exercise
 * the real `android-bridge` JNI library and therefore only run where NativeCore
 * is enabled (the `:android-app` module); a module with `RUST_ENABLED=false`
 * skips them via JUnit assumptions. `MessageShareTest` also drives
 * [MessageShareSelection] end-to-end with real JNI.
 */
class ShareSelectionControllerTest {
    private companion object {
        // Byte-for-byte shape locked in `crates/chat-ui/src/share_selection.rs`
        // (`default_state_json_is_locked`). Field order, camelCase names and
        // the empty selection array must all match Rust.
        const val DEFAULT_JSON = """{"active":false,"selectedIds":[]}"""
        const val ACTIVE_JSON = """{"active":true,"selectedIds":["q1","q2"]}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native share-selection tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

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
        )
    )

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = ShareSelectionStateDto()
        assertFalse(dto.active)
        assertTrue(dto.selectedIds.isEmpty())

        assertEquals(DEFAULT_JSON, ShareSelectionJson.encodeToString(ShareSelectionStateDto.serializer(), dto))
        assertEquals(dto, ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), DEFAULT_JSON))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future = """{"futureField":{"nested":true},"active":true,"selectedIds":["q1"],"later":1}"""
        assertEquals(
            ShareSelectionStateDto(active = true, selectedIds = listOf("q1")),
            ShareSelectionJson.decodeFromString(ShareSelectionStateDto.serializer(), future),
        )
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
            assertFalse("exit() only leaves selection mode; the handle stays open", selection.closed)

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
    fun closeReleasesTheNativeHandleAndRejectsFurtherWork() {
        requireNative()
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

        // close is idempotent and frees only once.
        selection.close()
        assertTrue(selection.closed)
    }

    @Test
    fun closingOneControllerDoesNotAffectAnother() {
        requireNative()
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
        requireNative()
        // Duplicates are removed and inactive leftovers cleared by Rust restore.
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

        // Corrupt / wrong-shape restore JSON never blocks startup: Rust starts clean.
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
        requireNative()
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
        requireNative()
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
    fun facadeDelegatesToRustAndStaysReusableAfterClose() {
        requireNative()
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
        requireNative()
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
}
