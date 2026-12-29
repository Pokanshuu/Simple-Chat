package com.simplechat.app.data.import

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupMessage

/**
 * 一条消息 → 我们能存/能显示的 [BackupMessage]。
 *
 * 纯函数（图片已由调用方读好、按序传进来），有单测 —— 正文/思考/状态/父子的映射
 * 错一处，表现是"导入后这条回复内容不对、或者版本数不对"，从界面上极难反推。
 */
internal fun toDeepSeekBackupMessage(
    message: DeepSeekHistory.ParsedMessage,
    planned: DeepSeekHistory.SessionPlan,
    sessionId: String,
    attachments: List<Attachment>,
): BackupMessage? {
    if (message.number !in planned.kept) return null
    val role = if (message.role == "USER") "user" else "assistant"
    val content = if (role == "user") {
        message.request
    } else {
        // 模板正文（超时 / 内容过滤那类）也是正文：我们只透传，不做取舍
        if (message.template.isEmpty()) message.response else message.response + message.template
    }
    val elapsedMs = message.thinks.sumOf { it.second }
    return BackupMessage(
        id = "$DeepSeekIdPrefix$sessionId-${message.number}",
        parentId = planned.kept[message.number]
            ?.let { "$DeepSeekIdPrefix$sessionId-$it" }
            ?: "",
        variantIndex = planned.variantIndex[message.number] ?: 0,
        active = message.number in planned.active,
        role = role,
        content = content,
        // 字节落盘，单条消息的附件也不再需要配额（行里只有文件名）
        attachments = attachments,
        reasoning = (if (message.thinks.size == 1) message.thinks[0].first
            else message.thinks.joinToString("\n") { it.first }).takeIf { it.isNotBlank() },
        status = statusOf(message.status),
        model = null,
        thinkingMs = elapsedMs.takeIf { it > 0L },
        timeline = message.timeline,
        stopReason = when (message.status) {
            "CONTENT_FILTER" -> "refusal"
            "TIMEOUT" -> "timeout"
            "CONTEXT_LENGTH_EXCEEDED" -> "context_length_exceeded"
            else -> null
        },
        createdAt = deepSeekParseIso(message.insertedAt) ?: planned.createdAt,
    )
}

/** 状态映射，规则来自官方 README（`FINISHED` / `INCOMPLETE` / `FAILED` …）。 */
private fun statusOf(status: String?): String = when (status) {
    "FINISHED" -> "DONE"
    "INCOMPLETE", "WIP" -> "STOPPED"
    "FAILED", "CONTEXT_LENGTH_EXCEEDED", "TIMEOUT" -> "ERROR"
    // 内容过滤在官方那边是"拒绝"：这里是**正常收尾**，正文照旧显示，
    // 并且按我们的规矩不做任何裁量（见 ChatViewModel 收尾处的说明）
    "CONTENT_FILTER" -> "DONE"
    else -> "DONE"
}
