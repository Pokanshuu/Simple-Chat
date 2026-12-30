package com.simplechat.app.ui.chat

/**
 * Wire-level image mode of share images (`long` single image or `pages`
 * split images). The app-facing enum remains `ShareImageMode`.
 */
internal enum class ShareImageModeWire(val wire: String) {
    LONG("long"),
    PAGES("pages");

    companion object {
        fun fromWire(wire: String): ShareImageModeWire? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One message-share tools intent, ported one-for-one from the former Rust
 * `chat_ui::message_share_tools::MessageShareToolsEvent` (10 events).
 */
internal sealed interface MessageShareToolsEvent {
    data object BeginExport : MessageShareToolsEvent
    data object FinishExport : MessageShareToolsEvent
    data class SetHint(val message: String) : MessageShareToolsEvent
    data class ShowPreview(val generatedWallpaper: Boolean) : MessageShareToolsEvent
    data object ClosePreview : MessageShareToolsEvent
    data class SetImageMode(val mode: ShareImageModeWire) : MessageShareToolsEvent
    data class SetHideBranding(val value: Boolean) : MessageShareToolsEvent
    data class SetPersonalizedChoice(val value: Boolean?) : MessageShareToolsEvent
    data object Reset : MessageShareToolsEvent
    data object Close : MessageShareToolsEvent
}

/**
 * Pure Kotlin message-share workflow state machine (formerly
 * `chat_ui::message_share_tools`).
 *
 * Owns `busy`, `hint`, `preview`, `generatedWallpaper`, `imageMode`,
 * `hideBranding` and `personalizedChoice` (`null` = follow the stored
 * setting). The actual copy/share/save/export I/O, temporary file assets
 * (`markdownFile`, `images`, `imageDocument`), SAF launchers, style resolution
 * and rendering remain with Compose and the share helpers.
 */

/** Blank hints are cleared instead of being stored; non-blank hints are kept verbatim. */
internal fun MessageShareToolsStateDto.normalized(): MessageShareToolsStateDto =
    copy(hint = hint?.takeIf { it.trim().isNotEmpty() })

/** Invariant: the hint is `null` or non-blank. */
internal fun MessageShareToolsStateDto.invariantsHold(): Boolean =
    hint == null || hint.trim().isNotEmpty()

/** Pure transition: returns the state after [event] without mutating [this]. */
internal fun MessageShareToolsStateDto.apply(event: MessageShareToolsEvent): MessageShareToolsStateDto {
    val base = normalized()
    val next = when (event) {
        MessageShareToolsEvent.BeginExport -> base.copy(busy = true, hint = null)
        MessageShareToolsEvent.FinishExport -> base.copy(busy = false)
        is MessageShareToolsEvent.SetHint ->
            base.copy(hint = event.message.takeIf { it.trim().isNotEmpty() })

        is MessageShareToolsEvent.ShowPreview ->
            base.copy(preview = true, generatedWallpaper = event.generatedWallpaper)

        MessageShareToolsEvent.ClosePreview -> base.copy(preview = false)
        is MessageShareToolsEvent.SetImageMode -> base.copy(imageMode = event.mode.wire)
        is MessageShareToolsEvent.SetHideBranding -> base.copy(hideBranding = event.value)
        is MessageShareToolsEvent.SetPersonalizedChoice -> base.copy(personalizedChoice = event.value)
        MessageShareToolsEvent.Reset, MessageShareToolsEvent.Close -> return MessageShareToolsStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON. Required fields: `message` on `setHint`,
 * `generatedWallpaper` on `showPreview`, `mode` (`long`/`pages`) on
 * `setImageMode`, `value` (bool) on `setHideBranding`; `value` on
 * `setPersonalizedChoice` is an optional bool (`null`/omitted = follow the
 * stored setting). Unknown fields are ignored. Malformed JSON, wrong types,
 * missing required fields and unknown modes/types return `null`.
 */
internal fun parseMessageShareToolsEvent(eventJson: String): MessageShareToolsEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "beginExport" -> MessageShareToolsEvent.BeginExport
        "finishExport" -> MessageShareToolsEvent.FinishExport
        "setHint" -> MessageShareToolsEvent.SetHint(obj.composerString("message"))
        "showPreview" -> MessageShareToolsEvent.ShowPreview(obj.composerBoolean("generatedWallpaper"))
        "closePreview" -> MessageShareToolsEvent.ClosePreview
        "setImageMode" -> MessageShareToolsEvent.SetImageMode(
            ShareImageModeWire.fromWire(obj.composerString("mode"))
                ?: throw ComposerWireException("unknown share image mode"),
        )

        "setHideBranding" -> MessageShareToolsEvent.SetHideBranding(obj.composerBoolean("value"))
        "setPersonalizedChoice" -> MessageShareToolsEvent.SetPersonalizedChoice(obj.composerBooleanOrNull("value"))
        "reset" -> MessageShareToolsEvent.Reset
        "close" -> MessageShareToolsEvent.Close
        else -> throw ComposerWireException("unknown message share tools event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots, unknown image modes and wrong field types return `null`.
 * Unknown fields are ignored, missing fields default and blank hints are
 * cleaned to `null` by [normalized].
 */
internal fun decodeMessageShareToolsState(savedJson: String?): MessageShareToolsStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return MessageShareToolsStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        val imageMode = if (!obj.containsKey("imageMode")) {
            ShareImageModeWire.LONG.wire
        } else {
            (ShareImageModeWire.fromWire(obj.composerString("imageMode"))
                ?: throw ComposerWireException("unknown share image mode")).wire
        }
        MessageShareToolsStateDto(
            busy = obj.composerBooleanOrDefault("busy", false),
            hint = obj.composerStringOrNull("hint"),
            preview = obj.composerBooleanOrDefault("preview", false),
            generatedWallpaper = obj.composerBooleanOrDefault("generatedWallpaper", false),
            imageMode = imageMode,
            hideBranding = obj.composerBooleanOrDefault("hideBranding", false),
            personalizedChoice = obj.composerBooleanOrNull("personalizedChoice"),
        ).normalized()
    } catch (_: Exception) {
        null
    }
}
