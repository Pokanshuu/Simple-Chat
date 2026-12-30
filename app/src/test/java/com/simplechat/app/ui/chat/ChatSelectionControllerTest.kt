package com.simplechat.app.ui.chat

import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM contract + controller behaviour for chat selection / draft
 * ownership (formerly Rust `chat_ui::chat_selection`, the 9th stateful UI
 * registry).
 *
 * Ports:
 * - all 21 former Rust tests (`chat_selection.rs`) one-for-one, against the
 *   pure [ChatSelectionMachine] + strict JSON readers;
 * - all 24 former JNI-backed controller/[MessageTextSelection] tests, now
 *   running on the plain JVM (no `NativeCore`, no assumptions).
 *
 * Nothing here needs the native library: the former Rust wire JSON is only
 * consumed by raw [ChatSelectionController.dispatch].
 */
class ChatSelectionControllerTest {
    private companion object {
        // Byte-for-byte shapes locked by the former Rust tests
        // (`default_state_json_is_locked` / `populated_state_json_is_locked_and_camel_case`).
        // Field order, camelCase names and explicit nulls must all stay stable.
        const val DEFAULT_JSON =
            """{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}"""
        const val FULL_JSON =
            """{"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1"}"""
    }

    private fun json(state: ChatSelectionStateDto): String =
        ChatSelectionJson.encodeToString(ChatSelectionStateDto.serializer(), state)

    private fun state(saved: String): ChatSelectionStateDto =
        ChatSelectionMachine.restoreStrict(saved) // throws, like former `restore(..).expect(..)`

    private fun event(eventJson: String): ChatSelectionEvent =
        checkNotNull(ChatSelectionMachine.parseEvent(eventJson)) { "valid event json: $eventJson" }

    private fun applyEvent(
        current: ChatSelectionStateDto,
        action: ChatSelectionEvent,
    ): ChatSelectionStateDto {
        val next = ChatSelectionMachine.apply(current, action)
        assertTrue(
            "invariant broken by $action: $next",
            ChatSelectionMachine.invariantsHold(next),
        )
        return next
    }

    private fun applyJson(
        current: ChatSelectionStateDto,
        eventJson: String,
    ): ChatSelectionStateDto? =
        ChatSelectionMachine.parseEvent(eventJson)?.let { applyEvent(current, it) }

    private fun setOwner(id: String?): ChatSelectionEvent = ChatSelectionEvent.SetComposerOwner(id)
    private fun begin(messageId: String): ChatSelectionEvent = ChatSelectionEvent.BeginTextSelection(messageId)
    private fun dismiss(messageId: String?): ChatSelectionEvent = ChatSelectionEvent.DismissTextSelection(messageId)
    private fun setDelete(value: Boolean): ChatSelectionEvent = ChatSelectionEvent.SetDeleteSelectionMode(value)

    private fun fullState(): ChatSelectionStateDto {
        var next = applyEvent(ChatSelectionStateDto(), setOwner("conv-1"))
        next = applyEvent(next, setDelete(true))
        return applyEvent(next, begin("m1"))
    }

    // ── Rust port: chat_selection.rs (21 tests) ──────────────────────────────

    @Test
    fun defaultStateJsonIsLocked() {
        val default = ChatSelectionStateDto()
        assertEquals(default, state(DEFAULT_JSON))
        assertEquals(DEFAULT_JSON, json(default))
        assertTrue(ChatSelectionMachine.invariantsHold(default))
        assertNull(default.composerOwner)
        assertFalse(default.deleteSelectionMode)
        assertNull(default.textSelectionMessageId)
    }

    @Test
    fun populatedStateJsonIsLockedAndCamelCase() {
        val next = fullState()
        assertEquals(FULL_JSON, json(next))
        // The serialized snapshot restores to the exact same value.
        assertEquals(next, state(json(next)))
        assertTrue(ChatSelectionMachine.invariantsHold(next))
    }

    @Test
    fun eventJsonShapesAreLocked() {
        // The exact JSON shapes the former bridge accepted; `parseEvent` maps
        // each to the matching typed event and the raw event drives the same
        // transition as the typed one.
        val cases = listOf(
            ChatSelectionEvent.SetComposerOwner("conv-1") to """{"type":"setComposerOwner","id":"conv-1"}""",
            ChatSelectionEvent.SetComposerOwner(null) to """{"type":"setComposerOwner","id":null}""",
            ChatSelectionEvent.ClearComposerOwner to """{"type":"clearComposerOwner"}""",
            ChatSelectionEvent.SetDeleteSelectionMode(true) to """{"type":"setDeleteSelectionMode","value":true}""",
            ChatSelectionEvent.SetDeleteSelectionMode(false) to """{"type":"setDeleteSelectionMode","value":false}""",
            ChatSelectionEvent.BeginTextSelection("m1") to """{"type":"beginTextSelection","messageId":"m1"}""",
            ChatSelectionEvent.DismissTextSelection("m1") to
                """{"type":"dismissTextSelection","messageId":"m1"}""",
            ChatSelectionEvent.DismissTextSelection(null) to
                """{"type":"dismissTextSelection","messageId":null}""",
            ChatSelectionEvent.Close to """{"type":"close"}""",
        )
        for ((value, eventJson) in cases) {
            assertEquals(value, event(eventJson))
            assertEquals(
                "raw event $eventJson must match the typed transition",
                applyEvent(fullState(), value),
                applyEvent(fullState(), event(eventJson)),
            )
        }
    }

