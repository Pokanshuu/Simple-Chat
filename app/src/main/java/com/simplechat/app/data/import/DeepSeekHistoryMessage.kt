package com.simplechat.app.data.import

import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.net.ReplyBlock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// P0-3：DeepSeek 导入的 DTO 与薄映射。字段/状态/时间线/引用/标题/树规则全部在
// Rust `p13_content::deepseek_archive`（经 `deepseek_archive` FFI）；这里只把
// Rust 输出解码成数据类，并在宿主解析附件后组装 [BackupMessage]。

@Serializable
internal data class DeepSeekScanDto(
    val header: JsonObject = JsonObject(emptyMap()),
    val messages: List<DeepSeekScanMessageDto> = emptyList(),
)

@Serializable
internal data class DeepSeekScanMessageDto(
    val id: Long,
    val parentId: Long? = null,
    val role: String? = null,
    val requestHead: String? = null,
)

@Serializable
internal data class DeepSeekKeptDto(
    val id: Long,
    val parentId: Long? = null,
)

@Serializable
internal data class DeepSeekVariantDto(
    val id: Long,
    val variantIndex: Int,
)

@Serializable
internal data class DeepSeekPlanDto(
    val sessionId: String = "",
    val header: BackupConversation,
    val kept: List<DeepSeekKeptDto> = emptyList(),
    val variantIndex: List<DeepSeekVariantDto> = emptyList(),
    val active: List<Long> = emptyList(),
    val createdAt: Long,
    val repairs: Int = 0,
)

@Serializable
internal data class DeepSeekImageRefDto(
    val path: String,
    val name: String? = null,
)

/** One `BackupMessage` draft emitted by Rust; attachments are resolved by the host. */
@Serializable
internal data class DeepSeekDraftDto(
    val id: String,
    val parentId: String = "",
    val variantIndex: Int = 0,
    val active: Boolean = true,
    val role: String,
    val content: String,
    val reasoning: String? = null,
    val status: String = "DONE",
    val thinkingMs: Long? = null,
    val timeline: List<ReplyBlock> = emptyList(),
    val stopReason: String? = null,
    val createdAt: Long,
    val images: List<DeepSeekImageRefDto> = emptyList(),
)

@Serializable
internal data class DeepSeekMissingDto(
    val id: String,
    val title: String? = null,
)

@Serializable
internal data class DeepSeekArchivePlanDto(
    val detected: Boolean = false,
    val open: String = "not_deepseek",
    val version: Long? = null,
    val expectedVersion: Int = 3,
    val sessionEntries: List<String> = emptyList(),
    val expected: Int = 0,
    val indexVerified: Boolean = false,
    val missing: List<DeepSeekMissingDto> = emptyList(),
    val indexTitles: Map<String, String?> = emptyMap(),
)

/**
 * Draft → [BackupMessage] 的薄组装：父子/variant/active/正文/思考/状态/时间线/
 * createdAt 全部由 Rust 算好；宿主只补已解析的图片附件。没有第二套映射规则。
 */
internal fun DeepSeekDraftDto.toBackupMessage(attachments: List<Attachment>): BackupMessage =
    BackupMessage(
        id = id,
        parentId = parentId,
        variantIndex = variantIndex,
        active = active,
        role = role,
        content = content,
        attachments = attachments,
        reasoning = reasoning,
        status = status,
        thinkingMs = thinkingMs,
        timeline = timeline,
        stopReason = stopReason,
        createdAt = createdAt,
    )
