package com.simplechat.app.data

import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.MessageLight
import com.simplechat.core.conversationDuplicatePlan
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * 「复制对话（Duplicate chat）」的 **Rust 规则适配器**。
 *
 * 共享业务规则全部在 Rust `chat_runtime::p13_content::conversation_duplicate`
 * （经 UniFFI `conversation_duplicate_plan` 暴露，Kotlin/Swift 共用同一份）：
 *
 * - 标题唯一性：首次严格 `原标题 + 后缀`（不剥已有后缀、不返回原标题），撞名按
 *   `原标题 + 后缀N(2/3/…)` 取第一个空位；`%1$d` 模板的数字格式化也在 Rust。
 *   后缀文案由宿主按界面语言从资源传入（`conversation_copy_suffix` /
 *   `conversation_copy_suffix_n`），标题占用集合用全库标题（含回收站）。
 * - 只保留未删除消息（`trashedAt == null && !isDeletedNode`）；被删桥的未删除后代
 *   提升到最近保留祖先，`parentId` / `variantIndex` / `active` / `versionGroup`
 *   一致重映射。**active 投影直接用 Rust `chat_core::message_tree`**
 *   （与打开会话时的显示路径同一规则），不需要宿主另算。
 * - 压缩摘要：边界消息保留的复制并把 `throughMessageId` 指到新 id；边界被排除 /
 *   不存在的整条丢弃，不留悬空引用。
 * - 新 id 不随机：消息 id / 摘要 id / 新组键的 UUID 池由宿主生成传入，Rust 只按
 *   源顺序消费；源数据成环、id 冲突、池不够等异常一律返回 null。
 *
 * 这里只做 JSON 往返与把结果映射回实体；Room 读取、事务、写库、壁纸 / 附件文件与
 * 日志在 `ChatRepositoryParts/ChatRepositoryDuplicate.kt`（Kotlin 平台层）。
 *
 * 与 `ConversationForkPlanner` 一样：**Kotlin 没有规则 fallback**。Rust 返回 null
 * 或 JSON 不合法就抛错，由仓储层包成 `Result.failure` 并记日志。
 *
 * 语义与边界见 `docs/DUPLICATE-CONVERSATION.md`。
 */
internal data class DuplicateMessagePlan(
    val sourceId: String,
    val id: String,
    val parentId: String,
    val variantIndex: Int,
    val active: Boolean,
    val versionGroup: String?,
)

internal data class DuplicatePlan(
    val title: String,
    val messages: List<DuplicateMessagePlan>,
    val compactions: List<CompactionEntity>,
    val droppedMessageIds: Set<String>,
    val droppedCompactionIds: Set<String>,
    val sourceToNewId: Map<String, String>,
)

internal object ConversationDuplicatePlanner {

    @Serializable
    private data class RowDto(
        val id: String,
        val parentId: String,
        val variantIndex: Int,
        val active: Boolean,
        val versionGroup: String? = null,
        val trashedAt: Long? = null,
        val isDeletedNode: Boolean = false,
        val createdAt: Long = 0,
    )

    @Serializable
    private data class CompactionDto(
        val id: String,
        val throughMessageId: String,
    )

    @Serializable
    private data class Request(
        val rows: List<RowDto>,
        val compactions: List<CompactionDto>,
        val title: String,
        val takenTitles: List<String>,
        val copySuffix: String,
        val copySuffixN: String,
        val newMessageIds: List<String>,
        val newCompactionIds: List<String>,
        val newGroupKeys: List<String>,
    )

    @Serializable
    private data class PlannedMessageDto(
        val sourceId: String,
        val id: String,
        val parentId: String,
        val variantIndex: Int,
        val active: Boolean,
        val versionGroup: String? = null,
    )

    @Serializable
    private data class PlannedCompactionDto(
        val sourceId: String,
        val id: String,
        val throughMessageId: String,
    )

    @Serializable
    private data class Response(
        val title: String,
        val messages: List<PlannedMessageDto> = emptyList(),
        val compactions: List<PlannedCompactionDto> = emptyList(),
        val droppedMessageIds: List<String> = emptyList(),
        val droppedCompactionIds: List<String> = emptyList(),
    )

