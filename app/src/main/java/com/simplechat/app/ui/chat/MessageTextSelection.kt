package com.simplechat.app.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Screen-level text-selection owner.
 *
 * The state machine part — *which* message id owns the active selection — lives
 * in Rust (`chat_ui::chat_selection::ChatSelectionState.textSelectionMessageId`)
 * and is read/written through the shared [ChatSelectionController]. This
 * facade keeps only the Compose [SelectionState] (`nativeState`: selection
 * geometry, anchors, handles and the selected text), which cannot cross the
 * bridge and is still cleared synchronously here:
 *
 * - [messageId] / [isActive] read the Rust snapshot ([ChatSelectionController]),
 *   so composition and `snapshotFlow` observe changes;
 * - [begin] first clears the previous selection exactly like the old
 *   `dismiss()` did (`nativeState?.clear()`, `nativeState = null`), then stores
 *   the new Compose state and sends `beginTextSelection{messageId}`;
 * - [dismiss] clears `nativeState` and sends an unconditional
 *   `dismissTextSelection`;
 * - `dismiss(messageId)` clears only when the Rust owner equals `messageId`
 *   (old `if (this.messageId == messageId) dismiss()`), so a stale callback
 *   cannot dismiss a newer selection.
 *
 * ChatScreen creates one shared `ChatSelectionController` for both
 * [composerOwner][ChatSelectionController.composerOwner] and this facade and
 * passes it in, so `remember(chatSelection) { MessageTextSelection(chatSelection) }`.
 * The no-arg constructor exists for the `MessageList` default parameter and
 * the text-selection regression harness, which construct the facade without a
 * ChatScreen; it creates a private controller. Callers that own the controller
 * release it with [ChatSelectionController.close]; the no-arg fallback leaves
 * its handle to process exit (only preview/test paths use it).
 */
@Stable
class MessageTextSelection(private val controller: ChatSelectionController) {
    /**
     * Compatibility constructor for callers without a ChatScreen-level
     * controller (`MessageList`'s default parameter, the text-selection
     * regression harness). Creates a private controller; prefer passing the
     * shared one in production.
     */
    constructor() : this(ChatSelectionController())

    /** Message whose text selection is active, or `null` when there is none. */
    val messageId: String? get() = controller.textSelectionMessageId

    val isActive: Boolean get() = controller.textSelectionMessageId != null

    internal var nativeState: SelectionState? = null
        private set

    internal fun begin(messageId: String, state: SelectionState) {
        // Old `begin`: dismiss the previous selection (clearing both the native
        // anchors and the Rust owner), then remember the Compose state and the
        // new owning message id.
        dismiss()
        nativeState = state
        controller.beginTextSelection(messageId)
    }

    fun dismiss() {
        nativeState?.clear()
        nativeState = null
        controller.dismissTextSelection()
    }

    internal fun dismiss(messageId: String) {
        if (controller.textSelectionMessageId == messageId) dismiss()
    }
}

/**
 * Observe before children, but only consume the UP of a completed short tap. DOWN and
 * movement must reach native selection/scroll handlers. Distance is measured from DOWN,
 * not from the previous frame: many small moves are still a drag. Handle/toolbar popups
 * have their own pointer stream and are deliberately left to Compose.
 */
internal fun Modifier.dismissMessageSelectionOnTap(selection: MessageTextSelection): Modifier =
    pointerInput(selection) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val selectedId = selection.messageId ?: return@awaitEachGesture
            var dragged = false
            var multiplePointers = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) multiplePointers = true
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    dragged = true
                }
                if (change.changedToUpIgnoreConsumed()) {
                    if (!dragged && !multiplePointers &&
                        change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                    ) {
                        change.consume()
                        selection.dismiss(selectedId)
                    }
                    break
                }
            }
        }
    }

internal val LocalShareExcerpt = staticCompositionLocalOf<((String) -> Unit)?> { null }
