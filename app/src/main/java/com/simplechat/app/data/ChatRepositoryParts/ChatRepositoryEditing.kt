package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import androidx.room.withTransaction
import com.simplechat.app.db.AttachmentRefEntity
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.db.DraftEntity
import com.simplechat.app.db.MessageDeletionScope
import com.simplechat.app.db.MessageTree
import com.simplechat.app.db.MessageTrashPlanner
import com.simplechat.app.db.PresetEntity
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import java.io.File
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.chat.Preset
import com.simplechat.app.ui.chat.UiMessage
import com.simplechat.core.ownBackupFileJson
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ChatRepository 的「消息删除 / 回收站 / 变体 / 编辑，预设、压缩摘要与草稿」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

/**
 * 把选中的消息连同**它们的全部生成版本**移入回收站。
 *
 * 为什么不能只删"传进来的那几个 id"：多选列表里只显示当前分支的那一版回复，
 * 同一个问题的其他生成版本挂在同一父节点下、**不在可见路径上**，界面根本
 * 选不到它们。旧实现按 `versionGroup ?: parentId` 反查组键，一旦这一列是空串
 * （历史导入）或过期（消息被删过一轮后子节点被重挂），同组就裂成几组，
 * 于是只删掉其中一组 —— 用户看到的就是"同一条回复还有版本残留"。
 *
 * 现在改用 [MessageTree.deletionIds]：从**完整树**（含所有分支、所有版本）
 * 按父节点 + 角色求版本组。界面上的"选中提问就删整轮"仍然由
 * `deletionMessageIds` 在可见列表上展开，本方法不再重复展开。
 *
 * @return 真正移入回收站的行数（提示文案用真实条数，不按界面勾选数猜）。
 */
internal suspend fun ChatRepository.deleteMessageVersionsImpl(conversationId: String, messageIds: Set<String>): Int =
    deleteMessages(conversationId, messageIds, MessageDeletionScope.ALL_VERSIONS)

/**
 * 按指定作用域把消息移入回收站。
 *
 * 这里刻意**不修改 parentId / active**：删除只是可见性变化，隐藏桥仍能让
 * “保留分支”的下游可达；恢复时清掉 trash 标记即可逐字节回到原树。路径末尾
 * 的整段隐藏节点由 `MessageTree.activePathForProjection` 裁掉。
 */
internal suspend fun ChatRepository.deleteMessagesImpl(
    conversationId: String,
    messageIds: Set<String>,
    scope: MessageDeletionScope,
): Int {
    if (messageIds.isEmpty()) return 0
    val trashed = db.withTransaction {
        check(conversations.findById(conversationId)?.let { it.deletedAt == null } == true)
        // 已进回收站的版本不重复写：再写一次会把它并进新的操作批次，撤销时跟着复活。
        val plan = MessageTrashPlanner.planDelete(
            rows = messages.getLightFor(conversationId),
            selected = messageIds,
            scope = scope,
            compactions = compactionDao.getFor(conversationId).map { it.id to it.throughMessageId },
        )
        if (plan.trashIds.isEmpty()) return@withTransaction 0
        val now = System.currentTimeMillis()
        val operation = java.util.UUID.randomUUID().toString()
        plan.compactionIds.forEach { compactionDao.delete(it) }
        plan.trashIds.chunked(MessageQueryChunk).forEach { messages.setMessageTrash(it, now, operation) }
        plan.trashIds.size
    }
    deleteCompactionCheckpoint(conversationId)
    return trashed
}