    @Test
    fun optionalFieldsDefaultToClearAndSnakeCaseIsNotAccepted() {
        // `id` may be omitted (clears the owner) and `messageId` may be
        // omitted on dismiss (clears the selection).
        assertEquals(
            ChatSelectionEvent.SetComposerOwner(null),
            event("""{"type":"setComposerOwner"}"""),
        )
        assertEquals(
            ChatSelectionEvent.SetComposerOwner(null),
            event("""{"type":"setComposerOwner","id":null}"""),
        )
        assertEquals(
            ChatSelectionEvent.DismissTextSelection(null),
            event("""{"type":"dismissTextSelection"}"""),
        )
        assertEquals(
            ChatSelectionEvent.DismissTextSelection(null),
            event("""{"type":"dismissTextSelection","messageId":null}"""),
        )
        // Wire names are camelCase only.
        for (bad in listOf(
            """{"type":"set_composer_owner","id":"c"}""",
            """{"type":"clear_composer_owner"}""",
            """{"type":"set_delete_selection_mode","value":true}""",
            """{"type":"begin_text_selection","messageId":"m"}""",
            """{"type":"dismiss_text_selection"}""",
            """{"type":"beginTextSelection","message_id":"m"}""",
            """{"type":"setDeleteSelectionMode","enabled":true}""",
        )) {
            assertNull("bad event accepted: $bad", ChatSelectionMachine.parseEvent(bad))
        }
        // NOTE: `id` (on setComposerOwner) and `messageId` (on
        // dismissTextSelection) are optional, so a misspelled / snake_case key
        // is an unknown field and the event means "clear", never a silent
        // no-op.
        assertEquals(
            ChatSelectionEvent.DismissTextSelection(null),
            event("""{"type":"dismissTextSelection","message_id":"m1"}"""),
        )
        // Unknown extra fields on a known event are ignored, so future
        // producers can add fields without breaking an older bridge.
        assertEquals(
            ChatSelectionEvent.SetComposerOwner("c"),
            event("""{"type":"setComposerOwner","id":"c","future":1}"""),
        )
        assertEquals(
            ChatSelectionEvent.BeginTextSelection("m"),
            event("""{"type":"beginTextSelection","messageId":"m","future":true}"""),
        )
    }

    @Test
    fun malformedEventsAreRejectedWithoutChangingTheState() {
        val full = fullState()
        for (bad in listOf(
            "",
            "not json",
            "[]",
            "null",
            "\"close\"",
            "42",
            "true",
            """{"type":"explode"}""",
            """{"type":"setComposerOwner","id":1}""",
            """{"type":"setComposerOwner","id":[]}""",
            """{"type":"setComposerOwner","id":{}}""",
            """{"type":"setComposerOwner","id":true}""",
            """{"type":"setDeleteSelectionMode"}""",
            """{"type":"setDeleteSelectionMode","value":"yes"}""",
            """{"type":"setDeleteSelectionMode","value":1}""",
            """{"type":"setDeleteSelectionMode","value":null}""",
            """{"type":"beginTextSelection"}""",
            """{"type":"beginTextSelection","messageId":1}""",
            """{"type":"beginTextSelection","messageId":null}""",
            """{"type":"beginTextSelection","messageId":["m"]}""",
            """{"type":"dismissTextSelection","messageId":5}""",
            """{"type":"dismissTextSelection","messageId":true}""",
        )) {
            assertNull("bad event accepted: $bad", applyJson(full, bad))
        }
        // Rejected events never mutate the caller's snapshot.
        assertEquals(full, fullState())
        assertTrue(ChatSelectionMachine.invariantsHold(checkNotNull(applyJson(full, """{"type":"close"}"""))))
    }

    @Test
    fun composerOwnerIsStoredVerbatimAndReplacedOrCleared() {
        val owned = applyEvent(ChatSelectionStateDto(), setOwner("conv-1"))
        assertEquals("conv-1", owned.composerOwner)
        assertEquals(
            """{"composerOwner":"conv-1","deleteSelectionMode":false,"textSelectionMessageId":null}""",
            json(owned),
        )

        // Replacing is a plain assignment: the previous owner is dropped.
        val replaced = applyEvent(owned, setOwner("conv-2"))
        assertEquals("conv-2", replaced.composerOwner)

        // Non-blank ids are kept verbatim; surrounding spaces are NOT trimmed
        // (old `composerOwner = composerKey` assigned whatever key it got).
        val spaced = applyEvent(replaced, setOwner("  conv-3  "))
        assertEquals("  conv-3  ", spaced.composerOwner)
        assertEquals(
            """{"composerOwner":"  conv-3  ","deleteSelectionMode":false,"textSelectionMessageId":null}""",
            json(spaced),
        )
        assertTrue(ChatSelectionMachine.invariantsHold(spaced))
        assertEquals(spaced, state(json(spaced)))
    }

