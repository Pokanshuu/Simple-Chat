package com.simplechat.app.ui.onboarding

import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.ThinkingAfter
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.settings.booleanField
import com.simplechat.app.ui.settings.booleanFieldOrDefault
import com.simplechat.app.ui.settings.parseSettingsJsonObject
import com.simplechat.app.ui.settings.stringField
import com.simplechat.app.ui.settings.stringFieldOrDefault
import com.simplechat.app.ui.theme.AccentColor
import kotlinx.serialization.json.JsonObject

/**
 * Pure Kotlin onboarding-wizard state machine (formerly Rust
 * `chat_ui::onboarding::OnboardingState`).
 *
 * The state DTO ([OnboardingStateDto]) is the snapshot the controller publishes
 * and the wire shape locked by the former Rust tests:
 * `step`, `apiKey`, `selectedModelId`, `selectedThemeId`, `imported`,
 * `showImportModes`, `selectedImportModeId`, `crossChatMemory` and
 * `thinkingDisplay` (`{"expand":false,"during":"FULL","after":"EXPAND"}`).
 *
 * ## Ids
 * - `step`: `welcome`, `key`, `model`, `backup`, `theme`, `features` (Kotlin
 *   `OnboardingStep.wire`, declaration order is part of the UI contract);
 * - `selectedModelId`: `deepseek-flash` (default) or `deepseek-v4-pro`
 *   ([OnboardingController.MODEL_IDS]);
 * - `selectedThemeId`: an [AccentColor] name (`BLUE` default);
 * - `selectedImportModeId`: an [ImportMode] name (`MERGE` default; `SYNC_APPLY`
 *   is legal state but never offered by the dialog, exactly like the old
 *   `listOf(MERGE, REPLACE_SAME, RENAME)`);
 * - `thinkingDisplay`: the typed [ThinkingDisplaySettings] (`expand` plus
 *   `during` = `FULL`/`PARTIAL`, `after` = `EXPAND`/`COLLAPSE`).
 *
 * ## Events
 * - `next`: WELCOME -> KEY; KEY -> MODEL when the key is non-blank else BACKUP;
 *   MODEL -> BACKUP; BACKUP -> THEME; THEME -> FEATURES; FEATURES is sticky.
 * - `previous`: the reverse walk; BACKUP -> MODEL only with a non-blank key,
 *   otherwise KEY; WELCOME/KEY -> WELCOME; nothing is cleared.
 * - `skipKey`: KEY's "Later" link — clears the key and enters BACKUP; from any
 *   other step it is a true no-op (including the key).
 * - `setApiKey`: raw value stored verbatim (never trimmed or validated here;
 *   only blank-ness decides navigation). Clearing it on MODEL falls back to KEY.
 * - `setModel` / `setTheme` / `setImportMode`: unknown ids are ignored (the
 *   snapshot is returned unchanged, not rejected).
 * - `setImported`: sticky `imported` flag written by the import coroutine.
 * - `setShowImportModes`: dialog visibility; only sticks on BACKUP.
 * - `setCrossChatMemory` / `setThinkingDisplay`: Round-8 FEATURES switches; the
 *   whole thinking policy is replaced, so hidden `during`/`after` choices
 *   survive toggling `expand` off and on (the old `thinking.copy(...)`).
 *
 * Unknown `type` values, missing/mistyped event fields, unknown thinking
 * display ids, missing thinking-display subfields and malformed/non-object JSON
 * are rejected (`null`) without mutating the caller's state. Unknown extra
 * event fields are ignored.
 *
 * ## Invariants (repaired deterministically by [normalized])
 * 1. Every id field is one of the legal values above; restore maps unknown ids
 *    back to that field's default (`welcome`, `deepseek-flash`, `BLUE`,
 *    `MERGE`, `FULL`, `EXPAND`) while keeping the remaining fields.
 * 2. `step == model` implies a non-blank `apiKey`; a violating state falls back
 *    to KEY while keeping the raw key text verbatim (whitespace included).
 * 3. `showImportModes` is only true on `backup`; leaving BACKUP clears it and
 *    never touches `imported`.
 * 4. `apiKey` is stored raw: not trimmed, not masked, not format-validated.
 *
 * ## Restore
 * A blank string restores defaults. Malformed JSON, a non-object root, a
 * `thinkingDisplay` that is not an object (including `null`) and wrong field
 * types (string booleans/numbers, explicit `null` for non-nullable fields) are
 * rejected (`null`; the controller falls back to defaults). Missing fields take
 * their defaults and unknown extra fields are ignored. Unknown ids inside a
 * well-typed snapshot fall back per field (see invariant 1).
 */