internal suspend fun ChatRepository.changeMessageTrashImpl(entries: List<com.simplechat.app.db.TrashedMessage>, restore: Boolean) {
    val releasedPaths = db.withTransaction {
        val released = HashSet<String>()
        entries.groupBy { it.conversationId }.forEach { (conversationId, selected) ->
            if (conversations.findById(conversationId)?.let { it.deletedAt == null } != true) return@forEach
            // 一次删除操作是一个整体：恢复/彻底删除都必须覆盖同 operationId 的全部行。
            val operationIds = selected.mapTo(HashSet()) { it.operationId }
            val plan = MessageTrashPlanner.planChange(
                rows = messages.getLightFor(conversationId),
                operationIds = operationIds,
                restore = restore,
            )
            if (plan.targetIds.isEmpty()) return@forEach
            if (restore) {
                plan.targetIds.chunked(MessageQueryChunk).forEach { messages.setMessageTrash(it, null, null) }
            } else {
                plan.targetIds.chunked(MessageQueryChunk).forEach { messages.scrubMessageNodes(it) }
                // 消息被彻底删除：收藏保留正文与图片，只断开指向它的指针（§48.7.1）。
                plan.targetIds.forEach { favorites.detachMessage(it) }
                attachmentRefs.pathsOf(conversationId).forEach { path ->
                    attachmentRefs.removeIfUnused(conversationId, path)
                    released += path
                }
            }
            plan.deleteIds.chunked(MessageQueryChunk).forEach { messages.deleteByIds(it) }
            if (!restore) {
                plan.activations.forEach { activation ->
                    messages.activate(activation.id, conversationId, activation.parentId)
                }
            }
        }
        released
    }
    withContext(Dispatchers.IO) {
        for (path in releasedPaths) {
            // 收藏与消息共用同一份文件（§48.5.5），引用表还保活时绝不能删。
            if (!attachmentRefs.containsPath(path) &&
                favoriteMedia.references(path) == 0 &&
                !messages.referencesAttachment(path)
            ) {
                AttachmentFiles.delete(context, path)
            }
        }
    }
}

internal suspend fun ChatRepository.activateVariantAtImpl(conversationId: String, parentId: String, position: Int): String? = db.withTransaction {
    val tree = MessageTree.navigable(messages.getLightFor(conversationId))
    val id = tree.filter { it.parentId == parentId }.sortedBy { it.variantIndex }
        .getOrNull(position)?.id ?: return@withTransaction null
    messages.activate(id, conversationId, parentId)
    id
}

/**
 * 在 [parentId] 下追加一个新版本并立即激活它。
 *
 * 「重新生成」与「编辑后重发」都走这里。旧版本**连同它的子树**原样留着 ——
 * 这就是"分支"：切回去的时候，旧分支的下游也一起回来。
 *
 * ⚠️ 单纯的「保存」**不走这里**（那是原地改文字，见 [editMessageInPlace]）：
 * 只改个错别字不该长出一条新分支，更不该让会话下半段当场消失。
 */
internal suspend fun ChatRepository.addActiveVariantImpl(
    conversationId: String,
    parentId: String,
    role: MessageRole,
    content: String,
    attachments: List<Attachment> = emptyList(),
    reasoning: String? = null,
    /** 新版本预置的时间线；「修改并续写」时用来把旧回复的思考过程带到修改后的回复上。 */
    timeline: List<ReplyBlock> = emptyList(),
    status: MessageStatus = MessageStatus.DONE,
    ttftMs: Long? = null,
    tps: Float? = null,
    thinkingMs: Long? = null,
    versionOf: String? = null,
): UiMessage = db.withTransaction {
    val entity = addSibling(
        conversationId = conversationId,
        parentId = parentId,
        role = role,
        content = content,
        attachments = attachments,
        reasoning = reasoning,
        timeline = timeline,
        status = status,
        versionGroup = versionOf?.let { id ->
            messages.exportHeader(id)?.let { it.versionGroup ?: it.parentId }
        },
    )
    messages.finish(
        id = entity.id,
        content = entity.content,
        reasoning = entity.reasoning,
        status = status.toStorage(),
        error = null,
        ttftMs = ttftMs,
        tps = tps,
        thinkingMs = thinkingMs,
        timeline = ReplyBlocks.encode(timeline),
        stopReason = null,
        tokensIn = null,
        tokensOut = null,
        cacheHitTokens = null,
    )
    toUiWithCounts(conversationId, entity.copy(ttftMs = ttftMs, tps = tps, thinkingMs = thinkingMs))
}

