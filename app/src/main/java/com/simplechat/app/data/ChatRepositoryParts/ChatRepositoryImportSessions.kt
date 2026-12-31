package com.simplechat.app.data

import kotlinx.coroutines.flow.map
import androidx.room.withTransaction
import com.simplechat.app.R
import com.simplechat.app.db.AttachmentRefEntity
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.PresetEntity
import com.simplechat.app.data.import.ImportSession
import com.simplechat.app.data.import.ImportSessionSource
import com.simplechat.core.planSessionImport
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

// ChatRepository 的「流式导入落库：批量写消息、会话规划、压缩摘要」实现（internal 扩展函数；公开入口见 ChatRepository.kt）。

/**
 * 把 [ImportReport] 拼成一句**能对账**的话。
 *
 * 结果页是用户判断"迁移成没成"的唯一依据，所以这里按"声明 → 结果 → 差额 → 原因"
 * 的顺序说完整：会话 4 个（归档共 5 个）· 1 个未能导入：会话文件损坏 ×1。
 * 宁可句子长一点，也不要一句"导入完成"然后少一条。
 */
internal fun ChatRepository.importSummary(
    sourceName: String,
    report: ImportReport,
    warnings: List<AppText>,
): String = buildString {
    append(Res.get(if (report.complete) R.string.import_done else R.string.import_partial,
        sourceName, report.conversations, report.messages))
    if (report.indexVerified == false) append(Res.get(R.string.import_index_unverified))
    if (report.repairedMessages > 0) append(Res.get(R.string.import_repaired_messages, report.repairedMessages))
    report.expected?.let { expected ->
        if (expected != report.conversations + report.alreadyPresent) {
            append(Res.get(R.string.import_done_expected, expected))
        }
    }
    if (report.alreadyPresent > 0) {
        append(Res.get(R.string.import_done_duplicates, report.alreadyPresent))
    }
    if (report.failures.isNotEmpty()) {
        append(
            Res.get(
                R.string.import_done_failed,
                report.failures.size,
                failureReasons(report.failures),
            ),
        )
        /*
         * 能说出**是哪一条**就尽量说：DeepSeek 归档的索引里有标题，
         * 用户看到"《示例会话》没能导入"才知道该重建哪一个，
         * 一个光秃秃的"1 个未能导入"帮不上忙。最多列 3 个，再多就把提示撑成一段日志了。
         */
        val titles = report.failures
            .mapNotNull { failure -> failure.title?.trim()?.takeIf { it.isNotEmpty() } }
            .distinct()
            .take(MaxFailedTitlesInSummary)
        if (titles.isNotEmpty()) {
            append(
                Res.get(
                    R.string.import_failed_titles,
                    titles.joinToString(Res.get(R.string.list_separator)),
                ),
            )
        }
    }
    if (report.droppedImages > 0) {
        append(Res.get(R.string.import_note_separator))
        append(Res.get(R.string.warn_dropped_images, report.droppedImages))
    }
    if (warnings.isNotEmpty()) {
        append(Res.get(R.string.import_note_separator))
        append(warnings.joinToString(Res.get(R.string.list_separator)) { it.resolve() })
    }
}

/** 失败原因按"一句话 × 条数"归并：`会话文件损坏 ×3、会话文件过大 ×1`。 */
internal fun ChatRepository.failureReasons(failures: List<ImportFailure>): String =
    failures.groupingBy { it.reason }.eachCount()
        .entries
        .sortedBy { it.key.ordinal }
        .joinToString(Res.get(R.string.list_separator)) { (reason, count) ->
            Res.get(R.string.import_fail_item, Res.get(reason.labelRes()), count)
        }

// ── DeepSeek 导出：逐条流式写库 ────────────────────────
//
// 为什么单独一条链路：它的单条会话可以几十 MB（长篇创作 + 大量分支），
// 整条建进内存再写会 OOM，所以走"读一条、写一条"（见 `ImportSession`）。
// 本应用备份与已解析的外部格式都复用同一个会话事务写入器。

/**
 * 逐条会话写库：**每个会话一个事务**。
 *
 * 为什么不沿用"一批 50 个会话一个事务"：流式会话的正文是现从 ZIP 里读的，
 * 攒 50 个会话就意味着攒 50 份正文 —— 又回到内存问题。每会话一个事务的代价
 * 只是多几次提交。峰值仍受最大单条消息影响，必须用低内存设备验证。
 */
