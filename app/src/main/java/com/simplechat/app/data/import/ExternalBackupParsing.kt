package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppText
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.BackupPreset
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.chatboxImageKeys
import com.simplechat.core.chatboxIndexResources
import com.simplechat.core.chatboxParseCopilots
import com.simplechat.core.chatboxPlanSession
import com.simplechat.core.chatboxResolveResources
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Chatbox 备份的字段映射与模型组装（V2 映射树 + 共享资源/附件辅助）。
 *
 * 字段解析、V2 消息树（parentId / variantIndex / active）、UUID 兜底、时间与标题
 * 兜底、缺失图片计数全部在 Rust `chatbox_backup::plan_session`；资源路径解析在
 * Rust `chatbox_archive::resolve_resources`（`chatboxResolveResources`）。
 * 这里只保留 ZIP/图片 I/O、命名回调、`Backup*` 模型组装；无规则 fallback。
 */
internal data class ResourceRef(val path: String, val mime: String)

@Serializable
private data class ResourceDto(val path: String, val mime: String)

/** Rust `chatbox_plan_session` 的输出（V3 同构的 V2 映射树）。 */
@Serializable
internal data class ChatboxV2MessagePlan(
    val id: String,
    val parentId: String = "",
    val variantIndex: Int = 0,
    val active: Boolean = true,
    val role: String = "",
    val content: String = "",
    val reasoning: String? = null,
    val imageKeys: List<String> = emptyList(),
    val createdAt: Long = 0L,
)

@Serializable
internal data class ChatboxV2SessionPlan(
    val id: String,
    /** 源 name 原样保留（EMPTY 失败行显示用）。 */
    val name: String? = null,
    /** 非空 name 原样；null 表示使用本地化兜底标题。 */
    val title: String? = null,
    val provider: String = "DEEPSEEK",
    val model: String = "",
    val systemPrompt: String? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val messages: List<ChatboxV2MessagePlan> = emptyList(),
    /** 候选消息里宿主未能解析到的图片引用总数（按引用次数计）。 */
    val missingImageCount: Int = 0,
)

/**
 * 建立 `storageKey` → 资源 的索引。
 *
 * 消息里存的是 `picture:input-box:<uuid>` 这种 key，而 ZIP 里是
 * `resources/resource-000002.jpg` —— 两边唯一的接头是 manifest 里
 * 每个资源的 `originalStorageKeys` 数组。只收 `kind == "image"`，
 * 头像（`kind == "avatar"`）不是消息内容。
 */
internal fun indexResources(manifest: JsonObject): Map<String, ResourceRef> {
    val resources = runCatching {
        apiProfileJson.decodeFromString<Map<String, ResourceDto>>(
            chatboxIndexResources(manifest.toString()),
        )
    }.getOrDefault(emptyMap())
    return resources.mapValues { (_, resource) -> ResourceRef(resource.path, resource.mime) }
}

/** 一条会话里所有被引用到的图片 key（去重、保持首次出现顺序）。 */
internal fun imageKeysOf(sessionJson: String): Set<String> =
    runCatching {
        apiProfileJson.decodeFromString<List<String>>(chatboxImageKeys(sessionJson))
    }.getOrDefault(emptyList()).toSet()

@Serializable
private data class ResourceResolution(
    val entry: String? = null,
    val matchedBy: String? = null,
)

@Serializable
private data class ResourceResolutionResponse(
    val resolved: Map<String, ResourceResolution> = emptyMap(),
)

/**
 * 把资源索引里的 `path` 解析成 ZIP 中真实存在的条目名。
 *
 * 规则在 Rust `chatbox_archive::resolve_resources`：精确匹配优先（旧行为），
 * 其次 `file:` URL / 百分号编码 / 分隔符归一化、最长 `/` 边界后缀、ASCII
 * 大小写不敏感。只把 `needed` 中且有索引的 key 交给 Rust；返回 key → entry。
 */
internal fun resolveResourceEntries(
    entryNames: List<String>,
    resources: Map<String, ResourceRef>,
    needed: Set<String>,
): Map<String, String> {
    if (needed.isEmpty()) return emptyMap()
    val requestResources = needed.mapNotNull { key -> resources[key]?.let { key to it } }
    if (requestResources.isEmpty()) return emptyMap()
    val request = buildJsonObject {
        put("entries", JsonArray(entryNames.map { JsonPrimitive(it) }))
        put("resources", JsonArray(requestResources.map { (key, ref) ->
            buildJsonObject {
                put("id", key)
                put("path", ref.path)
            }
        }))
    }
    val raw = chatboxResolveResources(request.toString())
        ?: error("Native chatbox resource resolver returned null")
    val response = apiProfileJson.decodeFromString<ResourceResolutionResponse>(raw)
    return response.resolved.mapNotNull { (key, resolution) -> resolution.entry?.let { key to it } }.toMap()
}

