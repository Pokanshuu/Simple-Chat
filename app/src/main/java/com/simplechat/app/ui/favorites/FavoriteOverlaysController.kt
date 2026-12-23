package com.simplechat.app.ui.favorites

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/**
 * Wire DTO for the folder-management sheet target:
 * `{"kind":"manage","favoriteId":null}`, `{"kind":"batch","favoriteId":null}`
 * or `{"kind":"single","favoriteId":"f1"}`.
 */
@Serializable
data class FavoriteSheetDto(
    val kind: String = "",
    val favoriteId: String? = null,
)

/**
 * Immutable Favorites dialog/sheet state owned by Rust
 * (`chat_ui::favorites_overlays::FavoriteOverlaysState`). All fields are
 * always present on the wire; default:
 * `{"sheet":null,"filterMenuOpen":false,"creatingFolder":false,"noteTargetId":null,"deleteTargetId":null,"viewerFavoriteId":null,"batchDeleteOpen":false}`.
 */
@Serializable
data class FavoriteOverlaysStateDto(
    val sheet: FavoriteSheetDto? = null,
    val filterMenuOpen: Boolean = false,
    val creatingFolder: Boolean = false,
    val noteTargetId: String? = null,
    val deleteTargetId: String? = null,
    val viewerFavoriteId: String? = null,
    val batchDeleteOpen: Boolean = false,
)

/** JSON dialect shared with Rust (explicit nulls/defaults + forward-compatible reads). */
internal val FavoriteOverlaysJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust Favorites overlay targets
 * (`chat_ui::favorites_overlays`), the 20th independent Rust UI state registry.
 *
 * `FavoritesScreen` used to keep seven Compose fields for the folder sheet,
 * filter menu, new-folder/note/delete/batch-delete confirmations and image
 * viewer. The target state now lives in Rust: this controller owns one native
 * handle, forwards open/close intents and publishes the returned snapshot.
 * Compose still resolves favorite entities against the live list, decodes the
 * viewer's image attachments, renders the dialogs and performs every VM side
 * effect. Blank favorite ids are ignored by Rust.
 */
class FavoriteOverlaysController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: FavoriteOverlaysStateDto by mutableStateOf(FavoriteOverlaysStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "FavoriteOverlaysController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Favorites overlay state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.favoriteOverlayNew(restoreJson)
        check(created != 0L) {
            "NativeCore.favoriteOverlayNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.favoriteOverlaySnapshot(created)
                ?: error("NativeCore.favoriteOverlaySnapshot returned null for a fresh handle")
            state = FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.favoriteOverlayFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val sheet: FavoriteSheetDto? get() = state.sheet
    val filterMenuOpen: Boolean get() = state.filterMenuOpen
    val creatingFolder: Boolean get() = state.creatingFolder
    val noteTargetId: String? get() = state.noteTargetId
    val deleteTargetId: String? get() = state.deleteTargetId
    val viewerFavoriteId: String? get() = state.viewerFavoriteId
    val batchDeleteOpen: Boolean get() = state.batchDeleteOpen

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): FavoriteOverlaysStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.favoriteOverlayDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = FavoriteOverlaysJson.decodeFromString(FavoriteOverlaysStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.favoriteOverlaySnapshot(current) else null
        snapshot ?: FavoriteOverlaysJson.encodeToString(FavoriteOverlaysStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = FavoriteOverlaysStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.favoriteOverlayFree(current)
        }
    }

    private fun openSheet(kind: String, favoriteId: String?): FavoriteOverlaysStateDto? = dispatch(
        buildJsonObject {
            put("type", "openSheet")
            put("kind", kind)
            put("favoriteId", favoriteId?.let(::JsonPrimitive) ?: JsonNull)
        }.toString(),
    )

    /** Top-bar folder management (rename / delete / create). */
    fun openSheetManage(): FavoriteOverlaysStateDto? = openSheet("manage", null)

    /** Batch add current selection to folders (only adds). */
    fun openSheetBatch(): FavoriteOverlaysStateDto? = openSheet("batch", null)

    /** Choose folders for one favorite; Rust ignores a blank id. */
    fun openSheetSingle(favoriteId: String): FavoriteOverlaysStateDto? = openSheet("single", favoriteId)

    fun closeSheet(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeSheet"}""")

    fun openFilterMenu(): FavoriteOverlaysStateDto? = dispatch("""{"type":"openFilterMenu"}""")

    fun closeFilterMenu(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeFilterMenu"}""")

    fun openCreateFolder(): FavoriteOverlaysStateDto? = dispatch("""{"type":"openCreateFolder"}""")

    fun closeCreateFolder(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeCreateFolder"}""")

    fun openNote(favoriteId: String): FavoriteOverlaysStateDto? = dispatchId("openNote", favoriteId)

    fun closeNote(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeNote"}""")

    fun openDelete(favoriteId: String): FavoriteOverlaysStateDto? = dispatchId("openDelete", favoriteId)

    fun closeDelete(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeDelete"}""")

    fun openViewer(favoriteId: String): FavoriteOverlaysStateDto? = dispatchId("openViewer", favoriteId)

    fun closeViewer(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeViewer"}""")

    fun openBatchDelete(): FavoriteOverlaysStateDto? = dispatch("""{"type":"openBatchDelete"}""")

    fun closeBatchDelete(): FavoriteOverlaysStateDto? = dispatch("""{"type":"closeBatchDelete"}""")

    private fun dispatchId(type: String, favoriteId: String): FavoriteOverlaysStateDto? = dispatch(
        buildJsonObject {
            put("type", type)
            put("favoriteId", favoriteId)
        }.toString(),
    )

    /** Forget every overlay/target while keeping the handle usable. */
    fun reset(): FavoriteOverlaysStateDto? = dispatch("""{"type":"reset"}""")

    companion object {
        fun restore(savedJson: String?): FavoriteOverlaysController = FavoriteOverlaysController(savedJson)

        val saver: Saver<FavoriteOverlaysController, String> = Saver(
            save = { it.saveJson() },
            restore = { FavoriteOverlaysController.restore(it) },
        )
    }
}
