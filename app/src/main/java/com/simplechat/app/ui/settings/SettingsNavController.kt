package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable settings-navigation snapshot owned and produced by Rust
 * (`chat_ui::settings_nav::SettingsNavState`).
 *
 * Property order and defaults are aligned with the Rust struct, so encoding the
 * default DTO is byte-identical to the native default snapshot (locked by
 * `SettingsNavControllerTest` and `settings_nav.rs`):
 * `{"page":"root","editingProfileId":null,"serviceVisit":0}`.
 *
 * The three fields are the state `SettingsScreen` used to keep in Compose:
 * - [page] ↔ the old `var page by rememberSaveable { ... }` (a [SettingsPage]
 *   wire id; see [SettingsNavController.page] for the typed view);
 * - [editingProfileId] ↔ the old `var editingProfileId by rememberSaveable`
 *   (the API profile the editor page is showing; kept when leaving the editor,
 *   just like the old variable);
 * - [serviceVisit] ↔ the old `var serviceVisit by remember` (bumped by every
 *   `openService` so a service page can tell a fresh visit from a plain
 *   recomposition; now survives Activity recreation through the Saver).
 *
 * The settings payload itself (`StoredSettings`, `ApiProfile`, API keys,
 * dialogs, `editingSettings`) deliberately stays in Kotlin: Rust only knows
 * which page is current and which profile id was remembered.
 */
@Serializable
data class SettingsNavStateDto(
    val page: String = SettingsPage.ROOT.wire,
    val editingProfileId: String? = null,
    val serviceVisit: Int = 0,
)

/**
 * JSON dialect shared with Rust. `encodeDefaults` and `explicitNulls` keep
 * default fields (including `"editingProfileId":null`) on the wire so the
 * Kotlin default encodes exactly like the Rust default; `ignoreUnknownKeys`
 * lets an older Kotlin layer read snapshots after Rust adds fields.
 */
