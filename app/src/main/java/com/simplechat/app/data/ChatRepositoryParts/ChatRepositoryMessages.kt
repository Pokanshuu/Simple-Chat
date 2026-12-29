package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import android.database.sqlite.SQLiteBlobTooBigException
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.AttachmentRefEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.ConversationForkPlanner
import com.simplechat.app.db.UsageTotals
import com.simplechat.app.db.MessageEntity
import com.simplechat.app.db.MessageTree
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.ui.chat.MessageRole
import com.simplechat.app.ui.chat.MessageStatus
import com.simplechat.app.ui.chat.UiMessage
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ChatRepository 的「消息树：分叉、加载、追加、流式收尾、图片与用量」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

// ── 会话分叉：「从这里新建对话」（§21）──────────────────

/**
 * 把活跃路径上到 [fromMessageId] 为止的那一段，复制成一个**独立的新会话**。
 *
 * **原会话一个字节都不动** —— 这是这个功能的全部意义。
 *
 * - 只复制**当前选中的那一版**，不搬兄弟版本；新会话里全是单版本
 * - 消息 id 全部重挂（沿用旧 id 会撞主键），`parentId` 重新串成一条新链
 * - 会话级设置（模式 / Provider / 模型 / 系统提示词 / 挂载的预设）一并复制
 * - **压缩摘要不复制**：被它盖住的原文本来就在复制范围内，摘要是多余的
 * - 消息**保留原始 `createdAt`**：它记录的是"这些话什么时候写的"，
 *   重盖时间戳会让历史失真（树序本来也不依赖时间）
 *
 * @return 新会话 id；目标不在活跃路径上时返回 null
 */
internal suspend fun ChatRepository.forkConversationImpl(fromMessageId: String): String? = db.withTransaction {
    val source = messages.exportHeader(fromMessageId) ?: return@withTransaction null
    val origin = conversations.findById(source.conversationId) ?: return@withTransaction null
    val rows = messages.getLightFor(source.conversationId)
    val plan = ConversationForkPlanner.plan(
        fromMessageId = fromMessageId,
        rows = rows,
        title = origin.title,
        takenTitles = conversations.allTitles(),
        forkSuffix = Res.get(R.string.conversation_fork_suffix),
        forkSuffixN = Res.get(R.string.conversation_fork_suffix_n),
        newMessageIds = List(rows.size) { UUID.randomUUID().toString() },
    ) ?: return@withTransaction null
    val sources = loadMessagesByIds(plan.links.map { it.sourceId }).associateBy { it.id }
    val now = System.currentTimeMillis()
    val newId = UUID.randomUUID().toString()

    conversations.upsert(
        ConversationEntity(
            id = newId,
            title = plan.title,
            mode = origin.mode,
            provider = origin.provider,
            model = origin.model,
            systemPrompt = origin.systemPrompt,
            memoryEnabled = origin.memoryEnabled,
            agentSession = origin.agentSession,
            pinned = false,
            pinnedAt = null,
            createdAt = now,
            updatedAt = now,
        ),
    )
    val copies = plan.links.map { link ->
        val entity = checkNotNull(sources[link.sourceId]) { "Fork source message missing: ${link.sourceId}" }
        entity.copy(
            id = link.id,
            conversationId = newId,
            parentId = link.parentId,
            versionGroup = null,
            variantIndex = 0,
            active = true,
        )
    }
    messages.upsertAll(copies)
    val sharedPaths = copies.flatMap { Attachments.decode(it.attachments).mapNotNull { attachment -> attachment.path } }.distinct()
    attachmentRefs.upsertAll(sharedPaths.map { AttachmentRefEntity(it, newId) })
    writePresetLinks(newId, getEnabledPresetIds(origin.id))

    newId
}

// ── 消息（树）─────────────────────────────────────────
//
// 一切以 `parentId` 为准，不再有"第几位"。当前对话 =
// `MessageTree.activePath(all)` 走出来的那条路径。

/**
 * 当前对话：从根沿 active 走到底。
 *
 * ### 为什么要先读"骨架"
 *
 * 打开长会话最贵的不是"走树"，而是**把用不到的消息正文读出来**：
 * 每「重新生成」一次，树上就多一条被放弃的回复，而界面只显示其中一条；
 * `SELECT *` 会把这些分支的正文（还带 `attachments` / `timeline` 两段 JSON）
 * 全部读进内存。几十条消息看不出差别，几千条的会话就是几十兆 ——
 * 真机上就是"点进去转很久，甚至闪退"。
 *
 * 现在分两步：先只读骨架（每行几十字节）走出活跃路径，再按 id 只取这条路径的正文。
 * 被放弃的分支因此**一次都不会被读出来**，内存与 IO 都只与"当前分支有多大"成正比。
 */
