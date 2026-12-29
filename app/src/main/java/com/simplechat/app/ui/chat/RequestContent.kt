package com.simplechat.app.ui.chat

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.net.ImageInput
import com.simplechat.app.net.MessageContent
import com.simplechat.core.AttachmentTokenInput
import com.simplechat.core.PathMessageRef
import com.simplechat.core.attachmentTokenSummary as rustAttachmentTokenSummary
import com.simplechat.core.generatedImageHeadContext
import com.simplechat.core.generatedImageRecentId
import com.simplechat.core.messageIsSendableOutgoing
import com.simplechat.core.messageShouldAttachVisualFollowUp
import com.simplechat.core.userContentJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.Json

/** Typed UniFFI record inputs; no JSON round-trip on the token-estimate path. */
private fun List<Attachment>.encodeTokenInputs(): List<AttachmentTokenInput> = map {
    AttachmentTokenInput(
        kind = it.kind.name,
        name = it.name,
        mime = it.mime,
        data = it.data,
        fileId = it.fileId,
        fileEndpoint = it.fileEndpoint,
        fileAccount = it.fileAccount,
        remoteImage = it.remoteImage,
        originalTextChars = it.originalTextChars,
        originalBytes = it.originalBytes,
    )
}

/** Request-only attachment, so the same generated image is not resent on unrelated turns. */
internal fun UiMessage.withVisualFollowUp(latestUserId: String?, image: Attachment?): UiMessage =
    if (image != null && messageShouldAttachVisualFollowUp(
            roleUser = role == MessageRole.USER,
            id = id,
            hasLatestUser = latestUserId != null,
            latestUserId = latestUserId.orEmpty(),
            hasImageAttachment = attachments.any { it.isImage },
            hasImage = true,
        )
    ) {
        copy(attachments = attachments + image)
    } else this

/** Only explicit image references may look past the immediately preceding message. */
internal fun recentGeneratedImage(path: List<UiMessage>, latestUserId: String, explicitReference: Boolean): UiMessage? {
    val refs = path.map {
        PathMessageRef(
            id = it.id,
            role = it.role.name,
            status = it.status.name,
            imageGeneration = it.imageGeneration,
            hasImage = it.attachments.any { attachment -> attachment.isImage },
        )
    }
    val id = generatedImageRecentId(refs, latestUserId, explicitReference) ?: return null
    return path.firstOrNull { it.id == id }
}

/**
 * 请求**头部**（system / 第一条消息）里允许出现的上下文。
 *
 * 只允许放**不随时间变化**的内容：前缀缓存从第一个 token 开始匹配，头部里只要
 * 有一个每天会变的字符（日期、星期、时刻），本地零点之后**整段历史**都要重新
 * prefill —— 用户侧看到的就是"过了零点所有缓存都要重新命中"。
 *
 * 所以这里只剩"这一轮在讨论一张模型看不见的生成图"这种会话内稳定的说明；
 * 日期/时刻一律走 `turnTailNote`（紧邻最新 user 的尾部注记）。
 * v1.2.5 曾把当天日期拼在这里，成为跨零点全量失配的直接原因。
 */
internal fun headContextForGeneratedImage(mentionsGeneratedImage: Boolean): String =
    generatedImageHeadContext(mentionsGeneratedImage)

/**
 * 组装一条 **user** 消息的 `content`。
 *
 * 三种形态，按"能简单就简单"排：
 *
 * | 附件 | content |
 * |---|---|
 * | 无 | 纯字符串 |
 * | 只有文本文件 | 纯字符串（附件内容按定界块拼进去） |
 * | 有图片 | content block 数组 |
 *
 * ### 为什么图片必须走数组
 *
 * 官方 Vision 指南明确：图片只能出现在 **user** 消息里，且必须写成
 * `{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}}`。
 * 放进 system / assistant 会直接 400。
 *
 * ### 图片会随每一轮请求重发
 *
 * 接口是无状态的，历史里的图片每次都要重新带上（这也是把它存进数据库、
 * 而不是用完即弃的原因）。token 账要按"每轮都算"来看。
 *
 * 抽成纯函数是为了能单测：这里错一处，表现是"模型对图片视而不见"
 * 或者"请求直接 400"，从界面上完全看不出是哪一环。
 */
fun userContent(text: String, attachments: List<Attachment>): JsonElement {
    val raw = userContentJson(text, attachments.encodeTokenInputs())
    return Json.parseToJsonElement(raw)
}

/**
 * 图片精度。
 *
 * 官方给了四档，这里固定用 `high`（保留原图，服务端再统一缩到约 1300×1300 等效）。
 *
 * 不用 `low` 的原因很实际：`low` 会把图**缩到 512×512**，
 * 而本项目最常见的图片用法就是"截图里有一段文字，帮我看看" ——
 * 512×512 下小字直接糊成一团。
 * 代价可控：每张图上限 1024 token，且只有带图的会话才会付这个成本。
 */
const val ImageDetail = "high"

internal data class AttachmentTokenSummary(
    val tokens: Int,
    val unknownCount: Int,
)

/**
 * 附件 token 的**唯一估算入口**。上下文圆环、附件分类、消息标签和压缩切点都必须走这里。
 *
 * 兜底顺序：本地正文 → 原文字符数 → 纯文本字节数 → 未知。
 * 二进制文档的字节数与服务端解析结果没有可靠换算，因此只增加 [unknownCount]，
 * 不编造 token 数；有原文字符数时仍可按字符量级估算。
 */
internal fun attachmentTokenSummary(attachments: List<Attachment>): AttachmentTokenSummary {
    val dto = rustAttachmentTokenSummary(attachments.encodeTokenInputs())
    return AttachmentTokenSummary(
        tokens = dto.tokens,
        unknownCount = dto.unknownCount,
    )
}

fun attachmentTokenEstimate(attachments: List<Attachment>): Int =
    attachmentTokenSummary(attachments).tokens

/** File blocks carry only the ID; the referenced content still consumes input tokens. */
internal fun referencedAttachmentTokenEstimate(attachments: List<Attachment>): Int =
    attachmentTokenSummary(attachments.filter { it.fileId != null }).tokens

/**
 * 这条历史消息值不值得发出去（OpenAI 兼容通道）。
 *
 * 历史里确实可能出现"什么都没有"的消息：回复出错 / 被中断后正文与思考都为空、
 * 或者一条既没正文也没附件的空 user。DeepSeek 官方对 `content: ""` 比较宽松，
 * 但不少兼容网关会直接 400（`content must not be empty`）——
 * 一条空消息让整段历史发不出去，代价远大于少发一条。
 *
 * 纯函数，有单测（`RequestContentTest`）。
 */
internal fun isSendableOutgoing(message: UiMessage): Boolean =
    messageIsSendableOutgoing(message.content, message.attachments.encodeTokenInputs())

/** 官方 Vision 指南给出的单图 token 上限。 */
const val ImageTokenUpperBound = 1024
