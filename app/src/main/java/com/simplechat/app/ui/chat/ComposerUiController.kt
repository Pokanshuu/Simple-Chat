package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Input panels of the former Rust composer state machine
 * (`chat_ui::composer_ui::ComposerPanel`).
 *
 * [wire] is the exact snake_case string used by the wire representation.
 * This is the DTO-side enum; `ChatScreen` maps it to the Compose-facing
 * [InputPanelState] with [toInputPanelState], so `InputPanels.kt` keeps using
 * the same enum it always did.
 */
@Serializable
enum class ComposerPanelDto(val wire: String) {
    @SerialName("none") None("none"),
    @SerialName("thinking") Thinking("thinking"),
    @SerialName("stats") Stats("stats"),
    @SerialName("settings") Settings("settings"),
    @SerialName("attach") Attach("attach"),
    @SerialName("image_models") ImageModels("image_models"),
    @SerialName("image_ratios") ImageRatios("image_ratios"),
}

/**
 * Immutable snapshot of the composer panels / expansion / image mode,
 * formerly owned and produced by Rust (`chat_ui::composer_ui::ComposerUiState`)
 * and now held by the pure-Kotlin [ComposerUiController].
 *
 * Property order and defaults are aligned with the former Rust struct:
 * encoding the default DTO is byte-identical to the native default snapshot
 * (locked by `ComposerUiControllerTest` and the ported `composer_ui.rs` tests).
 * All fields are read-only; the only way to change them is dispatching an
 * event through [ComposerUiController], which returns a fresh snapshot.
 *
 * Field mapping to the five values `ChatScreen` used to own locally:
 * - [panel] ↔ `panel` (`InputPanelState`)
 * - [composerExpanded] ↔ `composerExpanded`
 * - [imageMode] ↔ `imageMode`
 * - [imageAspectRatio] ↔ `imageAspectRatio`
 * - [pickedImageModel] ↔ `pickedImageModel`
 */
@Serializable
data class ComposerUiStateDto(
    val conversationKey: String = "",
    val panel: ComposerPanelDto = ComposerPanelDto.None,
    val composerExpanded: Boolean = false,
    val imageMode: Boolean = false,
    val imageAspectRatio: String? = null,
    val pickedImageModel: String? = null,
)

/**
 * JSON dialect of saved snapshots. `encodeDefaults` keeps null/default fields
 * on the wire (so the Kotlin default encodes exactly like the former Rust
 * default); `ignoreUnknownKeys` lets an older Kotlin layer read snapshots
 * after newer fields are added.
 */
internal val ComposerUiJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** Maps a wire panel to the enum `ChatScreen`/`InputPanels.kt` render. */
internal fun ComposerPanelDto.toInputPanelState(): InputPanelState = when (this) {
    ComposerPanelDto.None -> InputPanelState.NONE
    ComposerPanelDto.Thinking -> InputPanelState.THINKING
    ComposerPanelDto.Stats -> InputPanelState.STATS
    ComposerPanelDto.Settings -> InputPanelState.SETTINGS
    ComposerPanelDto.Attach -> InputPanelState.ATTACH
    ComposerPanelDto.ImageModels -> InputPanelState.IMAGE_MODELS
    ComposerPanelDto.ImageRatios -> InputPanelState.IMAGE_RATIOS
}

/** The inverse of [toInputPanelState], used for `openPanel`. */
internal fun InputPanelState.toComposerPanelDto(): ComposerPanelDto = when (this) {
    InputPanelState.NONE -> ComposerPanelDto.None
    InputPanelState.THINKING -> ComposerPanelDto.Thinking
    InputPanelState.STATS -> ComposerPanelDto.Stats
    InputPanelState.SETTINGS -> ComposerPanelDto.Settings
    InputPanelState.ATTACH -> ComposerPanelDto.Attach
    InputPanelState.IMAGE_MODELS -> ComposerPanelDto.ImageModels
    InputPanelState.IMAGE_RATIOS -> ComposerPanelDto.ImageRatios
}