/** One onboarding-wizard intent (formerly `chat_ui::onboarding::OnboardingEvent`). */
internal sealed interface OnboardingEvent {
    data object Next : OnboardingEvent
    data object Previous : OnboardingEvent
    data object SkipKey : OnboardingEvent
    data class SetApiKey(val value: String) : OnboardingEvent
    data class SetModel(val id: String) : OnboardingEvent
    data class SetTheme(val id: String) : OnboardingEvent
    data class SetImported(val value: Boolean) : OnboardingEvent
    data class SetShowImportModes(val value: Boolean) : OnboardingEvent
    data class SetImportMode(val id: String) : OnboardingEvent
    data class SetCrossChatMemory(val value: Boolean) : OnboardingEvent
    data class SetThinkingDisplay(val value: ThinkingDisplaySettings) : OnboardingEvent
}

private val OnboardingThemeIds: List<String> = AccentColor.entries.map { it.name }
private val OnboardingImportModeIds: List<String> = ImportMode.entries.map { it.name }

/** Kotlin `String.isNotBlank()`: the raw key has at least one non-whitespace char. */
private fun keyIsPresent(apiKey: String): Boolean = apiKey.isNotBlank()

/**
 * Repairs every invariant deterministically:
 * - an unknown step / model / theme / import-mode id falls back to that
 *   field's default (the Rust struct used typed enums, so restore already
 *   mapped unknown ids; [decodeOnboardingState] feeds the same repair here);
 * - MODEL without a non-blank key falls back to KEY, raw key text kept;
 * - `showImportModes` outside BACKUP is cleared, `imported` untouched.
 */
internal fun OnboardingStateDto.normalized(): OnboardingStateDto {
    var next = this
    if (OnboardingStep.fromWire(next.step).wire != next.step) {
        next = next.copy(step = OnboardingStep.WELCOME.wire)
    }
    if (next.selectedModelId !in OnboardingController.MODEL_IDS) {
        next = next.copy(selectedModelId = ProviderKind.DEEPSEEK.defaultModel)
    }
    if (next.selectedThemeId !in OnboardingThemeIds) {
        next = next.copy(selectedThemeId = AccentColor.BLUE.name)
    }
    if (next.selectedImportModeId !in OnboardingImportModeIds) {
        next = next.copy(selectedImportModeId = ImportMode.MERGE.name)
    }
    if (next.step == OnboardingStep.MODEL.wire && !keyIsPresent(next.apiKey)) {
        next = next.copy(step = OnboardingStep.KEY.wire)
    }
    if (next.step != OnboardingStep.BACKUP.wire) {
        next = next.copy(showImportModes = false)
    }
    return next
}

/** Checks every invariant documented at module level. */
internal fun OnboardingStateDto.invariantsHold(): Boolean {
    val stepValid = OnboardingStep.fromWire(step).wire == step
    val modelValid = selectedModelId in OnboardingController.MODEL_IDS
    val themeValid = selectedThemeId in OnboardingThemeIds
    val importModeValid = selectedImportModeId in OnboardingImportModeIds
    val modelHasKey = step != OnboardingStep.MODEL.wire || keyIsPresent(apiKey)
    val dialogOnlyOnBackup = !showImportModes || step == OnboardingStep.BACKUP.wire
    return stepValid && modelValid && themeValid && importModeValid && modelHasKey && dialogOnlyOnBackup
}

/**
 * Pure transition mirroring the old Kotlin wizard helpers and the former Rust
 * state machine. The receiver is never mutated; the returned snapshot is
 * normalized.
 */
