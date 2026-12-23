package com.simplechat.app.ui.chat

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

/** One `messageId -> expanded` manual thinking-panel pin. */
@Serializable
data class ThinkingOverrideDto(
    val messageId: String = "",
    val expanded: Boolean = false,
)

/**
 * Immutable insertion-ordered thinking-panel override snapshot owned by Rust
 * (`chat_ui::thinking_overrides::ThinkingOverridesState`).
 *
 * Order is oldest-write-first; updating an existing id keeps its position and
 * a new id at capacity evicts the oldest entry. Default DTO encodes
 * byte-identically to Rust: `{"overrides":[]}`.
 */
@Serializable
data class ThinkingOverridesStateDto(
    val overrides: List<ThinkingOverrideDto> = emptyList(),
)

/** JSON dialect shared with Rust (defaults + explicit nulls + forward-compatible reads). */
internal val ThinkingOverridesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust per-message thinking override state
 * (`chat_ui::thinking_overrides`), the 12th independent Rust UI state registry.
 *
 * `ChatViewModel` used to keep `var thinkingOverrides by mutableStateOf<Map<String,
 * Boolean>>(emptyMap())` plus the capacity/eviction logic. That map now lives
 * in Rust: the controller owns one native handle, sends explicit events and
 * publishes the snapshot Rust returns; it keeps no second Kotlin copy.
 *
 * Events (see `chat_ui::thinking_overrides::ThinkingOverridesEvent`):
 * - [setExpanded] — `{"type":"setExpanded","messageId":...,"expanded":...}`:
 *   old `setThinkingExpanded` (insert at tail, update in place, evict oldest
 *   only when adding a new id at capacity 1000). Blank ids are ignored.
 * - [clear] — `{"type":"clear","messageId":...}`: old `clearThinkingOverride`.
 * - [reset] — `{"type":"close"}`: clear every pin while keeping the handle.
 *
 * [overrides] is a linked map derived from the latest Rust snapshot for
 * `MessageList`/`StickyThinkingHeader` lookups. The process-local lifetime is
 * unchanged: never persisted, kept across scrolling/conversation switches,
 * reset on process death. [saver]/[restore] exist for callers that explicitly
 * want `rememberSaveable`; `ChatViewModel` closes the controller in
 * `onCleared()`.
 */
class ThinkingOverridesController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ThinkingOverridesStateDto by mutableStateOf(ThinkingOverridesStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ThinkingOverridesController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The thinking override state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.thinkingOverridesNew(restoreJson)
        check(created != 0L) {
            "NativeCore.thinkingOverridesNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.thinkingOverridesSnapshot(created)
                ?: error("NativeCore.thinkingOverridesSnapshot returned null for a fresh handle")
            state = ThinkingOverridesJson.decodeFromString(ThinkingOverridesStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.thinkingOverridesFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Insertion-ordered `messageId -> expanded` map derived from the Rust snapshot. */
    val overrides: Map<String, Boolean>
        get() = state.overrides.asSequence().associateTo(LinkedHashMap()) { it.messageId to it.expanded }

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ThinkingOverridesStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.thinkingOverridesDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ThinkingOverridesJson.decodeFromString(ThinkingOverridesStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to the last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.thinkingOverridesSnapshot(current) else null
        snapshot ?: ThinkingOverridesJson.encodeToString(ThinkingOverridesStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ThinkingOverridesStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.thinkingOverridesFree(current)
        }
    }

    /** Pin a message's thinking panel open/closed (old `setThinkingExpanded`). */
    fun setExpanded(messageId: String, expanded: Boolean): ThinkingOverridesStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "setExpanded")
                put("messageId", messageId)
                put("expanded", expanded)
            }.toString(),
        )

    /** Forget one message's manual state (old `clearThinkingOverride`). */
    fun clear(messageId: String): ThinkingOverridesStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "clear")
                put("messageId", messageId)
            }.toString(),
        )

    /** Clear every override while keeping the handle usable. */
    fun reset(): ThinkingOverridesStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        fun restore(savedJson: String?): ThinkingOverridesController = ThinkingOverridesController(savedJson)

        val saver: Saver<ThinkingOverridesController, String> = Saver(
            save = { it.saveJson() },
            restore = { ThinkingOverridesController.restore(it) },
        )
    }
}
