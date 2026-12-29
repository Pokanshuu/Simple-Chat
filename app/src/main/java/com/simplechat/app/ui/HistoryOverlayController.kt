package com.simplechat.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Snapshot of the single active history-drawer dialog
 * (formerly `chat_ui::history_overlays::HistoryOverlay`):
 * - `kind = "rename"` / `"delete"` with a non-blank [conversationId];
 * - `kind = "confirmBatchDelete"` with no target id.
 */
@Serializable
data class HistoryOverlayDto(
    val kind: String = "",
    val conversationId: String? = null,
)

/** Immutable snapshot of the history-drawer modal target state (at most one active dialog). */
@Serializable
data class HistoryOverlayStateDto(
    val active: HistoryOverlayDto? = null,
)

/**
 * JSON dialect of saved snapshots. Absent ids are omitted (`explicitNulls =
 * false`), so encoding the empty DTO directly yields `{}` and a batch
 * confirmation yields `{"active":{"kind":"confirmBatchDelete"}}`; both `{}`
 * and the former Rust default `{"active":null}` decode to the default
 * snapshot. ([HistoryOverlayController.saveJson] emits the canonical
 * `{"active":null}` for the empty state.) `ignoreUnknownKeys` keeps old/new
 * snapshots readable.
 */
internal val HistoryOverlayJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

private const val KIND_RENAME = "rename"
private const val KIND_DELETE = "delete"
private const val KIND_CONFIRM_BATCH_DELETE = "confirmBatchDelete"

/**
 * Canonical default saved snapshot, byte-identical to the former Rust
 * `HistoryOverlayState::to_json` (`{"active":null}`). [HistoryOverlayJson]
 * omits nulls, so [HistoryOverlayController.saveJson] emits this literal for
 * the empty state while still accepting `{}` on restore.
 */
private const val DEFAULT_SAVED_JSON = """{"active":null}"""

/** One history-overlay intent (formerly `chat_ui::history_overlays::HistoryOverlayEvent`). */
internal sealed interface HistoryOverlayEvent {
    /** Open rename for [conversationId] (blank id ignored). */
    data class Rename(val conversationId: String = "") : HistoryOverlayEvent

    /** Open single delete confirmation for [conversationId] (blank id ignored). */
    data class Delete(val conversationId: String = "") : HistoryOverlayEvent

    /** Open the batch-delete confirmation, replacing any active dialog. */
    data object ConfirmBatchDelete : HistoryOverlayEvent

    /** Close the active dialog. */
    data object Dismiss : HistoryOverlayEvent

    /** Reset to defaults (the former `close` event). */
    data object Close : HistoryOverlayEvent
}

/**
 * Pure transition, ported one-for-one from the former Rust
 * `HistoryOverlayState::apply`: the current snapshot is normalized first, the
 * event is applied, and the result is normalized again. Blank ids are ignored
 * without dismissing or replacing an already-open dialog; non-blank ids are
 * kept verbatim (not trimmed).
 */
internal fun HistoryOverlayStateDto.apply(event: HistoryOverlayEvent): HistoryOverlayStateDto {
    val next = normalized()
    val result = when (event) {
        is HistoryOverlayEvent.Rename -> if (event.conversationId.isNotBlank()) {
            next.copy(active = HistoryOverlayDto(kind = KIND_RENAME, conversationId = event.conversationId))
        } else {
            next
        }
        is HistoryOverlayEvent.Delete -> if (event.conversationId.isNotBlank()) {
            next.copy(active = HistoryOverlayDto(kind = KIND_DELETE, conversationId = event.conversationId))
        } else {
            next
        }
        HistoryOverlayEvent.ConfirmBatchDelete ->
            next.copy(active = HistoryOverlayDto(kind = KIND_CONFIRM_BATCH_DELETE))
        HistoryOverlayEvent.Dismiss -> next.copy(active = null)
        HistoryOverlayEvent.Close -> HistoryOverlayStateDto()
    }
    return result.normalized()
}

/**
 * Canonicalizes the snapshot: unknown kinds and rename/delete targets with a
 * missing or blank id are dropped (the dialog cannot resolve to a row), and a
 * batch confirmation carries no conversation id.
 */
internal fun HistoryOverlayStateDto.normalized(): HistoryOverlayStateDto {
    val current = active ?: return this
    val canonical = when (current.kind) {
        KIND_RENAME, KIND_DELETE -> current.takeIf { it.isValid() }
        KIND_CONFIRM_BATCH_DELETE -> HistoryOverlayDto(kind = KIND_CONFIRM_BATCH_DELETE, conversationId = null)
        else -> null
    }
    return copy(active = canonical)
}

/** Whether this overlay is a well-formed target (non-blank id for rename/delete). */
internal fun HistoryOverlayDto.isValid(): Boolean = when (kind) {
    KIND_RENAME, KIND_DELETE -> !conversationId.isNullOrBlank()
    KIND_CONFIRM_BATCH_DELETE -> true
    else -> false
}