    @Test
    fun nullMissingAndBlankComposerOwnerClearToNone() {
        // `None` (explicit null or a missing field) clears.
        val ownerOnly = applyEvent(ChatSelectionStateDto(), setOwner("conv-1"))
        assertNull(applyEvent(ownerOnly, setOwner(null)).composerOwner)
        assertNull(applyEvent(ownerOnly, event("""{"type":"setComposerOwner"}""")).composerOwner)
        assertNull(
            applyEvent(ownerOnly, event("""{"type":"setComposerOwner","id":null}""")).composerOwner,
        )
        // Blank and whitespace-only ids normalize to `None`, never to a
        // blank Some("").
        for (blank in listOf("", " ", "   ", "\t", "\n", " \t\n ")) {
            val clearing = applyEvent(ownerOnly, setOwner(blank))
            assertNull("owner $blank", clearing.composerOwner)
            assertEquals("owner $blank", ChatSelectionStateDto(), clearing)
            assertTrue(ChatSelectionMachine.invariantsHold(clearing))
            // Clearing from the default is a no-op.
            assertEquals(
                ChatSelectionStateDto(),
                applyEvent(ChatSelectionStateDto(), setOwner(blank)),
            )
        }
    }

    @Test
    fun clearComposerOwnerIsIdempotentAndLeavesTheOtherFieldsAlone() {
        val full = fullState()
        val cleared = applyEvent(full, ChatSelectionEvent.ClearComposerOwner)
        assertNull(cleared.composerOwner)
        // The other two fields are not touched by the owner events.
        assertTrue(cleared.deleteSelectionMode)
        assertEquals("m1", cleared.textSelectionMessageId)
        assertEquals(
            """{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":"m1"}""",
            json(cleared),
        )
        // Idempotent, and clearing an already-null owner changes nothing.
        assertEquals(cleared, applyEvent(cleared, ChatSelectionEvent.ClearComposerOwner))
        assertEquals(
            ChatSelectionStateDto(),
            applyEvent(ChatSelectionStateDto(), ChatSelectionEvent.ClearComposerOwner),
        )
        // setComposerOwner(None) is the same transition as the named clear.
        assertEquals(cleared, applyEvent(full, setOwner(null)))
    }

    @Test
    fun deleteSelectionModeTogglesWithoutTouchingOtherFields() {
        val default = ChatSelectionStateDto()
        assertFalse(default.deleteSelectionMode)

        val entered = applyEvent(default, setDelete(true))
        assertTrue(entered.deleteSelectionMode)
        assertNull(entered.composerOwner)
        assertNull(entered.textSelectionMessageId)
        assertEquals(
            """{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":null}""",
            json(entered),
        )

        // Setting the same value again is idempotent.
        assertEquals(entered, applyEvent(entered, setDelete(true)))

        // Leaving clears only the flag.
        val left = applyEvent(entered, setDelete(false))
        assertFalse(left.deleteSelectionMode)
        assertEquals(default, left)

        // It coexists with the other two fields and never changes them.
        val full = fullState()
        val leftFull = applyEvent(full, setDelete(false))
        assertFalse(leftFull.deleteSelectionMode)
        assertEquals("conv-1", leftFull.composerOwner)
        assertEquals("m1", leftFull.textSelectionMessageId)
        assertEquals(full, applyEvent(leftFull, setDelete(true)))
        // The owner / text-selection events never change the delete flag.
        assertTrue(applyEvent(full, setOwner(null)).deleteSelectionMode)
        assertTrue(applyEvent(full, begin("m2")).deleteSelectionMode)
        assertTrue(applyEvent(full, dismiss(null)).deleteSelectionMode)
        assertTrue(applyEvent(full, dismiss("m1")).deleteSelectionMode)
    }