internal suspend fun ChatRepository.importSessions(
    stream: ImportSessionSource,
    mode: ImportMode,
    failures: MutableList<ImportFailure>,
): ImportReport {
    var alreadyPresent = 0
    var importedMessages = 0
    var importedConversations = 0
    val writeFailures = mutableListOf<ImportFailure>()
    val audits = mutableListOf<ImportedSessionAudit>()
    val importedIds = mutableSetOf<String>()
    var repairedMessages = 0

    /*
     * 同名判定要反复用（每个会话一次），先取一份标题快照。
     *
     * 它同时充当"本次导入已经占用的标题"：同一份备份里出现两个同名会话时，
     * 第二个也能拿到不同的副本名，不会两条都叫「副本」。
     */
    val titles = mutableSetOf<String>()
    db.withTransaction { titles += conversations.allTitles() }

    if (stream.presets.isNotEmpty()) db.withTransaction {
        stream.presets.forEach { preset -> presets.upsert(PresetEntity(
            id = preset.id, name = preset.name, content = preset.content, sortOrder = preset.sortOrder,
            createdAt = preset.createdAt, updatedAt = preset.updatedAt,
        )) }
    }

    stream.forEachSession { session ->
        val header = session.header
        val titlesBefore = titles.toSet()
        val createdPaths = linkedSetOf<String>()
        fun discardCreated() {
            session.discard()
            createdPaths.forEach { AttachmentFiles.delete(context, it) }
        }
        val outcome = try {
            db.withTransaction { writeStreamedSession(session, mode, titles, importedIds, createdPaths) }
        } catch (error: CancellationException) {
            discardCreated()
            throw error
        } catch (error: Throwable) {
            discardCreated()
            titles.clear()
            titles += titlesBefore
            /*
             * 一条会话写不进去就隔离它：事务已经整体回滚，这条会话不会留下
             * 半截数据，后面的会话照常导入。原因如实记进结果页 ——
             * 用户至少知道"少了哪一个"。
             */
            android.util.Log.w(ImportLogTag, "Session import failed: ${error.javaClass.simpleName}")
            writeFailures += ImportFailure(
                title = header.title,
                reference = header.id,
                reason = when (error) {
                    is android.database.sqlite.SQLiteFullException -> ImportFailure.Reason.INSUFFICIENT_SPACE
                    is OutOfMemoryError -> ImportFailure.Reason.INSUFFICIENT_MEMORY
                    is java.io.IOException -> if (context.filesDir.usableSpace < 16L * 1024 * 1024) ImportFailure.Reason.INSUFFICIENT_SPACE else ImportFailure.Reason.WRITE_FAILED
                    else -> ImportFailure.Reason.WRITE_FAILED
                },
                detail = "${error.javaClass.simpleName}: ${error.message}",
            )
            null
        }
        audits += ImportedSessionAudit(header.id, outcome?.targetId, session.expectedMessages,
            outcome?.messages ?: 0, if (outcome == null) "FAILED" else if (outcome.skipped) "ALREADY_PRESENT" else "IMPORTED")
        when {
            outcome == null -> Unit
            outcome.skipped -> alreadyPresent++
            else -> {
                importedConversations++
                importedMessages += outcome.messages
                repairedMessages += session.repairedMessages
                outcome.targetId?.let { importedIds += it }
            }
        }
    }

    importFavorites(stream.favoriteFolders, stream.favorites)

    return ImportReport(
        conversations = importedConversations,
        messages = importedMessages,
        presets = stream.presets.size,
        alreadyPresent = alreadyPresent,
        expected = stream.expected,
        failures = failures.toList() + writeFailures,
        // 图片丢弃数在消费过程中累加，由调用方补进来（见 importExternalFile）
        droppedImages = 0,
        repairedMessages = repairedMessages,
        indexVerified = stream.indexVerified,
        sessions = audits + failures.map { ImportedSessionAudit(it.reference.orEmpty(), null, null, 0, "FAILED") },
    )
}

/** 写一条流式会话的结果。[skipped] 表示按导入策略跳过了（已存在）。 */
internal class StreamedOutcome(val skipped: Boolean, val messages: Int = 0, val targetId: String? = null)