/**
 * Compose-facing holder for the composer UI state (formerly Rust
 * `chat_ui::composer_ui::ComposerUiState`).
 *
 * The controller is thin on purpose: it owns one immutable snapshot and turns
 * each semantic method into an explicit typed [ComposerUiEvent] (or a strictly
 * decoded JSON event through [dispatch]) and publishes the result of the pure
 * Kotlin [ComposerUiMachine]. Defaults, transitions and invariants live in the
 * state machine; nothing here retains an Android `Context`, `ViewModel` or
 * `Activity`.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot; read `state.panel`,
 * `state.composerExpanded`, `state.imageMode`, `state.imageAspectRatio`,
 * `state.pickedImageModel` inside composition like any other Compose state.
 * `ChatScreen` derives its `panel`/`composerExpanded`/`imageMode`/... `val`s
 * from it. It changes only after a successful [dispatch]; a closed controller
 * or a rejected event leaves it untouched.
 *
 * ### Side effects that stay at the call site
 * The state machine owns only the five composer values. Everything around them
 * stays at the `ChatScreen` call site: dismissing focus/keyboard
 * (`dismissInput`, with its text-selection preservation), `textSelection`
 * dismissal, launching the reference picker, moving the image prompt between
 * the text fields, draft persistence, attachments and the image option data.
 * When a panel closes, focus/keyboard dismissal is still the caller's job.
 *
 * ### Lifecycle
 * Create with `rememberSaveable(saver = ...)` that saves [saveJson] and
 * restores via [restore] (the snapshot is per-conversation and survives
 * leaving/re-entering the chat screen), and release with [close] from
 * `DisposableEffect`. [close] is idempotent and safe to call from any thread;
 * a closed controller rejects further dispatches (`null`) and keeps returning
 * its last [state] / [saveJson] so a late save cannot crash. Closing the
 * controller never affects other controllers.
 *
 * ### Restore
 * A corrupt or incompatible restore JSON is *not* an error: construction falls
 * back to defaults so a stale saved state never blocks startup.
 */
class ComposerUiController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest immutable snapshot; corrupt restore JSON starts from defaults. */
    var state: ComposerUiStateDto by mutableStateOf(
        decodeComposerUiState(restoreJson) ?: ComposerUiStateDto(),
    )
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /**
     * Applies one JSON event (`{"type":"..."}`, see [ComposerUiEvent]) and
     * publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event is rejected (malformed JSON, unknown `type`/panel, missing
     *   field, wrong field type). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ComposerUiStateDto? {
        val event = parseComposerUiEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ComposerUiEvent): ComposerUiStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Encodes the
     * last published [state]; after [close] this still produces valid JSON.
     */
    fun saveJson(): String = synchronized(lock) {
        ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), state)
    }

    /** Releases the controller. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        synchronized(lock) { closedFlag = true }
    }

    // ── Conversation ─────────────────────────────────────────────────────────

    /**
     * A different key resets the whole composer (panel, expansion, image mode,
     * aspect ratio, model); the same key is a no-op so re-entering the screen
     * keeps the snapshot.
     */
    fun switchConversation(key: String): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.SwitchConversation(key))

    // ── Panels / expansion ───────────────────────────────────────────────────

    /**
     * Open [panel], or close it when it is already open; always collapses the
     * expanded composer. [gpt] mirrors the active tool-panel style for the
     * matching [backPanel].
     *
     * Callers still dismiss focus/keyboard themselves (`dismissInput` with the
     * right text-field selection).
     */
    fun openPanel(panel: ComposerPanelDto, gpt: Boolean): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.OpenPanel(panel, gpt))

    /** Close whichever panel is open (no other change). */
    fun closePanel(): ComposerUiStateDto? = applySafely(ComposerUiEvent.ClosePanel)

    /**
     * Back from the open panel. `thinking`/`stats`/`settings` go to `attach` in
     * GPT tool style and to `none` otherwise; every other panel goes to `none`.
     */
    fun backPanel(gpt: Boolean): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.BackPanel(gpt))

    /** Expanding closes any open panel. */
    fun setExpanded(value: Boolean): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.SetExpanded(value))

    /** Close any panel, then flip the expanded composer. */
    fun toggleExpanded(): ComposerUiStateDto? = applySafely(ComposerUiEvent.ToggleExpanded)

    // ── Image mode ───────────────────────────────────────────────────────────

    /**
     * Leaving image mode closes an image-only panel but keeps the chosen
     * aspect ratio and model.
     */
    fun setImageMode(value: Boolean): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.SetImageMode(value))

    /**
     * `null` (or empty) selects the default ratio; empty strings are
     * normalized to `null`.
     */
    fun setImageAspectRatio(value: String?): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.SetImageAspectRatio(value))

    /**
     * `null` (or empty) means "first model in the catalog".
     */
    fun setPickedImageModel(value: String?): ComposerUiStateDto? =
        applySafely(ComposerUiEvent.SetPickedImageModel(value))

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults instead of failing.
         */
        fun restore(savedJson: String?): ComposerUiController = ComposerUiController(savedJson)
    }
}
