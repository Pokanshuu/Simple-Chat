package com.simplechat.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Wire DTO for the single active history-drawer dialog
 * (`chat_ui::history_overlays::HistoryOverlay`):
 * - `kind = "rename"` / `"delete"` with a non-blank [conversationId];
 * - `kind = "confirmBatchDelete"` with no target id.
 */
@Serializable
data class HistoryOverlayDto(
    val kind: String = "",
    val conversationId: String? = null,
)

/** Immutable snapshot owned by Rust. Default wire shape: `{"active":null}`. */
@Serializable
data class HistoryOverlayStateDto(
    val active: HistoryOverlayDto? = null,
)

/** JSON dialect shared with Rust (omit absent ids, forward-compatible reads). */
internal val HistoryOverlayJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust history-drawer modal target state
 * (`chat_ui::history_overlays`), the 15th independent Rust UI state registry.
 *
 * `RootScreen` used to keep three independent Compose fields
 * (`renameTarget`, `deleteTarget`, `confirmBatchDelete`) that together encoded
 * one mutually exclusive dialog intent. The state machine now lives in Rust:
 * this controller owns one native handle, forwards intents as JSON events and
 * publishes the returned snapshot. It keeps no second Kotlin state machine.
 *
 * Events (see `chat_ui::history_overlays::HistoryOverlayEvent`):
 * - [openRename] / [openDelete] — open the dialog for a conversation id,
 *   replacing any currently active dialog; a blank id is ignored by Rust.
 * - [openBatchDelete] — open the batch-delete confirmation.
 * - [dismiss] — close the active dialog.
 * - [reset] — return to defaults while keeping the handle usable.
 *
 * Compose still resolves the conversation id against the current conversation
 * list, renders the dialog and performs the rename/delete side effects.
 */
class HistoryOverlayController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: HistoryOverlayStateDto by mutableStateOf(HistoryOverlayStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "HistoryOverlayController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The history overlay state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.historyOverlayNew(restoreJson)
        check(created != 0L) {
            "NativeCore.historyOverlayNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.historyOverlaySnapshot(created)
                ?: error("NativeCore.historyOverlaySnapshot returned null for a fresh handle")
            state = HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.historyOverlayFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** The active dialog, or `null` when no history dialog is open. */
    val active: HistoryOverlayDto? get() = state.active

    /** Conversation id whose rename dialog is open, or `null`. */
    val renameConversationId: String?
        get() = active?.takeIf { it.kind == "rename" }?.conversationId

    /** Conversation id whose delete confirmation is open, or `null`. */
    val deleteConversationId: String?
        get() = active?.takeIf { it.kind == "delete" }?.conversationId

    /** Whether the batch-delete confirmation is open. */
    val confirmBatchDelete: Boolean get() = active?.kind == "confirmBatchDelete"

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): HistoryOverlayStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.historyOverlayDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = HistoryOverlayJson.decodeFromString(HistoryOverlayStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.historyOverlaySnapshot(current) else null
        snapshot ?: HistoryOverlayJson.encodeToString(HistoryOverlayStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = HistoryOverlayStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.historyOverlayFree(current)
        }
    }

    /** Open the rename dialog for [conversationId]; Rust ignores blank ids. */
    fun openRename(conversationId: String): HistoryOverlayStateDto? = dispatch(
        buildJsonObject {
            put("type", "rename")
            put("conversationId", conversationId)
        }.toString(),
    )

    /** Open the single-conversation delete confirmation; Rust ignores blank ids. */
    fun openDelete(conversationId: String): HistoryOverlayStateDto? = dispatch(
        buildJsonObject {
            put("type", "delete")
            put("conversationId", conversationId)
        }.toString(),
    )

    /** Open the batch-delete confirmation (replaces any active dialog). */
    fun openBatchDelete(): HistoryOverlayStateDto? = dispatch("""{"type":"confirmBatchDelete"}""")

    /** Close whichever history dialog is active. */
    fun dismiss(): HistoryOverlayStateDto? = dispatch("""{"type":"dismiss"}""")

    /** Return to defaults while keeping the handle usable. */
    fun reset(): HistoryOverlayStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        fun restore(savedJson: String?): HistoryOverlayController = HistoryOverlayController(savedJson)

        val saver: Saver<HistoryOverlayController, String> = Saver(
            save = { it.saveJson() },
            restore = { HistoryOverlayController.restore(it) },
        )
    }
}