    @Test
    fun beginTextSelectionSetsTheMessageIdAndBlankClearsIt() {
        val default = ChatSelectionStateDto()
        val begun = applyEvent(default, begin("m1"))
        assertEquals("m1", begun.textSelectionMessageId)
        assertNull(begun.composerOwner)
        assertFalse(begun.deleteSelectionMode)
        assertEquals(
            """{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":"m1"}""",
            json(begun),
        )

        // A new begin replaces the previous message id (the facade first
        // clears the old selection, then begins the new one).
        val replaced = applyEvent(begun, begin("m2"))
        assertEquals("m2", replaced.textSelectionMessageId)

        // Non-blank ids are stored verbatim (no trimming); a message id from
        // the real model is never blank.
        val spaced = applyEvent(replaced, begin("  m3  "))
        assertEquals("  m3  ", spaced.textSelectionMessageId)
        assertEquals(spaced, state(json(spaced)))

        // A blank id is not a selectable message: it clears the selection
        // instead of storing a blank id, exactly like `dismiss`.
        for (blank in listOf("", " ", "   ", "\t\n")) {
            val cleared = applyEvent(spaced, begin(blank))
            assertNull("id $blank", cleared.textSelectionMessageId)
            assertTrue(ChatSelectionMachine.invariantsHold(cleared))
            assertEquals(
                "id $blank",
                ChatSelectionStateDto(),
                applyEvent(default, begin(blank)),
            )
        }
        // begin never touches the owner or the delete flag.
        val full = fullState()
        val rebound = applyEvent(full, begin("m9"))
        assertEquals("conv-1", rebound.composerOwner)
        assertTrue(rebound.deleteSelectionMode)
        assertEquals("m9", rebound.textSelectionMessageId)
    }

    @Test
    fun conditionalDismissOnlyClearsTheMatchingMessageId() {
        val begun = applyEvent(ChatSelectionStateDto(), begin("m1"))

        // A different id does not clear the active selection — old
        // `if (this.messageId == messageId) dismiss()`.
        for (other in listOf("m2", "missing", "m10", "m", "M1", " m1", "m1 ", "  m1  ")) {
            val kept = applyEvent(begun, dismiss(other))
            assertEquals(
                "dismiss($other) must not clear m1",
                "m1",
                kept.textSelectionMessageId,
            )
            assertEquals("dismiss($other) must be a no-op", begun, kept)
        }
        // A blank conditional id matches nothing because stored ids are never
        // blank: it is a no-op, NOT a clear-all.
        for (blank in listOf("", " ", "\t")) {
            val kept = applyEvent(begun, dismiss(blank))
            assertEquals("m1", kept.textSelectionMessageId)
            assertEquals(begun, kept)
        }

        // The exact same id clears the selection.
        val cleared = applyEvent(begun, dismiss("m1"))
        assertNull(cleared.textSelectionMessageId)
        assertEquals(ChatSelectionStateDto(), cleared)

        // Conditional dismiss on an inactive selection / default is a no-op.
        for (id in listOf("m1", "", "  ")) {
            assertEquals(ChatSelectionStateDto(), applyEvent(cleared, dismiss(id)))
            assertEquals(ChatSelectionStateDto(), applyEvent(ChatSelectionStateDto(), dismiss(id)))
        }
    }

    @Test
    fun unconditionalDismissClearsAnyActiveTextSelection() {
        val begun = applyEvent(ChatSelectionStateDto(), begin("m1"))

        // None (typed, explicit null, or an omitted/`null` messageId) clears.
        for (clear in listOf(
            dismiss(null),
            event("""{"type":"dismissTextSelection","messageId":null}"""),
            event("""{"type":"dismissTextSelection"}"""),
        )) {
            val cleared = applyEvent(begun, clear)
            assertNull("$clear", cleared.textSelectionMessageId)
            assertEquals("$clear", ChatSelectionStateDto(), cleared)
            // Idempotent on an already-clear state.
            assertEquals(ChatSelectionStateDto(), applyEvent(cleared, clear))
        }

        // It only clears the text selection, never the other two fields.
        val full = fullState()
        val cleared = applyEvent(full, dismiss(null))
        assertNull(cleared.textSelectionMessageId)
        assertEquals("conv-1", cleared.composerOwner)
        assertTrue(cleared.deleteSelectionMode)
        // And from any other message id.
        val other = applyEvent(full, begin("m2"))
        assertNull(applyEvent(other, dismiss(null)).textSelectionMessageId)
    }

    @Test
    fun allThreeFieldsCanCoexistAndEachEventOnlyTouchesItsOwnField() {
        // No cross-field invariants: the old code allowed a stale composer
        // owner (switch in progress), per-message delete mode and an active
        // text selection at the same time.
        val full = fullState()
        assertEquals(FULL_JSON, json(full))
        assertTrue(ChatSelectionMachine.invariantsHold(full))

        // Clearing the owner keeps both selection fields.
        val noOwner = applyEvent(full, setOwner(null))
        assertTrue(noOwner.deleteSelectionMode)
        assertEquals("m1", noOwner.textSelectionMessageId)
        // Leaving delete mode keeps the owner and the text selection.
        val noDelete = applyEvent(full, setDelete(false))
        assertEquals("conv-1", noDelete.composerOwner)
        assertEquals("m1", noDelete.textSelectionMessageId)
        // Clearing the text selection keeps the owner and delete mode.
        val noText = applyEvent(full, dismiss(null))
        assertEquals("conv-1", noText.composerOwner)
        assertTrue(noText.deleteSelectionMode)
        // The three pieces are independent also in a different order.
        val rebuilt = applyEvent(
            applyEvent(applyEvent(ChatSelectionStateDto(), begin("m1")), setDelete(true)),
            setOwner("conv-1"),
        )
        assertEquals(full, rebuilt)
    }