internal suspend fun ChatRepository.loadActivePathImpl(conversationId: String): List<UiMessage> {
    val light = runCatching { messages.getLightFor(conversationId) }
        .getOrElse { error ->
            // 骨架查询只读几列、不可能撞 CursorWindow；真出别的错就退回整读
            if (error is SQLiteBlobTooBigException) return loadActivePathFull(conversationId)
            throw error
        }
    if (light.isEmpty()) return emptyList()
    return projectActivePath(light, ::loadMessagesByIds)
}

internal suspend fun ChatRepository.projectActivePath(
    light: List<com.simplechat.app.db.MessageLight>,
    load: suspend (List<String>) -> List<MessageEntity>,
): List<UiMessage> {
    val navigable = MessageTree.navigable(light)
    val pathIds = MessageTree.activePathForProjection(navigable)
    if (pathIds.isEmpty()) return emptyList()
    val skeleton = navigable.associateBy { it.id }
    val siblings = navigable.groupBy { it.parentId }.mapValues { (_, group) -> group.sortedBy { it.variantIndex }.map { it.id } }
    /*
     * 映射放到后台线程。
     *
     * `toUi()` 要解 timeline / attachments 两段 JSON 并构造字符串，几百条消息
     * 累计是几十毫秒级的活 —— 在调用方（主线程）上做，正好卡在"侧边栏收起来"
     * 那段动画里，看起来就是动画一卡、然后内容才出现。
     */
    return withContext(Dispatchers.Default) {
        val byId = load(pathIds.filter { skeleton.getValue(it).visible }).associateBy { it.id }
        pathIds.mapNotNull { id ->
            val row = skeleton.getValue(id)
            val options = siblings.getValue(row.parentId)
            val entity = byId[id]
            if (entity != null) entity.toUiWithPosition(options)
            else if (!row.visible) UiMessage(
                id = row.id, parentId = row.parentId,
                role = if (row.role == "user") MessageRole.USER else MessageRole.ASSISTANT,
                content = "", variantIndex = options.indexOf(id), variantCount = options.size,
                deletedNavigation = true,
            ) else null
        }
    }
}

/** 活跃路径的正文：按 id 分批取（SQLite 的绑定变量数有上限）。 */
internal suspend fun ChatRepository.loadMessagesByIds(ids: List<String>): List<MessageEntity> = try {
    ids.chunked(MessageQueryChunk).flatMap { chunk -> messages.getByIds(chunk) }
} catch (error: SQLiteBlobTooBigException) {
    // Oversized text and legacy inline images are restored in byte slices, without truncation.
    ids.map { id -> readMessageForExport(id) }
}

internal suspend fun ChatRepository.loadActivePathFull(conversationId: String): List<UiMessage> {
    val all = loadMessagesSafely(conversationId)
    val byId = all.associateBy { it.id }
    val light = all.map { row ->
        com.simplechat.app.db.MessageLight(row.id, row.parentId, row.variantIndex, row.active,
            row.role, row.status, row.createdAt, row.versionGroup, row.trashedAt, row.trashOperationId, row.isDeletedNode)
    }
    return projectActivePath(light) { ids -> ids.mapNotNull(byId::get) }
}

/**
 * 读一个会话的全部消息，**带超大行的兜底**。
 *
 * Android 的 `CursorWindow` 是 2MB：某一条消息的附件列（图片 base64）超过它，
 * 整条 SQL 就抛 `SQLiteBlobTooBigException`，那个会话从列表点进去直接闪退 ——
 * 一次导入几万条历史之后，这种行必然存在。
 *
 * 整行读不了时按字节切片恢复全部字段；不截断正文或附件。
 */
internal suspend fun ChatRepository.loadMessagesSafely(conversationId: String): List<MessageEntity> =
    runCatching { messages.getAllFor(conversationId) }
        .getOrElse { error ->
            if (error !is SQLiteBlobTooBigException) throw error
            messages.idsFor(conversationId).map { readMessageForExport(it) }
        }

/**
 * 路径末尾节点 id；空会话返回 [MessageEntity.ROOT_PARENT]。
 *
 * 只读骨架：每次追加消息都会调用它，而它要的只是"最后一条是谁"。
 */
internal suspend fun ChatRepository.tailIdImpl(conversationId: String): String =
    MessageTree.activePathForProjection(MessageTree.navigable(messages.getLightFor(conversationId))).lastOrNull()
        ?: MessageEntity.ROOT_PARENT

