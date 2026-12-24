package com.simplechat.app.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Compose-facing wrapper around the Rust shell state machine
 * (`chat_ui::shell::ShellState`).
 *
 * The controller is thin on purpose: it owns one native handle, turns each
 * semantic method into an explicit `{"type": ...}` JSON event, and publishes the
 * snapshot Rust returns. Defaults, transitions and invariants live only in
 * Rust; nothing here retains an Android `Context`, `ViewModel` or `Activity`.
 *
 * ### Reading state
 * `state` is a Compose `mutableStateOf` snapshot; read `state.route`,
 * `state.searchMode`, `state.wideSidebarVisible`, ... inside composition like
 * any other Compose state. It changes only after a successful [dispatch]; a
 * closed controller or a rejected event leaves it untouched.
 *
 * ### Side effects Rust cannot perform
 * Rust owns only the shell snapshot. Two RootScreen actions also touch the
 * history view model and must stay at the call site:
 *  - leaving search clears the query: call `historyViewModel.updateQuery("")`
 *    wherever the UI used to call its local `exitSearch()`;
 *  - closing the drawer / leaving selection calls `historyViewModel.exitSelection()`,
 *    and opening a search hit still calls `chatViewModel.openConversation(...)`.
 *
 * ### Lifecycle
 * Create with `remember { ShellController() }` (or a `rememberSaveable` Saver
 * that saves [saveJson] and restores via [restore]) and release with
 * [close] from `DisposableEffect`. [close] is idempotent and safe to call from
 * any thread; a closed controller rejects further dispatches (`null`) and keeps
 * returning its last [state] / [saveJson] so a late save cannot crash.
 *
 * ### Native availability
 * A real native library is required. If [NativeCore.enabled] is `false`
 * (`RUST_ENABLED=false`, e.g. the legacy `:app` module) construction throws a
 * clear [IllegalStateException] instead of silently keeping a second Kotlin
 * state machine in sync. Corrupt or incompatible restore JSON is *not* an
 * error: Rust starts from `Default` so a stale saved state never blocks startup.
 */
