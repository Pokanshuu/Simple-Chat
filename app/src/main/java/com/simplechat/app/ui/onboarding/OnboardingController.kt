package com.simplechat.app.ui.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.ImportMode
import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.net.DEEPSEEK_PRO
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.ui.theme.AccentColor
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * The onboarding wizard's steps, in the same order as the old private
 * `OnboardingStep` enum and Rust's `chat_ui::onboarding::OnboardingStep::ALL`.
 *
 * The enum stays in Kotlin for UI mapping only: [ordinal] drives the progress
 * indicator (`onboarding_step` description, active segment) and the slide
 * direction in `AnimatedContent`; the `when (step)` switch picks the page.
 * The state itself (`state.step`, a wire id) lives in Rust. [wire] is
 * `name.lowercase()`, matching the Rust serde `snake_case` id, and
 * `OnboardingControllerTest` walks every entry through the real JNI library so
 * the two tables cannot drift apart.
 */
enum class OnboardingStep(val wire: String) {
    WELCOME("welcome"),
    KEY("key"),
    MODEL("model"),
    BACKUP("backup"),
    THEME("theme"),
    FEATURES("features"),
    ;

    companion object {
        /** Maps a Rust wire id back to the enum; unknown ids fall back to WELCOME (Rust's default). */
        fun fromWire(value: String): OnboardingStep = entries.firstOrNull { it.wire == value } ?: WELCOME
    }
}

/**
 * Immutable onboarding-wizard snapshot owned and produced by Rust
 * (`chat_ui::onboarding::OnboardingState`).
 *
 * Property order and defaults are aligned with the Rust struct, so encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `OnboardingControllerTest` and `onboarding.rs`):
 *
 * `{"step":"welcome","apiKey":"","selectedModelId":"deepseek-flash","selectedThemeId":"BLUE","imported":false,"showImportModes":false,"selectedImportModeId":"MERGE","crossChatMemory":false,"thinkingDisplay":{"expand":false,"during":"FULL","after":"EXPAND"}}`
 *
 * Field mapping to the Compose state `OnboardingScreen` used to own locally:
 * - [step] ↔ the old `var step by remember { mutableStateOf(OnboardingStep.WELCOME) }`;
 * - [apiKey] ↔ the old `var apiKey by remember { mutableStateOf("") }` (raw text,
 *   never trimmed; `verifyKey()` still validates the format in Kotlin);
 * - [selectedModelId] ↔ `selectedModel` (`ProviderKind.DEEPSEEK.defaultModel`,
 *   or the Pro model id offered by `ModelPage`);
 * - [selectedThemeId] ↔ `selectedTheme` (`AccentColor.name`, written verbatim by
 *   `finish()` via `setAccentColor`);
 * - [imported] ↔ the old `var imported by remember { mutableStateOf(false) }`;
 * - [showImportModes] ↔ `var showImportModes` (import-mode dialog visibility;
 *   only true on BACKUP);
 * - [selectedImportModeId] ↔ `selectedImportMode` (`ImportMode.name`; the
 *   dialog still offers MERGE / REPLACE_SAME / RENAME, and the enum's
 *   `SYNC_APPLY` is accepted by the state but never presented);
 * - [crossChatMemory] ↔ the Round-8 `var crossChatMemory` switch;
 * - [thinkingDisplay] ↔ the Round-8 `var thinkingDisplay:
 *   ThinkingDisplaySettings`; the DTO reuses the existing `@Serializable`
 *   settings type, so its camelCase JSON (`expand` / `during` / `after` with
 *   Kotlin enum names) is byte-identical to `apiProfileJson.encodeToString(...)`.
 *
 * The transient side-effect state deliberately stays in `OnboardingScreen`:
 * `busy`, `error`, `pendingFile`, `progressFlow` (import progress), plus the
 * file staging / deletion, `chatApi.fetchModels`, `repository.importExternal`
 * and the `SettingsStore` writes in `finish()`. Those describe an in-flight
 * operation or I/O, not a wizard choice, and are not restorable.
 */