/**
 * 把一条流式会话写进库：会话行 → 逐条消息 → 预设挂载 → 附件引用。
 *
 * 整段跑在调用方给的事务里：要么整条会话落地，要么一条都不留。
 * 消息按条数和字符数双重限制分批插入；ID 冲突必须回滚，不能覆盖别的会话。
 */
internal suspend fun ChatRepository.writeStreamedSession(
    session: ImportSession,
    mode: ImportMode,
    titles: MutableSet<String>,
    protectedIds: Set<String> = emptySet(),
    createdPaths: MutableSet<String>,
): StreamedOutcome {
    val prepared = prepareConversation(session.header, mode, titles, protectedIds)
        ?: return StreamedOutcome(skipped = true, targetId = session.header.id)
    val conversation = prepared.conversation
    val remapPrefix = prepared.remapPrefix

    // 会话内重复 ID 显式失败，全局 ID 冲突由 ABORT 插入保护。
    val existing = messages.idsFor(conversation.id).toHashSet()
    val batch = ArrayList<BackupMessage>(ImportMessageBatch)
    val imagePaths = LinkedHashSet<String>()
    var written = 0
    var batchChars = 0L
    var received = 0

    suspend fun flush() {
        if (batch.isEmpty()) return
        val entities = batch.map { it.toEntity(conversation.id).withOffloadedImages(createdPaths) }
        // 外置后的图片路径要一起登记，否则删会话时这些文件会变成没人管的垃圾
        entities.forEach { entity ->
            Attachments.decode(entity.attachments).mapNotNullTo(imagePaths) { it.path }
        }
        messages.insertImported(entities)
        written += entities.size
        batch.clear()
        batchChars = 0
    }

    session.forEachMessage { raw ->
        received++
        // Rust 计划给出重映射前缀（`<newId>#`）；空白 id（根 parentId 等）保持空串。
        val message = if (remapPrefix == null) raw else raw.withImportRemap(remapPrefix)
        check(existing.add(message.id)) { "Duplicate imported message: ${message.id}" }
        val chars = message.content.length.toLong() + (message.reasoning?.length ?: 0) +
            message.attachments.sumOf { it.data.length.toLong() }
        if (batch.isNotEmpty() && batchChars + chars > 512_000) flush()
        batch += message
        batchChars += chars
        if (batch.size >= ImportMessageBatch || batchChars >= 512_000) flush()
    }
    flush()
    session.expectedMessages?.let { check(received == it && written == it) { "Message count mismatch: $received/$written/$it" } }
    check(messages.countFor(conversation.id) == written) { "Stored message count mismatch" }

    /*
     * 摘要跟着消息一起恢复。边界必须落在**这次真的写进去的消息**上：
     * 回收站/永久删除挡在导出范围外的边界，导入后会变成一条永远不生效的摘要，
     * 不如直接丢掉，让请求回到全量。
     */
    writeCompactions(conversation, existing)

    // 恢复挂载的预设（顺序有意义：拼接顺序会影响模型对主次的判断）
    writePresetLinks(conversation.id, conversation.enabledPresetIds)
    /*
     * 登记落盘图片的引用（只记 path，几十字节）：删除会话时据此删文件，
     * 避开 messages.attachments 那一列的大 JSON（读它会撞 CursorWindow）。
     */
    if (imagePaths.isNotEmpty()) {
        attachmentRefs.upsertAll(
            imagePaths.map { path -> AttachmentRefEntity(path = path, conversationId = conversation.id) },
        )
    }
    return StreamedOutcome(skipped = false, messages = written, targetId = conversation.id)
}

/**
 * 导入一条会话的"外壳"：把 DB 事实交给 Rust `planSessionImport` 得到会话级决策
 * （跳过 / 覆盖 / 改名 / 同步原地替换 / 拒绝），再按计划执行删除、清理与写入。
 * 返回 null 表示应跳过（MERGE 已存在）。
 *
 * 四种 mode 的判重/合并、标题唯一化与副本编号、新 id、ID 重映射、以及草稿/收藏/
 * 附件引用/压缩检查点的清理决定全部在 Rust `p13_content::import_policy`。这里只做
 * 宿主该做的事：查询 DB 事实、生成 UUID、读取本地化副本后缀、按计划执行 DB 动作。
 * 没有第二套规则或 fallback。
 *
 * 抽出来是因为两条链路（常规备份的分批事务、DeepSeek 的逐条流式）都要它 ——
 * 各写一遍的话，"同名怎么处理"迟早会在其中一条上分叉。
 */
