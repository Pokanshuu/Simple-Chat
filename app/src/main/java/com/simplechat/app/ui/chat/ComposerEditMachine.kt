package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonObject

/**
 * One composer-edit intent, ported one-for-one from the former Rust
 * `chat_ui::composer_edit::ComposerEditEvent`.
 */
internal sealed interface ComposerEditEvent {
    /**
     * Start/retarget the active edit (old `beginUserEdit`). [currentInput] is
     * remembered as the pre-edit draft only when no edit is active; [text] is
     * the editing body captured at this boundary. A blank [messageId] is ignored.
     */
    data class Begin(
        val messageId: String,
        val text: String = "",
        val currentInput: String = "",
    ) : ComposerEditEvent

    /** End the active edit (old `cancelEdit`); saved per-conversation drafts stay. */
    data object Cancel : ComposerEditEvent

    /**
     * Save the active edit (with the current editing [text]) under composer
     * [key] on conversation switch, or remove a stale saved draft when no edit
     * is active. `""` is the valid key of the unsaved new conversation.
     */
    data class Park(val key: String = "", val text: String = "") : ComposerEditEvent

    /** Move the saved draft for [key] back to active and remove it from drafts. */
    data class Resume(val key: String = "") : ComposerEditEvent

    /** Reset active edit and every saved draft. */
    data object Close : ComposerEditEvent
}

/**
 * Pure Kotlin composer edit-session state machine (formerly
 * `chat_ui::composer_edit`).
 *
 * `active` is the edit session for the conversation currently owning the
 * composer; `drafts` maps a composer key (conversation id, or `""` for the
 * unsaved new conversation) to an edit session parked when the user switched
 * away. Drafts are kept sorted by key (matching the former Rust `BTreeMap`
 * wire order). The draft map's keys may be empty; session values always have a
 * non-blank `messageId`.
 *
 * The target `UiMessage` object, composer `TextFieldState` buffer, attachments,
 * focus/IME and `saveDraft`/`loadDraft` stay in Compose/Kotlin; this machine
 * records the edit text only at the explicit begin/park boundaries.
 */

private fun EditSessionDto.isValidSession(): Boolean = messageId.trim().isNotEmpty()

/** Drops sessions with blank message ids and keeps drafts sorted by composer key. */
internal fun ComposerEditStateDto.normalized(): ComposerEditStateDto {
    val nextDrafts = sortedMapOf<String, EditSessionDto>()
    for ((key, session) in drafts) {
        if (session.isValidSession()) nextDrafts[key] = session
    }
    return ComposerEditStateDto(
        active = active?.takeIf { it.isValidSession() },
        drafts = nextDrafts,
    )
}

/** Invariant: every present session has a non-blank message id. */
internal fun ComposerEditStateDto.invariantsHold(): Boolean =
    (active == null || active.isValidSession()) && drafts.values.all { it.isValidSession() }

/** Pure transition: returns the state after [event] without mutating [this]. */
internal fun ComposerEditStateDto.apply(event: ComposerEditEvent): ComposerEditStateDto {
    val base = normalized()
    val next = when (event) {
        is ComposerEditEvent.Begin -> {
            if (event.messageId.trim().isEmpty()) return base
            val previousDraft = base.active?.previousDraft ?: event.currentInput
            base.copy(
                active = EditSessionDto(
                    messageId = event.messageId,
                    previousDraft = previousDraft,
                    text = event.text,
                ),
            )
        }

        ComposerEditEvent.Cancel -> base.copy(active = null)
        is ComposerEditEvent.Park -> {
            val drafts = sortedMapOf<String, EditSessionDto>()
            drafts.putAll(base.drafts)
            val activeSession = base.active
            if (activeSession != null) {
                drafts[event.key] = activeSession.copy(text = event.text)
                base.copy(active = null, drafts = drafts)
            } else {
                drafts.remove(event.key)
                base.copy(drafts = drafts)
            }
        }

        is ComposerEditEvent.Resume -> {
            val drafts = sortedMapOf<String, EditSessionDto>()
            drafts.putAll(base.drafts)
            val resumed = drafts.remove(event.key)
            base.copy(active = resumed, drafts = drafts)
        }

        ComposerEditEvent.Close -> return ComposerEditStateDto()
    }
    return next.normalized()
}

private fun decodeEditSessionDto(obj: JsonObject): EditSessionDto = EditSessionDto(
    messageId = obj.composerStringOrEmpty("messageId"),
    previousDraft = obj.composerStringOrEmpty("previousDraft"),
    text = obj.composerStringOrEmpty("text"),
)

/**
 * Parses one event JSON (`{"type":"begin"|"cancel"|"park"|"resume"|"close", ...}`).
 * `begin` requires a string `messageId`; `text`/`currentInput`/`key` default to
 * `""` when omitted. Unknown fields are ignored. Malformed JSON, wrong types,
 * missing required fields and unknown event types return `null`.
 */
internal fun parseComposerEditEvent(eventJson: String): ComposerEditEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "begin" -> ComposerEditEvent.Begin(
            messageId = obj.composerString("messageId"),
            text = obj.composerStringOrEmpty("text"),
            currentInput = obj.composerStringOrEmpty("currentInput"),
        )

        "cancel" -> ComposerEditEvent.Cancel
        "park" -> ComposerEditEvent.Park(
            key = obj.composerStringOrEmpty("key"),
            text = obj.composerStringOrEmpty("text"),
        )

        "resume" -> ComposerEditEvent.Resume(key = obj.composerStringOrEmpty("key"))
        "close" -> ComposerEditEvent.Close
        else -> throw ComposerWireException("unknown composer edit event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots, wrong `active`/`drafts` shapes and wrong session field
 * types return `null`. Unknown fields are ignored, missing fields default and
 * blank-message sessions are dropped by [normalized]. Non-blank ids and text
 * are kept verbatim (never trimmed); draft map keys are kept verbatim.
 */
internal fun decodeComposerEditState(savedJson: String?): ComposerEditStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return ComposerEditStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        val active = obj.composerObjectOrNull("active")?.let(::decodeEditSessionDto)
        val drafts = sortedMapOf<String, EditSessionDto>()
        for ((key, session) in obj.composerObjectMap("drafts")) {
            drafts[key] = decodeEditSessionDto(session)
        }
        ComposerEditStateDto(active = active, drafts = drafts).normalized()
    } catch (_: Exception) {
        null
    }
}