/**
 * 在 [parentId] 下挂一个新兄弟并激活它。
 *
 * 「发送」「重新生成」「编辑」全都走这里 —— 区别只是挂在谁下面：
 * - 发送：挂在当前路径末尾
 * - 重新生成：挂在**被重新生成那条的父亲**下（于是成为它的兄弟）
 * - 编辑：同上，旧的那条连同它的子树原样留着
 */
internal suspend fun ChatRepository.addSibling(
    conversationId: String,
    parentId: String,
    role: MessageRole,
    content: String,
    attachments: List<Attachment> = emptyList(),
    reasoning: String? = null,
    /** 新建回复时预置的时间线（目前只用于把原回复的思考过程原样沿用到新回复）。 */
    timeline: List<ReplyBlock> = emptyList(),
    status: MessageStatus = MessageStatus.DONE,
    /** 这条由哪个模型产生；用户消息传 null。 */
    model: String? = null,
    imageGeneration: Boolean = false,
    imageRequest: ImageRequest? = null,
    versionGroup: String? = null,
): MessageEntity {
    val id = UUID.randomUUID().toString()
    val entity = newMessageEntity(
        id = id,
        conversationId = conversationId,
        parentId = parentId,
        variantIndex = messages.nextVariantIndex(conversationId, parentId),
        role = role,
        content = content,
        attachments = attachments,
        reasoning = reasoning,
        status = status,
        model = model,
        imageGeneration = imageGeneration,
        imageRequest = imageRequest,
    ).copy(
        versionGroup = versionGroup,
        timeline = ReplyBlocks.encode(timeline),
    ).withOffloadedImages()
    messages.upsert(entity)
    messages.activate(id, conversationId, parentId)
    val refs = Attachments.decode(entity.attachments).mapNotNull { it.path }.distinct()
        .map { AttachmentRefEntity(path = it, conversationId = conversationId) }
    if (refs.isNotEmpty()) attachmentRefs.upsertAll(refs)
    // The inserted entity is already available. Reading it back can exceed CursorWindow
    // for a large prompt or several attachments, before the network request even starts.
    return entity
}

internal suspend fun ChatRepository.toUiWithCounts(conversationId: String, entity: MessageEntity): UiMessage =
    entity.toUiWithPosition(MessageTree.navigable(messages.getLightFor(conversationId))
        .filter { it.parentId == entity.parentId }.sortedBy { it.variantIndex }.map { it.id })

/**
 * 追加一条用户消息，返回它本身。
 *
 * 返回**真实 id** —— 早先调用方自己编了个 `local-user-<时间戳>`，
 * 于是内存里的这条与库里的记录对不上，任何按 id 回查都会落空。
 */
internal suspend fun ChatRepository.appendUserMessageImpl(
    conversationId: String,
    content: String,
    attachments: List<Attachment> = emptyList(),
): UiMessage =
    db.withTransaction {
        val parentId = tailId(conversationId)
        val entity = addSibling(
            conversationId = conversationId,
            parentId = parentId,
            role = MessageRole.USER,
            content = content,
            attachments = attachments,
        )

        val now = System.currentTimeMillis()
        val conversation = conversations.findById(conversationId)
        // 只有正文参与标题推导 —— 一条纯图片消息不该把标题变成"image.jpg"
        val fallback = Res.get(R.string.conversation_default_title)
        val title = if (conversation != null && isAutoTitle(conversation.title)) {
            derivedTitle(content, fallback)
        } else {
            conversation?.title ?: fallback
        }
        conversations.rename(conversationId, title, now)

        toUiWithCounts(conversationId, entity)
    }

/** 新建一条 streaming 状态的 assistant，挂在 [parentId] 下。 */
internal suspend fun ChatRepository.beginAssistantMessageImpl(
    conversationId: String,
    parentId: String,
    model: String? = null,
    imageGeneration: Boolean = false,
    imageRequest: ImageRequest? = null,
): String =
    addSibling(
        conversationId = conversationId,
        parentId = parentId,
        role = MessageRole.ASSISTANT,
        content = "",
        status = MessageStatus.STREAMING,
        model = model,
        imageGeneration = imageGeneration,
        imageRequest = imageRequest,
    ).id

/** 流式 checkpoint。调用频率由 ViewModel 控制在 ~1.5s（§4.4）。 */
internal suspend fun ChatRepository.checkpointImpl(
    id: String,
    content: String,
    reasoning: String?,
    timeline: List<ReplyBlock> = emptyList(),
) = messages.checkpoint(
    id = id,
    content = content,
    reasoning = reasoning,
    status = MessageStatus.STREAMING.toStorage(),
    timeline = ReplyBlocks.encode(timeline),
)