internal suspend fun ChatRepository.prepareConversation(
    raw: BackupConversation,
    mode: ImportMode,
    titles: MutableSet<String>,
    protectedIds: Set<String> = emptySet(),
): PreparedConversation? {
    // DB 事实（live 查询，含回收站行）：与旧 findExistingId / findIdByTitle 完全一致。
    // findIdByTitle 只在 REPLACE_SAME 且 id 未撞时查询（保持旧的短路查询行为）。
    val existingId = conversations.findExistingId(raw.id)
    val titleClashId = if (mode == ImportMode.REPLACE_SAME && existingId == null) {
        conversations.findIdByTitle(raw.title)
    } else null
    val request = ImportSessionPlanRequest(
        mode = mode.name,
        source = ImportPlanSource(
            id = raw.id,
            title = raw.title,
            compactions = raw.compactions.map { ImportPlanRef(it.id, it.throughMessageId) },
        ),
        existingId = existingId,
        titleClashId = titleClashId,
        protectedIds = protectedIds.toList(),
        takenTitles = titles.toList(),
        newIdToken = UUID.randomUUID().toString(),
        copySuffix = Res.get(R.string.conversation_fork_suffix),
        copySuffixN = Res.get(R.string.conversation_fork_suffix_n),
    )
    val plan = planSessionImport(apiProfileJson.encodeToString(request))
        ?.let { raw ->
            runCatching { apiProfileJson.decodeFromString<ImportSessionPlan>(raw) }.getOrNull()
        }
        ?: error("planSessionImport returned null")
    when (plan.action) {
        // 增量：按 id 去重。已存在就跳过，本地改动一律不动。
        "SKIP" -> return null
        // 旧 REPLACE_SAME 的 check(...) / uniqueCopyTitle 的 error(...)：消息由 Rust 给。
        "REJECT" -> error(plan.message ?: "Import session rejected")
        "INSERT", "REPLACE", "RENAME", "SYNC_APPLY" -> Unit
        else -> error("Unexpected import session action: ${plan.action}")
    }
    plan.delete?.let { delete -> applyImportDelete(delete) }
    titles += plan.titlesAdded
    val remap = plan.remap
    val conversation = raw.applyImportPlan(plan.targetId, plan.title, remap)
    conversations.upsert(
        ConversationEntity(
            id = conversation.id,
            title = conversation.title,
            mode = conversation.mode,
            provider = conversation.provider,
            model = conversation.model,
            systemPrompt = conversation.systemPrompt,
            createdAt = conversation.createdAt,
            updatedAt = conversation.updatedAt,
            pinned = conversation.pinned,
            pinnedAt = conversation.pinnedAt,
            memoryEnabled = conversation.memoryEnabled,
            agentSession = conversation.agentSession,
        ),
    )
    return PreparedConversation(conversation, remap?.prefix)
}

/**
 * 把 Rust 计划应用到会话头：只换 id / 标题，并在改名时按计划的 `remap.compactions`
 * 重映射压缩摘要引用；消息正文、时间、附件等其他字段一律原样保留（流式消息由
 * [prepareConversation] 返回的 `remapPrefix` 在写入时换 id）。
 */
internal fun BackupConversation.applyImportPlan(
    targetId: String,
    title: String,
    remap: ImportPlanRemap?,
): BackupConversation = copy(
    id = targetId,
    title = title,
    compactions = remap?.compactions?.let { remapped ->
        check(remapped.size == compactions.size) { "Import compaction remap size mismatch" }
        compactions.zip(remapped) { old, fresh ->
            old.copy(id = fresh.id, throughMessageId = fresh.throughMessageId)
        }
    } ?: compactions,
)

/**
 * 执行 Rust 计划给出的"删旧"决定（`delete`）。
 *
 * 该删哪些附属记录、哪些必须保留（SYNC_APPLY 的草稿/收藏）由计划里的
 * `draft` / `favorites` / `attachmentRefs` / `compactionCheckpoint` 明确给出；
 * 这里只按值执行，遇到计划外的值直接失败，绝不猜测或静默保留。
 */
