package com.simplechat.app.ui.chat

/**
 * One composer UI intent, ported one-for-one from the former Rust
 * `chat_ui::composer_ui::ComposerUiEvent` (9 events).
 */
internal sealed interface ComposerUiEvent {
    /** The active conversation changed; a different key resets the whole composer. */
    data class SwitchConversation(val key: String) : ComposerUiEvent

    /** Open `panel`, or close it when already open; always collapses expansion. */
    data class OpenPanel(val panel: ComposerPanelDto, val gpt: Boolean) : ComposerUiEvent

    /** Close whichever panel is open (no other change). */
    data object ClosePanel : ComposerUiEvent

    /** Back from the open panel; `gpt` selects the attach-umbrella return path. */
    data class BackPanel(val gpt: Boolean) : ComposerUiEvent

    /** Explicitly expand/collapse the composer; expanding closes any panel. */
    data class SetExpanded(val value: Boolean) : ComposerUiEvent

    /** Close any panel, then flip the expanded composer. */
    data object ToggleExpanded : ComposerUiEvent

    /** Enter/leave image mode; leaving closes an image-only panel and keeps selections. */
    data class SetImageMode(val value: Boolean) : ComposerUiEvent

    /** Select the image aspect ratio (`null` / omitted / empty = provider default). */
    data class SetImageAspectRatio(val value: String?) : ComposerUiEvent

    /** Select the image model id (`null` / omitted / empty = first catalog model). */
    data class SetPickedImageModel(val value: String?) : ComposerUiEvent
}

/**
 * Pure Kotlin composer UI state machine (formerly `chat_ui::composer_ui`).
 *
 * Invariants (enforced by [normalized], checked after every event):
 * 1. An expanded composer and an open panel are mutually exclusive.
 * 2. Image-only panels (`imageModels`, `imageRatios`) exist only in image mode.
 * 3. Optional selections never store the empty string (`Some("")` -> `None`).
 *
 * Side effects and data that stay in Compose: text field content/selection,
 * focus/keyboard dismissal, draft persistence, pending attachments, editing
 * targets, the reference picker, image option catalog and `InputPanelState.back`.
 */

/** `true` for the panels that only exist inside image mode. */
internal fun ComposerPanelDto.isImageOnly(): Boolean =
    this == ComposerPanelDto.ImageModels || this == ComposerPanelDto.ImageRatios

/** Repairs every invariant deterministically without changing the conversation key. */
internal fun ComposerUiStateDto.normalized(): ComposerUiStateDto {
    var nextPanel = panel
    var expanded = composerExpanded
    if (nextPanel.isImageOnly() && !imageMode) nextPanel = ComposerPanelDto.None
    if (nextPanel != ComposerPanelDto.None) expanded = false
    return copy(
        panel = nextPanel,
        composerExpanded = expanded,
        imageAspectRatio = imageAspectRatio?.takeIf { it.isNotEmpty() },
        pickedImageModel = pickedImageModel?.takeIf { it.isNotEmpty() },
    )
}

/** Checks every invariant documented on [ComposerUiStateDto]. */
internal fun ComposerUiStateDto.invariantsHold(): Boolean =
    (panel == ComposerPanelDto.None || !composerExpanded) &&
        (!panel.isImageOnly() || imageMode) &&
        imageAspectRatio != "" &&
        pickedImageModel != ""