@Serializable
data class OnboardingStateDto(
    val step: String = OnboardingStep.WELCOME.wire,
    val apiKey: String = "",
    val selectedModelId: String = ProviderKind.DEEPSEEK.defaultModel,
    val selectedThemeId: String = AccentColor.BLUE.name,
    val imported: Boolean = false,
    val showImportModes: Boolean = false,
    val selectedImportModeId: String = ImportMode.MERGE.name,
    val crossChatMemory: Boolean = false,
    val thinkingDisplay: ThinkingDisplaySettings = ThinkingDisplaySettings(),
)

/**
 * JSON dialect shared with Rust. `encodeDefaults` keeps every default field
 * (including `thinkingDisplay`'s three defaults) on the wire so the Kotlin
 * default encodes exactly like the Rust default; `explicitNulls` mirrors the
 * other controllers' wire contract (the onboarding snapshot has no nullable
 * fields today); `ignoreUnknownKeys` lets an older Kotlin layer read snapshots
 * after Rust adds fields.
 */
internal val OnboardingJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/** Kotlin fallback for an accent-colour wire id; Rust already normalizes unknown ids to `BLUE`. */
internal fun accentColorFromWire(id: String): AccentColor =
    AccentColor.entries.firstOrNull { it.name == id } ?: AccentColor.BLUE

/** Kotlin fallback for an import-mode wire id; Rust already normalizes unknown ids to `MERGE`. */
internal fun importModeFromWire(id: String): ImportMode =
    ImportMode.entries.firstOrNull { it.name == id } ?: ImportMode.MERGE

/**
 * Compose-facing wrapper around the Rust onboarding-wizard state
 * (`chat_ui::onboarding::OnboardingState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. The step, key, selections, import flags and feature
 * switches live only in Rust; nothing here retains a second Kotlin state
 * machine, an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to Rust snapshot changes. The typed
 * getters ([step], [selectedTheme], [selectedImportMode], [thinkingDisplay])
 * and the remaining convenience getters ([apiKey], [selectedModel], [imported],
 * [showImportModes], [crossChatMemory]) are pure views over [state]. They
 * change only after a successful dispatch; a closed controller or a rejected
 * event leaves them untouched.
 *
 * ### Events (see `chat_ui::onboarding::OnboardingEvent`)
 * - [next] — the old `next()`: `WELCOME -> KEY`, `KEY -> MODEL` when the key is
 *   non-blank else `BACKUP`, `MODEL -> BACKUP`, `BACKUP -> THEME`,
 *   `THEME -> FEATURES`, `FEATURES -> FEATURES`. The KEY page's forward button
 *   is `verifyKey()`; only a successful verification calls [next].
 * - [previous] — the reverse walk; `BACKUP -> MODEL` only with a non-blank key,
 *   otherwise `KEY`. Clearing `error` stays in the screen's wrapper.
 * - [skipKey] — the KEY page's "Later" link: clears the key and enters BACKUP.
 *   Ignored from any other step (the link only exists on KEY).
 * - [setApiKey] — raw value, stored verbatim. A blank value is allowed on every
 *   step except MODEL: clearing the key on MODEL sends the wizard back to KEY.
 * - [setModel] — `"deepseek-flash"` or `"deepseek-v4-pro"`; unknown ids are
 *   ignored by Rust and the unchanged snapshot is returned.
 * - [setTheme] — one of the [AccentColor] names.
 * - [setImportMode] — one of the [ImportMode] names.
 * - [setImported] — success flag written by the import coroutine.
 * - [setShowImportModes] — import-mode dialog visibility; only sticks on BACKUP.
 * - [setCrossChatMemory] / [setThinkingDisplay] — the Round-8 FEATURES switches.
 *   Passing `expand = false` keeps the hidden `during` / `after` choices, just
 *   like `thinking.copy(expand = ...)` did.
 *
 * ### Lifecycle
 * `OnboardingScreen` creates one with `remember { OnboardingController() }` and
 * closes it in `DisposableEffect(controller) { onDispose { controller.close() } }`.
 * The old wizard state was plain `remember` (not `rememberSaveable`), so there
 * is no `Saver`; [saveJson] and [restore] are available as a backup for callers
 * that do want to survive recreation. [close] is idempotent and safe to call
 * from any thread; a closed controller rejects further dispatches (`null`) and
 * keeps returning its last [state] / [saveJson] so a late save cannot crash or
 * resurrect state.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible
 * restore JSON is *not* an error: Rust starts from `Default` (WELCOME) so a
 * stale saved state never blocks startup. Unknown ids inside a well-typed
 * snapshot are normalized by Rust to their legacy defaults.
 */
