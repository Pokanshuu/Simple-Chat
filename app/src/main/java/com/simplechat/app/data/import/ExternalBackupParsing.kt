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
import com.simplechat.core.chatboxParseSession
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Chatbox 备份的字段映射（Round220）。
 *
 * manifest 资源索引、图片 key、Copilot 预设、会话/系统提示/消息/时间戳归一
 * 由 Rust `chatbox_backup` 拥有；这里保留 ZIP/图片 I/O、命名回调、JVM UUID
 * 兜底与 `Backup*` 模型组装。
 */
internal data class ResourceRef(val path: String, val mime: String)

@Serializable
private data class ResourceDto(val path: String, val mime: String)

@Serializable
internal data class ChatboxMessagePlan(
    val id: String? = null,
    val index: Int = 0,
    val role: String = "",
    val content: String = "",
    val reasoning: String? = null,
    val timestamp: Long = 0,
    val imageKeys: List<String> = emptyList(),
)

@Serializable
internal data class ChatboxSessionPlan(
    val id: String? = null,
    val name: String? = null,
    val provider: String = "DEEPSEEK",
    val model: String = "",
    val systemPrompt: String? = null,
    val messages: List<ChatboxMessagePlan> = emptyList(),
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

internal fun buildParsed(
    sessions: List<String>,
    manifest: JsonObject,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
): ExternalBackup.Parsed {
    val warnings = mutableListOf<AppText>()
    val failures = mutableListOf<ImportFailure>()
    var droppedImages = 0
    val now = System.currentTimeMillis()
    val plans = sessions.mapNotNull { raw -> parseSessionPlan(raw, now)?.let { raw to it } }

    val conversations = plans.mapNotNull { (raw, plan) ->
        val conversation = runCatching {
            buildConversation(plan, raw, imageOf, naming) { droppedImages++ }
        }.getOrNull()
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

internal fun parseSessionPlan(sessionJson: String, now: Long): ChatboxSessionPlan? {
    val raw = chatboxParseSession(sessionJson, now) ?: return null
    return runCatching { apiProfileJson.decodeFromString<ChatboxSessionPlan>(raw) }.getOrNull()
}

/**
 * 组装单条会话：附件仍由图片回调解析，缺失计数；UUID/命名文案留在 Kotlin。
 * Rust 已过滤 system/tool 角色与无正文无图无思考的消息，并保留原始索引供兜底 id。
 */
private fun buildConversation(
    plan: ChatboxSessionPlan,
    rawSession: String,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
    onImageDropped: () -> Unit,
): BackupConversation? {
    if (plan.messages.isEmpty()) return null
    val sessionId = plan.id?.takeIf { it.isNotBlank() } ?: fallbackSessionId(rawSession)
    var parentId = ""
    val out = mutableListOf<BackupMessage>()
    val timestamps = mutableListOf<Long>()

    for (item in plan.messages) {
        val attachments = item.imageKeys.mapNotNull { key ->
            imageOf(key).also { if (it == null) onImageDropped() }
        }
        // 纯图片消息没有正文也不该丢；图片全丢且无正文/思考时才丢弃。
        if (item.content.isBlank() && item.reasoning.isNullOrBlank() && attachments.isEmpty()) {
            continue
        }
        val id = item.id?.takeIf { it.isNotBlank() }
            ?: UUID.nameUUIDFromBytes("$sessionId#${item.index}".toByteArray()).toString()
        timestamps += item.timestamp
        out += BackupMessage(
            id = id,
            parentId = parentId,
            variantIndex = 0,
            active = true,
            role = item.role,
            content = item.content,
            attachments = attachments,
            reasoning = item.reasoning,
            status = "DONE",
            createdAt = item.timestamp,
        )
        parentId = id
    }

    if (out.isEmpty()) return null
    val created = timestamps.min()
    val updated = timestamps.max()
    return BackupConversation(
        id = sessionId,
        title = plan.name?.takeIf { it.isNotBlank() } ?: naming.conversationFallbackTitle(),
        mode = "CREATIVE",
        provider = plan.provider,
        model = plan.model,
        systemPrompt = plan.systemPrompt,
        createdAt = created,
        updatedAt = updated,
        messages = out,
        agentSession = null,
    )
}

/** Chatbox 缺会话 id 时沿用原行为：对消息 JSON 列表做 name-based UUID。 */
private fun fallbackSessionId(rawSession: String): String {
    val root = apiProfileJson.parseToJsonElement(rawSession).jsonObject
    val rawMessages = root["messages"].asObjectList()
    return UUID.nameUUIDFromBytes(rawMessages.toString().toByteArray()).toString()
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
