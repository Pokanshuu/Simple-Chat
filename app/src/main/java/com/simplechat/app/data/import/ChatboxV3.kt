package com.simplechat.app.data.import

import com.simplechat.app.R
import com.simplechat.app.data.AppText
import com.simplechat.app.data.AppTextException
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.BackupConversation
import com.simplechat.app.data.BackupFile
import com.simplechat.app.data.BackupMessage
import com.simplechat.app.data.BackupPreset
import com.simplechat.app.data.ImportFailure
import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.chatboxPlanArchive
import com.simplechat.core.chatboxV3IndexResources
import com.simplechat.core.chatboxV3ParseCopilots
import com.simplechat.core.chatboxV3ParseSession
import java.util.zip.ZipFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Chatbox 备份（V2 / V3）的 **IO 包装**。
 *
 * 规则全在 Rust：`chatbox_archive`（manifest 路由、ZIP 布局/入口归类、会话文件名
 * 百分号解码、资源路径解析）、`chatbox_backup_v3`（线程树/分支/正文与思考/图片 key/
 * 标题与时间/置顶兜底）、`chatbox_backup`（V2 消息树、UUID/时间/标题兜底、Copilot）。
 * 这里只做：ZIP 条目读取、UTF-8 解码、图片字节读取与落盘、本地化兜底标题、
 * `BackupConversation` / `BackupFile` 组装；Swift/iOS 走同一组 UniFFI 函数。
 *
 * 证据与字段取舍见 `docs/CHATBOX-BACKUP.md`。
 */
internal object ChatboxV3 {
    /** 非目录条目名，按 ZIP 中央目录顺序（Rust 布局/资源规划函数的输入）。 */
    fun entryNames(zip: ZipFile): List<String> =
        zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()

    /** 交给 Rust `chatboxPlanArchive`：manifest 路由 + 条目归类 + 会话入口与 id hint。 */
    fun planArchive(manifest: JsonObject, entryNames: List<String>): ChatboxArchivePlan {
        val request = buildJsonObject {
            put("manifest", manifest)
            put("entries", JsonArray(entryNames.map { JsonPrimitive(it) }))
        }
        val raw = chatboxPlanArchive(request.toString())
            ?: error("Native chatbox archive plan returned null")
        return apiProfileJson.decodeFromString<ChatboxArchivePlan>(raw)
    }

    fun parse(
        zip: ZipFile,
        archive: ChatboxArchivePlan,
        entryNames: List<String>,
        naming: ExternalBackup.ImportNaming,
        now: Long = System.currentTimeMillis(),
    ): ExternalBackup.Parsed {
        val indexJson = readResourceIndex(zip, archive.entries.resources)
        val refs = runCatching {
            apiProfileJson.decodeFromString<Map<String, ChatboxV3ResourceRef>>(indexJson)
        }.getOrDefault(emptyMap<String, ChatboxV3ResourceRef>())
            .mapValues { (_, ref) -> ResourceRef(ref.path, ref.mime) }

        val failures = mutableListOf<ImportFailure>()
        val plans = mutableListOf<ChatboxV3SessionPlan>()
        for (session in archive.sessions) {
            val hintId = session.hintId.orEmpty()
            val raw = readEntryText(zip, session.entry)
            val plan = raw
                ?.let { runCatching { chatboxV3ParseSession(it, indexJson, hintId, now) }.getOrNull() }
                ?.let { runCatching { apiProfileJson.decodeFromString<ChatboxV3SessionPlan>(it) }.getOrNull() }
            when {
                plan == null -> failures += ImportFailure(
                    title = null,
                    reference = hintId.takeIf { it.isNotBlank() },
                    reason = ImportFailure.Reason.UNREADABLE,
                )
                plan.messages.isEmpty() -> failures += ImportFailure(
                    title = plan.title,
                    reference = plan.id,
                    reason = ImportFailure.Reason.EMPTY,
                )
                else -> plans += plan
            }
        }

        if (plans.isEmpty()) throw AppTextException(R.string.err_no_sessions)

        // 只读取这包会话真正引用到的图片；资源索引里的其它文件（PDF、音频等）不碰。
        val needed = LinkedHashSet<String>()
        for (plan in plans) for (message in plan.messages) needed += message.imageKeys
        val resolvedEntries = resolveResourceEntries(entryNames, refs, needed)
        val images = LinkedHashMap<String, Attachment>()
        for (key in needed) {
            val ref = refs[key] ?: continue
            val entry = resolvedEntries[key]?.let { zip.getEntry(it) } ?: continue
            val blob = runCatching {
                zip.getInputStream(entry).use { it.readBytes() }
            }.getOrNull() ?: continue
            val attachment = runCatching { buildImageAttachment(ref, blob, naming) }.getOrNull() ?: continue
            images[key] = attachment
        }

        var droppedImages = 0
        val conversations = plans.mapNotNull { plan ->
            buildConversation(plan, images::get, naming) { droppedImages++ }
        }
        if (conversations.isEmpty()) throw AppTextException(R.string.err_no_sessions)

        return ExternalBackup.Parsed(
            source = ExternalBackup.Source.CHATBOX,
            file = BackupFile(
                exportedAt = now,
                conversations = conversations,
                presets = readPresets(zip, archive.entries.copilots, now),
            ),
            warnings = listOf(AppText.of(R.string.warn_chatbox_v3_limited)),
            expected = archive.sessions.size,
            failures = failures,
            droppedImages = droppedImages,
        )
    }

