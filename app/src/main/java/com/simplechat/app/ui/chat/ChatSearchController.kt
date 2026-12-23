package com.simplechat.app.ui.chat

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
 * Wire DTO of the active chat search jump (`chat_ui::chat_search::SearchTargetState`).
 * `request` is the fresh per-jump token from the monotonic Rust counter; `ready`
 * flips only when the current message list acknowledges that exact token.
 */
@Serializable
data class SearchTargetDto(
    val messageId: String = "",
    val query: String = "",
    val request: Long = 0,
    val ready: Boolean = false,
    val reasoningMatch: Boolean = false,
)

/**
 * Immutable chat search navigation snapshot owned by Rust
 * (`chat_ui::chat_search::ChatSearchState`): the active target (or `null`) and
 * the monotonic request counter. Default wire shape:
 * `{"target":null,"counter":0}`.
 */
@Serializable
data class ChatSearchStateDto(
    val target: SearchTargetDto? = null,
    val counter: Long = 0,
)

/** JSON dialect shared with Rust (defaults + explicit nulls + forward-compatible reads). */
internal val ChatSearchJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing wrapper around the Rust in-conversation search navigation
 * state (`chat_ui::chat_search`), the 13th independent Rust UI state registry.
 *
 * `ChatViewModel` used to keep `var searchTarget by mutableStateOf<SearchTarget?>`
 * plus `private var searchRequest`, `markSearchReady`, `dismissSearch` and the
 * open/new-conversation assignments. That state now lives in Rust: this
 * controller owns one native handle, turns each intent into an explicit JSON
 * event and publishes the returned snapshot. It keeps no second Kotlin state
 * machine.
 *
 * Events (see `chat_ui::chat_search::ChatSearchEvent`):
 * - [request] — `{"type":"request","messageId":...,"query":...,"reasoningMatch":...}`:
 *   a non-blank id increments the monotonic token and installs a fresh target
 *   with `ready = false`; `null`/blank clears the target but keeps the counter.
 * - [markReady] — `{"type":"markReady","request":N}`: sets `ready = true` only
 *   for the current target's own token; stale tokens are ignored.
 * - [dismiss] — `{"type":"dismiss"}`: clears the target, keeps the counter
 *   (old `dismissSearch`, failed reveal, `newConversation`).
 * - [reset] — `{"type":"close"}`: clears target + counter while keeping handle.
 *
 * [target] maps the Rust snapshot to the existing Compose-facing [SearchTarget]
 * data class consumed by `MessageList`/highlighting; the highlight animation,
 * scroll placement and `repository.revealSearchMessage` remain in Kotlin.
 * [close] releases the native handle; [saveJson]/[restore]/[saver] exist for
 * explicit persistence (the old fields were plain `remember`, so ChatViewModel
 * keeps the same process-local lifetime and closes it in `onCleared()`).
 */
class ChatSearchController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** 0 until construction succeeds and after [close]; never reused. */
    private var handle: Long = 0L

    /** Latest snapshot produced by Rust. */
    var state: ChatSearchStateDto by mutableStateOf(ChatSearchStateDto())
        private set

    init {
        check(NativeCore.enabled) {
            "ChatSearchController requires the Rust android_bridge library, but NativeCore.enabled is false " +
                "(RUST_ENABLED=false). The chat search navigation state lives in Rust and is not duplicated in Kotlin."
        }
        val created = NativeCore.chatSearchNew(restoreJson)
        check(created != 0L) {
            "NativeCore.chatSearchNew returned an invalid handle (0); restoreJson was " +
                (if (restoreJson == null) "null" else "${restoreJson.length} chars")
        }
        try {
            val snapshot = NativeCore.chatSearchSnapshot(created)
                ?: error("NativeCore.chatSearchSnapshot returned null for a fresh handle")
            state = ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), snapshot)
        } catch (failure: Throwable) {
            NativeCore.chatSearchFree(created)
            throw failure
        }
        handle = created
    }

    /** `true` once [close] has released the native handle. */
    val closed: Boolean
        get() = synchronized(lock) { handle == 0L }

    /** Active jump rendered by the chat list, or `null` when no search jump is active. */
    val target: SearchTarget?
        get() = state.target?.let { SearchTarget(it.messageId, it.query, it.request, it.ready, it.reasoningMatch) }

    /** Monotonic request counter (last issued token); survives dismissals. */
    val counter: Long get() = state.counter

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatSearchStateDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) {
            null
        } else {
            val snapshot = NativeCore.chatSearchDispatch(current, eventJson)
            if (snapshot == null) {
                null
            } else {
                val next = ChatSearchJson.decodeFromString(ChatSearchStateDto.serializer(), snapshot)
                state = next
                next
            }
        }
    }

    /** Authoritative Rust snapshot for [saver]; falls back to last state after close. */
    fun saveJson(): String = synchronized(lock) {
        val current = handle
        val snapshot = if (current != 0L) NativeCore.chatSearchSnapshot(current) else null
        snapshot ?: ChatSearchJson.encodeToString(ChatSearchStateDto.serializer(), state)
    }

    /** Releases the native handle and resets [state]; idempotent. */
    override fun close() {
        val current = synchronized(lock) {
            val previous = handle
            handle = 0L
            state = ChatSearchStateDto()
            previous
        }
        if (current != 0L) {
            NativeCore.chatSearchFree(current)
        }
    }

    /** Old `openConversation(..., targetMessageId, query, reasoningMatch)`: null/blank id clears target. */
    fun request(messageId: String?, query: String = "", reasoningMatch: Boolean = false): ChatSearchStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "request")
                put("messageId", messageId?.let(::JsonPrimitive) ?: JsonNull)
                put("query", query)
                put("reasoningMatch", reasoningMatch)
            }.toString(),
        )

    /** Old `markSearchReady(request)`: ready only when [request] is the current target's token. */
    fun markReady(request: Long): ChatSearchStateDto? =
        dispatch(
            buildJsonObject {
                put("type", "markReady")
                put("request", request)
            }.toString(),
        )

    /** Old `dismissSearch()` / failed reveal / new conversation: clear target, keep counter. */
    fun dismiss(): ChatSearchStateDto? = dispatch("""{"type":"dismiss"}""")

    /** Clear target and counter while keeping the handle usable. */
    fun reset(): ChatSearchStateDto? = dispatch("""{"type":"close"}""")

    companion object {
        fun restore(savedJson: String?): ChatSearchController = ChatSearchController(savedJson)

        val saver: Saver<ChatSearchController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSearchController.restore(it) },
        )
    }
}