internal fun OnboardingStateDto.apply(event: OnboardingEvent): OnboardingStateDto {
    val base = normalized()
    val next = when (event) {
        OnboardingEvent.Next -> base.copy(
            step = when (base.step) {
                OnboardingStep.WELCOME.wire -> OnboardingStep.KEY.wire
                OnboardingStep.KEY.wire ->
                    if (keyIsPresent(base.apiKey)) OnboardingStep.MODEL.wire else OnboardingStep.BACKUP.wire
                OnboardingStep.MODEL.wire -> OnboardingStep.BACKUP.wire
                OnboardingStep.BACKUP.wire -> OnboardingStep.THEME.wire
                else -> OnboardingStep.FEATURES.wire
            },
        )
        OnboardingEvent.Previous -> base.copy(
            step = when (base.step) {
                OnboardingStep.WELCOME.wire, OnboardingStep.KEY.wire -> OnboardingStep.WELCOME.wire
                OnboardingStep.MODEL.wire -> OnboardingStep.KEY.wire
                OnboardingStep.BACKUP.wire ->
                    if (keyIsPresent(base.apiKey)) OnboardingStep.MODEL.wire else OnboardingStep.KEY.wire
                OnboardingStep.THEME.wire -> OnboardingStep.BACKUP.wire
                else -> OnboardingStep.THEME.wire
            },
        )
        OnboardingEvent.SkipKey ->
            if (base.step == OnboardingStep.KEY.wire) {
                base.copy(apiKey = "", step = OnboardingStep.BACKUP.wire)
            } else {
                base
            }
        is OnboardingEvent.SetApiKey -> base.copy(apiKey = event.value)
        is OnboardingEvent.SetModel ->
            if (event.id in OnboardingController.MODEL_IDS) base.copy(selectedModelId = event.id) else base
        is OnboardingEvent.SetTheme ->
            if (event.id in OnboardingThemeIds) base.copy(selectedThemeId = event.id) else base
        is OnboardingEvent.SetImported -> base.copy(imported = event.value)
        is OnboardingEvent.SetShowImportModes -> base.copy(showImportModes = event.value)
        is OnboardingEvent.SetImportMode ->
            if (event.id in OnboardingImportModeIds) base.copy(selectedImportModeId = event.id) else base
        is OnboardingEvent.SetCrossChatMemory -> base.copy(crossChatMemory = event.value)
        is OnboardingEvent.SetThinkingDisplay -> base.copy(thinkingDisplay = event.value)
    }
    return next.normalized()
}

/**
 * Parses one event JSON object (strictly typed, camelCase wire shape):
 * `next`, `previous`, `skipKey`, `setApiKey{value:string}`,
 * `setModel{id:string}`, `setTheme{id:string}`, `setImported{value:bool}`,
 * `setShowImportModes{value:bool}`, `setImportMode{id:string}`,
 * `setCrossChatMemory{value:bool}` and `setThinkingDisplay{value:{expand:bool,
 * during:string, after:string}}`.
 *
 * Unknown extra fields are ignored. Unknown `type`s, missing/wrongly typed
 * fields (string booleans/numbers, `null`), unknown/missing thinking-display
 * ids or subfields, and malformed/non-object JSON return `null`. Unknown
 * *string ids* in the otherwise well-formed `setModel`/`setTheme`/
 * `setImportMode` events are accepted (they become a no-op in [apply]).
 */
internal fun parseOnboardingEvent(eventJson: String): OnboardingEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "next" -> OnboardingEvent.Next
        "previous" -> OnboardingEvent.Previous
        "skipKey" -> OnboardingEvent.SkipKey
        "setApiKey" -> OnboardingEvent.SetApiKey(obj.stringField("value") ?: return null)
        "setModel" -> OnboardingEvent.SetModel(obj.stringField("id") ?: return null)
        "setTheme" -> OnboardingEvent.SetTheme(obj.stringField("id") ?: return null)
        "setImported" -> OnboardingEvent.SetImported(obj.booleanField("value") ?: return null)
        "setShowImportModes" -> OnboardingEvent.SetShowImportModes(obj.booleanField("value") ?: return null)
        "setImportMode" -> OnboardingEvent.SetImportMode(obj.stringField("id") ?: return null)
        "setCrossChatMemory" -> OnboardingEvent.SetCrossChatMemory(obj.booleanField("value") ?: return null)
        "setThinkingDisplay" -> {
            // `ThinkingDisplayState` has no serde defaults: all three fields are
            // required and the enum ids must be exact (`FULL`/`PARTIAL`,
            // `EXPAND`/`COLLAPSE`); unknown nested fields are ignored.
            val value = obj["value"] as? JsonObject ?: return null
            val expand = value.booleanField("expand") ?: return null
            val duringRaw = value.stringField("during") ?: return null
            val afterRaw = value.stringField("after") ?: return null
            val during = ThinkingDuring.entries.firstOrNull { it.name == duringRaw } ?: return null
            val after = ThinkingAfter.entries.firstOrNull { it.name == afterRaw } ?: return null
            OnboardingEvent.SetThinkingDisplay(ThinkingDisplaySettings(expand = expand, during = during, after = after))
        }
        else -> null
    }
}

