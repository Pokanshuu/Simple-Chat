package com.simplechat.app.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable

/** Rust snapshot for `chat_ui::row_menu_state`. */
@Serializable
data class RowMenuStateDto(
    val openTarget: String? = null,
)

internal val RowMenuStateJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around Rust page-level open-row menu target
 * (`chat_ui::row_menu_state`, the 39th stateful UI registry).
 *
 * One handle per list/sheet page identifies which row's context menu is open;
 * rows call [isOpen] with their stable key and [open]/[close] on interaction.
 * This replaces one Compose `remember { menuOpen }` per row without creating
 * a Rust handle per row (which would add JNI work while scrolling).
 */
class RowMenuStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    private var handle: Long = 0L

    var state: RowMenuStateDto by mutableStateOf(RowMenuStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "RowMenuStateController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). Row menu state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.rowMenuStateNew(restoreJson)
        check(created != 0L) {
            "NativeCore.rowMenuStateNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.rowMenuStateSnapshot(created)
                ?: error("NativeCore.rowMenuStateSnapshot returned null for a fresh handle")
            state = RowMenuStateJson.decodeFromString(RowMenuStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.rowMenuStateFree(created)
            throw failure
        }
        handle = created
    }

    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    val openTarget: String? get() = state.openTarget

    /** True while [target]'s row is the one whose menu is open. */
    fun isOpen(target: String): Boolean =
        target.isNotBlank() && state.openTarget == target

    fun dispatch(eventJson: String): RowMenuStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.rowMenuStateDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = RowMenuStateJson.decodeFromString(RowMenuStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Open [target]'s menu (replaces any other row's open target; blank clears). */
    fun open(target: String): RowMenuStateDto? = dispatch(
        buildJsonObject {
            put("type", "open")
            put("target", target)
        }.toString(),
    )

    /** Dismiss/select closed the open menu (no row open). */
    fun dismiss(): RowMenuStateDto? = dispatch("""{"type":"close"}""")

    fun reset(): RowMenuStateDto? = dispatch("""{"type":"reset"}""")

    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.rowMenuStateSnapshot(current) else null
        snapshot ?: RowMenuStateJson.encodeToString(RowMenuStateDto.serializer(), state)
    }

    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = RowMenuStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.rowMenuStateFree(current)
        }
    }

    companion object {
        fun restore(savedJson: String?): RowMenuStateController = RowMenuStateController(savedJson)

        val saver: Saver<RowMenuStateController, String> = Saver(
            save = { it.saveJson() },
            restore = { RowMenuStateController.restore(it) },
        )
    }
}
