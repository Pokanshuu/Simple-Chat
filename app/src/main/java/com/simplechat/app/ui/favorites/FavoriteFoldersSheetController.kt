package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Immutable Favorites folder-sheet local state owned by Rust
 * (`chat_ui::favorite_folders_sheet::FavoriteFoldersSheetState`). Default wire:
 * `{"checked":[],"creating":false,"renameTargetId":null,"deleteTargetId":null,"nameError":false,"closing":false}`.
 */
@Serializable
data class FavoriteFoldersSheetStateDto(
    val checked: List<String> = emptyList(),
    val creating: Boolean = false,
    val renameTargetId: String? = null,
    val deleteTargetId: String? = null,
    val nameError: Boolean = false,
    val closing: Boolean = false,
)

/** JSON dialect shared with Rust (explicit nulls/defaults + forward-compatible reads). */
internal val FavoriteFoldersSheetJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust folder-sheet local UI state
 * (`chat_ui::favorite_folders_sheet`), the 21st independent Rust UI state
 * registry.
 *
 * `FavoriteFoldersSheet` used to keep six Compose fields: provisional
 * `checked` folder selection, inline `creating` dialog, `renameTarget`
 * / `deleteTarget` folder ids, `nameError` flag and the `closing` latch that
 * makes `closeThen` run once while Liquid plays its fold animation. The state
 * now lives in Rust: this controller owns one native handle, forwards intents
 * and publishes the returned snapshot.
 *
 * Compose still resolves folder ids against the live `folders` list, owns the
 * Liquid fold `Animatable` and Dialog window, runs `onCreate`/`onRename`/
 * `onDelete`/`onApply`/`onDismiss`, and passes the provisional `checked` list
 * to apply. `seeded(selected)` initializes the provisional selection.
 */
class FavoriteFoldersSheetController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: FavoriteFoldersSheetStateDto by mutableStateOf(FavoriteFoldersSheetStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "FavoriteFoldersSheetController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Folder-sheet state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.favoriteFoldersSheetNew(restoreJson)
        check(created != 0L) {
            "NativeCore.favoriteFoldersSheetNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.favoriteFoldersSheetSnapshot(created)
                ?: error("NativeCore.favoriteFoldersSheetSnapshot returned null for a fresh handle")
            state = FavoriteFoldersSheetJson.decodeFromString(FavoriteFoldersSheetStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.favoriteFoldersSheetFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Provisional selection for the apply button (application order preserved). */
    val checked: List<String> get() = state.checked
    val creating: Boolean get() = state.creating
    val renameTargetId: String? get() = state.renameTargetId
    val deleteTargetId: String? get() = state.deleteTargetId
    val nameError: Boolean get() = state.nameError

    /** Exit latch; set once by [beginClosing] and used by Compose `closeThen`. */
    val closing: Boolean get() = state.closing

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): FavoriteFoldersSheetStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.favoriteFoldersSheetDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = FavoriteFoldersSheetJson.decodeFromString(FavoriteFoldersSheetStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.favoriteFoldersSheetSnapshot(current) else null
        snapshot ?: FavoriteFoldersSheetJson.encodeToString(FavoriteFoldersSheetStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = FavoriteFoldersSheetStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.favoriteFoldersSheetFree(current)
        }
    }

    /** Replace provisional selection; Rust drops blanks and dedups in order. */
    fun setChecked(ids: List<String>): FavoriteFoldersSheetStateDto? = dispatch(
        buildJsonObject {
            put("type", "setChecked")
            put("ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
        }.toString(),
    )

    /** Toggle one folder id (ignored by Rust when blank or closing). */
    fun toggle(id: String): FavoriteFoldersSheetStateDto? = dispatch(
        buildJsonObject { put("type", "toggle"); put("id", id) }.toString(),
    )

    fun openCreate(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"openCreate"}""")

    fun closeCreate(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"closeCreate"}""")

    fun openRename(folderId: String): FavoriteFoldersSheetStateDto? = dispatchFolder("openRename", folderId)

    fun closeRename(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"closeRename"}""")

    fun openDelete(folderId: String): FavoriteFoldersSheetStateDto? = dispatchFolder("openDelete", folderId)

    fun closeDelete(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"closeDelete"}""")

    private fun dispatchFolder(type: String, folderId: String): FavoriteFoldersSheetStateDto? = dispatch(
        buildJsonObject { put("type", type); put("folderId", folderId) }.toString(),
    )

    /** Record the latest create/rename result (shows the inline error text). */
    fun setNameError(value: Boolean): FavoriteFoldersSheetStateDto? =
        dispatch("""{"type":"setNameError","value":$value}""")

    /** Latch exit; further opens/toggles are ignored by Rust. */
    fun beginClosing(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"beginClosing"}""")

    /** Forget all sheet-local state while keeping the handle usable. */
    fun reset(): FavoriteFoldersSheetStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): FavoriteFoldersSheetController = FavoriteFoldersSheetController(savedJson)

        /** New controller seeded with the caller's currently selected folder ids. */
        fun seeded(selected: List<String>): FavoriteFoldersSheetController = FavoriteFoldersSheetController(
            FavoriteFoldersSheetJson.encodeToString(
                FavoriteFoldersSheetStateDto.serializer(),
                FavoriteFoldersSheetStateDto(checked = selected),
            ),
        )

        val saver: Saver<FavoriteFoldersSheetController, String> = Saver(
            save = { it.saveJson() },
            restore = { FavoriteFoldersSheetController.restore(it) },
        )
    }
}
