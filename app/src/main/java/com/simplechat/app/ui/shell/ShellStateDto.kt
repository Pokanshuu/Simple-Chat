package com.simplechat.app.ui.shell

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Routes of the Rust shell state machine (`chat_ui::shell::ShellRoute`).
 * [wire] is the exact string value used by the Rust serde representation.
 */
@Serializable
enum class ShellRoute(val wire: String) {
    @SerialName("chat") Chat("chat"),
    @SerialName("favorites") Favorites("favorites"),
    @SerialName("settings") Settings("settings"),
    @SerialName("image_settings") ImageSettings("image_settings"),
    @SerialName("api_settings") ApiSettings("api_settings"),
}

/** Settings destination (`chat_ui::shell::ShellSettingsEntry`). */
@Serializable
enum class ShellSettingsEntry(val wire: String) {
    @SerialName("root") Root("root"),
    @SerialName("image_api") ImageApi("image_api"),
    @SerialName("api_profiles") ApiProfiles("api_profiles"),
}

/**
 * Immutable snapshot owned and produced by Rust (`chat_ui::shell::ShellState`).
 *
 * Property order and defaults are aligned with the Rust struct: the KDoc order
 * below matches `ShellState`'s field order, [wideSidebarVisible] and
 * [pinnedGroupExpanded] default to `true`, and encoding the default DTO is
 * byte-identical to the native default snapshot (locked by `ShellControllerTest`).
 *
 * All fields are exposed read-only; the only way to change them is dispatching
 * an event through [ShellController], which returns a fresh native snapshot.
 */
@Serializable
data class ShellStateDto(
    val route: ShellRoute = ShellRoute.Chat,
    val settingsEntry: ShellSettingsEntry = ShellSettingsEntry.Root,
    val searchMode: Boolean = false,
    val readingSearchResult: Boolean = false,
    val selectedSearchResultKey: String? = null,
    val searchWasDocked: Boolean = false,
    val wideSidebarVisible: Boolean = true,
    val pinnedGroupExpanded: Boolean = true,
    /** In-flight search-result open guard; valid only while reading a selected hit. */
    val openingSearchResult: Boolean = false,
)

/**
 * JSON dialect shared with Rust. `encodeDefaults` keeps null/default fields on
 * the wire (so the Kotlin default encodes exactly like the Rust default);
 * `ignoreUnknownKeys` lets an older Kotlin layer read snapshots after Rust adds
 * fields.
 */
internal val ShellStateJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}
