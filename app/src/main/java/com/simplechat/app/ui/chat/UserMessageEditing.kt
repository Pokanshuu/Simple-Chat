package com.simplechat.app.ui.chat

/** The two explicit actions available while editing a sent user message. */
internal enum class UserMessageEditAction {
    SAVE,
    SEND_AND_REPLY,
}

internal fun UserMessageEditAction.triggersReply(): Boolean = this == UserMessageEditAction.SEND_AND_REPLY
