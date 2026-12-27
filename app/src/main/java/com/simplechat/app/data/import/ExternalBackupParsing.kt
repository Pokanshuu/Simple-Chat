package com.simplechat.app.data.import

import androidx.annotation.StringRes
import com.simplechat.app.R
import com.simplechat.app.data.AppText
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.ApiImage
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.BackupPreset
import com.simplechat.app.data.Res
import com.simplechat.app.data.archive.ChatArchive
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Parsing helpers for Chatbox backups, extracted from ExternalBackup to keep files <= 500 lines. */
/** 一个资源条目在 manifest 里的登记信息。 */
internal data class ResourceRef(val path: String, val mime: String)

/**
 * 建立 `storageKey` → 资源 的索引。
 *
 * 消息里存的是 `picture:input-box:<uuid>` 这种 key，而 ZIP 里是
 * `resources/resource-000002.jpg` —— 两边唯一的接头是 manifest 里
 * 每个资源的 `originalStorageKeys` 数组。
 *
 * **只收 `kind == "image"`**：`kind == "avatar"` 是会话头像，
 * 不是消息内容，导进来会变成一堆莫名其妙的图片气泡。
 */
internal fun indexResources(manifest: JsonObject): Map<String, ResourceRef> {
    val out = HashMap<String, ResourceRef>()
    for (resource in manifest["resources"].asObjectList()) {
        if (resource["kind"]?.jsonPrimitive?.contentOrNull != "image") continue
        val path = resource["path"]?.jsonPrimitive?.contentOrNull ?: continue
        val mime = resource["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg"
        val ref = ResourceRef(path, mime)
        for (key in resource["originalStorageKeys"].asStringList()) {
            out[key] = ref
        }
    }
    return out
}

/** 一条会话里所有被引用到的图片 key。 */
internal fun imageKeysOf(session: JsonObject): Set<String> {
    val keys = mutableSetOf<String>()
    for (message in session["messages"].asObjectList()) {
        for (part in message["contentParts"].asObjectList()) {
            if (part["type"]?.jsonPrimitive?.contentOrNull != "image") continue
            part["storageKey"]?.jsonPrimitive?.contentOrNull?.let { keys += it }
        }
    }
    return keys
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

internal fun buildParsed(
    sessions: List<JsonObject>,
    manifest: JsonObject,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
): ExternalBackup.Parsed {
    val warnings = mutableListOf<AppText>()
    val failures = mutableListOf<ImportFailure>()
    var droppedImages = 0

    val conversations = sessions.mapNotNull { session ->
        val conversation = runCatching {
            parseSession(session, imageOf, naming) { droppedImages++ }
        }.getOrNull()
        if (conversation == null) {
            // 读不出来也要记账：归档里有几条会话、进来几条，用户对得上账
            failures += ImportFailure(
                title = session["name"]?.jsonPrimitive?.contentOrNull,
                reference = session["id"]?.jsonPrimitive?.contentOrNull,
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
            exportedAt = System.currentTimeMillis(),
            conversations = conversations,
            presets = parseCopilots(manifest),
        ),
        warnings = warnings,
        expected = sessions.size,
        failures = failures,
        droppedImages = droppedImages,
    )
}

internal fun parseSession(
    session: JsonObject,
    imageOf: (String) -> Attachment?,
    naming: ExternalBackup.ImportNaming,
    onImageDropped: () -> Unit,
): BackupConversation? {
    val rawMessages = session["messages"].asObjectList()
    if (rawMessages.isEmpty()) return null

    val sessionId = session["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: UUID.nameUUIDFromBytes(rawMessages.toString().toByteArray()).toString()

    /*
     * 系统提示词。
     *
     * 真实格式里**没有** `session.systemPrompt` —— 它是 messages 里
     * 开头的 `role: "system"` 消息（有的会话有两条）。
     *
     * 这一条丢不得：对本项目来说系统提示词就是人设与写作要求，
     * 丢了等于把会话掏空。所以 system 消息**不进对话流**，
     * 而是合并成会话的 systemPrompt。
     */
    val systemPrompts = rawMessages.mapNotNull { raw ->
        if (raw.role() != "system") return@mapNotNull null
        textOf(raw).takeIf { it.isNotBlank() }
    }

    var parentId = ""
    val out = mutableListOf<BackupMessage>()
    val timestamps = mutableListOf<Long>()

    rawMessages.forEachIndexed { index, raw ->
        val role = raw.role()
        // tool 角色本期丢弃（本期不实现工具调用）
        if (role != "user" && role != "assistant") return@forEachIndexed

        val content = textOf(raw)
        val reasoning = reasoningOf(raw)

        // 图片：消息里只有一个 storageKey，真正的字节在资源里
        val attachments = raw["contentParts"].asObjectList()
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "image" }
            .mapNotNull { part ->
                val key = part["storageKey"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                imageOf(key).also { if (it == null) onImageDropped() }
            }

        // 纯图片的消息没有正文，但**不该丢** —— 正文留空即可
        if (content.isBlank() && reasoning.isNullOrBlank() && attachments.isEmpty()) {
            return@forEachIndexed
        }

        val id = raw["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: UUID.nameUUIDFromBytes("$sessionId#$index".toByteArray()).toString()
        val at = timestampOf(raw)

        timestamps += at
        out += BackupMessage(
            id = id,
            parentId = parentId,
            // Chatbox 的分支结构（messageForksHash）与我们的语义不同，
            // 这里只取主链，全部作为单版本导入
            variantIndex = 0,
            active = true,
            role = role,
            content = content,
            attachments = attachments,
            reasoning = reasoning,
            status = "DONE",
            createdAt = at,
        )
        parentId = id
    }

    if (out.isEmpty()) return null

    val created = timestamps.minOrNull() ?: System.currentTimeMillis()
    val updated = timestamps.maxOrNull() ?: created

    // session.settings 里有 provider / modelId；它们在本项目是"只写不读"的
    // 记录列，但**照着原样存下来**比硬编码一个常量更诚实
    val settings = session["settings"] as? JsonObject

    return BackupConversation(
        id = sessionId,
        title = session["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: naming.conversationFallbackTitle(),
        mode = "CREATIVE",
        provider = settings?.get("provider")?.jsonPrimitive?.contentOrNull
            ?.uppercase()
            ?.takeIf { it.isNotBlank() }
            ?: "DEEPSEEK",
        model = settings?.get("modelId")?.jsonPrimitive?.contentOrNull.orEmpty(),
        systemPrompt = systemPrompts.joinToString("\n\n").takeIf { it.isNotBlank() },
        createdAt = created,
        updatedAt = updated,
        messages = out,
        agentSession = null,
    )
}

/**
 * 正文：优先 `content` 字符串，否则把 `contentParts` 里的 text 块拼起来。
 *
 * 真实备份里**永远走第二条路** —— 实测 `content` 字段一次都没出现过。
 * 留第一条是为了兼容更老的导出。
 */
internal fun textOf(message: JsonObject): String {
    message["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }

    return message["contentParts"].asObjectList()
        .filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
        .mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
        .joinToString("\n\n")
        .trim()
}

/** 思考内容：`contentParts` 里的 reasoning 块，多块合并。 */
internal fun reasoningOf(message: JsonObject): String? {
    val merged = message["contentParts"].asObjectList()
        .filter { it["type"]?.jsonPrimitive?.contentOrNull == "reasoning" }
        .mapNotNull { it["text"]?.jsonPrimitive?.contentOrNull }
        .joinToString("\n\n")
        .trim()
    return merged.ifBlank { null }
}

internal fun JsonObject.role(): String =
    this["role"]?.jsonPrimitive?.contentOrNull.orEmpty()

/** 时间戳：Chatbox 有的写数字（毫秒）、有的写 ISO 字符串。 */
internal fun timestampOf(message: JsonObject): Long {
    val element = message["timestamp"] ?: message["createdAt"] ?: return System.currentTimeMillis()
    element.jsonPrimitive.longOrNull?.let { return it }

    val text = element.jsonPrimitive.contentOrNull ?: return System.currentTimeMillis()
    return runCatching { java.time.Instant.parse(text).toEpochMilli() }
        .getOrElse { System.currentTimeMillis() }
}

/**
 * Chatbox 的「Copilot」映射成我们的预设。
 *
 * Copilot 本质上就是"一段可命名的系统提示词"，和我们的预设是同一个东西。
 * 字段名在不同版本里叫过 `prompt` / `description`，两个都认。
 *
 * 注意：真实备份里 `data` 常常是**空的** —— 导出时可以只勾"会话"，
 * 不勾"预设"（`exportItems: ["conversations"]`）。那时这里就是空列表。
 */
internal fun parseCopilots(manifest: JsonObject): List<BackupPreset> {
    val data = manifest["data"] as? JsonObject ?: return emptyList()
    val copilots: List<JsonObject> = when (val raw = data["copilots"]) {
        is JsonArray -> raw.mapNotNull { it as? JsonObject }
        is JsonObject -> raw.values.mapNotNull { it as? JsonObject }
        else -> return emptyList()
    }

    return copilots.mapIndexedNotNull { index, copilot ->
        val name = copilot["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@mapIndexedNotNull null
        val content = copilot["prompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: copilot["description"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@mapIndexedNotNull null
        val id = copilot["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "cb-copilot-$index"

        BackupPreset(
            id = "chatbox-$id",
            name = name,
            content = content,
            sortOrder = index,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
    }
}

/** 容错：不是数组、或元素不是对象时一律当空，不给用户抛解析异常。 */
internal fun kotlinx.serialization.json.JsonElement?.asObjectList(): List<JsonObject> =
    (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun kotlinx.serialization.json.JsonElement?.asStringList(): List<String> =
    (this as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