    /**
     * 调 Rust 规划一次复制。
     *
     * @param rows 源会话**全部**消息骨架（含回收站 / 墓碑 / 非 active 分支）。
     * @param compactions 源会话全部压缩摘要。
     * @param sourceTitle 原标题。
     * @param takenTitles 全库标题（含回收站）。
     * @param copySuffix 本地化后缀（如 `（副本）` / ` (Copy)`）。
     * @param copySuffixN 本地化编号后缀模板（`%1$d` 占位，如 `（副本 %1$d）`）。
     * @param newConversationId 新会话 id（只用于把复制后的摘要 `conversationId` 写成新值）。
     * @param newMessageId / newCompactionId / newGroupKey 新 id 池的生成器（默认 UUID；
     *   单测注入计数器以获得确定性）。
     */
    fun plan(
        rows: List<MessageLight>,
        compactions: List<CompactionEntity> = emptyList(),
        sourceTitle: String,
        takenTitles: List<String>,
        copySuffix: String,
        copySuffixN: String,
        newConversationId: String,
        newMessageId: () -> String = { UUID.randomUUID().toString() },
        newCompactionId: () -> String = { UUID.randomUUID().toString() },
        newGroupKey: () -> String = { UUID.randomUUID().toString() },
    ): DuplicatePlan {
        val request = Request(
            rows = rows.map { row ->
                RowDto(
                    id = row.id,
                    parentId = row.parentId,
                    variantIndex = row.variantIndex,
                    active = row.active,
                    versionGroup = row.versionGroup,
                    trashedAt = row.trashedAt,
                    isDeletedNode = row.isDeletedNode,
                    createdAt = row.createdAt,
                )
            },
            compactions = compactions.map { CompactionDto(id = it.id, throughMessageId = it.throughMessageId) },
            title = sourceTitle,
            takenTitles = takenTitles,
            copySuffix = copySuffix,
            copySuffixN = copySuffixN,
            // 池按源数量给足：Rust 只消费保留消息对应的前若干项；组键只在旧组键
            // 无法落到保留消息时才消费（至多一个保留消息一个）。
            newMessageIds = List(rows.size) { newMessageId() },
            newCompactionIds = List(compactions.size) { newCompactionId() },
            newGroupKeys = List(rows.size + 1) { newGroupKey() },
        )
        val raw = checkNotNull(
            conversationDuplicatePlan(apiProfileJson.encodeToString(Request.serializer(), request)),
        ) { "Native conversation duplicate plan returned null" }
        val response = apiProfileJson.decodeFromString(Response.serializer(), raw)
        val sourceCompactions = compactions.associateBy { it.id }
        return DuplicatePlan(
            title = response.title,
            messages = response.messages.map { planned ->
                DuplicateMessagePlan(
                    sourceId = planned.sourceId,
                    id = planned.id,
                    parentId = planned.parentId,
                    variantIndex = planned.variantIndex,
                    active = planned.active,
                    versionGroup = planned.versionGroup,
                )
            },
            compactions = response.compactions.map { planned ->
                val source = sourceCompactions[planned.sourceId]
                    ?: error("Duplicate plan referenced an unknown compaction: ${planned.sourceId}")
                source.copy(
                    id = planned.id,
                    conversationId = newConversationId,
                    throughMessageId = planned.throughMessageId,
                )
            },
            droppedMessageIds = response.droppedMessageIds.toSet(),
            droppedCompactionIds = response.droppedCompactionIds.toSet(),
            sourceToNewId = response.messages.associate { it.sourceId to it.id },
        )
    }
}

/**
 * 副本的会话行：**只改** id / 标题 / 两个时间戳 / 置顶与回收站状态，其余列
 * （mode / provider / model / systemPrompt / memoryEnabled / wallpaperOverride 已由
 * 调用方处理好 / agentSession …）原样带过去。用 `copy` 而不是逐列重建，新加的列
 * 不会在复制时被悄悄丢掉。
 */
internal fun ConversationEntity.duplicateFor(
    newId: String,
    title: String,
    now: Long,
    wallpaperOverride: String?,
): ConversationEntity = copy(
    id = newId,
    title = title,
    createdAt = now,
    updatedAt = now,
    pinned = false,
    pinnedAt = null,
    deletedAt = null,
    wallpaperOverride = wallpaperOverride,
)

/**
 * 副本的单条消息：换会话 / id / 父链 / 版本位置 / active / 组键，清掉回收站与墓碑
 * 标记；正文、附件 JSON、reasoning、status、error、model、excluded、计时与用量、
 * timeline、stopReason、图片生成字段、图片请求、消息创建时间等**其余所有列原样保留**。
 */
internal fun MessageEntity.duplicateFor(planned: DuplicateMessagePlan, conversationId: String): MessageEntity = copy(
    id = planned.id,
    conversationId = conversationId,
    parentId = planned.parentId,
    variantIndex = planned.variantIndex,
    active = planned.active,
    versionGroup = planned.versionGroup,
    trashedAt = null,
    trashOperationId = null,
    isDeletedNode = false,
)

/**
 * 副本消息里出现的落盘附件路径（去重）：只登记这些路径，内联图片 / 文本附件没有
 * path，不需要也不能登记；坏的附件 JSON 由 [Attachments.decode] 当“没有附件”处理。
 */
internal fun duplicateAttachmentRefPaths(messages: List<MessageEntity>): List<String> =
    messages.flatMap { message -> Attachments.decode(message.attachments).mapNotNull { it.path } }.distinct()
