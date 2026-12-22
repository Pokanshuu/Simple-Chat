package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Input panels of the Rust composer state machine (`chat_ui::composer_ui::ComposerPanel`).
 *
 * [wire] is the exact snake_case string used by the Rust serde representation.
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
 * Immutable snapshot owned and produced by Rust (`chat_ui::composer_ui::ComposerUiState`).
 *
 * Property order and defaults are aligned with the Rust struct: encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `ComposerUiControllerTest` and `composer_ui.rs`). All fields are read-only;
 * the only way to change them is dispatching an event through
 * [ComposerUiController], which returns a fresh native snapshot.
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
 * JSON dialect shared with Rust. `encodeDefaults` keeps null/default fields on
 * the wire (so the Kotlin default encodes exactly like the Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots after Rust adds
 * fields.
 */
internal val ComposerUiJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** Maps a Rust wire panel to the enum `ChatScreen`/`InputPanels.kt` render. */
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
 * Compose-facing wrapper around the Rust composer UI state machine
 * (`chat_ui::composer_ui::ComposerUiState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. Defaults, transitions and invariants live only in
 * Rust; nothing here retains an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot; read `state.panel`,
 * `state.composerExpanded`, `state.imageMode`, `state.imageAspectRatio`,
 * `state.pickedImageModel` inside composition like any other Compose state.
 * `ChatScreen` derives its `panel`/`composerExpanded`/`imageMode`/... `val`s
 * from it. It changes only after a successful [dispatch]; a closed controller
 * or a rejected event leaves it untouched.
 *
 * ### Side effects Rust cannot perform
 * The state machine owns only the five composer values. Everything around them
 * stays at the `ChatScreen` call site: dismissing focus/keyboard
 * (`dismissInput`, with its text-selection preservation), `textSelection`
 * dismissal, launching the reference picker, moving the image prompt between
 * the text fields, draft persistence, attachments and the image option data.
 * When a panel closes, focus/keyboard dismissal is still the caller's job
 * ([openPanel] in `ChatScreen` does both, and `closePanel` callers keep their
 * existing `dismissInput` calls).
 *
 * ### Lifecycle
 * Create with `rememberSaveable(saver = ...)` that saves [saveJson] and
 * restores via [restore] (the snapshot is per-conversation and survives
 * leaving/re-entering the chat screen), and release with [close] from
 * `DisposableEffect`. [close] is idempotent and safe to call from any thread;
 * a closed controller rejects further dispatches (`null`) and keeps returning
 * its last [state] / [saveJson] so a late save cannot crash. Closing the
 * controller never affects other controllers or the shell state machine.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible restore
 * JSON is *not* an error: Rust starts from `Default` so a stale saved state
 * never blocks startup.
 */
class ComposerUiController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ComposerUiStateDto by mutableStateOf(ComposerUiStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ComposerUiController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The composer UI state machine lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.composerUiNew(restoreJson)
        check(created != 0L) {
            "NativeCore.composerUiNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.composerUiSnapshot(created)
                ?: error("NativeCore.composerUiSnapshot returned null for a fresh handle")
            state = ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after composerUiNew.
            NativeCore.composerUiFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /**
     * Applies one JSON event (`{"type":"..."}`, see `chat_ui::composer_ui::ComposerUiEvent`)
     * and publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`/panel, missing
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): ComposerUiStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.composerUiDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ComposerUiJson.decodeFromString(ComposerUiStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /**
     * Snapshot to persist (for example in `rememberSaveable`). Uses the
     * authoritative Rust snapshot while open; after [close] it re-encodes the
     * last published [state] so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.composerUiSnapshot(current) else null
        snapshot ?: ComposerUiJson.encodeToString(ComposerUiStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.composerUiFree(current)
        }
    }

    // ── Conversation ─────────────────────────────────────────────────────────

    /**
     * `{"type":"switchConversation","key":"..."}`: a different key resets the
     * whole composer (panel, expansion, image mode, aspect ratio, model); the
     * same key is a no-op so re-entering the screen keeps the snapshot.
     */
    fun switchConversation(key: String): ComposerUiStateDto? =
        dispatch(composerEvent("switchConversation") { put("key", key) })

    // ── Panels / expansion ───────────────────────────────────────────────────

    /**
     * `{"type":"openPanel","panel":"...","gpt":...}`: open [panel], or close it
     * when it is already open; always collapses the expanded composer. [gpt]
     * mirrors the active tool-panel style for the matching [backPanel].
     *
     * Callers still dismiss focus/keyboard themselves (`dismissInput` with the
     * right text-field selection).
     */
    fun openPanel(panel: ComposerPanelDto, gpt: Boolean): ComposerUiStateDto? =
        dispatch(composerEvent("openPanel") {
            put("panel", panel.wire)
            put("gpt", gpt)
        })

    /** `{"type":"closePanel"}`: close whichever panel is open (no other change). */
    fun closePanel(): ComposerUiStateDto? = dispatch(composerEvent("closePanel"))

    /**
     * `{"type":"backPanel","gpt":...}`: back from the open panel.
     * `thinking`/`stats`/`settings` go to `attach` in GPT tool style and to
     * `none` otherwise; every other panel goes to `none`.
     */
    fun backPanel(gpt: Boolean): ComposerUiStateDto? =
        dispatch(composerEvent("backPanel") { put("gpt", gpt) })

    /** `{"type":"setExpanded","value":...}`: expanding closes any open panel. */
    fun setExpanded(value: Boolean): ComposerUiStateDto? =
        dispatch(composerEvent("setExpanded") { put("value", value) })

    /** `{"type":"toggleExpanded"}`: close any panel, then flip the expanded composer. */
    fun toggleExpanded(): ComposerUiStateDto? = dispatch(composerEvent("toggleExpanded"))

    // ── Image mode ───────────────────────────────────────────────────────────

    /**
     * `{"type":"setImageMode","value":...}`: leaving image mode closes an
     * image-only panel but keeps the chosen aspect ratio and model.
     */
    fun setImageMode(value: Boolean): ComposerUiStateDto? =
        dispatch(composerEvent("setImageMode") { put("value", value) })

    /**
     * `{"type":"setImageAspectRatio","value":...}`: `null` (or empty) selects
     * the default ratio; empty strings are normalized to `null` by Rust too.
     */
    fun setImageAspectRatio(value: String?): ComposerUiStateDto? =
        dispatch(composerEvent("setImageAspectRatio") { putNullable("value", value) })

    /**
     * `{"type":"setPickedImageModel","value":...}`: `null` (or empty) means
     * "first model in the catalog".
     */
    fun setPickedImageModel(value: String?): ComposerUiStateDto? =
        dispatch(composerEvent("setPickedImageModel") { putNullable("value", value) })

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): ComposerUiController = ComposerUiController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `ComposerUiEvent` expects. `buildJsonObject` is used instead
 * of serializing a Kotlin event class so the wire names are visible at each call
 * site and cannot drift through serializer defaults.
 */
private fun composerEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()

/** Writes an explicit `null` for a cleared optional selection (camelCase wire). */
private fun JsonObjectBuilder.putNullable(name: String, value: String?) {
    put(name, value?.let(::JsonPrimitive) ?: JsonNull)
}