internal fun buildImageAttachment(
    ref: ResourceRef,
    blob: ByteArray,
    naming: ExternalBackup.ImportNaming,
): Attachment {
    val size = imageSizeOf(blob)
    // manifest 里的 mimeType 只是"当时上传者声明的"，与真实内容未必一致；
    // 服务端只认内容，所以这里按字节校正（见 ApiImage）
    val mime = ApiImage.mediaTypeOf(blob, declared = ref.mime)
    val stored = naming.storeImage?.invoke(blob, mime)
    return Attachment(
        kind = Attachment.Kind.IMAGE,
        // 资源本身没有文件名（ZIP 里就是 resource-000002.jpg），
        // 用尺寸当可读标识，比一串 uuid 有用
        name = size?.let { naming.imageName(it.first, it.second) } ?: naming.imageFallbackName(),
        mime = mime,
        // 落盘成功就只留文件名，字节在 filesDir 里（见 AttachmentFiles）
        data = if (stored != null) "" else Base64.getEncoder().encodeToString(blob),
        width = size?.first ?: 0,
        height = size?.second ?: 0,
        path = stored,
    )
}

// ── 会话与消息 ────────────────────────────────────────

/**
 * V2 导入汇总（ZIP 与单文件共用）。
 *
 * `availableImageKeys` 是宿主实际解析成功的图片 key 集合（ZIP 路径为 `images.keys`；
 * 单文件 JSON 无资源，传空集）。Rust 用它与消息的 `imageKeys` 做过滤与缺失计数：
 * 纯图片消息仅当至少一张图可解析时保留，所有候选消息里不可解析的图片引用计入
 * `droppedImages`（与旧 Kotlin“先解析附件再丢空消息”的结果一致）。
 */
internal fun buildParsed(
    sessions: List<String>,
    manifest: JsonObject,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
    availableImageKeys: Set<String> = emptySet(),
): ExternalBackup.Parsed {
    val warnings = mutableListOf<AppText>()
    val failures = mutableListOf<ImportFailure>()
    var droppedImages = 0
    val now = System.currentTimeMillis()
    val availableJson = JsonArray(availableImageKeys.map { JsonPrimitive(it) }).toString()
    val plans = sessions.mapNotNull { raw -> planSession(raw, availableJson, now) }

    val conversations = plans.mapNotNull { plan ->
        droppedImages += plan.missingImageCount
        val conversation = runCatching { buildConversation(plan, imageOf, naming) }.getOrNull()
        if (conversation == null) {
            // 读不出来也要记账：归档里有几条会话、进来几条，用户对得上账
            failures += ImportFailure(
                title = plan.name,
                reference = plan.id,
                reason = ImportFailure.Reason.EMPTY,
            )
        }
        conversation
    }

    if (conversations.isEmpty()) {
        throw AppTextException(R.string.err_no_sessions)
    }

    warnings += AppText.of(R.string.warn_single_branch)

    return ExternalBackup.Parsed(
        source = ExternalBackup.Source.CHATBOX,
        file = BackupFile(
            exportedAt = now,
            conversations = conversations,
            presets = parseCopilots(manifest, now),
        ),
        warnings = warnings,
        expected = plans.size,
        failures = failures,
        droppedImages = droppedImages,
    )
}

/** 调用 Rust `chatboxPlanSession`：V2 会话 → V3 同构映射树（含 UUID/时间/标题兜底）。 */
internal fun planSession(
    sessionJson: String,
    availableImageKeysJson: String,
    now: Long,
): ChatboxV2SessionPlan? {
    val raw = chatboxPlanSession(sessionJson, availableImageKeysJson, now) ?: return null
    return runCatching { apiProfileJson.decodeFromString<ChatboxV2SessionPlan>(raw) }.getOrNull()
}

/**
 * 组装单条 V2 会话：Rust 已给出保留消息、父子链、时间与标题兜底；这里只映射
 * 附件/`BackupMessage` 模型。`title = null` 表示使用宿主本地化兜底标题。
 */
private fun buildConversation(
    plan: ChatboxV2SessionPlan,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
): BackupConversation? {
    if (plan.messages.isEmpty()) return null
    val messages = plan.messages.map { item ->
        BackupMessage(
            id = item.id,
            parentId = item.parentId,
            variantIndex = item.variantIndex,
            active = item.active,
            role = item.role,
            content = item.content,
            attachments = item.imageKeys.mapNotNull(imageOf),
            reasoning = item.reasoning,
            status = "DONE",
            createdAt = item.createdAt,
        )
    }
    val created = checkNotNull(plan.createdAt) { "Chatbox V2 plan with messages must carry createdAt" }
    val updated = checkNotNull(plan.updatedAt) { "Chatbox V2 plan with messages must carry updatedAt" }
    return BackupConversation(
        id = plan.id,
        title = plan.title ?: naming.conversationFallbackTitle(),
        mode = "CREATIVE",
        provider = plan.provider,
        model = plan.model,
        systemPrompt = plan.systemPrompt,
        createdAt = created,
        updatedAt = updated,
        messages = messages,
        agentSession = null,
    )
}

/**
 * Chatbox 的「Copilot」映射成预设。字段名在不同版本里叫过 `prompt` / `description`，
 * 两个都认；真实备份里 `data` 常为空（只导出会话）。顺序/跳过/兜底 id 由 Rust 处理。
 */
internal fun parseCopilots(
    manifest: JsonObject,
    now: Long = System.currentTimeMillis(),
): List<BackupPreset> =
    runCatching {
        apiProfileJson.decodeFromString<List<BackupPreset>>(
            chatboxParseCopilots(manifest.toString(), now),
        )
    }.getOrDefault(emptyList())

/** 容错：不是数组、或元素不是对象时一律当空，不给用户抛解析异常。 */
internal fun JsonElement?.asObjectList(): List<JsonObject> =
    (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun JsonElement?.asStringList(): List<String> =
    (this as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
