package com.simplechat.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Immutable settings-navigation snapshot produced by the pure Kotlin state
 * machine in `SettingsNavStateMachine.kt` (formerly owned by Rust
 * `chat_ui::settings_nav::SettingsNavState`).
 *
 * Property order and defaults are aligned with the historical Rust struct, so
 * encoding the default DTO is byte-identical to the saved default snapshot
 * (locked by `SettingsNavControllerTest` and `SettingsNavStateMachine`):
 * `{"page":"root","editingProfileId":null,"serviceVisit":0}`.
 *
 * The three fields are the state `SettingsScreen` keeps for navigation:
 * - [page] — current page wire id; see [SettingsNavController.page] for the
 *   typed view;
 * - [editingProfileId] — API profile the editor page is showing; kept when
 *   leaving the editor, just like the old `rememberSaveable` variable;
 * - [serviceVisit] — bumped by every `openService` so a service page can tell a
 *   fresh visit from a plain recomposition; now survives Activity recreation
 *   through the Saver.
 *
 * The settings payload itself (`StoredSettings`, `ApiProfile`, API keys,
 * dialogs, `editingSettings`) deliberately stays in Kotlin/Compose.
 */
@Serializable
data class SettingsNavStateDto(
    val page: String = SettingsPage.ROOT.wire,
    val editingProfileId: String? = null,
    val serviceVisit: Int = 0,
)

/**
 * JSON dialect of saved snapshots. `encodeDefaults` and `explicitNulls` keep
 * default fields (including `"editingProfileId":null`) on the wire so the
 * default DTO encodes byte-for-byte like the historical snapshot;
 * `ignoreUnknownKeys` lets an older build read snapshots written after fields
 * were added.
 */
internal val SettingsNavJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the settings-navigation state.
 *
 * The state machine lives in Kotlin (`SettingsNavStateMachine.kt`: typed
 * [SettingsNavEvent]s, pure `apply`, `normalized`, strict wire parsing). This
 * controller is a plain state holder: it keeps one immutable
 * [SettingsNavStateDto] in a Compose `mutableStateOf`, turns each semantic
 * method into the matching typed event, applies the pure transition and
 * publishes the result. It keeps no native handle and no Android `Context`,
 * `ViewModel` or `Activity`.
 *
 * ### Reading state
 * [state] is a Compose `mutableStateOf` snapshot, so reading it inside
 * composition subscribes the composable to changes. [page] is the typed
 * [SettingsPage] view of `state.page`; [editingProfileId] and [serviceVisit]
 * are convenience getters over [state].
 *
 * ### Events (see `SettingsNavStateMachine.kt`)
 * - [open] — switch page (old `page = X`). The remembered profile id and the
 *   visit counter are untouched. Opening `API_PROFILE` directly is honoured
 *   only if a profile id is already remembered; otherwise it normalizes to
 *   `API_PROFILES` (the profile list), so the editor is entered through
 *   [openProfile].
 * - [openProfile] — remember the profile id and switch to `API_PROFILE` (old
 *   `openProfile(profile)`). A blank id is ignored; a non-blank id is stored
 *   verbatim.
 * - [openService] — bump `serviceVisit` by one and switch page (old
 *   `openService(target)`); every call bumps it, even re-opening the same page.
 * - [back] — go to the page's parent, or stay at `ROOT` (old
 *   `page = page.parent ?: SettingsPage.ROOT`). `SettingsScreen` decides the
 *   two `startAt...` early-outs and the `savingService` / `serviceBack`
 *   branches before sending this event.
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
 * [close] is idempotent; after close the controller rejects further events,
 * keeps its last [state] and [saveJson] still encodes it so a late save cannot
 * crash or resurrect state.
 *
 * Corrupt or incompatible restore JSON is not an error: the controller starts
 * from defaults (`root`) so a stale saved state never blocks startup.
 */