    @Test
    fun closeResetsEveryFieldToDefaultAndIsIdempotent() {
        val full = fullState()
        val closed = applyEvent(full, ChatSelectionEvent.Close)
        assertEquals(ChatSelectionStateDto(), closed)
        assertEquals(DEFAULT_JSON, json(closed))
        // Close is idempotent.
        assertEquals(ChatSelectionStateDto(), applyEvent(closed, ChatSelectionEvent.Close))
        // Closing a partially populated state clears it completely.
        for (partial in listOf(
            applyEvent(ChatSelectionStateDto(), setOwner("conv-1")),
            applyEvent(ChatSelectionStateDto(), setDelete(true)),
            applyEvent(ChatSelectionStateDto(), begin("m1")),
        )) {
            assertEquals(ChatSelectionStateDto(), applyEvent(partial, ChatSelectionEvent.Close))
        }
        // The state machine stays reusable after close.
        val reopened = applyEvent(closed, event("""{"type":"beginTextSelection","messageId":"m7"}"""))
        assertEquals("m7", reopened.textSelectionMessageId)
    }

    @Test
    fun restoreRoundTripsValidSnapshots() {
        for (saved in listOf(
            DEFAULT_JSON,
            FULL_JSON,
            """{"composerOwner":"conv-1","deleteSelectionMode":false,"textSelectionMessageId":null}""",
            """{"composerOwner":null,"deleteSelectionMode":true,"textSelectionMessageId":"m1"}""",
            """{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}""",
        )) {
            val parsed = state(saved)
            assertTrue("restore produced invalid state: $saved", ChatSelectionMachine.invariantsHold(parsed))
            assertEquals(saved, json(parsed))
            assertEquals(parsed, state(json(parsed)))
        }
    }

    @Test
    fun restoreRepairsBlankIdsAndToleratesMissingAndUnknownFields() {
        // Blank / whitespace-only ids are repaired to null.
        assertEquals(
            ChatSelectionStateDto(),
            state("""{"composerOwner":"","textSelectionMessageId":""}"""),
        )
        assertEquals(
            ChatSelectionStateDto(),
            state("""{"composerOwner":"   ","textSelectionMessageId":"\t\n"}"""),
        )
        assertEquals(
            ChatSelectionStateDto(composerOwner = null, deleteSelectionMode = true, textSelectionMessageId = null),
            state("""{"composerOwner":"   ","deleteSelectionMode":true,"textSelectionMessageId":" "}"""),
        )

        // Missing fields take their defaults; missing ids are None.
        assertEquals(ChatSelectionStateDto(), state("{}"))
        assertEquals(
            ChatSelectionStateDto(composerOwner = "conv-1", deleteSelectionMode = false, textSelectionMessageId = null),
            state("""{"composerOwner":"conv-1"}"""),
        )
        assertEquals(
            ChatSelectionStateDto(composerOwner = null, deleteSelectionMode = true, textSelectionMessageId = null),
            state("""{"deleteSelectionMode":true}"""),
        )
        assertEquals(
            ChatSelectionStateDto(composerOwner = null, deleteSelectionMode = false, textSelectionMessageId = "m1"),
            state("""{"textSelectionMessageId":"m1"}"""),
        )
        assertEquals(
            ChatSelectionStateDto(),
            state("""{"composerOwner":null,"deleteSelectionMode":false,"textSelectionMessageId":null}"""),
        )

        // Unknown fields are ignored, including nested future objects.
        assertEquals(
            ChatSelectionStateDto("conv-1", true, "m1"),
            state(
                """{"futureField":{"nested":true},"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1","later":1}""",
            ),
        )
        // Non-blank ids keep their surrounding whitespace on restore too
        // (normalization only removes blank ids, never trims real ones).
        val spaced = state(
            """{"composerOwner":"  conv-2  ","deleteSelectionMode":false,"textSelectionMessageId":"  m2  "}""",
        )
        assertEquals("  conv-2  ", spaced.composerOwner)
        assertEquals("  m2  ", spaced.textSelectionMessageId)
    }

