package com.simplechat.app.ui.selection

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust multi-select
 * state machine.
 *
 * The DTO/wire tests run everywhere. The controller tests exercise the real
 * `android-bridge` JNI library and therefore only run where NativeCore is
 * enabled (the `:android-app` module); a module with `RUST_ENABLED=false` skips
 * them via JUnit assumptions.
 */
class SelectionControllerTest {
    private companion object {
        // Byte-for-byte shape locked in `crates/chat-ui/src/selection.rs`
        // (`default_state_json_is_locked`). Field order, camelCase names and
        // the empty selection array must all match Rust.
        const val DEFAULT_JSON = """{"owner":"","active":false,"selectedIds":[]}"""
        const val ACTIVE_JSON = """{"owner":"history","active":true,"selectedIds":["a","b"]}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native selection tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = SelectionStateDto()
        assertEquals("", dto.owner)
        assertFalse(dto.active)
        assertTrue(dto.selectedIds.isEmpty())

        assertEquals(DEFAULT_JSON, SelectionJson.encodeToString(SelectionStateDto.serializer(), dto))
        assertEquals(dto, SelectionJson.decodeFromString(SelectionStateDto.serializer(), DEFAULT_JSON))
    }

    @Test
    fun dtoDecodesActiveSnapshotAndUnknownFutureFields() {
        val state = SelectionJson.decodeFromString(SelectionStateDto.serializer(), ACTIVE_JSON)
        assertEquals("history", state.owner)
        assertTrue(state.active)
        assertEquals(listOf("a", "b"), state.selectedIds)
        assertEquals(ACTIVE_JSON, SelectionJson.encodeToString(SelectionStateDto.serializer(), state))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future =
            """{"futureField":{"nested":true},"owner":"history","active":true,"selectedIds":["a","b"],"later":1}"""
        assertEquals(state, SelectionJson.decodeFromString(SelectionStateDto.serializer(), future))
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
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
        requireNative()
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
        requireNative()
        SelectionController().use { selection ->
            selection.enter(SelectionController.OWNER_HISTORY, "a")
            assertTrue(selection.active)

            // A blank owner cannot own a session; Rust normalizes it to default.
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
        requireNative()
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
    fun rawDispatchAcceptsRustWireEventsAndRejectsInvalidOnes() {
        requireNative()
        SelectionController().use { selection ->
            // The exact event shapes locked in `selection.rs`.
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
                assertEquals("rejected event must not change native state: $bad", beforeJson, selection.saveJson())
            }

            // Exit returns the default snapshot and is accepted on the wire.
            assertNotNull(selection.dispatch("""{"type":"exit"}"""))
            assertEquals(DEFAULT_JSON, selection.saveJson())
        }
    }

    @Test
    fun restoreRoundTripsThroughSaveJsonAndConstructor() {
        requireNative()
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
            // The restored controller is a live state machine on its own handle.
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
    fun inconsistentRestoreIsNormalizedByRust() {
        requireNative()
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
        requireNative()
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
    fun controllersOwnIndependentNativeHandles() {
        requireNative()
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

                // Closing one must not invalidate the other's handle.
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
