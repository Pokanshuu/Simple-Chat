package com.simplechat.app.ui.chat

/** The two explicit actions available while editing a sent user message. */
internal enum class UserMessageEditAction {
    SAVE,
    SEND_AND_REPLY,
}

internal fun UserMessageEditAction.triggersReply(): Boolean = this == UserMessageEditAction.SEND_AND_REPLY

/**
 * 编辑已发送的用户消息时，附件加号是否仍显示。
 *
 * 附件不是“编辑态要隐藏的设置”，而是这次编辑要保存的内容：`pending` 初始装着原消息的附件，
 * 用户可以移除、打开裁剪，再通过加号补图/传文件，保存或修改并发送时一并写回。是否可挂附件
 * 只由全局的 [canAttach] 决定（例如已选满参考图），不因正在编辑用户消息而被关掉。
 * （main `cfd0aa5` 同步。）
 */
internal fun canShowAttachmentEntry(canAttach: Boolean, editingUserMessage: Boolean): Boolean = canAttach

/**
 * 附件面板里是否还显示「生成图片」。
 *
 * 它会把输入栏切到独立的 AI 生图模式，不是往当前消息里添加/替换附件。编辑已发送消息时
 * 附件面板只保留上传与附件管理，避免“保存修改 / 修改并发送”被生图模式抢走。
 */
internal fun canShowImageGenerationInAttachPanel(available: Boolean, editingUserMessage: Boolean): Boolean =
    available && !editingUserMessage