internal val SettingsNavJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust settings-navigation state
 * (`chat_ui::settings_nav::SettingsNavState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. The page, the remembered profile id and the visit
 * counter live only in Rust; nothing here retains a second Kotlin state machine,
 * an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to Rust snapshot changes. [page] is the
 * typed [SettingsPage] view of `state.page`, [editingProfileId] and
 * [serviceVisit] are convenience getters over [state]. They change only after a
 * successful dispatch; a closed controller or a rejected event leaves them
 * untouched.
 *
 * ### Events (see `chat_ui::settings_nav::SettingsNavEvent`)
 * - [open] — `{"type":"open","page":"..."}`: switch page (old `page = X`).
 *   The remembered profile id and the visit counter are untouched. Opening
 *   `API_PROFILE` directly is honoured only if a profile id is already
 *   remembered; otherwise Rust falls back to `API_PROFILES` (the profile list),
 *   so the editor is entered through [openProfile].
 * - [openProfile] — `{"type":"openProfile","id":"..."}`: remember the profile
 *   id and switch to `API_PROFILE` (old `openProfile(profile)`). A blank id is
 *   ignored; a non-blank id is stored verbatim.
 * - [openService] — `{"type":"openService","page":"..."}`: bump `serviceVisit`
 *   by one and switch page (old `openService(target)`); every call bumps it,
 *   even re-opening the same page. Any valid page is accepted; the UI uses it
 *   for `SEARCH_API`, `FILES_API` and `IMAGE_API`.
 * - [back] — `{"type":"back"}`: go to the page's parent, or stay at `ROOT`
 *   (old `page = page.parent ?: SettingsPage.ROOT`). The remembered profile id
 *   and the visit counter are kept. `SettingsScreen` decides the two
 *   `startAt...` early-outs and the `savingService` / `serviceBack` branches
 *   before sending this event.
 *
 * ### Lifecycle and Saver
 * `SettingsScreen` creates one with `rememberSaveable(saver =
 * SettingsNavController.saver)` and closes it in `DisposableEffect`. The Saver
 * saves [saveJson] and restores through [restore], so an Activity recreation
 * (for example the language switch in appearance settings) keeps the current
 * page, the remembered profile id and the visit counter. `initialPage` comes
 * from `startAtImageApi` / `startAtApiProfiles` and only seeds a *fresh*
 * controller: `rememberSaveable`'s initializer does not run when a saved value
 * exists, and a non-null `restoreJson` always wins over `initialPage`.
 * [close] is idempotent and safe to call from any thread; a closed controller
 * rejects further dispatches (`null`) and keeps returning its last [state] /
 * [saveJson] so a late save cannot crash or resurrect state.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * construction throws a clear [IllegalStateException] instead of silently
 * keeping a second Kotlin state machine in sync. Corrupt or incompatible
 * restore JSON is *not* an error: Rust starts from `Default` (root) so a stale
 * saved state never blocks startup.
 */
class SettingsNavController(
    restoreJson: String? = null,
    initialPage: SettingsPage = SettingsPage.ROOT,
) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: SettingsNavStateDto by mutableStateOf(SettingsNavStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "SettingsNavController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The settings navigation state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.settingsNavNew(restoreJson)
        check(created != 0L) {
            "NativeCore.settingsNavNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.settingsNavSnapshot(created)
                ?: error("NativeCore.settingsNavSnapshot returned null for a fresh handle")
            var initial = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), snapshot)
            // `startAtImageApi` / `startAtApiProfiles` only seed a fresh controller.
            // A saved snapshot (or a caller-supplied restoreJson) is authoritative.
            if (restoreJson == null && initialPage != SettingsPage.ROOT) {
                val opened = NativeCore.settingsNavDispatch(
                    created,
                    settingsNavEvent("open") { put("page", initialPage.wire) },
                ) ?: error("NativeCore.settingsNavDispatch rejected the initial page ${initialPage.wire}")
                initial = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), opened)
            }
            state = initial
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after settingsNavNew.
            NativeCore.settingsNavFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Current page as the typed Kotlin enum; unknown wire ids fall back to [SettingsPage.ROOT]. */
    val page: SettingsPage get() = SettingsPage.fromWire(state.page)

    /** Remembered API-profile editor target, or `null` when no profile was opened yet. */
    val editingProfileId: String? get() = state.editingProfileId

    /** Number of `openService` visits so far; never decreases. */
    val serviceVisit: Int get() = state.serviceVisit

    /**
     * Applies one JSON event (`{"type":"..."}`, see
     * `chat_ui::settings_nav::SettingsNavEvent`) and publishes the resulting
     * snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`/page, missing/wrong
     *   field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): SettingsNavStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.settingsNavDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = SettingsNavJson.decodeFromString(SettingsNavStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /**
     * Snapshot to persist (used by [saver] for `rememberSaveable`). Uses the
     * authoritative Rust snapshot while open; after [close] it re-encodes the
     * last published [state] so a save during disposal is still valid.
     */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.settingsNavSnapshot(current) else null
        snapshot ?: SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.settingsNavFree(current)
        }
    }

    // ── Settings-navigation events ───────────────────────────────────────────

    /**
     * `{"type":"open","page":"..."}`: switch to [page] (old `page = SettingsPage.X`).
     * `editingProfileId` and `serviceVisit` are untouched. Opening
     * [SettingsPage.API_PROFILE] without a remembered profile id falls back to
     * [SettingsPage.API_PROFILES] in Rust; use [openProfile] to enter the editor.
     */
    fun open(page: SettingsPage): SettingsNavStateDto? =
        dispatch(settingsNavEvent("open") { put("page", page.wire) })

    /**
     * `{"type":"openProfile","id":"..."}`: remember [id] and switch to
     * [SettingsPage.API_PROFILE] (old `openProfile(profile)`). A blank id is
     * ignored and leaves the snapshot unchanged; a non-blank id is kept
     * verbatim and replaces any previously remembered id.
     */
    fun openProfile(id: String): SettingsNavStateDto? =
        dispatch(settingsNavEvent("openProfile") { put("id", id) })

    /**
     * `{"type":"openService","page":"..."}`: bump `serviceVisit` by one and
     * switch to [page] (old `openService(target) { serviceVisit++; page = target }`).
     * Used for the `SEARCH_API` / `FILES_API` / `IMAGE_API` editors; any valid
     * page is accepted by Rust and every call bumps the counter.
     */
    fun openService(page: SettingsPage): SettingsNavStateDto? =
        dispatch(settingsNavEvent("openService") { put("page", page.wire) })

    /**
     * `{"type":"back"}`: go to the current page's parent, or stay at
     * [SettingsPage.ROOT] (old `page = page.parent ?: SettingsPage.ROOT`).
     * `editingProfileId` and `serviceVisit` are kept.
     */
    fun back(): SettingsNavStateDto? = dispatch(settingsNavEvent("back"))

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults (root) instead of failing.
         */
        fun restore(savedJson: String?): SettingsNavController = SettingsNavController(savedJson)

        /**
         * `rememberSaveable` saver: persists the Rust snapshot and restores a
         * live controller from it. Mirrors the `Saver<ShellController, String>`
         * pattern in `RootScreen`.
         */
        val saver: Saver<SettingsNavController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsNavController.restore(it) },
        )
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `SettingsNavEvent` expects. `buildJsonObject` is used
 * instead of serializing a Kotlin event class so the wire names are visible at
 * each call site and cannot drift through serializer defaults.
 */
private fun settingsNavEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
