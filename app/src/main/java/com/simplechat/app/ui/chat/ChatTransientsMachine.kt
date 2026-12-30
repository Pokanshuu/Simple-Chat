package com.simplechat.app.ui.chat

/**
 * One chat-screen transient intent, ported one-for-one from the former Rust
 * `chat_ui::chat_transients::ChatTransientEvent` (8 events).
 */
internal sealed interface ChatTransientEvent {
    /** Record which composer owns the pending photo-picker result (blank clears). */
    data class BeginReferencePick(val owner: String) : ChatTransientEvent
    data object FinishReferencePick : ChatTransientEvent

    /** Show a conversation-export result/error hint (blank clears). */
    data class ShowExportHint(val message: String) : ChatTransientEvent
    data object ClearExportHint : ChatTransientEvent
    data object OpenWallpaperEditor : ChatTransientEvent
    data object CloseWallpaperEditor : ChatTransientEvent
    data object Reset : ChatTransientEvent
    data object Close : ChatTransientEvent
}

/**
 * Pure Kotlin chat transient targets/feedback state machine (formerly
 * `chat_ui::chat_transients`).
 *
 * The image-reference picker owner, conversation export hint and wallpaper
 * editor visibility are stored here. The picker launcher, reference image
 * list, export file I/O, wallpaper editor UI and labels stay with
 * Compose/view-model. The controller is kept through `rememberSaveable` so
 * `referencePickerOwner` survives Activity recreation; `wallpaperEditorOpen`
 * is still closed by the existing Compose call site on conversation change.
 */
internal object ChatTransientsMachine {
    fun defaultState(): ChatTransientsStateDto = ChatTransientsStateDto()

    private fun clean(value: String?): String? = value?.takeIf { it.trim().isNotEmpty() }

    /** Canonicalizes blank strings to absent without changing other fields. */
    fun normalized(state: ChatTransientsStateDto): ChatTransientsStateDto = state.copy(
        referencePickerOwner = clean(state.referencePickerOwner),
        exportHint = clean(state.exportHint),
    )

    /** Pure transition: returns the state after [event] without mutating [current]. */
    fun apply(current: ChatTransientsStateDto, event: ChatTransientEvent): ChatTransientsStateDto {
        val base = normalized(current)
        val next = when (event) {
            is ChatTransientEvent.BeginReferencePick -> base.copy(referencePickerOwner = clean(event.owner))
            ChatTransientEvent.FinishReferencePick -> base.copy(referencePickerOwner = null)
            is ChatTransientEvent.ShowExportHint -> base.copy(exportHint = clean(event.message))
            ChatTransientEvent.ClearExportHint -> base.copy(exportHint = null)
            ChatTransientEvent.OpenWallpaperEditor -> base.copy(wallpaperEditorOpen = true)
            ChatTransientEvent.CloseWallpaperEditor -> base.copy(wallpaperEditorOpen = false)
            ChatTransientEvent.Reset, ChatTransientEvent.Close -> defaultState()
        }
        return normalized(next)
    }

    /**
     * Parses one event JSON (`{"type":"...", ...}`). `beginReferencePick`
     * requires a string `owner`; `showExportHint` requires a string `message`;
     * missing/`null`/non-string fields and unknown event types are rejected.
     * Unknown fields are ignored.
     */
    fun parseEvent(eventJson: String): ChatTransientEvent? = try {
        val obj = parseChatJsonObject(eventJson)
        when (val type = obj.requiredChatString("type")) {
            "beginReferencePick" -> ChatTransientEvent.BeginReferencePick(obj.requiredChatString("owner"))
            "finishReferencePick" -> ChatTransientEvent.FinishReferencePick
            "showExportHint" -> ChatTransientEvent.ShowExportHint(obj.requiredChatString("message"))
            "clearExportHint" -> ChatTransientEvent.ClearExportHint
            "openWallpaperEditor" -> ChatTransientEvent.OpenWallpaperEditor
            "closeWallpaperEditor" -> ChatTransientEvent.CloseWallpaperEditor
            "reset" -> ChatTransientEvent.Reset
            "close" -> ChatTransientEvent.Close
            else -> throw ChatWireException("unknown chat transient event type '$type'")
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Parses and normalizes a saved snapshot. Null, blank, malformed/non-object
     * JSON and wrong field types fall back to defaults; unknown fields are
     * ignored and blank strings are dropped.
     */
    fun restore(savedJson: String?): ChatTransientsStateDto {
        if (savedJson == null || savedJson.trim().isEmpty()) return defaultState()
        return try {
            val obj = parseChatJsonObject(savedJson)
            normalized(
                ChatTransientsStateDto(
                    referencePickerOwner = obj.optionalChatStringOrNull("referencePickerOwner"),
                    exportHint = obj.optionalChatStringOrNull("exportHint"),
                    wallpaperEditorOpen = obj.optionalChatBoolean("wallpaperEditorOpen"),
                ),
            )
        } catch (_: Exception) {
            defaultState()
        }
    }

    /** Invariants: every present string is non-blank. */
    fun invariantsHold(state: ChatTransientsStateDto): Boolean = listOf(
        state.referencePickerOwner,
        state.exportHint,
    ).all { value -> value == null || value.trim().isNotEmpty() }
}
