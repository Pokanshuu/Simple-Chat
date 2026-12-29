package com.simplechat.app.ui.chat

import androidx.compose.runtime.mutableStateListOf

/**
 * Compose-facing **display buffer** for the active path.
 *
 * This replaces the old `ChatMessagesStateController` (Rust
 * `chat_ui::chat_messages_state`): it owns no canonical state and performs no
 * JSON round-trip. During a streaming turn the canonical message/turn state
 * lives in `ConversationRuntime`; the buffer is only mutated in place from
 * `MessageDelta` events and replaced from `MessageCommitted` / `Resync`
 * snapshots (see [ConversationDisplayProjector]). Non-streaming path changes
 * (open / edit / delete / fork / switch) still flow through Room and rebuild
 * this buffer exactly like before; the runtime is reloaded from the path at the
 * start of the next turn.
 */
internal class ConversationMirror {
    private val items = mutableStateListOf<UiMessage>()

    /** Read-only view for Compose; callers cannot mutate the root list. */
    val messages: List<UiMessage> get() = items

    fun replaceAll(values: List<UiMessage>) {
        items.clear()
        items.addAll(values)
    }

    fun append(message: UiMessage) {
        items.add(message)
    }

    /** Replace the last row with [id]; no-op when the row is not on the path. */
    fun replace(id: String, message: UiMessage) {
        val index = items.indexOfLast { it.id == id }
        if (index >= 0) items[index] = message
    }

    fun clear() {
        items.clear()
    }
}
