package com.simplechat.app.ui.shell

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Routes of the shell state machine (formerly `chat_ui::shell::ShellRoute`).
 * [wire] is the exact string value used by the saved snapshot / former serde
 * representation, so persisted state stays readable.
 */
@Serializable
enum class ShellRoute(val wire: String) {
    @SerialName("chat") Chat("chat"),
    @SerialName("favorites") Favorites("favorites"),
    @SerialName("settings") Settings("settings"),
    @SerialName("image_settings") ImageSettings("image_settings"),
    @SerialName("api_settings") ApiSettings("api_settings"),
}

/** Settings destination (formerly `chat_ui::shell::ShellSettingsEntry`). */
@Serializable
enum class ShellSettingsEntry(val wire: String) {
    @SerialName("root") Root("root"),
    @SerialName("image_api") ImageApi("image_api"),
    @SerialName("api_profiles") ApiProfiles("api_profiles"),
}

/**
 * Immutable snapshot of the Kotlin shell state machine (formerly
 * `chat_ui::shell::ShellState`).
 *
 * Property order and defaults are aligned with the former Rust struct: the
 * KDoc order below matches `ShellState`'s field order, [wideSidebarVisible] and
 * [pinnedGroupExpanded] default to `true`, and encoding the default DTO is
 * byte-identical to the historical default snapshot (locked by
 * `ShellControllerTest` and `ShellStateTest`), so old saved state restores.
 *
 * All fields are immutable; the only way to change them is a typed event
 * through [ShellController], which publishes a fresh snapshot.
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
 * JSON dialect of saved snapshots ([ShellController.saveJson] /
 * [decodeShellState]). `encodeDefaults` keeps null/default fields on the wire
 * (so the default snapshot encodes byte-for-byte like the historical Rust
 * default); `ignoreUnknownKeys` lets a running build read snapshots written
 * after new fields were added.
 */
internal val ShellStateJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}
