package com.simplechat.app.ui.chat

import kotlinx.serialization.json.JsonObject

/**
 * One chat-viewer / crop intent, ported one-for-one from the former Rust
 * `chat_ui::chat_viewer::ChatViewerEvent`.
 */
internal sealed interface ChatViewerEvent {
    /** Open a message image; blank [messageId] is ignored. */
    data class OpenMessage(val messageId: String, val imageOrdinal: Int) : ChatViewerEvent

    /** Open a composer attachment image; [allowCrop] is true for regular pending images. */
    data class OpenPending(val imageIndex: Int, val allowCrop: Boolean = false) : ChatViewerEvent

    data object DismissViewer : ChatViewerEvent
    data object BeginCrop : ChatViewerEvent
    data object FinishCrop : ChatViewerEvent
    data object Reset : ChatViewerEvent
    data object Close : ChatViewerEvent
}

internal const val CHAT_VIEWER_SOURCE_MESSAGE: String = "message"
internal const val CHAT_VIEWER_SOURCE_PENDING: String = "pending"

/**
 * Normalizes one viewer target, dropping it when required fields are missing
 * or blank:
 * - Message: needs a non-blank `messageId` and an `imageOrdinal`; clears
 *   `imageIndex` and `allowCrop`;
 * - Pending: needs an `imageIndex`; clears `messageId`/`imageOrdinal` and
 *   keeps `allowCrop`;
 * - anything else (unknown source) is dropped.
 */
internal fun ChatViewerTargetDto.normalized(): ChatViewerTargetDto? {
    return when (source) {
        CHAT_VIEWER_SOURCE_MESSAGE -> {
            val id = messageId?.takeIf { it.trim().isNotEmpty() } ?: return null
            val ordinal = imageOrdinal ?: return null
            ChatViewerTargetDto(
                source = CHAT_VIEWER_SOURCE_MESSAGE,
                messageId = id,
                imageOrdinal = ordinal,
                imageIndex = null,
                allowCrop = false,
            )
        }

        CHAT_VIEWER_SOURCE_PENDING -> {
            val index = imageIndex ?: return null
            ChatViewerTargetDto(
                source = CHAT_VIEWER_SOURCE_PENDING,
                messageId = null,
                imageOrdinal = null,
                imageIndex = index,
                allowCrop = allowCrop,
            )
        }

        else -> null
    }
}

/**
 * Viewer-vs-crop normalization: the viewer wins over a stale crop index, and
 * invalid targets are dropped.
 */
internal fun ChatViewerStateDto.normalized(): ChatViewerStateDto {
    val nextViewer = viewer?.normalized()
    return ChatViewerStateDto(
        viewer = nextViewer,
        cropIndex = if (nextViewer != null) null else cropIndex,
    )
}

/** A target is valid when it has exactly the fields its source allows. */
internal fun ChatViewerTargetDto.isValidTarget(): Boolean = when (source) {
    CHAT_VIEWER_SOURCE_MESSAGE ->
        messageId != null && messageId.trim().isNotEmpty() &&
            imageOrdinal != null && imageIndex == null && !allowCrop

    CHAT_VIEWER_SOURCE_PENDING ->
        imageIndex != null && messageId == null && imageOrdinal == null

    else -> false
}

/**
 * Invariants: the viewer (if any) is a valid target, and an active crop
 * target excludes an active viewer.
 */
internal fun ChatViewerStateDto.invariantsHold(): Boolean =
    (viewer == null || viewer.isValidTarget()) &&
        (cropIndex == null || viewer == null)

/**
 * Pure transition: returns the state after [event] without mutating [this].
 *
 * - `openMessage` / `openPending` replace the viewer and clear any crop target
 *   (a blank message id is a no-op and keeps an existing crop target);
 * - `dismissViewer` clears only the viewer;
 * - `beginCrop` moves a croppable Pending target to `cropIndex` and clears the
 *   viewer; every other viewer kind is unchanged;
 * - `finishCrop` clears only `cropIndex`;
 * - `reset` / `close` clear everything.
 */
