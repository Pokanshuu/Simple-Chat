package com.simplechat.app.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** Snapshot of the page-level open-row context-menu target (formerly `chat_ui::row_menu_state`). */
@Serializable
data class RowMenuStateDto(
    val openTarget: String? = null,
)

/** JSON dialect of saved snapshots (camelCase, explicit null, unknown keys ignored). */
internal val RowMenuStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the page-level open-row menu target (formerly
 * Rust `chat_ui::row_menu_state`, the 39th stateful UI registry).
 *
 * One holder per list/sheet page identifies which row's context menu is open;
 * rows call [isOpen] with their stable key and [open]/[dismiss] on interaction.
 * This replaces one Compose `remember { menuOpen }` per row without creating a
 * state holder per row while scrolling. The pure state machine lives in
 * [RowMenuStateMachine.kt] ([RowMenuEvent], [apply], [normalized]); menu
 * layout, press position, animation, callbacks and rendering stay Compose.
 *
 * ### Lifecycle
 * Create with `remember { RowMenuStateController() }` and release it from a
 * `DisposableEffect` via [close] (the former native handle lifecycle is gone;
 * closing now just marks the holder closed and clears the snapshot to the
 * default, exactly like the former handle release). [saveJson] / [restore] /
 * [saver] keep the `rememberSaveable` snapshot semantics. Corrupt or
 * incompatible restore JSON is not an error: the controller starts from the
 * defaults.
 */
class RowMenuStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] has been called; never reused. */
    private var closedFlag = false

    /** Latest immutable snapshot. */
    var state: RowMenuStateDto by mutableStateOf(restoreRowMenuState(restoreJson))
        private set

    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    val openTarget: String? get() = state.openTarget

    /** True while [target]'s row is the one whose menu is open. */
    fun isOpen(target: String): Boolean = state.isOpen(target)

    /**
     * Applies one JSON event (`{"type":"..."}`, see [RowMenuEvent]).
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event is rejected (malformed JSON, unknown `type`, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): RowMenuStateDto? = synchronized(lock) {
        if (closedFlag) {
            null
        } else {
            val event = parseRowMenuEvent(eventJson)
            if (event == null) null else publishLocked(state.apply(event))
        }
    }

    /** Open [target]'s menu (replaces any other row's open target; blank clears). */
    fun open(target: String): RowMenuStateDto? = dispatchEvent(RowMenuEvent.Open(target))

    /** Dismiss/select closed the open menu (no row open). */
    fun dismiss(): RowMenuStateDto? = dispatchEvent(RowMenuEvent.Close)

    fun reset(): RowMenuStateDto? = dispatchEvent(RowMenuEvent.Reset)

    /** Snapshot to persist (for example in `rememberSaveable`). */
    fun saveJson(): String = synchronized(lock) {
        RowMenuStateJson.encodeToString(RowMenuStateDto.serializer(), state)
    }

    /** Releases this holder. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = RowMenuStateDto()
        }
    }

    private fun dispatchEvent(event: RowMenuEvent): RowMenuStateDto? = synchronized(lock) {
        if (closedFlag) null else publishLocked(state.apply(event))
    }

    private fun publishLocked(next: RowMenuStateDto): RowMenuStateDto {
        state = next
        return next
    }

    companion object {
        fun restore(savedJson: String?): RowMenuStateController = RowMenuStateController(savedJson)

        val saver: Saver<RowMenuStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { RowMenuStateController.restore(it) },
        )

        private fun restoreRowMenuState(savedJson: String?): RowMenuStateDto =
            if (savedJson == null) RowMenuStateDto() else decodeRowMenuState(savedJson) ?: RowMenuStateDto()
    }
}