    // ── ZIP / JSONL 读取（只做 IO，规则在 Rust） ───────────────────

    private fun readEntryText(zip: ZipFile, name: String): String? {
        val entry = zip.getEntry(name) ?: return null
        return runCatching { zip.getInputStream(entry).use { it.readBytes() }.decodeToString() }.getOrNull()
    }

    /** 读取 `resources.jsonl` 文本并交给 Rust 建索引；缺失/损坏时返回空索引 `{}`。 */
    private fun readResourceIndex(zip: ZipFile, entryName: String?): String {
        val raw = entryName?.let { readEntryText(zip, it) } ?: return "{}"
        return runCatching { chatboxV3IndexResources(raw) }.getOrDefault("{}")
    }

    private fun readPresets(zip: ZipFile, entryName: String?, now: Long): List<BackupPreset> {
        val raw = entryName?.let { readEntryText(zip, it) } ?: return emptyList()
        val presetsJson = runCatching { chatboxV3ParseCopilots(raw, now) }.getOrNull() ?: return emptyList()
        return runCatching { apiProfileJson.decodeFromString<List<BackupPreset>>(presetsJson) }
            .getOrDefault(emptyList<BackupPreset>())
    }

    // ── 组装现有 Backup 模型（Rust 已给出树/时间/标题兜底/图片 key） ──────

    private fun buildConversation(
        plan: ChatboxV3SessionPlan,
        imageOf: (String) -> Attachment?,
        naming: ExternalBackup.ImportNaming,
        onImageDropped: () -> Unit,
    ): BackupConversation? {
        if (plan.messages.isEmpty()) return null
        val messages = plan.messages.map { message ->
            val attachments = message.imageKeys.mapNotNull { key ->
                imageOf(key).also { if (it == null) onImageDropped() }
            }
            BackupMessage(
                id = message.id,
                parentId = message.parentId,
                variantIndex = message.variantIndex,
                active = message.active,
                role = message.role,
                content = message.content,
                attachments = attachments,
                reasoning = message.reasoning,
                status = "DONE",
                model = message.model,
                createdAt = message.createdAt,
            )
        }
        // Rust 已把 createdAt 兜底到最早消息；title=null 表示使用本地化兜底标题。
        val created = checkNotNull(plan.createdAt) { "Chatbox V3 plan with messages must carry createdAt" }
        return BackupConversation(
            id = plan.id,
            title = plan.title ?: naming.conversationFallbackTitle(),
            mode = "CREATIVE",
            provider = plan.provider,
            model = plan.model,
            systemPrompt = plan.systemPrompt,
            pinned = plan.starred,
            pinnedAt = plan.pinnedAt,
            createdAt = created,
            updatedAt = plan.updatedAt,
            messages = messages,
            agentSession = null,
        )
    }
}

// Rust `chatbox_v3_parse_session` 的 JSON 契约；字段名与生成的 plan 一一对应。
@Serializable
internal data class ChatboxV3MessagePlan(
    val id: String,
    val parentId: String = "",
    val variantIndex: Int = 0,
    val active: Boolean = false,
    val role: String = "",
    val content: String = "",
    val reasoning: String? = null,
    val imageKeys: List<String> = emptyList(),
    val model: String? = null,
    val createdAt: Long = 0L,
)

@Serializable
internal data class ChatboxV3SessionPlan(
    val id: String,
    /** 已由 Rust clean 掉空白；null 表示宿主用本地化兜底标题。 */
    val title: String? = null,
    val provider: String = "DEEPSEEK",
    val model: String = "",
    val systemPrompt: String? = null,
    val starred: Boolean = false,
    val createdAt: Long? = null,
    val updatedAt: Long = 0L,
    /** starred 时为 updatedAt，否则 null（Rust 计算）。 */
    val pinnedAt: Long? = null,
    val messages: List<ChatboxV3MessagePlan> = emptyList(),
)

@Serializable
private data class ChatboxV3ResourceRef(
    val path: String,
    val mime: String = "",
)

/** Rust `chatbox_plan_archive` 的输出（V2/V3 路由、条目归类、会话入口）。 */
@Serializable
internal data class ChatboxArchivePlan(
    val format: String? = null,
    /** "v3" | "v2" */
    val mode: String = "v2",
    /** formatVersion == 3 && layout == "rows" */
    val supported: Boolean = false,
    val formatVersion: Int? = null,
    val formatVersionLabel: String = "?",
    val layout: String? = null,
    val layoutLabel: String = "?",
    val sessions: List<ChatboxArchiveSession> = emptyList(),
    val v2Sessions: List<String> = emptyList(),
    val entries: ChatboxArchiveEntries = ChatboxArchiveEntries(),
    val resourceEntries: List<String> = emptyList(),
    val unknownEntries: List<String> = emptyList(),
)

@Serializable
internal data class ChatboxArchiveSession(
    val entry: String,
    /** 会话文件名百分号解码后的 id 兜底；非法编码/空名为 null。 */
    val hintId: String? = null,
)

@Serializable
internal data class ChatboxArchiveEntries(
    val manifest: String? = null,
    val resources: String? = null,
    val copilots: String? = null,
    val settings: String? = null,
    val sessionSettings: String? = null,
    val complete: String? = null,
    val warnings: String? = null,
)