class ShellController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ShellStateDto by mutableStateOf(ShellStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ShellController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The shell state machine lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.shellNew(restoreJson)
        check(created != 0L) {
            "NativeCore.shellNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.shellSnapshot(created)
                ?: error("NativeCore.shellSnapshot returned null for a fresh handle")
            state = ShellStateJson.decodeFromString(ShellStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            // Never leak the native handle if construction fails after shellNew.
            NativeCore.shellFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /**
     * Applies one JSON event (`{"type":"..."}`, see `chat_ui::shell::ShellEvent`)
     * and publishes the resulting snapshot.
     *
     * @return the new [state], or `null` when the controller is closed or Rust
     *   rejected the event (malformed JSON, unknown `type`/route). In that case
     *   [state] is unchanged.
     */
    fun dispatch(eventJson: String): ShellStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.shellDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ShellStateJson.decodeFromString(ShellStateDto.serializer(), snapshot)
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
        val snapshot = if (current != 0L) NativeCore.shellSnapshot(current) else null
        snapshot ?: ShellStateJson.encodeToString(ShellStateDto.serializer(), state)
    }

    /** Releases the native handle. Idempotent; subsequent dispatches return `null`. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeCore.shellFree(current)
        }
    }

    // ── Route events ─────────────────────────────────────────────────────────

    /** `{"type":"navigate","route":"..."}`: jump to a route; leaving chat exits search. */
    fun navigate(route: ShellRoute): ShellStateDto? =
        dispatch(shellEvent("navigate") { put("route", route.wire) })

    /**
     * `{"type":"openSettings"[,"entry":"..."]}`: open settings at [entry]
     * (`null` = root). `ImageApi`/`ApiProfiles` select their dedicated route.
     */
    fun openSettings(entry: ShellSettingsEntry? = null): ShellStateDto? =
        dispatch(shellEvent("openSettings") { if (entry != null) put("entry", entry.wire) })

    /** `{"type":"openFavorites"}`: switch to favorites; leaving chat exits search. */
    fun openFavorites(): ShellStateDto? = dispatch(shellEvent("openFavorites"))

    /** `{"type":"backToChat"}`: back to the chat route from any page. */
    fun backToChat(): ShellStateDto? = dispatch(shellEvent("backToChat"))

    // ── Search events ────────────────────────────────────────────────────────

    /**
     * `{"type":"openSearch","docked":...}`: enter search on chat, clear any
     * reading flag/selected key and remember whether it was opened from the
     * docked wide sidebar.
     */
    fun openSearch(docked: Boolean = false): ShellStateDto? =
        dispatch(shellEvent("openSearch") { put("docked", docked) })

    /**
     * `{"type":"exitSearch"}`: leave search, clear reading/selection, and
     * restore the wide sidebar only if the finished search was docked.
     * Call `historyViewModel.updateQuery("")` next to this call.
     */
    fun exitSearch(): ShellStateDto? = dispatch(shellEvent("exitSearch"))

    /**
     * `{"type":"selectSearchResult","key":"..."}`: highlight [key] and enter
     * reading mode. Enters search on the chat route when needed.
     */
    fun selectSearchResult(key: String): ShellStateDto? =
        dispatch(shellEvent("selectSearchResult") { put("key", key) })

    /**
     * `{"type":"clearSelectedSearchResult"}`: the query changed, so drop the
     * highlight and leave reading mode while staying in search.
     */
    fun clearSelectedSearchResult(): ShellStateDto? = dispatch(shellEvent("clearSelectedSearchResult"))

    /**
     * `{"type":"setReadingSearchResult","value":...}`: `true` enters search on
     * chat and marks a result as being read; `false` also clears the selected
     * key so no stale highlight survives.
     */
    fun setReadingSearchResult(value: Boolean): ShellStateDto? =
        dispatch(shellEvent("setReadingSearchResult") { put("value", value) })

    /**
     * `{"type":"setSearchWasDocked","value":...}`: `true` implies search mode on
     * chat; `false` only clears the marker.
     */
    fun setSearchWasDocked(value: Boolean): ShellStateDto? =
        dispatch(shellEvent("setSearchWasDocked") { put("value", value) })

    /**
     * `{"type":"beginOpenSearchResult"}`: mark an in-flight search-result open
     * (call after [selectSearchResult]); Rust ignores it unless a selected hit
     * is being read, and clears it when search/reading ends.
     */
    fun beginOpenSearchResult(): ShellStateDto? = dispatch(shellEvent("beginOpenSearchResult"))

    /** `{"type":"finishOpenSearchResult"}`: clear the in-flight open guard. */
    fun finishOpenSearchResult(): ShellStateDto? = dispatch(shellEvent("finishOpenSearchResult"))

    // ── Preferences ──────────────────────────────────────────────────────────

    /** `{"type":"setWideSidebarVisible","value":...}`. */
    fun setWideSidebarVisible(value: Boolean): ShellStateDto? =
        dispatch(shellEvent("setWideSidebarVisible") { put("value", value) })

    /** `{"type":"toggleWideSidebar"}`: the wide chat hamburger. */
    fun toggleWideSidebar(): ShellStateDto? = dispatch(shellEvent("toggleWideSidebar"))

    /** `{"type":"togglePinnedGroup"}`: collapse/expand the pinned group. */
    fun togglePinnedGroup(): ShellStateDto? = dispatch(shellEvent("togglePinnedGroup"))

    companion object {
        /**
         * Restores a controller from [saveJson] output. `null`, blank or corrupt
         * JSON starts from the Rust defaults instead of failing.
         */
        fun restore(savedJson: String?): ShellController = ShellController(savedJson)
    }
}

/**
 * Builds one event object with explicit keys, in the exact shape Rust's
 * internally-tagged `ShellEvent` expects. `buildJsonObject` is used instead of
 * serializing a Kotlin event class so the wire names are visible at each call
 * site and cannot drift through serializer defaults.
 */
private fun shellEvent(type: String, fields: JsonObjectBuilder.() -> Unit = {}): String =
    buildJsonObject {
        put("type", type)
        fields()
    }.toString()