class SettingsNavController(
    restoreJson: String? = null,
    initialPage: SettingsPage = SettingsPage.ROOT,
) : Closeable {
    /** Latest snapshot. A fresh controller may be seeded by `initialPage`. */
    var state: SettingsNavStateDto by mutableStateOf(
        when {
            restoreJson != null -> decodeSettingsNavState(restoreJson) ?: SettingsNavStateDto()
            initialPage != SettingsPage.ROOT -> SettingsNavStateDto().apply(SettingsNavEvent.Open(initialPage))
            else -> SettingsNavStateDto()
        },
    )
        private set

    private var isClosed = false

    /** `true` once [close] has been called. */
    val closed: Boolean get() = isClosed

    /** Current page as the typed Kotlin enum; unknown wire ids fall back to [SettingsPage.ROOT]. */
    val page: SettingsPage get() = SettingsPage.fromWire(state.page)

    /** Remembered API-profile editor target, or `null` when no profile was opened yet. */
    val editingProfileId: String? get() = state.editingProfileId

    /** Number of `openService` visits so far; never decreases. */
    val serviceVisit: Int get() = state.serviceVisit

    /**
     * Applies one JSON event (`{"type":"..."}`, see `SettingsNavStateMachine.kt`)
     * and publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or the
     *   event is malformed/unknown (malformed JSON, unknown `type`/page,
     *   missing/wrong field). In that case [state] is unchanged.
     */
    fun dispatch(eventJson: String): SettingsNavStateDto? {
        if (isClosed) return null
        val event = parseSettingsNavEvent(eventJson) ?: return null
        return publish(event)
    }

    private fun publish(event: SettingsNavEvent): SettingsNavStateDto? {
        if (isClosed) return null
        val next = state.apply(event)
        state = next
        return next
    }

    /**
     * Snapshot to persist (used by [saver] for `rememberSaveable`). Encodes the
     * current [state]; after [close] the last state is preserved so a save
     * during disposal is still valid.
     */
    fun saveJson(): String = SettingsNavJson.encodeToString(SettingsNavStateDto.serializer(), state)

    /** Stops accepting events. Idempotent; the last [state] / [saveJson] stay readable. */
    override fun close() {
        isClosed = true
    }

    // ── Settings-navigation events ───────────────────────────────────────────

    /**
     * Switch to [page] (old `page = SettingsPage.X`). `editingProfileId` and
     * `serviceVisit` are untouched. Opening [SettingsPage.API_PROFILE] without
     * a remembered profile id falls back to [SettingsPage.API_PROFILES]; use
     * [openProfile] to enter the editor.
     */
    fun open(page: SettingsPage): SettingsNavStateDto? = publish(SettingsNavEvent.Open(page))

    /**
     * Remember [id] and switch to [SettingsPage.API_PROFILE] (old
     * `openProfile(profile)`). A blank id is ignored and leaves the snapshot
     * unchanged; a non-blank id is kept verbatim and replaces any previously
     * remembered id.
     */
    fun openProfile(id: String): SettingsNavStateDto? = publish(SettingsNavEvent.OpenProfile(id))

    /**
     * Bump `serviceVisit` by one and switch to [page] (old
     * `openService(target) { serviceVisit++; page = target }`). Used for the
     * `SEARCH_API` / `FILES_API` / `IMAGE_API` editors; any valid page is
     * accepted and every call bumps the counter.
     */
    fun openService(page: SettingsPage): SettingsNavStateDto? = publish(SettingsNavEvent.OpenService(page))

    /**
     * Go to the current page's parent, or stay at [SettingsPage.ROOT] (old
     * `page = page.parent ?: SettingsPage.ROOT`). `editingProfileId` and
     * `serviceVisit` are kept.
     */
    fun back(): SettingsNavStateDto? = publish(SettingsNavEvent.Back)

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the defaults (root) instead of failing.
         */
        fun restore(savedJson: String?): SettingsNavController = SettingsNavController(savedJson)

        /**
         * `rememberSaveable` saver: persists the snapshot and restores a live
         * controller from it.
         */
        val saver: Saver<SettingsNavController, String> = Saver(
            save = { it.saveJson() },
            restore = { SettingsNavController.restore(it) },
        )
    }
}
