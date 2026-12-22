package com.simplechat.app.ui.chat

import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.simplechat.app.data.NativeCore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract + controller behaviour for the Rust chat-selection /
 * draft-ownership state machine (`chat_ui::chat_selection::ChatSelectionState`).
 *
 * The DTO/wire tests run everywhere. The controller and [MessageTextSelection]
 * facade tests exercise the real `android-bridge` JNI library (a 9th,
 * independent `chatSelection*` registry) and therefore only run where NativeCore
 * is enabled (the `:android-app` module); a module with `RUST_ENABLED=false`
 * skips them via JUnit assumptions.
 */
class ChatSelectionControllerTest {
    private companion object {
        // Byte-for-byte shapes locked in `crates/chat-ui/src/chat_selection.rs`
        // (`default_state_json_is_locked` / `populated_state_json_is_locked_and_camel_case`).
        // Field order, camelCase names and explicit nulls must all match Rust.
        const val DEFAULT_JSON =
            """{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}"""
        const val FULL_JSON =
            """{"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1"}"""
    }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false in this module; native chat-selection tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    // ── DTO ↔ Rust wire contract (pure Kotlin, no native library) ────────────

    @Test
    fun defaultDtoMatchesRustDefaultsAndEncodesByteForByte() {
        val dto = ChatSelectionStateDto()
        assertNull(dto.composerOwner)
        assertFalse(dto.deleteSelectionMode)
        assertNull(dto.textSelectionMessageId)

        assertEquals(DEFAULT_JSON, ChatSelectionJson.encodeToString(ChatSelectionStateDto.serializer(), dto))
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), DEFAULT_JSON))
        // Explicit nulls decode to the same defaults as missing fields.
        assertEquals(
            dto,
            ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), "{}"),
        )
    }

    @Test
    fun populatedDtoMatchesRustWireShapeAndIgnoresUnknownFields() {
        val dto = ChatSelectionStateDto(composerOwner = "conv-1", deleteSelectionMode = true, textSelectionMessageId = "m1")
        assertEquals(FULL_JSON, ChatSelectionJson.encodeToString(ChatSelectionStateDto.serializer(), dto))
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), FULL_JSON))

        // A newer Rust may add fields; an older Kotlin layer must still read it.
        val future =
            """{"futureField":{"nested":true},"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1","later":1}"""
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), future))
        // An absent id stays null; a spaced id is preserved verbatim (Rust owns trimming/normalization).
        assertEquals(
            ChatSelectionStateDto(composerOwner = "  conv-2  ", deleteSelectionMode = false, textSelectionMessageId = "  m2  "),
            ChatSelectionJson.decodeFromString(
                ChatSelectionStateDto.serializer(),
                """{"composerOwner":"  conv-2  ","textSelectionMessageId":"  m2  "}""",
            ),
        )
    }

    // ── New-conversation composer-owner token mapping (pure Kotlin) ──────────

    @Test
    fun composerOwnerTokenMapsTheUnsavedNewConversationKeyWithoutSendingBlankIdsToRust() {
        // ChatScreen's composerKey is `vm.currentConversationId.orEmpty()`; the
        // unsaved new conversation is keyed by "" (`DraftEntity.NewConversation`),
        // and the old composerOwner held that "" after the switch effect.
        assertNull(composerOwnerKey(null)) // unassigned — old initial null
        assertEquals("", composerOwnerKey(NewConversationComposerToken)) // new-chat key
        assertEquals("conv-uuid", composerOwnerKey("conv-uuid"))
        assertEquals("  spaced  ", composerOwnerKey("  spaced  "))

        // Rust only ever receives a non-blank id; real ids pass through verbatim.
        assertTrue(NewConversationComposerToken.isNotBlank())
        assertEquals(NewConversationComposerToken, composerOwnerToken(""))
        assertEquals("conv-uuid", composerOwnerToken("conv-uuid"))
        assertEquals("  spaced  ", composerOwnerToken("  spaced  "))
        // The token itself must survive Rust's blank-id normalization.
        assertEquals(NewConversationComposerToken, NewConversationComposerToken.trim())

        // Round trip: every Kotlin owner key (including "") comes back unchanged.
        for (key in listOf("", "conv-1", "  3f2a-uuid  ")) {
            assertEquals(key, composerOwnerKey(composerOwnerToken(key)))
        }
    }

    // ── Controller + JNI + Rust state machine ────────────────────────────────

    @Test
    fun composerOwnerTokenRoundTripsThroughTheRustState() {
        requireNative()
        ChatSelectionController().use { chat ->
            // Fresh: Rust None → null (unassigned); no blank id is ever stored.
            assertNull(composerOwnerKey(chat.composerOwner))
            assertNull(chat.composerOwner)

            // The unsaved new conversation is stored as the reserved non-blank
            // token (Rust never sees ""), and reads back as the "" draft key.
            chat.setComposerOwner(composerOwnerToken(""))
            assertEquals(NewConversationComposerToken, chat.composerOwner)
            assertEquals("", composerOwnerKey(chat.composerOwner))
            assertEquals(
                """{"composerOwner":"$NewConversationComposerToken","deleteSelectionMode":false,"textSelectionMessageId":null}""",
                chat.saveJson(),
            )

            // A real conversation id passes through unchanged.
            chat.setComposerOwner(composerOwnerToken("conv-uuid"))
            assertEquals("conv-uuid", chat.composerOwner)
            assertEquals("conv-uuid", composerOwnerKey(chat.composerOwner))

            // Leaving the new chat's owner unassigned is still a null clear.
            chat.setComposerOwner(null)
            assertNull(chat.composerOwner)
            assertNull(composerOwnerKey(chat.composerOwner))
        }
    }

    @Test
    fun derivedComposerOwnerViewIsObservedBySnapshotFlowLikeChatScreen() = runBlocking {
        requireNative()
        ChatSelectionController().use { chat ->
            // ChatScreen reads `val composerOwner by remember { derivedStateOf {
            // composerOwnerKey(chatSelection.composerOwner) } }` inside its draft
            // `snapshotFlow`. A plain captured `val` would go stale there; this
            // proves the derived read-only view emits when the Rust snapshot
            // changes and stays silent for unrelated fields.
            val composerOwner = derivedStateOf { composerOwnerKey(chat.composerOwner) }
            val seen = mutableListOf<String?>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                snapshotFlow { composerOwner.value }.collect { seen += it }
            }
            try {
                suspend fun awaitSeen(expected: String?) {
                    withTimeout(5_000) {
                        while (seen.lastOrNull() != expected) {
                            // Compose UI normally sends apply notifications from
                            // the global snapshot manager; a plain JVM test has
                            // no Recomposer, so nudge the dispatcher.
                            Snapshot.sendApplyNotifications()
                            delay(5)
                        }
                    }
                }

                awaitSeen(null) // unassigned before the switch effect
                assertEquals(listOf<String?>(null), seen)

                // The conversation-switch effect assigns the new-chat owner ("").
                chat.setComposerOwner(composerOwnerToken(""))
                awaitSeen("")
                assertEquals(listOf(null, ""), seen)

                // Switching to a real conversation re-emits with its id.
                chat.setComposerOwner(composerOwnerToken("conv-1"))
                awaitSeen("conv-1")
                assertEquals(listOf(null, "", "conv-1"), seen)

                // Unrelated fields (text selection / delete mode) never re-emit
                // the composer-owner flow, so draft saves are not disturbed.
                chat.setDeleteSelectionMode(true)
                chat.beginTextSelection("m1")
                repeat(5) {
                    Snapshot.sendApplyNotifications()
                    delay(10)
                }
                assertEquals(listOf(null, "", "conv-1"), seen)
            } finally {
                collector.cancel()
            }
        }
    }

    @Test
    fun freshControllerStartsFromRustDefaultAndNativeSnapshotMatchesDto() {
        requireNative()
        ChatSelectionController().use { chat ->
            assertEquals(ChatSelectionStateDto(), chat.state)
            assertNull(chat.composerOwner)
            assertFalse(chat.deleteSelectionMode)
            assertNull(chat.textSelectionMessageId)
            assertEquals(DEFAULT_JSON, chat.saveJson())
            assertFalse(chat.closed)
        }
    }

    @Test
    fun composerOwnerIsStoredVerbatimAndReplacesPrevious() {
        requireNative()
        ChatSelectionController().use { chat ->
            assertNull(chat.composerOwner)
            assertEquals("conv-1", chat.setComposerOwner("conv-1")?.composerOwner)
            assertEquals("conv-1", chat.composerOwner)
            assertEquals(
                """{"composerOwner":"conv-1","deleteSelectionMode":false,"textSelectionMessageId":null}""",
                chat.saveJson(),
            )

            // Replacing is a plain assignment: the previous owner is dropped.
            assertNotNull(chat.setComposerOwner("conv-2"))
            assertEquals("conv-2", chat.composerOwner)

            // Non-blank ids are kept verbatim; surrounding spaces are NOT trimmed.
            chat.setComposerOwner("  conv-3  ")
            assertEquals("  conv-3  ", chat.composerOwner)
            assertEquals(
                """{"composerOwner":"  conv-3  ","deleteSelectionMode":false,"textSelectionMessageId":null}""",
                chat.saveJson(),
            )
        }
    }

    @Test
    fun composerOwnerClearsOnNullBlankMissingAndClearEvent() {
        requireNative()
        ChatSelectionController().use { chat ->
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(true)
            chat.beginTextSelection("m1")

            // `null` (old `composerOwner = null`) clears only the owner.
            assertNotNull(chat.setComposerOwner(null))
            assertNull(chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)
            assertEquals("m1", chat.textSelectionMessageId)

            // Blank / whitespace-only ids normalize to None, never to "".
            for (blank in listOf("", " ", "   ", "\t", "\n", " \t\n ")) {
                chat.setComposerOwner("conv-1")
                assertNotNull("blank owner $blank", chat.setComposerOwner(blank))
                assertNull("blank owner $blank", chat.composerOwner)
                assertTrue(chat.deleteSelectionMode)
                assertEquals("m1", chat.textSelectionMessageId)
            }

            // Named clear event; idempotent and only touches the owner.
            chat.setComposerOwner("conv-1")
            assertNotNull(chat.clearComposerOwner())
            assertNull(chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)
            assertEquals("m1", chat.textSelectionMessageId)
            assertEquals(ChatSelectionStateDto(null, true, "m1"), chat.clearComposerOwner())

            // Raw wire shapes: missing id / explicit null / blank all clear.
            chat.setComposerOwner("conv-1")
            assertNotNull(chat.dispatch("""{"type":"setComposerOwner"}"""))
            assertNull(chat.composerOwner)
            chat.setComposerOwner("conv-1")
            assertNotNull(chat.dispatch("""{"type":"setComposerOwner","id":null}"""))
            assertNull(chat.composerOwner)
            chat.setComposerOwner("conv-1")
            assertNotNull(chat.dispatch("""{"type":"setComposerOwner","id":"   "}"""))
            assertNull(chat.composerOwner)
            assertEquals(ChatSelectionStateDto(null, true, "m1"), chat.state)
        }
    }

    @Test
    fun deleteSelectionModeSetsWithoutTouchingOtherFields() {
        requireNative()
        ChatSelectionController().use { chat ->
            assertFalse(chat.deleteSelectionMode)
            chat.setComposerOwner("conv-1")
            chat.beginTextSelection("m1")

            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.setDeleteSelectionMode(true))
            assertTrue(chat.deleteSelectionMode)
            assertEquals("conv-1", chat.composerOwner)
            assertEquals("m1", chat.textSelectionMessageId)
            assertEquals(FULL_JSON, chat.saveJson())

            // Setting the same value is accepted and idempotent.
            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.setDeleteSelectionMode(true))

            // Leaving clears only the flag.
            assertEquals(ChatSelectionStateDto("conv-1", false, "m1"), chat.setDeleteSelectionMode(false))
            assertFalse(chat.deleteSelectionMode)
            assertEquals("conv-1", chat.composerOwner)
            assertEquals("m1", chat.textSelectionMessageId)
        }
    }

    @Test
    fun beginTextSelectionSetsMessageIdAndBlankClearsIt() {
        requireNative()
        ChatSelectionController().use { chat ->
            assertEquals("m1", chat.beginTextSelection("m1")?.textSelectionMessageId)
            assertNull(chat.composerOwner)
            assertFalse(chat.deleteSelectionMode)
            assertEquals(
                """{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":"m1"}""",
                chat.saveJson(),
            )

            // A new begin replaces the previous message id.
            assertEquals("m2", chat.beginTextSelection("m2")?.textSelectionMessageId)
            // Non-blank ids are kept verbatim (no trimming).
            assertEquals("  m3  ", chat.beginTextSelection("  m3  ")?.textSelectionMessageId)

            // A blank id is not a selectable message: it clears the selection
            // (never stores a blank id).
            for (blank in listOf("", " ", "   ", "\t\n")) {
                chat.beginTextSelection("m1")
                assertNotNull("blank message id $blank", chat.beginTextSelection(blank))
                assertNull("blank message id $blank", chat.textSelectionMessageId)
            }

            // begin never touches the composer owner or the delete flag.
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(true)
            chat.beginTextSelection("m9")
            assertEquals(ChatSelectionStateDto("conv-1", true, "m9"), chat.state)
        }
    }

    @Test
    fun conditionalDismissOnlyClearsMatchingMessageId() {
        requireNative()
        ChatSelectionController().use { chat ->
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(true)
            chat.beginTextSelection("m1")

            // A different id does not clear the active selection — old
            // `if (this.messageId == messageId) dismiss()`. The comparison is
            // exact (no trimming) and a blank id matches nothing.
            for (other in listOf("m2", "missing", "m10", "m", "M1", " m1", "m1 ", "  m1  ", "", "  ")) {
                assertNotNull("dismiss($other)", chat.dismissTextSelection(other))
                assertEquals("dismiss($other) must keep m1", "m1", chat.textSelectionMessageId)
                assertEquals("dismiss($other) must be a no-op", FULL_JSON, chat.saveJson())
            }

            // The exact same id clears only the text selection.
            assertEquals(ChatSelectionStateDto("conv-1", true, null), chat.dismissTextSelection("m1"))
            assertNull(chat.textSelectionMessageId)
            assertEquals("conv-1", chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)

            // A conditional dismiss on an inactive text selection is a no-op.
            assertEquals(ChatSelectionStateDto("conv-1", true, null), chat.dismissTextSelection("m1"))
            assertEquals(ChatSelectionStateDto("conv-1", true, null), chat.dismissTextSelection(""))
        }
    }

    @Test
    fun unconditionalDismissClearsAnyTextSelection() {
        requireNative()
        ChatSelectionController().use { chat ->
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(true)

            chat.beginTextSelection("m1")
            assertNotNull(chat.dismissTextSelection())
            assertNull(chat.textSelectionMessageId)
            assertEquals("conv-1", chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)

            // Raw omitted messageId and explicit null both clear unconditionally.
            chat.beginTextSelection("m2")
            assertNotNull(chat.dispatch("""{"type":"dismissTextSelection"}"""))
            assertNull(chat.textSelectionMessageId)
            chat.beginTextSelection("m3")
            assertNotNull(chat.dispatch("""{"type":"dismissTextSelection","messageId":null}"""))
            assertNull(chat.textSelectionMessageId)

            // Idempotent on an already-clear selection.
            assertNotNull(chat.dismissTextSelection())
            assertNull(chat.textSelectionMessageId)
            assertEquals("conv-1", chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)
        }
    }

    @Test
    fun fieldsCoexistAndRawCloseEventResetsSnapshot() {
        requireNative()
        ChatSelectionController().use { chat ->
            // No cross-field invariants: all three coexist.
            chat.beginTextSelection("m1")
            chat.setDeleteSelectionMode(true)
            chat.setComposerOwner("conv-1")
            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.state)
            assertEquals(FULL_JSON, chat.saveJson())

            // Each event only changes its own field.
            chat.setComposerOwner("conv-2")
            assertEquals(ChatSelectionStateDto("conv-2", true, "m1"), chat.state)
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(false)
            assertEquals(ChatSelectionStateDto("conv-1", false, "m1"), chat.state)
            chat.setDeleteSelectionMode(true)
            chat.beginTextSelection("m2")
            assertEquals(ChatSelectionStateDto("conv-1", true, "m2"), chat.state)
            chat.beginTextSelection("m1")
            assertEquals(FULL_JSON, chat.saveJson())

            // The raw `close` event resets all three fields but keeps the handle
            // usable (`close()` is the lifecycle release and is tested below).
            assertEquals(ChatSelectionStateDto(), chat.dispatch("""{"type":"close"}"""))
            assertEquals(DEFAULT_JSON, chat.saveJson())
            assertFalse(chat.closed)
            assertEquals("m7", chat.beginTextSelection("m7")?.textSelectionMessageId)
        }
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
        requireNative()
        ChatSelectionController().use { chat ->
            chat.setComposerOwner("conv-1")
            chat.setDeleteSelectionMode(true)
            chat.beginTextSelection("m1")
            assertEquals(FULL_JSON, chat.saveJson())

            for (bad in listOf(
                "", "not json", "[]", "null", "\"close\"", "42",
                """{"type":"explode"}""",
                """{"type":"setComposerOwner","id":1}""",
                """{"type":"setComposerOwner","id":[]}""",
                """{"type":"setComposerOwner","id":true}""",
                """{"type":"setDeleteSelectionMode"}""",
                """{"type":"setDeleteSelectionMode","value":"yes"}""",
                """{"type":"setDeleteSelectionMode","value":1}""",
                """{"type":"setDeleteSelectionMode","value":null}""",
                """{"type":"beginTextSelection"}""",
                """{"type":"beginTextSelection","messageId":1}""",
                """{"type":"beginTextSelection","messageId":null}""",
                """{"type":"dismissTextSelection","messageId":5}""",
                """{"type":"set_delete_selection_mode","value":true}""",
                """{"type":"begin_text_selection","messageId":"m2"}""",
                """{"type":"dismiss_text_selection"}""",
            )) {
                assertNull("event must be rejected: $bad", chat.dispatch(bad))
                assertEquals("rejected event changed state: $bad", FULL_JSON, chat.saveJson())
                assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.state)
            }

            // Well-formed events with a blank conditional id are no-ops, not
            // rejects: the stored owner is m1 and "" / "  " match nothing.
            assertEquals(FULL_JSON, chat.saveJson())
            assertNotNull(chat.dismissTextSelection("  "))
            assertEquals(FULL_JSON, chat.saveJson())
        }
    }

    @Test
    fun restoreRepairsDirtySnapshotsAndFallsBackToDefault() {
        requireNative()
        ChatSelectionController(FULL_JSON).use { chat ->
            assertEquals(FULL_JSON, chat.saveJson())
            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.state)
        }

        // Blank ids are normalized to null on restore; the boolean and all
        // non-blank ids survive.
        ChatSelectionController("""{"composerOwner":"  ","deleteSelectionMode":true,"textSelectionMessageId":"\t"}""").use { chat ->
            assertNull(chat.composerOwner)
            assertTrue(chat.deleteSelectionMode)
            assertNull(chat.textSelectionMessageId)
            assertEquals(
                """{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":null}""",
                chat.saveJson(),
            )
        }
        // Missing fields default; unknown fields are ignored.
        ChatSelectionController("""{"futureField":{"nested":true},"composerOwner":"conv-1","textSelectionMessageId":"m1","later":1}""").use { chat ->
            assertEquals(ChatSelectionStateDto("conv-1", false, "m1"), chat.state)
        }
        ChatSelectionController("""{"deleteSelectionMode":true}""").use { chat ->
            assertEquals(ChatSelectionStateDto(null, true, null), chat.state)
        }
        // Non-blank ids stay verbatim on restore (not trimmed).
        ChatSelectionController("""{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}""").use { chat ->
            assertEquals("  conv-2  ", chat.composerOwner)
            assertEquals("  m2  ", chat.textSelectionMessageId)
        }

        // Corrupt / wrong-shape restore JSON never blocks startup: Rust starts clean.
        for (bad in listOf(
            "", "   ", "not json", "{", "[]", "null",
            """{"composerOwner":1}""", """{"deleteSelectionMode":"yes"}""", """{"textSelectionMessageId":[1]}""",
        )) {
            ChatSelectionController(bad).use { chat ->
                assertEquals("bad restore must start from default: $bad", ChatSelectionStateDto(), chat.state)
                assertEquals("bad restore must start from default: $bad", DEFAULT_JSON, chat.saveJson())
            }
        }
    }

    @Test
    fun closeIsIdempotentResetsStateAndRejectsFurtherWork() {
        requireNative()
        val chat = ChatSelectionController()
        chat.setComposerOwner("conv-1")
        chat.setDeleteSelectionMode(true)
        chat.beginTextSelection("m1")
        assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), chat.state)

        chat.close()
        assertTrue(chat.closed)
        assertEquals(ChatSelectionStateDto(), chat.state)
        assertNull(chat.composerOwner)
        assertFalse(chat.deleteSelectionMode)
        assertNull(chat.textSelectionMessageId)
        assertEquals(DEFAULT_JSON, chat.saveJson())

        // A closed controller dispatches nothing and stays on the default snapshot.
        assertNull(chat.dispatch("""{"type":"setComposerOwner","id":"late"}"""))
        assertNull(chat.dispatch("""{"type":"close"}"""))
        assertNull(chat.setComposerOwner("late"))
        assertNull(chat.clearComposerOwner())
        assertNull(chat.setDeleteSelectionMode(true))
        assertNull(chat.beginTextSelection("m1"))
        assertNull(chat.dismissTextSelection())
        assertNull(chat.dismissTextSelection("m1"))
        assertEquals(ChatSelectionStateDto(), chat.state)
        assertEquals(DEFAULT_JSON, chat.saveJson())

        // close is idempotent and frees only once.
        chat.close()
        assertTrue(chat.closed)
    }

    @Test
    fun closingOneControllerDoesNotAffectAnother() {
        requireNative()
        val first = ChatSelectionController()
        val second = ChatSelectionController()
        try {
            first.setComposerOwner("conv-1")
            first.setDeleteSelectionMode(true)
            first.beginTextSelection("m1")
            second.setComposerOwner("conv-2")
            second.beginTextSelection("m2")

            first.close()
            assertTrue(first.closed)
            assertEquals(ChatSelectionStateDto(), first.state)

            assertFalse(second.closed)
            assertEquals("conv-2", second.composerOwner)
            assertFalse(second.deleteSelectionMode)
            assertEquals("m2", second.textSelectionMessageId)
            assertEquals(ChatSelectionStateDto("conv-2", true, "m2"), second.setDeleteSelectionMode(true))
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun saveRestoreAndSaverRoundTripThroughRust() {
        requireNative()
        val chat = ChatSelectionController()
        chat.setComposerOwner("conv-1")
        chat.setDeleteSelectionMode(true)
        chat.beginTextSelection("m1")
        val saved = chat.saveJson()
        assertEquals(FULL_JSON, saved)

        val saverScope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        // `Saver.save` is a member extension on `SaverScope`, so both receivers
        // must be implicit: `with(saver) { with(scope) { save(chat) } }`.
        val saverSaved = with(ChatSelectionController.saver) { with(saverScope) { save(chat) } }
        assertNotNull("Saver must save the Rust snapshot", saverSaved)
        assertEquals(saved, saverSaved)

        // The old controller is disposed (as Compose would after saving), then
        // the Saver rebuilds a live controller from exactly that string.
        chat.close()
        val restored = ChatSelectionController.restore(saverSaved)
        restored.use { live ->
            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), live.state)
            assertEquals(FULL_JSON, live.saveJson())
        }
        val fromSaver = ChatSelectionController.saver.restore(saverSaved!!)
        assertNotNull(fromSaver)
        fromSaver!!.use { live -> assertEquals(FULL_JSON, live.saveJson()) }

        // `restore(null)` starts from the Rust default.
        ChatSelectionController.restore(null).use { fresh ->
            assertEquals(ChatSelectionStateDto(), fresh.state)
            assertEquals(DEFAULT_JSON, fresh.saveJson())
        }
    }

    @Test
    fun rawDispatchMatchesSemanticHelpersAcrossTheEventSpace() {
        requireNative()
        ChatSelectionController().use { chat ->
            val steps = listOf(
                """{"type":"setComposerOwner","id":"conv-1"}""" to ChatSelectionStateDto("conv-1", false, null),
                """{"type":"setDeleteSelectionMode","value":true}""" to ChatSelectionStateDto("conv-1", true, null),
                """{"type":"beginTextSelection","messageId":"m1"}""" to ChatSelectionStateDto("conv-1", true, "m1"),
                """{"type":"dismissTextSelection","messageId":"other"}""" to ChatSelectionStateDto("conv-1", true, "m1"),
                """{"type":"dismissTextSelection","messageId":"m1"}""" to ChatSelectionStateDto("conv-1", true, null),
                """{"type":"beginTextSelection","messageId":"m2"}""" to ChatSelectionStateDto("conv-1", true, "m2"),
                """{"type":"setComposerOwner","id":"  conv-2  "}""" to ChatSelectionStateDto("  conv-2  ", true, "m2"),
                """{"type":"dismissTextSelection"}""" to ChatSelectionStateDto("  conv-2  ", true, null),
                """{"type":"beginTextSelection","messageId":"m3"}""" to ChatSelectionStateDto("  conv-2  ", true, "m3"),
                """{"type":"clearComposerOwner"}""" to ChatSelectionStateDto(null, true, "m3"),
                """{"type":"setComposerOwner","id":"   "}""" to ChatSelectionStateDto(null, true, "m3"),
                """{"type":"beginTextSelection","messageId":"   "}""" to ChatSelectionStateDto(null, true, null),
                """{"type":"setDeleteSelectionMode","value":false}""" to ChatSelectionStateDto(null, false, null),
                """{"type":"close"}""" to ChatSelectionStateDto(),
            )
            for ((json, expected) in steps) {
                assertEquals("event $json", expected, chat.dispatch(json))
                assertEquals("event $json", expected, chat.state)
                assertFalse("event $json must not release the handle", chat.closed)
            }
        }
    }

    // ── MessageTextSelection facade (ChatScreen's existing API) ──────────────

    @Test
    fun facadeReadsRustOwnerAndStoresComposeStateWithoutOwningIt() {
        requireNative()
        ChatSelectionController().use { controller ->
            val selection = MessageTextSelection(controller)
            assertNull(selection.messageId)
            assertFalse(selection.isActive)
            assertNull(selection.nativeState)

            val native = SelectionState()
            selection.begin("m1", native)
            assertEquals("m1", selection.messageId)
            assertEquals("m1", controller.textSelectionMessageId)
            assertTrue(selection.isActive)
            assertSame("Compose SelectionState stays in the facade", native, selection.nativeState)
            // Rust only knows the owning message id; geometry/selected text
            // stay in the Kotlin object and are not serialized.
            assertEquals(ChatSelectionStateDto(null, false, "m1"), controller.state)
            assertTrue(native.selectedTexts.isEmpty())
        }
    }

    @Test
    fun facadeConditionalDismissOnlyClearsMatchingOwner() {
        requireNative()
        ChatSelectionController().use { controller ->
            controller.setComposerOwner("conv-1")
            controller.setDeleteSelectionMode(true)
            val selection = MessageTextSelection(controller)
            val native = SelectionState()
            selection.begin("m1", native)

            // A stale callback for another message neither clears the Compose
            // state nor the Rust owner.
            selection.dismiss("m2")
            assertSame(native, selection.nativeState)
            assertEquals("m1", selection.messageId)
            assertTrue(selection.isActive)
            assertEquals("m1", controller.textSelectionMessageId)

            // The matching id clears both.
            selection.dismiss("m1")
            assertNull(selection.nativeState)
            assertNull(selection.messageId)
            assertFalse(selection.isActive)
            assertNull(controller.textSelectionMessageId)
            // Conditional dismiss only ever touches the text selection.
            assertEquals("conv-1", controller.composerOwner)
            assertTrue(controller.deleteSelectionMode)
        }
    }

    @Test
    fun facadeBeginReplacesPreviousNativeStateAndDismissIsIdempotent() {
        requireNative()
        ChatSelectionController().use { controller ->
            val selection = MessageTextSelection(controller)
            val first = SelectionState()
            val second = SelectionState()

            selection.begin("m1", first)
            assertEquals("m1", selection.messageId)
            assertSame(first, selection.nativeState)

            // Re-begin dismisses the previous selection, stores the new Compose
            // state and replaces the Rust owner.
            selection.begin("m2", second)
            assertEquals("m2", selection.messageId)
            assertEquals("m2", controller.textSelectionMessageId)
            assertSame(second, selection.nativeState)
            assertTrue(selection.isActive)

            selection.dismiss()
            assertNull(selection.nativeState)
            assertNull(selection.messageId)
            assertFalse(selection.isActive)
            assertNull(controller.textSelectionMessageId)

            // dismiss() is idempotent and the facade stays reusable.
            selection.dismiss()
            assertNull(selection.messageId)
            assertNull(controller.textSelectionMessageId)

            val third = SelectionState()
            selection.begin("m3", third)
            assertEquals("m3", selection.messageId)
            assertEquals("m3", controller.textSelectionMessageId)
            assertSame(third, selection.nativeState)
        }
    }

    @Test
    fun facadeSharesControllerWithComposerDeleteStateAndCloseClearsIt() {
        requireNative()
        val controller = ChatSelectionController()
        val selection = MessageTextSelection(controller)
        try {
            controller.setComposerOwner("conv-1")
            controller.setDeleteSelectionMode(true)
            val native = SelectionState()
            selection.begin("m1", native)
            assertEquals(ChatSelectionStateDto("conv-1", true, "m1"), controller.state)

            // Dismissing the text selection never touches the composer owner or
            // the delete mode (the three fields are independent).
            selection.dismiss()
            assertEquals(ChatSelectionStateDto("conv-1", true, null), controller.state)
            assertNull(selection.messageId)
            assertFalse(selection.isActive)

            // Re-begin, then dispose the shared controller like ChatScreen leaving.
            selection.begin("m2", SelectionState())
            assertEquals("m2", controller.textSelectionMessageId)
            controller.close()
            assertTrue(controller.closed)
            assertNull(controller.composerOwner)
            assertFalse(controller.deleteSelectionMode)
            assertNull(controller.textSelectionMessageId)

            // The facade now reads the default snapshot; its Compose state is
            // still cleared by its own dismiss path.
            assertFalse(selection.isActive)
            assertNull(selection.messageId)
            selection.dismiss()
            assertNull(selection.nativeState)
            assertFalse(selection.isActive)
        } finally {
            controller.close()
        }
    }

    @Test
    fun facadeNoArgConstructorWorksForCompatibilityCallers() {
        requireNative()
        // MessageList's default parameter and the text-selection regression
        // harness construct the facade without a ChatScreen controller. This
        // creates a private, independent chat-selection controller (one handle;
        // the compatibility path deliberately has no release, as only preview /
        // test callers use it).
        val selection = MessageTextSelection()
        assertFalse(selection.isActive)
        assertNull(selection.messageId)

        val native = SelectionState()
        selection.begin("m1", native)
        assertEquals("m1", selection.messageId)
        assertTrue(selection.isActive)
        assertSame(native, selection.nativeState)
        selection.dismiss("other")
        assertEquals("m1", selection.messageId)
        selection.dismiss("m1")
        assertFalse(selection.isActive)
        assertNull(selection.messageId)
        assertNull(selection.nativeState)
    }
}
