package com.simplechat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simplechat.app.data.NativeCore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable

@Serializable
private data class ChatMessagesSnapshotDto(
    val messages: List<UiMessage> = emptyList(),
    val revision: Long = 0,
)

@Serializable
private data class ChatMessagesAckDto(
    val revision: Long = 0,
    val index: Int? = null,
    val count: Int = 0,
)

@Serializable
private data class ReplaceAllMessagesEvent(
    val type: String = "replaceAll",
    val messages: List<UiMessage>,
)

@Serializable
private data class AppendMessageEvent(
    val type: String = "append",
    val message: UiMessage,
)

@Serializable
private data class ReplaceMessageEvent(
    val type: String = "replace",
    val id: String,
    val message: UiMessage,
)

@Serializable
private data class MessagesCommandEvent(val type: String)

internal val ChatMessagesJson: Json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}

/**
 * Rust-owned visible message list for `ChatViewModel`
 * (`chat_ui::chat_messages_state`).
 *
 * Kotlin sends the complete message wire object through an intent and keeps a
 * read-only Compose observation mirror. Rust owns membership, order and the
 * canonical contents; it returns only an accepted revision/index so streaming
 * patches do not round-trip the whole conversation. `messages` is exposed as
 * `List<UiMessage>`, so callers cannot mutate the root list behind Rust's back.
 */
class ChatMessagesStateController(restoreJson: String? = null) : Closeable {
    private val lock = Any()
    private var handle: Long = 0L
    private val items = mutableStateListOf<UiMessage>()

    val messages: List<UiMessage> get() = items
    var revision: Long by mutableStateOf(0L)
        private set

    init {
        check(NativeCore.enabled) {
            "ChatMessagesStateController requires the Rust android_bridge library, but NativeCore.enabled is false"
        }
        val created = NativeCore.chatMessagesNew(restoreJson)
        check(created != 0L) { "NativeCore.chatMessagesNew returned an invalid handle (0)" }
        try {
            val raw = NativeCore.chatMessagesSnapshot(created)
                ?: error("NativeCore.chatMessagesSnapshot returned null for a fresh handle")
            val snapshot = ChatMessagesJson.decodeFromString(ChatMessagesSnapshotDto.serializer(), raw)
            items.addAll(snapshot.messages)
            revision = snapshot.revision
        } catch (failure: Throwable) {
            NativeCore.chatMessagesFree(created)
            throw failure
        }
        handle = created
    }

    fun replaceAll(values: List<UiMessage>): Boolean {
        val ack = dispatch(
            ChatMessagesJson.encodeToString(
                ReplaceAllMessagesEvent.serializer(),
                ReplaceAllMessagesEvent(messages = values),
            ),
        ) ?: return false
        items.clear()
        items.addAll(values)
        check(ack.count == values.size) { "Rust accepted ${ack.count} messages, expected ${values.size}" }
        return true
    }

    fun append(message: UiMessage): Boolean {
        val ack = dispatch(
            ChatMessagesJson.encodeToString(AppendMessageEvent.serializer(), AppendMessageEvent(message = message)),
        ) ?: return false
        if (ack.index == items.size) {
            items.add(message)
        } else {
            resync()
        }
        return true
    }

    /** Replace the last message with [id]; returns false when Rust has no such row. */
    fun replace(id: String, message: UiMessage): Boolean {
        val ack = dispatch(
            ChatMessagesJson.encodeToString(
                ReplaceMessageEvent.serializer(),
                ReplaceMessageEvent(id = id, message = message),
            ),
        ) ?: return false
        val index = ack.index ?: return false
        if (items.getOrNull(index)?.id == message.id) {
            items[index] = message
        } else {
            resync()
        }
        return true
    }

    fun clear(): Boolean {
        val ack = dispatch(
            ChatMessagesJson.encodeToString(MessagesCommandEvent.serializer(), MessagesCommandEvent(type = "clear")),
        ) ?: return false
        items.clear()
        check(ack.count == 0) { "Rust reported ${ack.count} messages after clear" }
        return true
    }

    /** Full Rust snapshot; used for restore/parity tests, not on the streaming hot path. */
    fun snapshotJson(): String = synchronized(lock) {
        val current = handle
        if (current == 0L) "{}" else NativeCore.chatMessagesSnapshot(current) ?: "{}"
    }

    private fun resync() {
        val raw = synchronized(lock) {
            val current = handle
            if (current == 0L) null else NativeCore.chatMessagesSnapshot(current)
        } ?: return
        val snapshot = ChatMessagesJson.decodeFromString(ChatMessagesSnapshotDto.serializer(), raw)
        items.clear()
        items.addAll(snapshot.messages)
        revision = snapshot.revision
    }

    private fun dispatch(eventJson: String): ChatMessagesAckDto? = synchronized(lock) {
        val current = handle
        if (current == 0L) return@synchronized null
        val raw = NativeCore.chatMessagesDispatch(current, eventJson) ?: return@synchronized null
        val ack = ChatMessagesJson.decodeFromString(ChatMessagesAckDto.serializer(), raw)
        revision = ack.revision
        ack
    }

    override fun close() {
        val current = synchronized(lock) {
            val value = handle
            handle = 0L
            value
        }
        if (current != 0L) NativeCore.chatMessagesFree(current)
    }
}