/**
 * Decodes the nested `thinkingDisplay` on restore.
 *
 * Absent -> the default `ThinkingDisplaySettings()`. Present but not an object
 * (including `null`, arrays, strings, numbers, booleans) -> invalid (`null`).
 * A present object defaults missing subfields individually and ignores unknown
 * subfields and unknown enum ids (per-field fallback `FULL` / `EXPAND`), while
 * wrong subfield types (string booleans, numeric strings, `null`) are invalid.
 */
private fun decodeOnboardingThinkingDisplay(obj: JsonObject): ThinkingDisplaySettings? {
    val element = obj["thinkingDisplay"] ?: return ThinkingDisplaySettings()
    val value = element as? JsonObject ?: return null
    val expand = value.booleanFieldOrDefault("expand", false) ?: return null
    val duringRaw = value.stringFieldOrDefault("during", ThinkingDuring.FULL.name) ?: return null
    val afterRaw = value.stringFieldOrDefault("after", ThinkingAfter.EXPAND.name) ?: return null
    val during = ThinkingDuring.entries.firstOrNull { it.name == duringRaw } ?: ThinkingDuring.FULL
    val after = ThinkingAfter.entries.firstOrNull { it.name == afterRaw } ?: ThinkingAfter.EXPAND
    return ThinkingDisplaySettings(expand = expand, during = during, after = after)
}

/**
 * Strictly decodes a saved snapshot.
 *
 * Blank input restores defaults. Non-object JSON, a non-object
 * `thinkingDisplay`, wrong field types (string booleans/numbers, explicit
 * `null` for non-nullable fields, arrays/objects for strings) and malformed
 * JSON return `null`. Missing fields take defaults, unknown fields are
 * ignored, and unknown ids inside well-typed fields fall back per field via
 * [normalized].
 */
internal fun decodeOnboardingState(savedJson: String): OnboardingStateDto? {
    if (savedJson.isBlank()) return OnboardingStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val step = obj.stringFieldOrDefault("step", OnboardingStep.WELCOME.wire) ?: return null
    val apiKey = obj.stringFieldOrDefault("apiKey", "") ?: return null
    val selectedModelId =
        obj.stringFieldOrDefault("selectedModelId", ProviderKind.DEEPSEEK.defaultModel) ?: return null
    val selectedThemeId = obj.stringFieldOrDefault("selectedThemeId", AccentColor.BLUE.name) ?: return null
    val imported = obj.booleanFieldOrDefault("imported", false) ?: return null
    val showImportModes = obj.booleanFieldOrDefault("showImportModes", false) ?: return null
    val selectedImportModeId = obj.stringFieldOrDefault("selectedImportModeId", ImportMode.MERGE.name) ?: return null
    val crossChatMemory = obj.booleanFieldOrDefault("crossChatMemory", false) ?: return null
    val thinkingDisplay = decodeOnboardingThinkingDisplay(obj) ?: return null
    return OnboardingStateDto(
        step = step,
        apiKey = apiKey,
        selectedModelId = selectedModelId,
        selectedThemeId = selectedThemeId,
        imported = imported,
        showImportModes = showImportModes,
        selectedImportModeId = selectedImportModeId,
        crossChatMemory = crossChatMemory,
        thinkingDisplay = thinkingDisplay,
    ).normalized()
}