/**
 * 「保存」编辑后的回复：**原地**改文字，不新增版本。
 *
 * 与 [addActiveVariant] 是两种语义，不能混：
 * - 这里 = 用户只是在改这条（错别字、语气、删掉一段），旧文本不需要留着；
 * - 那边 = 换一份新的回答（重新生成 / 编辑后继续生成），旧的那份要能切回去。
 *
 * 原地改还有一个必须做对的副作用：`timeline` 里的正文块要一起换，否则
 * 扩展通道的界面与请求都还在用旧文本（见 `rewriteTimelineText`）。
 * 「纯编辑」允许同时改思维链：`reasoning` 摘要与 `timeline` 的思考块一起更新；
 * 没有思考内容可编辑（OpenAI 通道 / 老数据）时 `timeline` 保持为空。
 */
internal suspend fun ChatRepository.editMessageInPlaceImpl(
    id: String,
    content: String,
    attachments: List<Attachment> = emptyList(),
    timeline: List<ReplyBlock> = emptyList(),
    reasoning: String? = null,
) = db.withTransaction {
    messages.editContent(
        id = id,
        content = content,
        attachments = Attachments.encode(attachments),
        timeline = ReplyBlocks.encode(timeline),
        reasoning = reasoning,
    )
    // 落盘附件的引用登记：改了附件也要保证删会话时能一起清干净
    val conversationId = messages.exportHeader(id)?.conversationId
    val refs = attachments.mapNotNull { it.path }.distinct()
    if (conversationId != null && refs.isNotEmpty()) {
        attachmentRefs.upsertAll(refs.map { AttachmentRefEntity(path = it, conversationId = conversationId) })
    }
}

/** 回填远程附件大小；附件是 JSON 列，不触发数据库迁移。 */
internal suspend fun ChatRepository.updateMessageAttachmentsImpl(id: String, attachments: List<Attachment>) {
    messages.updateAttachments(id, Attachments.encode(attachments))
}

/** 串行读取某个父亲下当前激活的版本。 */
internal suspend fun ChatRepository.activeMessageAtImpl(conversationId: String, parentId: String): UiMessage? {
    // 同样走兜底：这条路径也在"点开会话"的链路上，超大行一样会崩
    val all = loadMessagesSafely(conversationId)
    val node = all.firstOrNull { it.parentId == parentId && it.active } ?: return null
    return toUiWithCounts(conversationId, node)
}

// ── 预设 ──────────────────────────────────────────────

/**
 * 让库里的**内置预设**与代码保持一致（每次启动跑一次，很便宜）。
 *
 * 规则（不额外存"种子版本号"，靠时间戳区分）：
 *
 * - 内置预设**不存在** → 插入
 * - 存在且**没被改过**（`createdAt == updatedAt`）→ 用代码里的最新文案覆盖
 * - 存在但**被改过** → 原样不动（用户的手笔优先）
 * - 已下线的旧内置预设（Rust `presetCatalogDefaults` 的退役清单/默认指纹）且没被改过 → 删掉
 * - **用户明确删除过**（[removedIds]，来自设置里的墓碑）→ **不插入**
 *
 * 最后一条是"系统预设删不掉"的修复：以前删掉之后，下次启动对账发现"库里没有"，
 * 就当成缺了再插回来。现在删除会把 id 记进设置，对账时跳过它。
 * 于是开发期"改文案"仍然顺手：改代码 → 下次启动自动生效，**不用清应用数据**；
 * 而用户在界面上改过、或明确删掉的预设都不会被动。
 *
 * ⚠️ `createdAt` 必须由 [upsertPreset] 保留 —— 它是这里唯一的"改过没"判据。
 */
internal suspend fun ChatRepository.reconcileBuiltInPresetsImpl(removedIds: Set<String> = emptySet()) {
    val now = System.currentTimeMillis()
    val existing = presets.getAll().associateBy { it.id }
    val plan = planBuiltInPresetReconcile(
        builtIns = builtInPresets(),
        existing = existing,
        removedIds = removedIds,
        now = now,
    )
    plan.upserts.forEach { presets.upsert(it) }
    plan.deletes.forEach { presets.delete(it) }
}

internal suspend fun ChatRepository.upsertPresetImpl(preset: Preset, order: Int) {
    val now = System.currentTimeMillis()
    // ⚠️ 保留 createdAt —— 它是 reconcileBuiltInPresets 判断"这条被改过没"的依据
    val createdAt = presets.findById(preset.id)?.createdAt ?: now
    presets.upsert(
        PresetEntity(
            id = preset.id,
            name = preset.name,
            content = preset.content,
            sortOrder = order,
            createdAt = createdAt,
            updatedAt = now,
        ),
    )
}