    @Test
    fun restoreRejectsMalformedShapesAndWrongFieldTypes() {
        // Blank input restores the default, matching the other UI snapshots.
        for (blank in listOf("", "   \n")) {
            assertEquals(ChatSelectionStateDto(), state(blank))
        }
        // Malformed JSON, non-object shapes and wrong field types are errors
        // (the strict restore throws; the lenient controller entry falls back
        // to defaults, asserted in the controller section below).
        for (bad in listOf(
            "not json",
            "{",
            "[]",
            "[true]",
            """["conv-1",true,"m1"]""",
            "null",
            "42",
            "\"conv-1\"",
            """{"composerOwner":1}""",
            """{"composerOwner":[]}""",
            """{"composerOwner":{}}""",
            """{"composerOwner":true}""",
            """{"deleteSelectionMode":"yes"}""",
            """{"deleteSelectionMode":1}""",
            """{"deleteSelectionMode":null}""",
            """{"deleteSelectionMode":[]}""",
            """{"textSelectionMessageId":7}""",
            """{"textSelectionMessageId":{}}""",
            """{"textSelectionMessageId":false}""",
            """{"textSelectionMessageId":["m1"]}""",
        )) {
            assertThrows("bad snapshot accepted: $bad", ChatUiWireException::class.java) {
                ChatSelectionMachine.restoreStrict(bad)
            }
            assertEquals("lenient restore must start from defaults: $bad", ChatSelectionStateDto(), ChatSelectionMachine.restore(bad))
        }
    }

    @Test
    fun restoreRejectsPositionalArrayFormEvenWithMatchingArity() {
        // A struct serialized as a positional array is NOT the wire shape: the
        // camelCase object must be the only accepted state form.
        for (bad in listOf(
            """["conv-1",true,"m1"]""",
            """[null,false,null]""",
            """["conv-1"]""",
        )) {
            assertThrows("positional state accepted: $bad", ChatUiWireException::class.java) {
                ChatSelectionMachine.restoreStrict(bad)
            }
        }
    }

    @Test
    fun everyEventFromEveryReachableStatePreservesTheInvariants() {
        val states = listOf(
            ChatSelectionStateDto(),
            applyEvent(ChatSelectionStateDto(), setOwner("conv-1")),
            applyEvent(ChatSelectionStateDto(), setDelete(true)),
            applyEvent(ChatSelectionStateDto(), begin("m1")),
            fullState(),
            applyEvent(fullState(), ChatSelectionEvent.Close),
            applyEvent(fullState(), dismiss(null)),
            applyEvent(fullState(), setOwner(null)),
        )
        val events = listOf(
            setOwner("conv-1"),
            setOwner("conv-2"),
            setOwner("  conv-3  "),
            setOwner(""),
            setOwner("   "),
            setOwner("\t\n"),
            setOwner(null),
            ChatSelectionEvent.ClearComposerOwner,
            setDelete(true),
            setDelete(false),
            begin("m1"),
            begin("m2"),
            begin("  m3  "),
            begin(""),
            begin("   "),
            dismiss("m1"),
            dismiss("m2"),
            dismiss(""),
            dismiss("   "),
            dismiss("m1 "),
            dismiss(null),
            ChatSelectionEvent.Close,
        )
        for (current in states) {
            assertTrue("initial state invalid: $current", ChatSelectionMachine.invariantsHold(current))
            for (action in events) {
                val next = ChatSelectionMachine.apply(current, action)
                assertTrue(
                    "invariant broken by $action on $current: $next",
                    ChatSelectionMachine.invariantsHold(next),
                )
                // normalized is idempotent and canonical: re-applying
                // normalization (through restore of its wire form) changes nothing.
                val roundTrip = ChatSelectionMachine.restoreStrict(json(next))
                assertEquals("not canonical after $action", next, roundTrip)
            }
        }
    }

    @Test
    fun jsonRoundTripNeverBreaksInvariantsForInconsistentInputs() {
        for (raw in listOf(
            DEFAULT_JSON,
            FULL_JSON,
            """{}""",
            """{"composerOwner":""}""",
            """{"composerOwner":"   "}""",
            """{"composerOwner":"conv-1","deleteSelectionMode":true}""",
            """{"deleteSelectionMode":true,"futureField":1}""",
            """{"textSelectionMessageId":"m1"}""",
            """{"textSelectionMessageId":"  "}""",
        )) {
            val parsed = state(raw)
            assertTrue("restore produced invalid state for $raw", ChatSelectionMachine.invariantsHold(parsed))
            assertEquals(parsed, state(json(parsed)))
        }
    }

    @Test
    fun applyJsonMatchesTheTypedTransitionForEveryEvent() {
        var expected = ChatSelectionStateDto()
        val steps = listOf(
            """{"type":"setComposerOwner","id":"conv-1"}""" to setOwner("conv-1"),
            """{"type":"setDeleteSelectionMode","value":true}""" to setDelete(true),
            """{"type":"beginTextSelection","messageId":"m1"}""" to begin("m1"),
            """{"type":"dismissTextSelection","messageId":"other"}""" to dismiss("other"),
            """{"type":"dismissTextSelection","messageId":"m1"}""" to dismiss("m1"),
            """{"type":"beginTextSelection","messageId":"m2"}""" to begin("m2"),
            """{"type":"dismissTextSelection"}""" to dismiss(null),
            """{"type":"setComposerOwner","id":"   "}""" to setOwner("   "),
            """{"type":"clearComposerOwner"}""" to ChatSelectionEvent.ClearComposerOwner,
            """{"type":"setDeleteSelectionMode","value":false}""" to setDelete(false),
            """{"type":"close"}""" to ChatSelectionEvent.Close,
        )
        for ((eventJson, typed) in steps) {
            val actual = checkNotNull(applyJson(expected, eventJson)) { "well-formed event $eventJson" }
            expected = applyEvent(expected, typed)
            assertTrue(ChatSelectionMachine.invariantsHold(expected))
            assertEquals("event $eventJson", expected, actual)
            assertEquals("event $eventJson", json(expected), json(actual))
        }
        assertEquals(ChatSelectionStateDto(), expected)
    }

