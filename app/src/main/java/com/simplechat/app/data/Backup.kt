package com.simplechat.app.data

import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.PresetEntity
import com.simplechat.core.backupFreshCompactionRefs
import com.simplechat.core.backupFreshMessageRefs
import com.simplechat.core.backupUniqueCopyTitle
import com.simplechat.core.ownBackupRestorableCompactions
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * 备份专用的 Json 实例。
 *
 * 与网络层的 `ChatApi.defaultJson()` 刻意分开：
 * 网络层要"紧凑 + 未知字段容忍"，备份要"**缩进好读** + 默认值补齐"——
 * 导出的文件是给人看的，一行 JSON 没法读也没法 diff。
 */
internal val backupJson: Json = Json {
    prettyPrint = true
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * 备份文件格式。
 *
 * 刻意**扁平**：会话下面直接挂消息数组，而不是两张平行表。
 * 导出文件是给人看、给别的工具读的，嵌套结构比「外键 + 表连接」直观得多。
 * 导入时再把嵌套拆回两张表。
 *
 * 不带 `notification`/`UI` 之类的派生字段 —— 只存数据，不存状态。
 */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val exportedAt: Long,
    val conversations: List<BackupConversation> = emptyList(),
    val presets: List<BackupPreset> = emptyList(),
    /** 收藏夹与收藏。旧版读到会忽略；不因此升版本号。 */
    val favoriteFolders: List<BackupFavoriteFolder> = emptyList(),
    val favorites: List<BackupFavorite> = emptyList(),
) {
    companion object {
        const val FORMAT = "simplechat-backup"

        /**
         * v1：槽位模型（`slotIndex`）。
         * v2：**树**（`parentId`）—— 语义变了，老文件不再兼容。
         */
        const val VERSION = 2
    }
}