/**
 * 把一条**失败**的消息原地重置，准备重新请求。
 *
 * 连同 `model` 一起写：重试用的是**当前**选的模型，不是当初失败的那个 ——
 * 用户很可能就是换了模型才来点重试的。
 */
internal suspend fun ChatRepository.resetForRetryImpl(id: String, model: String?) =
    messages.resetForRetry(id, model, MessageStatus.STREAMING.toStorage())

/**
 * 续写：原地转回流式，**内容保留**。
 *
 * 与 [resetForRetry] 相对：那个是"这次请求重来"，这个是"接着上一次写"。
 */
internal suspend fun ChatRepository.resumeStreamingImpl(id: String) =
    messages.resumeStreaming(id, MessageStatus.STREAMING.toStorage())

internal suspend fun ChatRepository.finishMessageImpl(
    id: String,
    content: String,
    reasoning: String?,
    status: MessageStatus,
    errorMessage: String? = null,
    ttftMs: Long? = null,
    tps: Float? = null,
    thinkingMs: Long? = null,
    timeline: List<ReplyBlock> = emptyList(),
    stopReason: String? = null,
    /** 服务端回报的用量；没报就留 null，不要填 0（0 会被当成真实值参与计价）。 */
    tokensIn: Int? = null,
    tokensOut: Int? = null,
    cacheHitTokens: Int? = null,
    directImageRequest: ImageRequest? = null,
) = messages.finish(
    id = id,
    content = content,
    reasoning = reasoning,
    status = status.toStorage(),
    error = errorMessage,
    ttftMs = ttftMs,
    tps = tps,
    thinkingMs = thinkingMs,
    timeline = ReplyBlocks.encode(timeline),
    stopReason = stopReason,
    tokensIn = tokensIn,
    tokensOut = tokensOut,
    cacheHitTokens = cacheHitTokens,
    directImageRequest = directImageRequest?.encode(),
)

internal suspend fun ChatRepository.attachGeneratedImageImpl(messageId: String, bytes: ByteArray, markDone: Boolean = false): Attachment =
    withContext(Dispatchers.IO) {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val mime = bounds.outMimeType
        require(mime in setOf("image/png", "image/jpeg", "image/webp") && bounds.outWidth > 0 &&
            bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 25_000_000) {
            "Invalid or oversized generated image"
        }
        val sample = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 512).coerceAtLeast(1)
        }
        val preview = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample)
            ?: throw IllegalArgumentException("Generated image cannot be decoded")
        preview.recycle()
        currentCoroutineContext().ensureActive()
        val extension = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
        val path = AttachmentFiles.save(context, bytes.inputStream(), mime.orEmpty())
        val attachment = Attachment(
            kind = Attachment.Kind.IMAGE,
            name = "generated-${UUID.randomUUID().toString().take(8)}.${extension}",
            mime = mime.orEmpty(),
            data = "",
            width = bounds.outWidth,
            height = bounds.outHeight,
            path = path,
        )
        try {
            db.withTransaction {
                val conversationId = messages.conversationIdOf(messageId)
                    ?: throw IllegalStateException("Generated image message no longer exists")
                check(messages.attachGeneratedImage(messageId, Attachments.encode(listOf(attachment)),
                    if (markDone) "DONE" else "STREAMING") == 1) { "Image request is no longer active" }
                attachmentRefs.upsertAll(listOf(AttachmentRefEntity(path = path, conversationId = conversationId)))
            }
        } catch (error: Throwable) {
            AttachmentFiles.delete(context, path)
            throw error
        }
        attachment
    }

internal suspend fun ChatRepository.settleImageGenerationImpl(id: String, status: MessageStatus, error: String? = null): Boolean =
    messages.settleImageGeneration(id, status.toStorage(), error) == 1

internal suspend fun ChatRepository.markImageGenerationImpl(messageId: String, request: ImageRequest) =
    messages.markImageGeneration(messageId, request.encode())

/** 全库累计用量（设置 → 用量与余额）。 */
internal suspend fun ChatRepository.usageTotalsImpl(): UsageTotals = messages.usageTotals()

internal suspend fun ChatRepository.dailyUsageImpl(since: Long) = messages.dailyUsage(since)

/**
 * 打开会话前清扫：把上次被中断的流式消息判为 STOPPED。
 *
 * 不做这一步，那条消息会以 STREAMING 状态永久留在库里 ——
 * UI 上不给操作入口，用户既删不掉也切不走。
 */
internal suspend fun ChatRepository.resolveDanglingStreamsImpl(conversationId: String) =
    messages.resolveDanglingStreams(conversationId, MessageStatus.STOPPED.toStorage())

/** Remove every selected message version while preserving all downstream branches. */
internal fun ChatRepository.observeMessageTrashImpl() = messages.observeMessageTrash()
