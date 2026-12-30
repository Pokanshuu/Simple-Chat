package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/** One `messageId -> expanded` manual thinking-panel pin. */
@Serializable
data class ThinkingOverrideDto(
    val messageId: String = "",
    val expanded: Boolean = false,
)

/**
 * Immutable insertion-ordered thinking-panel override snapshot (formerly owned
 * and produced by Rust `chat_ui::thinking_overrides::ThinkingOverridesState`).
 *
 * Order is oldest-write-first; updating an existing id keeps its position and
 * a new id at capacity evicts the oldest entry. Default DTO encodes
 * byte-identically to the former Rust snapshot: `{"overrides":[]}`.
 */
@Serializable
data class ThinkingOverridesStateDto(
    val overrides: List<ThinkingOverrideDto> = emptyList(),
)

/** JSON dialect of saved snapshots (defaults + explicit nulls + forward-compatible reads). */
internal val ThinkingOverridesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the per-message thinking override state (formerly
 * Rust `chat_ui::thinking_overrides`, the 12th independent UI state registry).
 *
 * `ChatViewModel` used to keep `var thinkingOverrides by mutableStateOf<Map<String,
 * Boolean>>(emptyMap())` plus the capacity/eviction logic. That map now lives
 * in the pure-Kotlin [ThinkingOverridesMachine] behind this controller: the
 * controller owns one immutable snapshot, forwards typed events and publishes
 * the returned snapshot; it keeps no second Kotlin copy.
 *
 * Events (see [ThinkingOverridesEvent]):
 * - [setExpanded] — old `setThinkingExpanded` (insert at tail, update in place,
 *   evict oldest only when adding a new id at capacity 1000). Blank ids are
 *   ignored.
 * - [clear] — old `clearThinkingOverride`.
 * - [reset] — clear every pin while keeping the controller usable.
 *
 * [overrides] is a linked map derived from the latest snapshot for
 * `MessageList`/`StickyThinkingHeader` lookups. The process-local lifetime is
 * unchanged: never persisted, kept across scrolling/conversation switches,
 * reset on process death. [saver]/[restore] exist for callers that explicitly
 * want `rememberSaveable`; `ChatViewModel` closes the controller in
 * `onCleared()`.
 */
class ThinkingOverridesController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ThinkingOverridesStateDto by mutableStateOf(
        decodeThinkingOverridesState(restoreJson) ?: ThinkingOverridesStateDto(),
    )
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Insertion-ordered `messageId -> expanded` map derived from the snapshot. */
    val overrides: Map<String, Boolean>
        get() = state.overrides.asSequence().associateTo(LinkedHashMap()) { it.messageId to it.expanded }

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ThinkingOverridesStateDto? {
        val event = parseThinkingOverridesEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ThinkingOverridesEvent): ThinkingOverridesStateDto? = synchronized(lock) {
        if (closedFlag) return null
        val next = state.apply(event)
        state = next
        next
    }

    /** Snapshot for [saver]; encodes the current state. */
    fun saveJson(): String = synchronized(lock) {
        ThinkingOverridesJson.encodeToString(ThinkingOverridesStateDto.serializer(), state)
    }

    /** Marks the controller closed and resets [state]; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ThinkingOverridesStateDto()
        }
    }

    /** Pin a message's thinking panel open/closed (old `setThinkingExpanded`). */
    fun setExpanded(messageId: String, expanded: Boolean): ThinkingOverridesStateDto? =
        applySafely(ThinkingOverridesEvent.SetExpanded(messageId, expanded))

    /** Forget one message's manual state (old `clearThinkingOverride`). */
    fun clear(messageId: String): ThinkingOverridesStateDto? =
        applySafely(ThinkingOverridesEvent.Clear(messageId))

    /** Clear every override while keeping the controller usable. */
    fun reset(): ThinkingOverridesStateDto? = applySafely(ThinkingOverridesEvent.Close)

    companion object {
        fun restore(savedJson: String?): ThinkingOverridesController = ThinkingOverridesController(savedJson)

        val saver: Saver<ThinkingOverridesController, String> = Saver(
            save = { it.saveJson() },
            restore = { ThinkingOverridesController.restore(it) },
        )
    }
}