class OnboardingController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: OnboardingStateDto by mutableStateOf(OnboardingStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "OnboardingController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The onboarding wizard state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.onboardingNew(restoreJson)
        check(created != 0L) {
            "NativeCore.onboardingNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.onboardingSnapshot(created)
                ?: error("NativeCore.onboardingSnapshot returned null for a fresh handle")
            state = OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after onboardingNew.
            NativeCore.onboardingFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Current step as the typed Kotlin enum; unknown wire ids fall back to [OnboardingStep.WELCOME]. */
    val step: OnboardingStep get() = OnboardingStep.fromWire(state.step)

    /** Raw API-key text (untrimmed, not validated by Rust). */
    val apiKey: String get() = state.apiKey

    /** Selected model id (`"deepseek-flash"` or `"deepseek-v4-pro"`). */
    val selectedModel: String get() = state.selectedModelId

    /** Selected accent colour, mapped from `selectedThemeId`; unknown ids fall back to BLUE. */
    val selectedTheme: AccentColor get() = accentColorFromWire(state.selectedThemeId)

    /** Whether the backup import finished successfully. */
    val imported: Boolean get() = state.imported

    /** Import-mode dialog visibility (only true on BACKUP). */
    val showImportModes: Boolean get() = state.showImportModes

    /** Selected import strategy, mapped from `selectedImportModeId`; unknown ids fall back to MERGE. */
    val selectedImportMode: ImportMode get() = importModeFromWire(state.selectedImportModeId)

    /** Round-8 cross-chat memory switch on FEATURES. */
    val crossChatMemory: Boolean get() = state.crossChatMemory

    /** Round-8 thinking display policy on FEATURES. */
    val thinkingDisplay: ThinkingDisplaySettings get() = state.thinkingDisplay

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::onboarding::OnboardingEvent`) and publishes the resulting
     * snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`, missing/wrong
     *   field, unknown thinking-display id). In that case [state] is unchanged.
     *   An unknown model/theme/import-mode id inside a well-formed set event is
     *   a no-op that returns the unchanged snapshot, not `null`.
     */
    fun dispatch(eventJson: String): OnboardingStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.onboardingDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = OnboardingJson.decodeFromString(OnboardingStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /**
     * Snapshot to persist (backup for callers that want to survive recreation;
     * the onboarding screen itself keeps the old non-saveable `remember`
     * semantics). Uses the authoritative Rust snapshot while open; after
     * [close] it re-encodes the last published [state] so a save during
     * disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.onboardingSnapshot(current) else null
        snapshot ?: OnboardingJson.encodeToString(OnboardingStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.onboardingFree(current)
        }
    }

    // ── Onboarding-wizard events ─────────────────────────────────────────────

    /**
     * `{"type":"next"}`: the old `next()`.
     *
     * WELCOME -> KEY; KEY -> MODEL when [apiKey] is non-blank else BACKUP;
     * MODEL -> BACKUP; BACKUP -> THEME; THEME -> FEATURES; FEATURES stays
     * FEATURES. The KEY page's primary button is `verifyKey()`, which calls
     * this only after a successful key verification.
     */
    fun next(): OnboardingStateDto? = dispatch(onboardingEvent("next"))

    /**
     * `{"type":"previous"}`: the old `previous()`.
     *
     * WELCOME/KEY -> WELCOME; MODEL -> KEY; BACKUP -> MODEL with a non-blank
     * key else KEY; THEME -> BACKUP; FEATURES -> THEME. Nothing is cleared.
     * The screen's wrapper clears `error` before calling this.
     */
    fun previous(): OnboardingStateDto? = dispatch(onboardingEvent("previous"))

    /**
     * `{"type":"skipKey"}`: the KEY page's "Later" link — clear the key and
     * enter BACKUP (old `apiKey = ""; error = null; step = BACKUP`). Ignored
     * from any other step; the link is only rendered on KEY.
     */
    fun skipKey(): OnboardingStateDto? = dispatch(onboardingEvent("skipKey"))

    /**
     * `{"type":"setApiKey","value":"..."}`: the key field changed. The raw value
     * is stored verbatim (not trimmed); arbitrary partial text is allowed while
     * typing. Clearing the key while on MODEL sends the wizard back to KEY.
     */
    fun setApiKey(value: String): OnboardingStateDto? =
        dispatch(onboardingEvent("setApiKey") { put("value", value) })

    /**
     * `{"type":"setModel","id":"..."}`: choose a model offered by `ModelPage`
     * (`"deepseek-v4-pro"` or `ProviderKind.DEEPSEEK.defaultModel`). Unknown ids
     * are ignored by Rust (the unchanged snapshot is returned).
     */
    fun setModel(id: String): OnboardingStateDto? =
        dispatch(onboardingEvent("setModel") { put("id", id) })

    /**
     * `{"type":"setTheme","id":"..."}`: choose an [AccentColor]; Rust stores
     * `theme.name` (the same string `finish()` passes to `setAccentColor`).
     */
    fun setTheme(theme: AccentColor): OnboardingStateDto? =
        dispatch(onboardingEvent("setTheme") { put("id", theme.name) })

    /**
     * `{"type":"setImported","value":...}`: the backup import result (old
     * `imported = true` after `repository.importExternal` succeeds). Sticky
     * across navigation until a later event changes it; a failed import never
     * sets it.
     */
    fun setImported(value: Boolean): OnboardingStateDto? =
        dispatch(onboardingEvent("setImported") { put("value", value) })

    /**
     * `{"type":"setShowImportModes","value":...}`: the import-mode dialog
     * visibility (old `showImportModes`). Only sticks on BACKUP; any other step
     * normalizes it to `false`, and leaving BACKUP closes the dialog.
     */
    fun setShowImportModes(value: Boolean): OnboardingStateDto? =
        dispatch(onboardingEvent("setShowImportModes") { put("value", value) })

    /**
     * `{"type":"setImportMode","id":"..."}`: choose an [ImportMode] (old
     * `selectedImportMode = it`). Selecting a mode never closes the dialog and
     * never changes [imported].
     */
    fun setImportMode(mode: ImportMode): OnboardingStateDto? =
        dispatch(onboardingEvent("setImportMode") { put("id", mode.name) })

    /**
     * `{"type":"setCrossChatMemory","value":...}`: the Round-8 cross-chat
     * memory switch on FEATURES (old `crossChatMemory = it`).
     */
    fun setCrossChatMemory(value: Boolean): OnboardingStateDto? =
        dispatch(onboardingEvent("setCrossChatMemory") { put("value", value) })

    /**
     * `{"type":"setThinkingDisplay","value":{"expand":...,"during":"...","after":"..."}}`:
     * the whole Round-8 thinking display policy on FEATURES (old
     * `thinkingDisplay = it`). The nested object is built explicitly from the
     * enum names so the wire shape is visible at the call site; switching
     * `expand` off keeps the hidden `during` / `after` choices.
     */
    fun setThinkingDisplay(settings: ThinkingDisplaySettings): OnboardingStateDto? =
        dispatch(
            onboardingEvent("setThinkingDisplay") {
                put(
                    "value",
                    buildJsonObject {
                        put("expand", settings.expand)
                        put("during", settings.during.name)
                        put("after", settings.after.name)
                    },
                )
            },
        )

    companion object {
        /** The two model ids `ModelPage` offers, in Rust `OnboardingModel::ALL` order. */
        val MODEL_IDS: List<String> = listOf(ProviderKind.DEEPSEEK.defaultModel, DEEPSEEK_PRO)

        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults (WELCOME + legacy defaults) instead
         * of failing.
         */
        fun restore(savedJson: String?): OnboardingController = OnboardingController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `OnboardingEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun onboardingEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
