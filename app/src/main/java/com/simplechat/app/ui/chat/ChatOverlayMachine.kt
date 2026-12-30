package com.simplechat.app.ui.chat

/**
 * One chat-overlay intent, ported one-for-one from the former Rust
 * `chat_ui::chat_overlays::ChatOverlayEvent` (10 events).
 */
internal sealed interface ChatOverlayEvent {
    /** Open the delete confirmation for [messageId] (blank id ignored). */
    data class ShowDelete(val messageId: String) : ChatOverlayEvent
    data object HideDelete : ChatOverlayEvent

    /** Open the AI reply edit dialog for [messageId] (blank id ignored). */
    data class ShowAiEdit(val messageId: String) : ChatOverlayEvent
    data object HideAiEdit : ChatOverlayEvent

    /** Open the favorite-folder sheet for [messageId] (blank id ignored). */
    data class ShowFavoriteSheet(val messageId: String) : ChatOverlayEvent
    data object HideFavoriteSheet : ChatOverlayEvent

    /** Open the batch-delete confirmation. */
    data object ShowPendingDeleteGroups : ChatOverlayEvent
    data object HidePendingDeleteGroups : ChatOverlayEvent

    /** Forget every target and flag (conversation change, delete lock). */
    data object Clear : ChatOverlayEvent

    /** Reset to defaults; idempotent and keeps the controller usable. */
    data object Close : ChatOverlayEvent
}

/**
 * Pure Kotlin chat dialog-target state machine (formerly
 * `chat_ui::chat_overlays`).
 *
 * Transient modal targets are not message content: each can be opened and
 * closed independently, every conversation switch and every
 * `canDeleteMessages == false` transition clears the relevant ones via the
 * existing `ChatScreen` call sites, and Compose resolves the stored ids against
 * `vm.messages` to render the dialogs. Invariants: every non-null id is
 * non-blank.
 */
internal object ChatOverlaysMachine {
    fun defaultState(): ChatOverlayStateDto = ChatOverlayStateDto()

    private fun cleanId(id: String?): String? = id?.takeIf { it.trim().isNotEmpty() }

    /** Canonicalizes blank ids to absent without changing which dialog is open. */
    fun normalized(state: ChatOverlayStateDto): ChatOverlayStateDto = state.copy(
        deleteMessageId = cleanId(state.deleteMessageId),
        aiEditMessageId = cleanId(state.aiEditMessageId),
        favoriteSheetMessageId = cleanId(state.favoriteSheetMessageId),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatOverlayStateDto, event: ChatOverlayEvent): ChatOverlayStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ChatOverlayEvent.ShowDelete ->
                cleanId(event.messageId)?.let { base.copy(deleteMessageId = it) } ?: base

            ChatOverlayEvent.HideDelete -> base.copy(deleteMessageId = null)
            is ChatOverlayEvent.ShowAiEdit ->
                cleanId(event.messageId)?.let { base.copy(aiEditMessageId = it) } ?: base

            ChatOverlayEvent.HideAiEdit -> base.copy(aiEditMessageId = null)
            is ChatOverlayEvent.ShowFavoriteSheet ->
                cleanId(event.messageId)?.let { base.copy(favoriteSheetMessageId = it) } ?: base

            ChatOverlayEvent.HideFavoriteSheet -> base.copy(favoriteSheetMessageId = null)
            ChatOverlayEvent.ShowPendingDeleteGroups -> base.copy(pendingDeleteGroups = true)
            ChatOverlayEvent.HidePendingDeleteGroups -> base.copy(pendingDeleteGroups = false)
            ChatOverlayEvent.Clear, ChatOverlayEvent.Close -> defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON (`{"type":"...", ...}`). A missing `messageId` on a
     * `show*` event is a valid blank id; `null`/number/array/boolean ids and
     * unknown event types are rejected. Unknown fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatOverlayEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "showDelete" -> ChatOverlayEvent.ShowDelete(obj.optionalChatStringDefaultEmpty("messageId"))
            "hideDelete" -> ChatOverlayEvent.HideDelete
            "showAiEdit" -> ChatOverlayEvent.ShowAiEdit(obj.optionalChatStringDefaultEmpty("messageId"))
            "hideAiEdit" -> ChatOverlayEvent.HideAiEdit
            "showFavoriteSheet" ->
                ChatOverlayEvent.ShowFavoriteSheet(obj.optionalChatStringDefaultEmpty("messageId"))

            "hideFavoriteSheet" -> ChatOverlayEvent.HideFavoriteSheet
            "showPendingDeleteGroups" -> ChatOverlayEvent.ShowPendingDeleteGroups
            "hidePendingDeleteGroups" -> ChatOverlayEvent.HidePendingDeleteGroups
            "clear" -> ChatOverlayEvent.Clear
            "close" -> ChatOverlayEvent.Close
            else -> throw ChatWireException("unknown chat overlay event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored and blank ids are dropped.
     */
    fun restore(savedJson: String?): ChatOverlayStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            normalized(
                ChatOverlayStateDto(
                    deleteMessageId = obj.optionalChatStringOrNull("deleteMessageId"),
                    aiEditMessageId = obj.optionalChatStringOrNull("aiEditMessageId"),
                    favoriteSheetMessageId = obj.optionalChatStringOrNull("favoriteSheetMessageId"),
                    pendingDeleteGroups = obj.optionalChatBoolean("pendingDeleteGroups"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: every present target id is non-blank. */
    fun invariantsHold(state: ChatOverlayStateDto): Boolean = listOf(
        state.deleteMessageId,
        state.aiEditMessageId,
        state.favoriteSheetMessageId,
    ).all { id -> id == null || id.trim().isNotEmpty() }
}
