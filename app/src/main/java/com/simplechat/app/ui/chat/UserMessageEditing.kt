package com.simplechat.app.ui.chat

/**
 * 已发送的用户消息进入编辑态后的两种明确意图。
 *
 * 用户消息的旧行为把「改字」和「改完让 AI 重新回答」绑在一个发送键上，改个错别字也会
 * 立刻多出分支并请求模型。现在入口拆开：
 * - 点气泡 / 长按菜单「编辑」→ [SAVE_ONLY]：只把输入栏当编辑器，确认即原地保存，不请求模型；
 * - 长按菜单「编辑」下方的独立「修改并发送」→ [SEND_AND_REPLY]：保留原有重发能力，
 *   新用户版本挂在原父亲下，旧版本连同下游留在旧分支，随后生成新的 AI 回复。
 *
 * 纯策略，有单测（`UserMessageEditingTest`）。
 */
internal enum class UserEditMode {
    SAVE_ONLY,
    SEND_AND_REPLY,
}

/** 进入用户消息编辑态的入口。 */
internal enum class UserEditEntry {
    /** 点用户气泡或长按菜单「编辑」：沿用最顺手的编辑入口，但现在是纯编辑。 */
    EDIT_WITHOUT_SENDING,

    /** 长按菜单独立项「修改并发送」：编辑后重发。 */
    EDIT_AND_SEND_MENU,
}

internal fun userEditModeFor(entry: UserEditEntry): UserEditMode = when (entry) {
    UserEditEntry.EDIT_AND_SEND_MENU -> UserEditMode.SEND_AND_REPLY
    UserEditEntry.EDIT_WITHOUT_SENDING -> UserEditMode.SAVE_ONLY
}

/** 这个编辑态提交后是否要发起新一轮 AI 回复。纯编辑必须返回 false。 */
internal fun UserEditMode.triggersReply(): Boolean = this == UserEditMode.SEND_AND_REPLY

/**
 * 已经在编辑同一条消息时又点了编辑入口，如何合并意图。
 *
 * 明确的「修改并发送」可以把保存态升为重发态；点气泡/普通编辑（[requested] = `SAVE_ONLY`）
 * 只当作再次聚焦，**不把已经选好的重发态悄悄降级**，避免用户改完点一下气泡就意外变成只保存。
 */
internal fun userEditModeOnReentry(current: UserEditMode, requested: UserEditMode): UserEditMode =
    if (requested == UserEditMode.SEND_AND_REPLY) requested else current
