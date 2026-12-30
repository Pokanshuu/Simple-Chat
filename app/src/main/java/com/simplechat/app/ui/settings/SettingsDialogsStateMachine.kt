package com.simplechat.app.ui.settings

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pure Kotlin settings-dialog target state machine (formerly Rust
 * `chat_ui::settings_dialogs`).
 *
 * The state stores only which dialog is open and its stable ids/simple fields
 * (profile id, preset id, `copyCurrent`, capability field name, staged share
 * file path). Compose resolves ids against `stored.apiProfiles` / `presets`
 * and keeps the parsed share `File` + `Preview` asset in a local remembered
 * slot; when a referenced object disappears the projection
 * (`SettingsDialogDelegate`) hides the dialog without mutating this state.
 *
 * Wire format is fixed: the empty snapshot is `{"dialog":null}`; open targets
 * are internally tagged with `kind` and only the fields of that variant, e.g.
 * `{"dialog":{"kind":"provider"}}`,
 * `{"dialog":{"kind":"apiProfileName","profileId":null,"copyCurrent":false}}`,
 * `{"dialog":{"kind":"modelCapability","field":"VISION"}}`,
 * `{"dialog":{"kind":"deleteApiProfile","profileId":"p1"}}`,
 * `{"dialog":{"kind":"deepSeekSharePreview","filePath":"/tmp/x.json"}}`,
 * `{"dialog":{"kind":"presetEditor","presetId":null}}`,
 * `{"dialog":{"kind":"deletePreset","presetId":"p1"}}`.
 *
 * Normalization: blank optional ids become `null`; a blank capability field,
 * blank required delete id or blank share path drops the target. Restore
 * ignores unknown fields, treats blank input as defaults, cleans optional ids
 * and rejects wrong types / unknown kinds / missing required fields /
 * non-object JSON.
 */

/** One settings-dialog intent (formerly `chat_ui::settings_dialogs::SettingsDialogsEvent`). */
internal sealed interface SettingsDialogsEvent {
    data class Open(val dialog: SettingsDialogDto) : SettingsDialogsEvent
    data object Dismiss : SettingsDialogsEvent
    data object Reset : SettingsDialogsEvent
    data object Close : SettingsDialogsEvent
}

private val SIMPLE_DIALOG_KINDS = setOf(
    "provider",
    "baseUrl",
    "model",
    "modelManual",
    "modelCapabilities",
    "apiKey",
    "deleteAll",
    "deepSeekShareLink",
    "importMode",
    "apiStyle",
    "location",
)

private const val DEFAULT_DIALOGS_JSON = """{"dialog":null}"""

/**
 * Normalizes one target: clears fields irrelevant to the kind, trims the
 * capability field, cleans optional ids, and drops targets whose required
 * id/field/file path is blank or whose kind is unknown.
 */
internal fun normalizeSettingsDialogTarget(target: SettingsDialogDto): SettingsDialogDto? = when (target.kind) {
    in SIMPLE_DIALOG_KINDS -> SettingsDialogDto(kind = target.kind)
    "modelCapability" -> target.field
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { SettingsDialogDto(kind = target.kind, field = it) }
    "apiProfileName" -> SettingsDialogDto(
        kind = target.kind,
        profileId = target.profileId?.takeIf { it.trim().isNotEmpty() },
        copyCurrent = target.copyCurrent,
    )
    "deleteApiProfile" -> target.profileId
        ?.takeIf { it.trim().isNotEmpty() }
        ?.let { SettingsDialogDto(kind = target.kind, profileId = it) }
    "deepSeekSharePreview" -> target.filePath
        ?.takeIf { it.trim().isNotEmpty() }
        ?.let { SettingsDialogDto(kind = target.kind, filePath = it) }
    "presetEditor" -> SettingsDialogDto(
        kind = target.kind,
        presetId = target.presetId?.takeIf { it.trim().isNotEmpty() },
    )
    "deletePreset" -> target.presetId
        ?.takeIf { it.trim().isNotEmpty() }
        ?.let { SettingsDialogDto(kind = target.kind, presetId = it) }
    else -> null
}

/** Checks every invariant documented at the top of this file. */
internal fun SettingsDialogsStateDto.invariantsHold(): Boolean {
    val target = dialog ?: return true
    return when (target.kind) {
        in SIMPLE_DIALOG_KINDS -> true
        "modelCapability" -> !target.field.isNullOrBlank()
        "apiProfileName" -> target.profileId == null || target.profileId.trim().isNotEmpty()
        "deleteApiProfile" -> !target.profileId.isNullOrBlank()
        "deepSeekSharePreview" -> !target.filePath.isNullOrBlank()
        "presetEditor" -> target.presetId == null || target.presetId.trim().isNotEmpty()
        "deletePreset" -> !target.presetId.isNullOrBlank()
        else -> false
    }
}

/**
 * Pure transition: `open` replaces the single target (normalized); `dismiss`,
 * `reset` and `close` clear it. Dialogs are mutually exclusive by construction:
 * the state holds at most one target.
 */