private suspend fun ChatRepository.applyImportDelete(delete: ImportPlanDelete) {
    conversations.delete(delete.id) // 消息 / 预设挂载 / 摘要靠外键级联
    memoryReplay.clear(delete.id) // G10: replaced/removed conversation drops its memory replay too
    when (delete.draft) {
        "clear" -> drafts.clearAll(listOf(delete.id))
        "keep" -> Unit
        else -> error("Unexpected draft cleanup: ${delete.draft}")
    }
    when (delete.favorites) {
        "detach" -> favorites.detachConversations(listOf(delete.id))
        "keep" -> Unit
        else -> error("Unexpected favorites cleanup: ${delete.favorites}")
    }
    when (delete.attachmentRefs) {
        "clear" -> attachmentRefs.clearAll(listOf(delete.id))
        "keep" -> Unit
        else -> error("Unexpected attachmentRefs cleanup: ${delete.attachmentRefs}")
    }
    when (delete.compactionCheckpoint) {
        "delete" -> deleteCompactionCheckpoint(delete.id)
        "keep" -> Unit
        else -> error("Unexpected compactionCheckpoint cleanup: ${delete.compactionCheckpoint}")
    }
}

internal class PreparedConversation(
    val conversation: BackupConversation,
    /** 流式消息 id 的重映射前缀（`<newId>#`）；为 null 表示不需要改。空白 id 保持空串。 */
    val remapPrefix: String?,
)

/**
 * 把 Rust 计划给出的改名重映射前缀应用到一条流式消息：id / parentId / versionGroup
 * 统一换成 `<newId>#<old>`；空白 id 保持空串（根 parentId 不能变成指向不存在消息的
 * `newId#`）。前缀本身由 Rust 计划决定，这里只做字符串套用。
 */
internal fun BackupMessage.withImportRemap(remapPrefix: String): BackupMessage = copy(
    id = if (id.isBlank()) "" else remapPrefix + id,
    parentId = if (parentId.isBlank()) "" else remapPrefix + parentId,
    versionGroup = versionGroup?.let { if (it.isBlank()) "" else remapPrefix + it },
)

/**
 * 写入随会话恢复的压缩摘要。
 *
 * 「同名新命名」时 [prepareConversation] 已按 Rust 计划的 `remap.compactions`
 * 把摘要 id 与边界换过，这里不再二次重映射。只保留边界真的落地、正文非空且不超上限的摘要。
 */
internal suspend fun ChatRepository.writeCompactions(conversation: BackupConversation, messageIds: Set<String>) {
    conversation.compactions.restorable(messageIds).forEach { compaction ->
        compactionDao.upsert(compaction.toEntity(conversation.id))
    }
}

// ── 导入冲突/合并计划（Rust `planSessionImport` 的 JSON 契约） ─────────────
//
// 规则在 Rust `p13_content::import_policy`；这些 DTO 只负责编码请求/解码计划。
// 字段名与 `crates/chat-core-ffi/src/import_policy.rs` 的文档一致。

@Serializable
internal data class ImportPlanRef(
    val id: String,
    val throughMessageId: String,
)

@Serializable
private data class ImportPlanSource(
    val id: String,
    val title: String,
    val compactions: List<ImportPlanRef> = emptyList(),
)

@Serializable
private data class ImportSessionPlanRequest(
    val mode: String,
    val source: ImportPlanSource,
    val existingId: String? = null,
    val titleClashId: String? = null,
    val protectedIds: List<String> = emptyList(),
    val takenTitles: List<String> = emptyList(),
    val newIdToken: String,
    val copySuffix: String,
    val copySuffixN: String,
)

@Serializable
internal data class ImportPlanDelete(
    val id: String,
    val draft: String,
    val favorites: String,
    val attachmentRefs: String,
    val compactionCheckpoint: String,
)

@Serializable
internal data class ImportPlanRemap(
    val prefix: String,
    val compactions: List<ImportPlanRef> = emptyList(),
)

@Serializable
private data class ImportSessionPlan(
    val action: String,
    val targetId: String,
    val title: String,
    val delete: ImportPlanDelete? = null,
    val remap: ImportPlanRemap? = null,
    val titlesAdded: List<String> = emptyList(),
    val code: String? = null,
    val message: String? = null,
)
