package com.simplechat.app.data.import

import java.io.Reader

/** 顶层只认这几个标量，其余字段（将来新增的）跳过 —— 不猜格式。 */
private val HeaderFields = setOf(
    "id", "title", "pinned", "current_message_id", "inserted_at", "updated_at",
)

/**
 * 第一遍最多记几条"提问开头"。
 *
 * 只为一件事：会话没有标题时，拿**当前分支的第一条提问**当标题。
 * 分支要等树建完才知道，所以不能只记第一条 —— 但也不必全记：
 * 几十条提问的开头（每条几百字节）足够覆盖正常数据，再多的会话
 * 本来就有官方标题（`title` 字段）。
 */
private const val TitleCandidateBudget = 32

/** 标题候选保留的字符数 —— 比最终标题长一点，够 trim/截断用。 */
private const val TitleCandidateChars = 64

/** 第一遍：流式扫一遍会话，只留下"建树/算标题"需要的东西。 */
internal fun scanDeepSeekSession(reader: Reader): DeepSeekHistory.SessionScan {
    val header = LinkedHashMap<String, String>()
    val messages = ArrayList<DeepSeekHistory.LightMessage>()
    val stream = JsonStream(reader)
    var headBudget = TitleCandidateBudget
    stream.beginObject()
    while (stream.hasNextField()) {
        when (val name = stream.fieldName()) {
            "messages" -> {
                if (stream.valueKind() == 'n') { stream.skipValue(); continue }
                stream.beginArray()
                while (stream.hasNextArrayElement()) {
                    // 一次只切一条消息的原文，解析完立刻丢
                    val light = readLightMessage(stream, captureHead = headBudget > 0)
                        ?: error("Message has no supported numeric id")
                    messages += light
                    if (light.requestHead != null) headBudget--
                }
            }

            in HeaderFields -> header[name] = stream.captureValue()
            else -> stream.skipValue()
        }
    }
    return DeepSeekHistory.SessionScan(header, messages)
}

private fun readLightMessage(stream: JsonStream, captureHead: Boolean): DeepSeekHistory.LightMessage? {
    var number: Long? = null
    var parent: Long? = null
    var role: String? = null
    var head: String? = null
    stream.beginObject()
    while (stream.hasNextField()) {
        when (val name = stream.fieldName()) {
            "id" -> number = stream.textValue()?.toLongOrNull()
            "parent_id" -> parent = stream.textValue()?.toLongOrNull()
            "role" -> role = stream.textValue()
            "fragments" -> if (captureHead && head == null) {
                head = readRequestHead(stream)
            } else {
                stream.skipValue()
            }

            else -> stream.skipValue()
        }
    }
    val id = number ?: return null
    return DeepSeekHistory.LightMessage(id, parent, role, head)
}

/** 在 `fragments` 数组里找第一条 `REQUEST` 片段，取它正文的开头几个字。 */
private fun readRequestHead(stream: JsonStream): String? {
    var head: String? = null
    if (stream.valueKind() == 'n') { stream.skipValue(); return null }
    stream.beginArray()
    while (stream.hasNextArrayElement()) {
        if (head != null) {
            // 已经拿到第一条提问了，剩下的片段只需要走一遍结构
            stream.skipValue()
            continue
        }
        var type: String? = null
        var content: String? = null
        stream.beginObject()
        while (stream.hasNextField()) {
            when (stream.fieldName()) {
                "type" -> type = stream.textValue()
                "content" -> content = stream.textValue(TitleCandidateChars)
                else -> stream.skipValue()
            }
        }
        if (type == "REQUEST") head = content?.takeIf { it.isNotBlank() }
    }
    return head
}
