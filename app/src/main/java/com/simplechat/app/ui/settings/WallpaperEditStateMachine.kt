package com.simplechat.app.ui.settings

/**
 * Pure Kotlin wallpaper-editor workflow state machine (formerly Rust
 * `chat_ui::wallpaper_edit_state`).
 *
 * Fields:
 * - `removed` — the user removed the wallpaper (save commits removal unless a
 *   new image is picked);
 * - `saving` — save/crop/commit coroutine in flight (disables close/save);
 * - `imageAction` — monotonically incremented when a new image is picked or
 *   the wallpaper is removed; used as a Compose `remember(imageAction)` key and
 *   pointer-input key to reset crop zoom/pan/changed state.
 *
 * Decoded crop source/bitmap assets, `loadOriginal`, crop geometry
 * (`zoom`/`pan`/`cropChanged`), picker I/O, cropping/saving, commit and
 * rendering stay in Compose / `WallpaperFiles`.
 */

/** One wallpaper-editor intent (formerly `chat_ui::wallpaper_edit_state::WallpaperEditEvent`). */
internal sealed interface WallpaperEditEvent {
    data object PickNewImage : WallpaperEditEvent
    data object RemoveImage : WallpaperEditEvent
    data object BeginSave : WallpaperEditEvent
    data object FinishSave : WallpaperEditEvent
    data object Reset : WallpaperEditEvent
    data object Close : WallpaperEditEvent
}

/** Negative counters can only come from hand-built DTOs; clamp them to 0. */
internal fun WallpaperEditStateDto.normalized(): WallpaperEditStateDto =
    if (imageAction < 0) copy(imageAction = 0) else this

/** Invariant: `removed && saving => imageAction > 0` (pick/remove always bump it). */
internal fun WallpaperEditStateDto.invariantsHold(): Boolean =
    !(removed && saving && imageAction == 0)

private fun incrementImageAction(value: Int): Int =
    if (value == Int.MAX_VALUE) Int.MAX_VALUE else value + 1

/**
 * Pure transition: pick clears `removed` and bumps `imageAction`; remove sets
 * `removed` and always bumps `imageAction` (even when already removed); save
 * progress is independent and idempotent; reset/close clear everything.
 */
internal fun WallpaperEditStateDto.apply(event: WallpaperEditEvent): WallpaperEditStateDto {
    val base = normalized()
    val next = when (event) {
        WallpaperEditEvent.PickNewImage -> base.copy(
            removed = false,
            imageAction = incrementImageAction(base.imageAction),
        )
        WallpaperEditEvent.RemoveImage -> base.copy(
            removed = true,
            imageAction = incrementImageAction(base.imageAction),
        )
        WallpaperEditEvent.BeginSave -> base.copy(saving = true)
        WallpaperEditEvent.FinishSave -> base.copy(saving = false)
        WallpaperEditEvent.Reset,
        WallpaperEditEvent.Close,
        -> return WallpaperEditStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON object (`{"type":"pickNewImage"}`,
 * `{"type":"removeImage"}`, `{"type":"beginSave"}`, `{"type":"finishSave"}`,
 * `{"type":"reset"}`, `{"type":"close"}`). Unit events ignore unknown fields;
 * malformed JSON, non-object shapes and unknown types return `null`.
 */
internal fun parseWallpaperEditEvent(eventJson: String): WallpaperEditEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "pickNewImage" -> WallpaperEditEvent.PickNewImage
        "removeImage" -> WallpaperEditEvent.RemoveImage
        "beginSave" -> WallpaperEditEvent.BeginSave
        "finishSave" -> WallpaperEditEvent.FinishSave
        "reset" -> WallpaperEditEvent.Reset
        "close" -> WallpaperEditEvent.Close
        else -> null
    }
}

/**
 * Decodes a saved snapshot. Blank input restores defaults; wrong field types,
 * negative `imageAction` and non-object JSON return `null`. Unknown fields are
 * ignored and missing fields take their defaults.
 */
internal fun decodeWallpaperEditState(savedJson: String): WallpaperEditStateDto? {
    if (savedJson.trim().isEmpty()) return WallpaperEditStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val removed = obj.booleanFieldOrDefault("removed", false) ?: return null
    val saving = obj.booleanFieldOrDefault("saving", false) ?: return null
    val imageAction = obj.strictIntFieldOrDefault("imageAction", 0) ?: return null
    return WallpaperEditStateDto(
        removed = removed,
        saving = saving,
        imageAction = imageAction,
    ).normalized()
}