/** Pure transition: returns the state after [event] without mutating [this]. */
internal fun ComposerUiStateDto.apply(event: ComposerUiEvent): ComposerUiStateDto {
    val base = normalized()
    val next = when (event) {
        is ComposerUiEvent.SwitchConversation ->
            if (base.conversationKey != event.key) {
                ComposerUiStateDto(conversationKey = event.key)
            } else {
                base
            }

        is ComposerUiEvent.OpenPanel -> base.copy(
            composerExpanded = false,
            panel = if (base.panel == event.panel) ComposerPanelDto.None else event.panel,
        )

        ComposerUiEvent.ClosePanel -> base.copy(panel = ComposerPanelDto.None)

        is ComposerUiEvent.BackPanel -> base.copy(
            panel = when (base.panel) {
                ComposerPanelDto.Thinking,
                ComposerPanelDto.Stats,
                ComposerPanelDto.Settings,
                -> if (event.gpt) ComposerPanelDto.Attach else ComposerPanelDto.None

                else -> ComposerPanelDto.None
            },
        )

        is ComposerUiEvent.SetExpanded -> base.copy(
            composerExpanded = event.value,
            panel = if (event.value) ComposerPanelDto.None else base.panel,
        )

        ComposerUiEvent.ToggleExpanded -> base.copy(
            panel = ComposerPanelDto.None,
            composerExpanded = !base.composerExpanded,
        )

        is ComposerUiEvent.SetImageMode -> base.copy(imageMode = event.value)
        is ComposerUiEvent.SetImageAspectRatio -> base.copy(imageAspectRatio = event.value)
        is ComposerUiEvent.SetPickedImageModel -> base.copy(pickedImageModel = event.value)
    }
    return next.normalized()
}

private fun composerPanelOfWire(wire: String): ComposerPanelDto? =
    ComposerPanelDto.entries.firstOrNull { it.wire == wire }

/**
 * Parses one event JSON (`{"type":"...", ...}`). Every field is required
 * except `value` on `setImageAspectRatio` / `setPickedImageModel` (an omitted
 * or explicit `null` value means "clear"). Unknown fields are ignored.
 * Malformed JSON, non-object shapes, unknown types/panels, wrong types and
 * missing required fields return `null`.
 */
internal fun parseComposerUiEvent(eventJson: String): ComposerUiEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "switchConversation" -> ComposerUiEvent.SwitchConversation(obj.composerString("key"))
        "openPanel" -> ComposerUiEvent.OpenPanel(
            panel = composerPanelOfWire(obj.composerString("panel"))
                ?: throw ComposerWireException("unknown composer panel"),
            gpt = obj.composerBoolean("gpt"),
        )

        "closePanel" -> ComposerUiEvent.ClosePanel
        "backPanel" -> ComposerUiEvent.BackPanel(obj.composerBoolean("gpt"))
        "setExpanded" -> ComposerUiEvent.SetExpanded(obj.composerBoolean("value"))
        "toggleExpanded" -> ComposerUiEvent.ToggleExpanded
        "setImageMode" -> ComposerUiEvent.SetImageMode(obj.composerBoolean("value"))
        "setImageAspectRatio" -> ComposerUiEvent.SetImageAspectRatio(obj.composerStringOrNull("value"))
        "setPickedImageModel" -> ComposerUiEvent.SetPickedImageModel(obj.composerStringOrNull("value"))
        else -> throw ComposerWireException("unknown composer event type '$type'")
    }
} catch (_: Exception) {
    null
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots, unknown panel names and wrong field types return `null`.
 * Unknown fields are ignored, missing fields take defaults and inconsistent
 * snapshots are repaired by [normalized].
 */
internal fun decodeComposerUiState(savedJson: String?): ComposerUiStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return ComposerUiStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        val panel = if (!obj.containsKey("panel")) {
            ComposerPanelDto.None
        } else {
            composerPanelOfWire(obj.composerString("panel"))
                ?: throw ComposerWireException("unknown composer panel")
        }
        ComposerUiStateDto(
            conversationKey = obj.composerStringOrEmpty("conversationKey"),
            panel = panel,
            composerExpanded = obj.composerBooleanOrDefault("composerExpanded", false),
            imageMode = obj.composerBooleanOrDefault("imageMode", false),
            imageAspectRatio = obj.composerStringOrNull("imageAspectRatio"),
            pickedImageModel = obj.composerStringOrNull("pickedImageModel"),
        ).normalized()
    } catch (_: Exception) {
        null
    }
}