internal suspend fun ChatRepository.deletePresetImpl(id: String) = presets.delete(id)

// ── 压缩摘要 ──────────────────────────────────────────

internal suspend fun ChatRepository.getCompactionsImpl(conversationId: String): List<CompactionEntity> =
    compactionDao.getFor(conversationId)

internal suspend fun ChatRepository.saveCompactionImpl(compaction: CompactionEntity) = compactionDao.upsert(compaction)

internal suspend fun ChatRepository.deleteCompactionImpl(id: String) = compactionDao.delete(id)

internal suspend fun ChatRepository.loadCompactionCheckpointImpl(id: String, fingerprint: String): CompactionCheckpoint? =
    withContext(Dispatchers.IO) { compactionCheckpoints.load(id, fingerprint) }

internal suspend fun ChatRepository.saveCompactionCheckpointImpl(id: String, state: CompactionCheckpoint) = withContext(Dispatchers.IO) {
    // A full disk must not invalidate a completed API response or the active summary.
    try {
        compactionCheckpoints.save(id, state)
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        android.util.Log.w("SimpleChat/Compaction", "Checkpoint could not be saved (${error.javaClass.simpleName})")
    }
}

internal suspend fun ChatRepository.deleteCompactionCheckpointImpl(id: String) = withContext(Dispatchers.IO) {
    compactionCheckpoints.delete(id)
}

// ── 未发送的输入草稿 ──────────────────────────────────

/**
 * 读回草稿。[key] 是会话 id，还没有会话时是 [DraftEntity.NewConversation]。
 *
 * @return 没有草稿返回 `null`（调用方据此把输入框留空）。
 */
internal suspend fun ChatRepository.findDraftImpl(key: String): String? = drafts.find(key)?.text

/** 「新对话」的待用标题。 */
internal suspend fun ChatRepository.findDraftTitleImpl(key: String): String? = drafts.find(key)?.title

internal suspend fun ChatRepository.findNewConversationMemoryEnabledImpl(): Boolean =
    drafts.find(DraftEntity.NewConversation)?.memoryEnabled ?: true

internal suspend fun ChatRepository.saveNewConversationMemoryEnabledImpl(enabled: Boolean) = mutateDraft(DraftEntity.NewConversation) {
    it.copy(memoryEnabled = enabled, updatedAt = System.currentTimeMillis())
}

/**
 * 落草稿。
 *
 * - **空文本删行**（连同待用标题一起没有了才删）；
 * - 超长**截尾**到 [DraftEntity.MaxChars] —— 只影响落库的那一份，界面上照旧。
 */
internal suspend fun ChatRepository.saveDraftImpl(key: String, text: String) = mutateDraft(key) {
    it.copy(text = draftForStorage(text).orEmpty(), updatedAt = System.currentTimeMillis())
}

/** 记下「新对话」的待用标题；空 / 空白即清掉。 */
internal suspend fun ChatRepository.saveDraftTitleImpl(key: String, title: String?) = mutateDraft(key) {
    it.copy(title = titleForStorage(title), updatedAt = System.currentTimeMillis())
}

internal suspend fun ChatRepository.clearDraftImpl(key: String) = drafts.clear(key)

/**
 * 行内两样东西（草稿正文 + 待用标题）共用一行，所以写入一律走这里 ——
 * 否则 `upsert` 整行覆盖会把另一样悄悄抹掉。两样都空就删行。
 */
internal suspend fun ChatRepository.mutateDraft(key: String, transform: (DraftEntity) -> DraftEntity) = db.withTransaction {
    val current = drafts.find(key) ?: DraftEntity(key, "", System.currentTimeMillis())
    val next = transform(current)
    if (next.text.isEmpty() && next.title == null && next.memoryEnabled) {
        drafts.clear(key)
    } else {
        drafts.upsert(next)
    }
}

/** 验收用：现存草稿条数。 */
internal suspend fun ChatRepository.draftCountImpl(): Int = drafts.count()

// ── 备份：导出 / 导入 / 清空 ──────────────────────────