    // ── Strict JSON decoding (beyond the Rust suite) ─────────────────────────

    @Test
    fun strictJsonRejectsQuotedNumbersAndBooleansEverywhere() {
        // Quoted booleans: serde never coerced `"true"` for a bool field.
        for (bad in listOf(
            """{"type":"setDeleteSelectionMode","value":"true"}""",
            """{"type":"setDeleteSelectionMode","value":"false"}""",
            """{"type":"setDeleteSelectionMode","value":"1"}""",
            """{"type":"beginTextSelection","messageId":true}""",
            """{"type":"setComposerOwner","id":false}""",
        )) {
            assertNull("quoted literal accepted: $bad", ChatSelectionMachine.parseEvent(bad))
        }
        // Quoted booleans / numbers where the snapshot requires a bool are rejected.
        for (bad in listOf(
            """{"deleteSelectionMode":"true"}""",
            """{"deleteSelectionMode":"false"}""",
            """{"deleteSelectionMode":1}""",
            """{"composerOwner":1}""",
            """{"textSelectionMessageId":true}""",
        )) {
            assertThrows(ChatUiWireException::class.java) { ChatSelectionMachine.restoreStrict(bad) }
        }
        // A valid bool still works, and a numeric-looking string id stays a string id.
        assertEquals(
            ChatSelectionStateDto(deleteSelectionMode = true, composerOwner = "1"),
            state("""{"composerOwner":"1","deleteSelectionMode":true}"""),
        )
    }

    // ── Former controller tests (24, now pure JVM) ───────────────────────────

