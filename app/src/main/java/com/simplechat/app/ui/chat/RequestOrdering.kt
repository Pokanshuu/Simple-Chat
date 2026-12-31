package com.simplechat.app.ui.chat

import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.db.CompactionEntity
import com.simplechat.core.requestOrderingPlan
import com.simplechat.app.net.isWithheldSearchAnswer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/*
 * Request-assembly ordering rules (Round 190).
 *
 * The rules live in Rust `chat_runtime::request_ordering` (via UniFFI). Kotlin sends only compact
 * per-row flags derived from UiMessage (never full content/attachments) and
 * maps returned ids back to its objects. Invalid Rust responses fail closed.
 */

private fun CompactionEntity.orderingJson(): JsonObject = buildJsonObject {
    put("id", id)
    put("throughMessageId", throughMessageId)
    put("summaryBlank", summary.isBlank())
    put("updatedAt", updatedAt)
}

private fun UiMessage.orderingRow(): JsonObject = buildJsonObject {
    put("id", id)
    put("isUser", role == MessageRole.USER)
    put("isAssistant", role == MessageRole.ASSISTANT)
    put("streaming", status == MessageStatus.STREAMING)
    put("contentBlank", content.isBlank())
    put("hasAttachments", attachments.isNotEmpty())
    put("deletedNavigation", deletedNavigation)
    // 被联网守卫拦截的本地提示只用于展示，不是模型回答，永远不再回传给模型。
    // 旧数据没有 stopReason 标记，按中英文守卫文案识别；新数据由收尾层写入标记。
    put("contextExcluded", role == MessageRole.ASSISTANT && isWithheldSearchAnswer(content, stopReason))
    model?.let { put("model", it) }
}

private fun orderingCall(
    op: String,
    path: List<UiMessage>,
    compaction: CompactionEntity? = null,
    candidates: List<CompactionEntity> = emptyList(),
    messageId: String? = null,
    selectedModel: String? = null,
): JsonObject {
    val request = buildJsonObject {
        put("op", op)
        put("rows", JsonArray(path.map { it.orderingRow() }))
        compaction?.let { put("compaction", it.orderingJson()) }
        if (candidates.isNotEmpty()) put("candidates", JsonArray(candidates.map { it.orderingJson() }))
        messageId?.let { put("messageId", it) }
        selectedModel?.let { put("selectedModel", it) }
    }
    val raw = requestOrderingPlan(request.toString())
        ?: error("Native request ordering returned null")
    return apiProfileJson.parseToJsonElement(raw).jsonObject
}

/**
 * Current-path compaction that is actually effective.
 *
 * A blank summary is not a compaction: otherwise its covered originals would be
 * dropped while no recap is injected, silently losing context.
 */
internal fun validCompaction(path: List<UiMessage>, compaction: CompactionEntity?): CompactionEntity? {
    if (compaction == null) return null
    val result = orderingCall("validCompaction", path, compaction = compaction)
    return if (result["valid"]?.jsonPrimitive?.boolean == true) compaction else null
}

/**
 * Pick the effective summary from several conversation summaries: prefer the
 * one covering furthest along the current path; ties pick the most recent
 * `updatedAt`, then the first candidate.
 */
internal fun selectCompaction(
    path: List<UiMessage>,
    candidates: List<CompactionEntity>,
): CompactionEntity? {
    if (candidates.isEmpty()) return null
    val result = orderingCall("selectCompaction", path, candidates = candidates)
    val id = (result["id"] as? JsonPrimitive)?.contentOrNull ?: return null
    return candidates.firstOrNull { it.id == id }
}

internal fun compactionInvalidatedByEdit(
    path: List<UiMessage>,
    compaction: CompactionEntity?,
    messageId: String,
): Boolean {
    if (compaction == null) return false
    val result = orderingCall(
        "compactionInvalidatedByEdit",
        path,
        compaction = compaction,
        messageId = messageId,
    )
    return result["invalidated"]?.jsonPrimitive?.boolean == true
}

internal fun modelSwitchedFrom(path: List<UiMessage>, selectedModel: String): String? {
    val result = orderingCall("modelSwitchedFrom", path, selectedModel = selectedModel)
    return (result["model"] as? JsonPrimitive)?.contentOrNull
}

/**
 * Active-path messages that are actually sent: no streaming/blank/deleted rows,
 * no rows covered by an effective compaction, and the sequence never starts
 * with an assistant message. Path order is preserved.
 */
internal fun orderedOutgoingMessages(
    path: List<UiMessage>,
    compaction: CompactionEntity?,
): List<UiMessage> {
    if (path.isEmpty()) return emptyList()
    val result = orderingCall("orderedOutgoingMessages", path, compaction = compaction)
    val byId = path.associateBy { it.id }
    return result.getValue("ids").jsonArray.mapNotNull { element ->
        byId[element.jsonPrimitive.content]
    }
}