/** 删除全部会话。消息 / 预设挂载 / 摘要靠外键级联一并清除。 */
internal suspend fun ChatRepository.deleteAllConversationsImpl() {
    // 全清也要把落盘图片一起删干净：路径同样只查引用表，不碰 messages 的大列。
    // 收藏图片可能只被 favorite_media 引用（内联图收藏时另存的一份），要单独收集。
    val files = attachmentRefs.allPaths()
    val favoriteFiles = favoriteMedia.allPaths()
    val wallpapers = db.withTransaction {
        val removed = conversations.allWallpaperOverrides().mapNotNull(ConversationWallpaper::decode)
        conversations.deleteEverything()
        drafts.clearEverything()
        attachmentRefs.clearEverything()
        // 「删除所有历史对话」连收藏一起清（§48.7.1）：正文副本、归属、图片登记、
        // 自定义夹都删，默认夹保留。
        favorites.clearAll()
        favoriteMemberships.clearAll()
        favoriteMedia.clearAll()
        favoriteFolders.clearCustom()
        removed
    }
    withContext(Dispatchers.IO) {
        wallpapers.forEach { WallpaperFiles.deleteWallpaper(context, it.fileName) }
        (files + favoriteFiles).distinct().forEach { AttachmentFiles.delete(context, it) }
    }
    withContext(Dispatchers.IO) { compactionCheckpoints.clear() }
    withContext(Dispatchers.IO) { File(context.filesDir, "file-api-cache").deleteRecursively() }
    memoryReplay.clearAll()
}

internal suspend fun ChatRepository.conversationCountImpl(): Int = conversations.count()

/** 导出为可读的 JSON 文本。含**所有版本**，不只当前激活的。 */
internal suspend fun ChatRepository.exportBackupImpl(): String =
    ownBackupFileJson(apiProfileJson.encodeToString(BackupFile.serializer(), fullBackup()), true)
        ?: error("Native own backup export returned null")

/** File-backed JSON export uses the same bounded message pipeline as ZIP. */
internal suspend fun ChatRepository.exportBackupImpl(
    file: File,
    onProgress: (Float) -> Unit = {},
    onlyConversation: String? = null,
    /**
     * 备份里的 `exportedAt`。普通导出用当前时间；**同步分片必须传固定值**，
     * 否则同一份内容每次导出字节都不同，内容哈希失去"判变化"的意义。
     */
    exportedAt: Long = System.currentTimeMillis(),
) = withContext(Dispatchers.IO) {
    db.withTransaction {
        onProgress(0f)
        val rows = if (onlyConversation == null) conversations.getAllRaw()
            else listOfNotNull(conversations.findById(onlyConversation))
        check(onlyConversation == null || rows.isNotEmpty()) { "Conversation no longer exists" }
        val exportIds = rows.associate { it.id to exportableIds(it.id) }
        val total = exportIds.values.sumOf { it.size }
        val compactions = compactionDao.getAll().groupBy { it.conversationId }
        val headers = rows.map { it.toBackup(emptyList(), getEnabledPresetIds(it.id), compactions[it.id].orEmpty()) }
        val linkedPresetIds = headers.flatMap { it.enabledPresetIds }.toSet()
        val presetRows = presets.getAll().filter { onlyConversation == null || it.id in linkedPresetIds }.map { it.toBackup() }
        val favoriteData = if (onlyConversation == null) favoriteBackupData() else emptyList<BackupFavoriteFolder>() to emptyList<BackupFavorite>()
        var written = 0
        file.outputStream().buffered().writer(Charsets.UTF_8).use { writer ->
            writeBackupStream(
                writer, exportedAt, headers, presetRows,
                favoriteFolders = favoriteData.first,
                favorites = favoriteData.second,
                attachmentSource = { AttachmentFiles.open(context, it) },
            ) { id, sink ->
                for (messageId in exportIds.getValue(id)) {
                    currentCoroutineContext().ensureActive()
                    val message = readMessageForExport(messageId).toBackup()
                    sink(message)
                    written++
                    onProgress(0.99f * written / total.coerceAtLeast(1))
                }
            }
        }
        check(written == total) { "Export count mismatch" }
        onProgress(1f)
    }
}