internal fun ChatViewerStateDto.apply(event: ChatViewerEvent): ChatViewerStateDto {
    val base = normalized()
    val next = when (event) {
        is ChatViewerEvent.OpenMessage -> {
            if (event.messageId.trim().isEmpty()) return base
            base.copy(
                viewer = ChatViewerTargetDto(
                    source = CHAT_VIEWER_SOURCE_MESSAGE,
                    messageId = event.messageId,
                    imageOrdinal = event.imageOrdinal,
                    imageIndex = null,
                    allowCrop = false,
                ),
                cropIndex = null,
            )
        }

        is ChatViewerEvent.OpenPending -> base.copy(
            viewer = ChatViewerTargetDto(
                source = CHAT_VIEWER_SOURCE_PENDING,
                messageId = null,
                imageOrdinal = null,
                imageIndex = event.imageIndex,
                allowCrop = event.allowCrop,
            ),
            cropIndex = null,
        )

        ChatViewerEvent.DismissViewer -> base.copy(viewer = null)
        ChatViewerEvent.BeginCrop -> {
            val target = base.viewer
            if (target != null &&
                target.source == CHAT_VIEWER_SOURCE_PENDING &&
                target.allowCrop &&
                target.imageIndex != null
            ) {
                base.copy(viewer = null, cropIndex = target.imageIndex)
            } else {
                base
            }
        }

        ChatViewerEvent.FinishCrop -> base.copy(cropIndex = null)
        ChatViewerEvent.Reset, ChatViewerEvent.Close -> return ChatViewerStateDto()
    }
    return next.normalized()
}

/**
 * Parses one event JSON. `openMessage` requires a non-negative integer
 * `imageOrdinal` and accepts an optional string `messageId` (default `""`,
 * which is a safe no-op); `openPending` requires a non-negative integer
 * `imageIndex` and accepts an optional boolean `allowCrop` (default `false`).
 * Quoted numbers/booleans, negatives, missing required fields and unknown
 * types are rejected; unknown extra fields are ignored.
 */
internal fun parseChatViewerEvent(eventJson: String): ChatViewerEvent? = try {
    val obj = parseComposerJsonObject(eventJson)
    when (val type = obj.composerString("type")) {
        "openMessage" -> ChatViewerEvent.OpenMessage(
            messageId = obj.composerStringOrEmpty("messageId"),
            imageOrdinal = obj.composerUnsignedInt("imageOrdinal"),
        )

        "openPending" -> ChatViewerEvent.OpenPending(
            imageIndex = obj.composerUnsignedInt("imageIndex"),
            allowCrop = obj.composerBooleanOrDefault("allowCrop", false),
        )

        "dismissViewer" -> ChatViewerEvent.DismissViewer
        "beginCrop" -> ChatViewerEvent.BeginCrop
        "finishCrop" -> ChatViewerEvent.FinishCrop
        "reset" -> ChatViewerEvent.Reset
        "close" -> ChatViewerEvent.Close
        else -> throw ComposerWireException("unknown chat viewer event type '$type'")
    }
} catch (_: Exception) {
    null
}

private fun decodeViewerTarget(obj: JsonObject): ChatViewerTargetDto {
    val source = obj.composerString("source")
    if (source != CHAT_VIEWER_SOURCE_MESSAGE && source != CHAT_VIEWER_SOURCE_PENDING) {
        throw ComposerWireException("unknown viewer source '$source'")
    }
    return ChatViewerTargetDto(
        source = source,
        messageId = obj.composerStringOrNull("messageId"),
        imageOrdinal = obj.composerUnsignedIntOrNull("imageOrdinal"),
        imageIndex = obj.composerUnsignedIntOrNull("imageIndex"),
        allowCrop = obj.composerBooleanOrDefault("allowCrop", false),
    )
}

/**
 * Decodes a saved snapshot. Blank/null input restores defaults; malformed JSON,
 * non-object roots, wrong field types (including quoted/negative indices),
 * invalid `viewer.source` values and non-object `viewer` values return `null`.
 * Unknown fields are ignored and missing fields default. Valid-but-incomplete
 * targets are dropped, irrelevant fields cleared and viewer-vs-crop conflicts
 * resolved in favour of the viewer by [normalized].
 */
internal fun decodeChatViewerState(savedJson: String?): ChatViewerStateDto? {
    if (savedJson == null || savedJson.trim().isEmpty()) return ChatViewerStateDto()
    return try {
        val obj = parseComposerJsonObject(savedJson)
        val viewer = obj.composerObjectOrNull("viewer")?.let(::decodeViewerTarget)
        val cropIndex = obj.composerUnsignedIntOrNull("cropIndex")
        ChatViewerStateDto(viewer = viewer, cropIndex = cropIndex).normalized()
    } catch (_: Exception) {
        null
    }
}