/** Invariants: a single active overlay, with non-blank ids for rename/delete. */
internal fun HistoryOverlayStateDto.invariantsHold(): Boolean = active?.isValid() ?: true

/**
 * Decodes a saved snapshot. `null`, blank input, malformed/non-object JSON and
 * wrong field types fall back to the defaults (the former bridge swallowed
 * restore errors the same way); a valid snapshot is normalized so blank ids,
 * unknown kinds and stray ids on a batch confirmation are dropped.
 */
private fun restoreHistoryOverlayState(savedJson: String?): HistoryOverlayStateDto {
    if (savedJson == null || savedJson.trim().isEmpty()) return HistoryOverlayStateDto()
    return try {
        HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), savedJson).normalized()
    } catch (_: Exception) {
        HistoryOverlayStateDto()
    }
}

/**
 * Compose-facing holder for the history-drawer modal target state.
 *
 * `RootScreen` used to keep three independent Compose fields (`renameTarget`,
 * `deleteTarget`, `confirmBatchDelete`) that together encoded one mutually
 * exclusive dialog intent. That state machine now lives in Kotlin
 * ([HistoryOverlayEvent], [apply], [normalized]) and this controller is a plain
 * state holder: one immutable [HistoryOverlayStateDto] in a Compose
 * `mutableStateOf`, each semantic call applies the pure transition and
 * publishes the result. It keeps no native handle and is no longer
 * [java.io.Closeable]; there is nothing to release.
 *
 * Events:
 * - [openRename] / [openDelete] — open the dialog for a conversation id,
 *   replacing any currently active dialog; a blank id is ignored.
 * - [openBatchDelete] — open the batch-delete confirmation, replacing any
 *   active dialog.
 * - [dismiss] — close the active dialog.
 * - [reset] — return to defaults.
 *
 * Compose still resolves the conversation id against the current conversation
 * list, renders the dialog and performs the rename/delete side effects; when
 * the target conversation disappears from the list, RootScreen calls [dismiss].
 *
 * ### Lifecycle
 * Create with `rememberSaveable(saver = HistoryOverlayController.saver)` (or
 * `remember` for a non-saved lifetime). Corrupt or incompatible restore JSON is
 * not an error: the controller starts from the defaults.
 */
class HistoryOverlayController(restoreJson: String? = null) {
    /** Latest immutable snapshot. */
    var state: HistoryOverlayStateDto by mutableStateOf(restoreHistoryOverlayState(restoreJson))
        private set

    /** The active dialog, or `null` when no history dialog is open. */
    val active: HistoryOverlayDto? get() = state.active

    /** Conversation id whose rename dialog is open, or `null`. */
    val renameConversationId: String?
        get() = active?.takeIf { it.kind == KIND_RENAME }?.conversationId

    /** Conversation id whose delete confirmation is open, or `null`. */
    val deleteConversationId: String?
        get() = active?.takeIf { it.kind == KIND_DELETE }?.conversationId

    /** Whether the batch-delete confirmation is open. */
    val confirmBatchDelete: Boolean get() = active?.kind == KIND_CONFIRM_BATCH_DELETE

    /** Applies one typed event and publishes the resulting snapshot. */
    internal fun dispatch(event: HistoryOverlayEvent): HistoryOverlayStateDto {
        val next = state.apply(event)
        state = next
        return next
    }

    /** Open the rename dialog for [conversationId]; blank ids are ignored. */
    fun openRename(conversationId: String): HistoryOverlayStateDto =
        dispatch(HistoryOverlayEvent.Rename(conversationId))

    /** Open the single-conversation delete confirmation; blank ids are ignored. */
    fun openDelete(conversationId: String): HistoryOverlayStateDto =
        dispatch(HistoryOverlayEvent.Delete(conversationId))

    /** Open the batch-delete confirmation (replaces any active dialog). */
    fun openBatchDelete(): HistoryOverlayStateDto = dispatch(HistoryOverlayEvent.ConfirmBatchDelete)

    /** Close whichever history dialog is active. */
    fun dismiss(): HistoryOverlayStateDto = dispatch(HistoryOverlayEvent.Dismiss)

    /** Return to defaults. */
    fun reset(): HistoryOverlayStateDto = dispatch(HistoryOverlayEvent.Close)

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Round-trips
     * through [restore]: the empty state encodes as the canonical
     * `{"active":null}`, any active target with the JSON dialect documented in
     * [HistoryOverlayJson].
     */
    fun saveJson(): String = if (state.active == null) {
        DEFAULT_SAVED_JSON
    } else {
        HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), state)
    }

    companion object {
        /** Restores a controller from [saveJson] output; null, blank or corrupt JSON starts from defaults. */
        fun restore(savedJson: String?): HistoryOverlayController = HistoryOverlayController(savedJson)

        val saver: Saver<HistoryOverlayController, String> = Saver(
            save = { it.saveJson() },
            restore = { HistoryOverlayController.restore(it) },
        )
    }
}