@Serializable
data class BackupFavoriteFolder(
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class BackupFavorite(
    val id: String,
    val messageId: String? = null,
    val conversationId: String,
    val conversationTitle: String,
    val role: String,
    val content: String,
    val preview: String,
    val note: String? = null,
    /** 图片在这里内联 base64；文本附件只有名字。 */
    val attachments: List<Attachment> = emptyList(),
    val attachmentNames: List<String> = emptyList(),
    val imageCount: Int = 0,
    val messageCreatedAt: Long,
    val createdAt: Long,
    val folderIds: List<String> = emptyList(),
)

@Serializable
data class BackupConversation(
    val id: String,
    val title: String,
    /** CREATIVE | ROLEPLAY */
    val mode: String,
    val provider: String = "DEEPSEEK",
    val model: String = "",
    val systemPrompt: String? = null,
    val pinned: Boolean = false,
    val pinnedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** 挂载的预设 id，按拼接顺序。 */
    val enabledPresetIds: List<String> = emptyList(),
    val messages: List<BackupMessage> = emptyList(),
    /**
     * 上下文压缩摘要。
     *
     * 摘要只改"发给模型的内容"，本地消息一条不少，所以它和消息一样是会话状态的一部分。
     * 不导出的话，恢复备份后会退化成全量发送 —— 用户以为压缩还在，实际 token 已经翻倍。
     * 旧备份没有这个字段，读进来是空列表；新备份被旧版本读到也只是忽略。
     */
    val compactions: List<BackupCompaction> = emptyList(),
    val memoryEnabled: Boolean = true,
    val agentSession: String? = null,
)

@Serializable
data class BackupMessage(
    val id: String,
    /** 父亲消息 id；空串为根。 */
    val parentId: String = "",
    val variantIndex: Int = 0,
    val active: Boolean = true,
    /** user | assistant */
    val role: String,
    val content: String,
    /**
     * 附件（图片 / 纯文本文件）。
     *
     * 直接复用 [Attachment]：它是 `@Serializable` 的，而备份与数据库里存的是
     * 同一个东西 —— 再定义一套"备份专用"的镜像类，只会多一处要同步的字段。
     *
     * 旧版本的备份没有这个字段，读进来是空列表；新备份被旧版本读到也只是忽略
     * （`ignoreUnknownKeys = true`），所以**不需要**升版本号。
     */
    val attachments: List<Attachment> = emptyList(),
    val reasoning: String? = null,
    val status: String = "DONE",
    val errorMessage: String? = null,
    /** 这条由哪个模型产生；用户消息与老备份为 null。 */
    val model: String? = null,
    val thinkingMs: Long? = null,
    val ttftMs: Long? = null,
    val tps: Float? = null,
    /**
     * 内容块时间线（扩展通道：思考 / 搜索 / 引用 / 网页）。
     *
     * 与附件同一个道理：**备份里丢了它，搜索过程与引用角标就永久没了** ——
     * 正文还在，但它凭什么这么说、看了哪几个网页全没了。
     * 旧版本读到这一列会忽略（`ignoreUnknownKeys = true`），不需要升版本号。
     */
    val timeline: List<com.simplechat.app.net.ReplyBlock> = emptyList(),
    /** 结束原因（`end_turn` / `max_tokens` / `refusal` 等）。 */
    val stopReason: String? = null,
    val imageGeneration: Boolean = false,
    val createdAt: Long,
    val versionGroup: String? = null,
    val isDeletedNode: Boolean = false,
)

@Serializable
data class BackupPreset(
    val id: String,
    val name: String,
    val content: String,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long = 0L,
)

/**
 * 一条压缩摘要。
 *
 * `throughMessageId` 指向**备份里真实导出**的消息 id：导入时按这个 id 是否落地决定
 * 摘要还有没有效（被回收站挡在导出范围外的边界会让摘要失效，直接跳过）。
 */
@Serializable
data class BackupCompaction(
    val id: String,
    val throughMessageId: String,
    val summary: String,
    val createdAt: Long,
    val updatedAt: Long,
)

// ── 实体 ↔ 备份模型 ──────────────────────────────────────

internal fun ConversationEntity.toBackup(
    messages: List<MessageEntity>,
    presetIds: List<String>,
    compactions: List<CompactionEntity> = emptyList(),
): BackupConversation = BackupConversation(
    id = id,
    title = title,
    mode = mode,
    provider = provider,
    model = model,
    systemPrompt = systemPrompt,
    pinned = pinned,
    pinnedAt = pinnedAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
    enabledPresetIds = presetIds,
    memoryEnabled = memoryEnabled,
    agentSession = agentSession,
    messages = messages.map { it.toBackup() },
    compactions = compactions.map { it.toBackup() },
)

internal fun PresetEntity.toBackup(): BackupPreset = BackupPreset(
    id = id,
    name = name,
    content = content,
    sortOrder = sortOrder,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun MessageEntity.toBackup(): BackupMessage = BackupMessage(
    id = id,
    versionGroup = versionGroup,
    isDeletedNode = isDeletedNode,
    parentId = parentId,
    variantIndex = variantIndex,
    active = active,
    role = role,
    content = content,
    attachments = Attachments.decode(attachments),
    reasoning = reasoning,
    status = status,
    errorMessage = errorMessage,
    model = model,
    thinkingMs = thinkingMs,
    ttftMs = ttftMs,
    tps = tps,
    timeline = com.simplechat.app.net.ReplyBlocks.decode(timeline),
    stopReason = stopReason,
    imageGeneration = imageGeneration,
    createdAt = createdAt,
)

internal fun BackupMessage.toEntity(conversationId: String): MessageEntity = MessageEntity(
    id = id,
    versionGroup = versionGroup,
    isDeletedNode = isDeletedNode,
    conversationId = conversationId,
    parentId = parentId,
    variantIndex = variantIndex,
    active = active,
    role = role,
    content = content,
    attachments = Attachments.encode(attachments),
    reasoning = reasoning,
    status = status,
    errorMessage = errorMessage,
    model = model,
    thinkingMs = thinkingMs,
    ttftMs = ttftMs,
    tps = tps,
    timeline = com.simplechat.app.net.ReplyBlocks.encode(timeline),
    stopReason = stopReason,
    imageGeneration = imageGeneration,
    createdAt = createdAt,
)

internal fun CompactionEntity.toBackup(): BackupCompaction = BackupCompaction(
    id = id,
    throughMessageId = throughMessageId,
    summary = summary,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun BackupCompaction.toEntity(conversationId: String): CompactionEntity = CompactionEntity(
    id = id,
    conversationId = conversationId,
    throughMessageId = throughMessageId,
    summary = summary,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

/**
 * 只留下能真正生效的摘要：正文非空、不超上限，且边界消息确实落地。
 *
 * 规则在 Rust `ownBackupRestorableCompactions`（非空白、≤ 262144 个 UTF-16 单元、
 * boundary 在本次导入落地的消息里）；抽出来是为了钉死"导入一条永远不生效的摘要"
 * 这条退化路径 —— 导入了但当前路径上找不到 boundary，界面上不会显示压缩，请求也
 * 不会变短。
 */
internal fun List<BackupCompaction>.restorable(messageIds: Set<String>): List<BackupCompaction> {
    val compactions = backupJson.encodeToJsonElement(ListSerializer(BackupCompaction.serializer()), this).toString()
    val ids = JsonArray(messageIds.map { JsonPrimitive(it) }).toString()
    val raw = ownBackupRestorableCompactions(compactions, ids)
    return backupJson.decodeFromString(ListSerializer(BackupCompaction.serializer()), raw)
}

/**
 * 导入策略。
 *
 * 三种**都只影响会话**：预设一律按 id 覆盖，从不清理 —— 那是用户长期积累的资产，
 * 不该因为恢复一份备份就被删掉。
 */
enum class ImportMode {
    /** 增量：本机已有这个会话（按 id 判定）就跳过，只补新数据。多设备汇总用。 */
    MERGE,

    /**
     * 覆盖同名：本机有**同名**会话时，先删掉它再导入这一份。
     *
     * 判同名看标题而不是 id：同一条会话换台设备、或隔一次导出，id 就变了，
     * 而标题才是用户认得出的"同一个对话"。
     */
    REPLACE_SAME,

    /** 同名新命名：本机已有同名会话时，导入的这条改名「…（副本 N）」并换新 id，两条并存。 */
    RENAME,

    /**
     * 同步：**只按会话 id** 定位（docs/40 §50.8.2）。
     *
     * - id 存在 → 用分片内容原地替换（消息 id 保持不变，这是跨设备一致的地基）；
     *   草稿保留、收藏靠 `messageId` 继续指向（消息 id 没变）；附件引用表清掉重建。
     * - id 不存在 → 直接插入。
     *
     * 和 [REPLACE_SAME] 的区别是身份判定：这里是 id，那里是标题 —— 标题相同的
     * 两条不同会话在同步里绝不能被当成同一条删掉。
     */
    SYNC_APPLY,
}

/**
 * 给导入 / 分叉出来的会话起一个不撞名的副本标题。纯函数，有单测。
 *
 * 顺序：原名 → 原名（副本）→ 原名（副本 2）→ …
 * 后缀文案由调用方给（[suffix] / [suffixN]），因为它要随界面语言变。
 */
internal fun uniqueCopyTitle(
    title: String,
    taken: Set<String>,
    suffix: String,
    suffixN: (Int) -> String,
): String {
    // 本地化文案由调用方给；候选顺序（原名 → 副本 → 副本 2…）与撞名跳过在 Rust。
    val candidates = buildList {
        add(title)
        add(title + suffix)
        for (n in 2..taken.size + 2) add(title + suffixN(n))
    }
    return backupUniqueCopyTitle(
        backupJson.encodeToString(candidates),
        backupJson.encodeToString(taken.toList()),
    ) ?: error("backupUniqueCopyTitle returned null")
}

@Serializable
private data class FreshMessageRefDto(val id: String, val parentId: String, val versionGroup: String? = null)

@Serializable
private data class FreshCompactionRefDto(val id: String, val throughMessageId: String)

/**
 * 换掉会话与**全部消息**的 id，父子引用同步重映射。
 *
 * 同名副本必须换 id：不换的话 `upsert` 会把原会话覆盖掉 —— 那正好变成"覆盖同名"，
 * 而用户选的是"两条都留着"。消息同理，主键是全局的。
 */
internal fun BackupConversation.withFreshIds(newId: String): BackupConversation {
    val freshMessages = backupFreshMessageRefs(
        newId,
        backupJson.encodeToString(messages.map { FreshMessageRefDto(it.id, it.parentId, it.versionGroup) }),
    )?.let { backupJson.decodeFromString<List<FreshMessageRefDto>>(it) }
        ?: error("backupFreshMessageRefs returned null")
    val freshCompactions = backupFreshCompactionRefs(
        newId,
        backupJson.encodeToString(compactions.map { FreshCompactionRefDto(it.id, it.throughMessageId) }),
    )?.let { backupJson.decodeFromString<List<FreshCompactionRefDto>>(it) }
        ?: error("backupFreshCompactionRefs returned null")
    return copy(
        id = newId,
        messages = messages.zip(freshMessages) { old, fresh ->
            old.copy(id = fresh.id, parentId = fresh.parentId, versionGroup = fresh.versionGroup)
        },
        compactions = compactions.zip(freshCompactions) { old, fresh ->
            old.copy(
                id = fresh.id,
                throughMessageId = fresh.throughMessageId,
            )
        },
    )
}

/** 导入结果见 [ImportReport]（对账模型：声明数 / 导入数 / 失败原因）。 */
