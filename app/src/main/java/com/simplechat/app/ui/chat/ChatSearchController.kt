package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Wire DTO of the active chat search jump (formerly
 * `chat_ui::chat_search::SearchTargetState`). `request` is the fresh per-jump
 * token from the monotonic counter; `ready` flips only when the current message
 * list acknowledges that exact token.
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
 * Immutable chat search navigation snapshot (formerly owned by Rust
 * `chat_ui::chat_search::ChatSearchState`): the active target (or `null`) and
 * the monotonic request counter. Default wire shape:
 * `{"target":null,"counter":0}`.
 */
@Serializable
data class ChatSearchStateDto(
    val target: SearchTargetDto? = null,
    val counter: Long = 0,
)

/**
 * JSON dialect of saved snapshots: explicit defaults/nulls keep the default DTO
 * byte-identical to the former wire shape. Event and snapshot *decoding* goes
 * through [ChatSearchMachine]'s strict readers (see `ChatUiJsonSupport`).
 */
internal val ChatSearchJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

/**
 * Compose-facing holder for the in-conversation search navigation state
 * (formerly Rust `chat_ui::chat_search`, the 13th independent state registry).
 *
 * `ChatViewModel` used to keep `var searchTarget by mutableStateOf<SearchTarget?>`
 * plus `private var searchRequest`, `markSearchReady`, `dismissSearch` and the
 * open/new-conversation assignments. The pure-Kotlin [ChatSearchMachine] owns
 * the target/counter rules; this controller publishes them and forwards
 * intents. No native library is required.
 *
 * Events (see [ChatSearchEvent]):
 * - [request] — a non-blank id increments the monotonic token and installs a
 *   fresh target with `ready = false`; `null`/blank clears the target but keeps
 *   the counter.
 * - [markReady] — sets `ready = true` only for the current target's own token;
 *   stale tokens are ignored.
 * - [dismiss] — clears the target, keeps the counter (old `dismissSearch`,
 *   failed reveal, `newConversation`).
 * - [reset] — clears target + counter while keeping the controller usable.
 *
 * [target] maps the snapshot to the existing Compose-facing [SearchTarget]
 * data class consumed by `MessageList`/highlighting; the highlight animation,
 * scroll placement and `repository.revealSearchMessage` remain in Kotlin.
 * [close] resets the controller; [saveJson]/[restore]/[saver] exist for
 * explicit persistence (the old fields were plain `remember`, so ChatViewModel
 * keeps the same process-local lifetime and closes it in `onCleared()`).
 */
class ChatSearchController(restoreJson: String? = null) : Closeable {
    private val lock = Any()

    /** `true` once [close] ran; never reset. */
    private var closedFlag = false

    /** Latest snapshot; corrupt restore JSON starts from defaults. */
    var state: ChatSearchStateDto by mutableStateOf(ChatSearchMachine.restore(restoreJson))
        private set

    /** `true` once [close] has released the controller. */
    val closed: Boolean
        get() = synchronized(lock) { closedFlag }

    /** Active jump rendered by the chat list, or `null` when no search jump is active. */
    val target: SearchTarget?
        get() = state.target?.let { SearchTarget(it.messageId, it.query, it.request, it.ready, it.reasoningMatch) }

    /** Monotonic request counter (last issued token); survives dismissals. */
    val counter: Long get() = state.counter

    /** Applies one JSON event; returns `null` when closed or rejected (state unchanged). */
    fun dispatch(eventJson: String): ChatSearchStateDto? {
        val event = ChatSearchMachine.parseEvent(eventJson) ?: return null
        return applySafely(event)
    }

    private fun applySafely(event: ChatSearchEvent): ChatSearchStateDto? =
        synchronized(lock) {
            if (closedFlag) return null
            val next = ChatSearchMachine.apply(state, event)
            state = next
            next
        }

    /** Snapshot for [saver]; encodes the last published state (defaults after close). */
    fun saveJson(): String = synchronized(lock) {
        ChatSearchJson.encodeToString(ChatSearchStateDto.serializer(), state)
    }

    /** Resets [state] to defaults and rejects further work; idempotent. */
    override fun close() {
        synchronized(lock) {
            closedFlag = true
            state = ChatSearchStateDto()
        }
    }

    /** Old `openConversation(..., targetMessageId, query, reasoningMatch)`: null/blank id clears target. */
    fun request(messageId: String?, query: String = "", reasoningMatch: Boolean = false): ChatSearchStateDto? =
        applySafely(ChatSearchEvent.Request(messageId, query, reasoningMatch))

    /** Old `markSearchReady(request)`: ready only when [request] is the current target's token. */
    fun markReady(request: Long): ChatSearchStateDto? =
        applySafely(ChatSearchEvent.MarkReady(request))

    /** Old `dismissSearch()` / failed reveal / new conversation: clear target, keep counter. */
    fun dismiss(): ChatSearchStateDto? = applySafely(ChatSearchEvent.Dismiss)

    /** Clear target and counter while keeping the controller usable. */
    fun reset(): ChatSearchStateDto? = applySafely(ChatSearchEvent.Close)

    companion object {
        fun restore(savedJson: String?): ChatSearchController = ChatSearchController(savedJson)

        val saver: Saver<ChatSearchController, String> = Saver(
            save = { it.saveJson() },
            restore = { ChatSearchController.restore(it) },
        )
    }
}