internal fun SettingsDialogsStateDto.apply(event: SettingsDialogsEvent): SettingsDialogsStateDto = when (event) {
    is SettingsDialogsEvent.Open -> SettingsDialogsStateDto(dialog = normalizeSettingsDialogTarget(event.dialog))
    SettingsDialogsEvent.Dismiss,
    SettingsDialogsEvent.Reset,
    SettingsDialogsEvent.Close,
    -> SettingsDialogsStateDto()
}

/**
 * Parses one target JSON object with the former serde shape. Missing required
 * fields (`field` / `profileId` / `filePath` / `presetId` for delete kinds),
 * unknown kinds, wrong field types, explicit `null` for required strings or
 * booleans, and non-object values return `null`. Unknown fields are ignored.
 */
internal fun parseSettingsDialogTarget(element: JsonElement?): SettingsDialogDto? {
    val obj = element as? JsonObject ?: return null
    val kind = obj.stringField("kind") ?: return null
    return when (kind) {
        in SIMPLE_DIALOG_KINDS -> SettingsDialogDto(kind = kind)
        "modelCapability" -> SettingsDialogDto(
            kind = kind,
            field = obj.stringField("field") ?: return null,
        )
        "apiProfileName" -> {
            val profileId = when (val field = obj.optionalStringField("profileId")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            val copyCurrent = obj.booleanFieldOrDefault("copyCurrent", false) ?: return null
            SettingsDialogDto(kind = kind, profileId = profileId, copyCurrent = copyCurrent)
        }
        "deleteApiProfile" -> SettingsDialogDto(
            kind = kind,
            profileId = obj.stringField("profileId") ?: return null,
        )
        "deepSeekSharePreview" -> SettingsDialogDto(
            kind = kind,
            filePath = obj.stringField("filePath") ?: return null,
        )
        "presetEditor" -> {
            val presetId = when (val field = obj.optionalStringField("presetId")) {
                is OptionalStringField.Value -> field.value
                OptionalStringField.Invalid -> return null
            }
            SettingsDialogDto(kind = kind, presetId = presetId)
        }
        "deletePreset" -> SettingsDialogDto(
            kind = kind,
            presetId = obj.stringField("presetId") ?: return null,
        )
        else -> null
    }
}

/**
 * Parses one event JSON object: `{"type":"open","dialog":{...}}`,
 * `{"type":"dismiss"}`, `{"type":"reset"}` or `{"type":"close"}`. Unknown
 * fields on valid events and targets are ignored; malformed events, unknown
 * types, missing `dialog` and invalid targets return `null`.
 */
internal fun parseSettingsDialogsEvent(eventJson: String): SettingsDialogsEvent? {
    val obj = parseSettingsJsonObject(eventJson) ?: return null
    return when (obj.stringField("type")) {
        "open" -> {
            val target = parseSettingsDialogTarget(obj["dialog"]) ?: return null
            SettingsDialogsEvent.Open(target)
        }
        "dismiss" -> SettingsDialogsEvent.Dismiss
        "reset" -> SettingsDialogsEvent.Reset
        "close" -> SettingsDialogsEvent.Close
        else -> null
    }
}

/** Encodes [state] in the canonical Rust-compatible snapshot shape. */
internal fun encodeSettingsDialogsState(state: SettingsDialogsStateDto): String {
    val target = state.dialog?.let(::normalizeSettingsDialogTarget) ?: return DEFAULT_DIALOGS_JSON
    val root = buildJsonObject {
        put("dialog", buildJsonObject {
            put("kind", target.kind)
            when (target.kind) {
                "modelCapability" -> put("field", target.field ?: "")
                "apiProfileName" -> {
                    put("profileId", target.profileId?.let(::JsonPrimitive) ?: JsonNull)
                    put("copyCurrent", target.copyCurrent)
                }
                "deleteApiProfile" -> put("profileId", target.profileId ?: "")
                "deepSeekSharePreview" -> put("filePath", target.filePath ?: "")
                "presetEditor" -> put("presetId", target.presetId?.let(::JsonPrimitive) ?: JsonNull)
                "deletePreset" -> put("presetId", target.presetId ?: "")
                else -> Unit
            }
        })
    }
    return root.toString()
}

/**
 * Decodes a saved snapshot. Blank input returns defaults; malformed/non-object
 * JSON, wrong field types, unknown kinds and missing required fields return
 * `null`. Unknown fields are ignored and missing optional fields take their
 * defaults. The decoded target is normalized (blank ids cleaned/dropped).
 */
internal fun decodeSettingsDialogsState(savedJson: String): SettingsDialogsStateDto? {
    if (savedJson.trim().isEmpty()) return SettingsDialogsStateDto()
    val obj = parseSettingsJsonObject(savedJson) ?: return null
    val dialogElement = obj["dialog"]
    val dialog = if (dialogElement == null || dialogElement is JsonNull) {
        null
    } else {
        val parsed = parseSettingsDialogTarget(dialogElement) ?: return null
        normalizeSettingsDialogTarget(parsed)
    }
    return SettingsDialogsStateDto(dialog = dialog)
}