    @Test
    fun defaultDtoMatchesDefaultsAndEncodesByteForByte() {
        val dto = ChatSelectionStateDto()
        assertNull(dto.composerOwner)
        assertFalse(dto.deleteSelectionMode)
        assertNull(dto.textSelectionMessageId)

        assertEquals(DEFAULT_JSON, json(dto))
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), DEFAULT_JSON))
        // Explicit nulls decode to the same defaults as missing fields.
        assertEquals(
            dto,
            ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), "{}"),
        )
    }

    @Test
    fun populatedDtoMatchesWireShapeAndIgnoresUnknownFields() {
        val dto = ChatSelectionStateDto(composerOwner = "conv-1", deleteSelectionMode = true, textSelectionMessageId = "m1")
        assertEquals(FULL_JSON, json(dto))
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), FULL_JSON))

        // A newer producer may add fields; an older reader must still read it.
        val future =
            """{"futureField":{"nested":true},"composerOwner":"conv-1","deleteSelectionMode":true,"textSelectionMessageId":"m1","later":1}"""
        assertEquals(dto, ChatSelectionJson.decodeFromString(ChatSelectionStateDto.serializer(), future))
        // An absent id stays null; a spaced id is preserved verbatim.
        assertEquals(
            ChatSelectionStateDto(composerOwner = "  conv-2  ", deleteSelectionMode = false, textSelectionMessageId = "  m2  "),
            ChatSelectionJson.decodeFromString(
                ChatSelectionStateDto.serializer(),
                """{"composerOwner":"  conv-2  ","textSelectionMessageId":"  m2  "}""",
            ),
        )
    }

    @Test
    fun composerOwnerTokenMapsTheUnsavedNewConversationKeyWithoutSendingBlankIdsToState() {
        // ChatScreen's composerKey is `vm.currentConversationId.orEmpty()`; the
        // unsaved new conversation is keyed by "" (`DraftEntity.NewConversation`),
        // and the old composerOwner held that "" after the switch effect.
        assertNull(composerOwnerKey(null)) // unassigned — old initial null
        assertEquals("", composerOwnerKey(NewConversationComposerToken)) // new-chat key
        assertEquals("conv-uuid", composerOwnerKey("conv-uuid"))
        assertEquals("  spaced  ", composerOwnerKey("  spaced  "))

        // The state machine only ever receives a non-blank id; real ids pass through verbatim.
        assertTrue(NewConversationComposerToken.isNotBlank())
        assertEquals(NewConversationComposerToken, composerOwnerToken(""))
        assertEquals("conv-uuid", composerOwnerToken("conv-uuid"))
        assertEquals("  spaced  ", composerOwnerToken("  spaced  "))
        // The token itself must survive blank-id normalization.
        assertEquals(NewConversationComposerToken, NewConversationComposerToken.trim())

        // Round trip: every Kotlin owner key (including "") comes back unchanged.
        for (key in listOf("", "conv-1", "  3f2a-uuid  ")) {
            assertEquals(key, composerOwnerKey(composerOwnerToken(key)))
        }
    }

    @Test
    fun composerOwnerTokenRoundTripsThroughTheState() {
        ChatSelectionController().use { chat ->
            // Fresh: None → null (unassigned); no blank id is ever stored.
            assertNull(composerOwnerKey(chat.composerOwner))
            assertNull(chat.composerOwner)

            // The unsaved new conversation is stored as the reserved non-blank
            // token (the machine never sees ""), and reads back as the "" draft key.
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
        ChatSelectionController().use { chat ->
            // ChatScreen reads `val composerOwner by remember { derivedStateOf {
            // composerOwnerKey(chatSelection.composerOwner) } }` inside its draft
            // `snapshotFlow`. A plain captured `val` would go stale there; this
            // proves the derived read-only view emits when the snapshot changes
            // and stays silent for unrelated fields.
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
    fun freshControllerStartsFromDefaultAndSnapshotMatchesDto() {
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

            // The raw `close` event resets all three fields but keeps the
            // controller usable (`close()` is the lifecycle release and is
            // tested below).
            assertEquals(ChatSelectionStateDto(), chat.dispatch("""{"type":"close"}"""))
            assertEquals(DEFAULT_JSON, chat.saveJson())
            assertFalse(chat.closed)
            assertEquals("m7", chat.beginTextSelection("m7")?.textSelectionMessageId)
        }
    }

    @Test
    fun malformedEventsAreRejectedAndLeaveStateUntouched() {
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

        // Corrupt / wrong-shape restore JSON never blocks startup: starts clean.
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

        // close is idempotent.
        chat.close()
        assertTrue(chat.closed)
    }

    @Test
    fun closingOneControllerDoesNotAffectAnother() {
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
    fun saveRestoreAndSaverRoundTrip() {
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
        assertNotNull("Saver must save the snapshot", saverSaved)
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

        // `restore(null)` starts from the default.
        ChatSelectionController.restore(null).use { fresh ->
            assertEquals(ChatSelectionStateDto(), fresh.state)
            assertEquals(DEFAULT_JSON, fresh.saveJson())
        }
    }

    @Test
    fun rawDispatchMatchesSemanticHelpersAcrossTheEventSpace() {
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
            for ((eventJson, expected) in steps) {
                assertEquals("event $eventJson", expected, chat.dispatch(eventJson))
                assertEquals("event $eventJson", expected, chat.state)
                assertFalse("event $eventJson must not close the controller", chat.closed)
            }
        }
    }

    // ── MessageTextSelection facade (ChatScreen's existing API) ──────────────

    @Test
    fun facadeReadsOwnerAndStoresComposeStateWithoutOwningIt() {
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
            // Only the owning message id is tracked here; geometry/selected text
            // stay in the Kotlin object and are not serialized.
            assertEquals(ChatSelectionStateDto(null, false, "m1"), controller.state)
            assertTrue(native.selectedTexts.isEmpty())
        }
    }

    @Test
    fun facadeConditionalDismissOnlyClearsMatchingOwner() {
        ChatSelectionController().use { controller ->
            controller.setComposerOwner("conv-1")
            controller.setDeleteSelectionMode(true)
            val selection = MessageTextSelection(controller)
            val native = SelectionState()
            selection.begin("m1", native)

            // A stale callback for another message neither clears the Compose
            // state nor the recorded owner.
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
        ChatSelectionController().use { controller ->
            val selection = MessageTextSelection(controller)
            val first = SelectionState()
            val second = SelectionState()

            selection.begin("m1", first)
            assertEquals("m1", selection.messageId)
            assertSame(first, selection.nativeState)

            // Re-begin dismisses the previous selection, stores the new Compose
            // state and replaces the recorded owner.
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
        // MessageList's default parameter and the text-selection regression
        // harness construct the facade without a ChatScreen controller. This
        // creates a private, independent chat-selection controller.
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

    // ── Pure-Kotlin guarantee ────────────────────────────────────────────────

    @Test
    fun controllerWorksWithoutNativeCore() {
        // The controller no longer touches NativeCore; this is the same code
        // path as production when the native library is absent. (Every test in
        // this class already runs on the plain JVM; this is an explicit smoke
        // test of the semantic API without any native setup.)
        ChatSelectionController().use { chat ->
            assertEquals("conv-1", chat.setComposerOwner("conv-1")?.composerOwner)
            assertEquals("m1", chat.beginTextSelection("m1")?.textSelectionMessageId)
            chat.dismissTextSelection("m1")
            assertNull(chat.textSelectionMessageId)
            chat.close()
            assertTrue(chat.closed)
        }
    }
}
