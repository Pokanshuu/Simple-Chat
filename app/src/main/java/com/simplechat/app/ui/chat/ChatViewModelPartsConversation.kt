package com.simplechat.app.ui.chat

import androidx.lifecycle.viewModelScope
import com.simplechat.app.R
import com.simplechat.core.ConversationRuntime
import com.simplechat.app.data.Diagnostics
import com.simplechat.app.ui.markdown.warmMarkdownCache
import kotlinx.coroutines.Dispatchers
import com.simplechat.app.data.Res
import com.simplechat.app.data.AgentSessionSnapshot
import com.simplechat.app.data.userMessage
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.db.DraftEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.simplechat.app.net.diagnosticToken

// ChatViewModel 的「会话切换 / 新建 / 路径重载 / 标题订阅」实现（internal 扩展函数；公开入口见 ChatViewModel.kt）。

// ── 会话切换 ──────────────────────────────────────────

internal fun ChatViewModel.initConversationDefaultsImpl() {
    viewModelScope.launch {
        val stored = repository.findDraftTitle(DraftEntity.NewConversation)
        pendingTitle = stored
        if (currentConversationId == null && currentConversationTitle == null) {
            currentConversationTitle = stored
        }
    }
    viewModelScope.launch {
        pendingMemoryEnabled = repository.findNewConversationMemoryEnabled()
    }
    viewModelScope.launch { repository.ensureDefaultFavoriteFolder() }
}

/**
 * 订阅某个会话的标题。
 *
 * 这是标题**唯一的写入者**：三种改名方式都只写库，界面侧一律由这里回流。
 * 切换会话时重订（旧的取消），所以回调里再核对一次 `currentConversationId`
 * 防止快切时旧会话的标题盖上来。
 */
internal fun ChatViewModel.observeTitleImpl(conversationId: String) {
    titleObserverJob?.cancel()
    titleObserverJob = viewModelScope.launch {
        repository.observeConversation(conversationId).collect { entity ->
            if (currentConversationId == conversationId) {
                currentConversationTitle = entity?.title
            }
        }
    }
}

/**
 * 把会话行里冻结的契约恢复成内存状态。
 *
 * - 空列 = 旧会话（v19 之前）：不冻结，继续按当前 profile 的开关走；
 * - 合法快照：按快照放行/禁用工具；
 * - 非空但坏掉 / schemaVersion 不认识：**fail-closed** —— 冻结为空工具集（界面也因此
 *   不可拨动开关），并记一条诊断。绝不能退化成 legacy，否则坏数据等于把工具全部放开。
 *
 * 库里那串坏数据原样保留（不覆盖），方便从导出/诊断里查因；分叉会原样带走它，
 * 打开分叉同样 fail-closed。唯一出口是用户显式点“重建工具契约”
 * （[rebuildAgentSessionImpl]），以当前模型/设置生成新快照后写库。
 */
internal fun ChatViewModel.restoreAgentSessionImpl(conversation: ConversationEntity) {
    val invalidReason = chatAgentSession.load(
        raw = conversation.agentSession,
        providerId = conversation.provider,
        modelId = conversation.model,
        apiStyleId = apiStyle.name,
        createdAt = conversation.createdAt,
    )
    if (invalidReason != null) {
        Diagnostics.log(
            "AGENT",
            "session_invalid conversation=${diagnosticToken(conversation.id)} " +
                "reason=${diagnosticToken(invalidReason)} tools=disabled",
        )
    }
}

/**
 * 重建工具契约（G12）。
 *
 * 只在快照损坏 / schema 不认识时由“重建工具契约”触发：用**当前**模型、协议、
 * 全局跨对话记忆与生图设置调用 Rust `agent_session_plan`（[AgentSessionSnapshot.freeze]）
 * 生成一份新的合法快照，不新增第二套冻结规则，也不改动联网 live 语义。结果语义：
 *
 * - 生图 / 跨对话记忆按**此刻**设置重新冻结（例如当前全局记忆开 → 新契约允许记忆）；
 * - `web_search` 位照旧只记录创建时状态，不参与任何门控；
 * - 旧会话的其它设置（标题、消息、压缩、会话记忆开关）一概不动，只更新 `agentSession` 列。
 *
 * 写入顺序是“先落库，后装内存”：写库失败（会话已删除 / IO 错误）时保持 fail-closed 并记
 * 诊断，绝不让界面显示已修复而重启后又坏掉。若写库期间用户切走，旧会话仍被修好，但不
 * 覆盖新会话的内存状态。legacy（无契约）不是损坏，不显示也不调用本入口。
 */
internal fun ChatViewModel.rebuildAgentSessionImpl() {
    if (switching || rebuildingAgentSession) return
    val targetId = currentConversationId
    // 同步生成（Rust 纯函数）；编码也先做，任何异常都不会留下“重建中”卡死的标志。
    val snapshot = buildAgentSessionSnapshotImpl()
    val encoded = AgentSessionSnapshot.encode(snapshot)
    rebuildingAgentSession = true
    viewModelScope.launch {
        try {
            if (targetId != null) {
                val saved = runCatching { repository.setConversationAgentSession(targetId, encoded) }
                    .getOrElse { error ->
                        Diagnostics.log(
                            "AGENT",
                            "session_rebuild_failed conversation=${diagnosticToken(targetId)} " +
                                "error=${error.javaClass.simpleName}",
                        )
                        false
                    }
                // 写库失败保持 fail-closed；写库成功但已切走时旧会话已修好，但不覆盖新会话内存。
                if (!shouldInstallRebuiltContract(saved, targetId, currentConversationId)) {
                    if (saved) {
                        Diagnostics.log(
                            "AGENT",
                            "session_rebuilt conversation=${diagnosticToken(targetId)} apply=skipped_current_changed",
                        )
                    }
                    return@launch
                }
            }
            // Rust 状态机把 set 视为合法快照：invalid/reason 一并清空。
            chatAgentSession.set(snapshot)
            Diagnostics.log(
                "AGENT",
                "session_rebuilt conversation=${targetId?.let { diagnosticToken(it) }.orEmpty()} " +
                    "tools=${snapshot.enabledToolIds.size}",
            )
        } finally {
            rebuildingAgentSession = false
        }
    }
}

internal fun ChatViewModel.openConversationImpl(id: String, targetMessageId: String? = null, query: String = "", reasoningMatch: Boolean = false) {
    if (id == currentConversationId && targetMessageId == null) return
    // 状态机分配单调递增的 request 令牌并安装目标；null/空白 id 清空目标但保留计数。
    searchController.request(targetMessageId, query, reasoningMatch)
    imageSkipNotice = null
    retrySkipNotice = null
    // Capture the outgoing stream job before stop() clears the field: its
    // NonCancellable finalization may still be committing the partial reply.
    val finishingStream = streamJob
    stopImpl()
    cancelCompactionImpl()
    switchJob?.cancel()

    val generation = ++switchGeneration
    currentConversationId = id
    // 目标会话的冻结契约要读库后才知道。加载期间（以及加载失败时）先冻结成"无工具"：
    // 沿用上一个会话的快照，可能把本会话已冻结的工具重新放开；读成功后再由
    // restoreAgentSession 覆盖成真实契约。
    chatAgentSession.failClosed(
        providerId = stored.providerId,
        modelId = settings.model.id,
        apiStyleId = apiStyle.name,
    )
    // 换会话 = 换一轮上下文：上一轮的用量与缓存命中率不再适用
    lastUsage = null
    // 标题立刻开始观察；下面那句清空只是防止旧标题残留一帧
    observeTitleImpl(id)
    switching = true
    compaction = null
    autoCompactArmed = true
    currentConversationTitle = null

    switchJob = viewModelScope.launch {
        try {
        runCatching { finishingStream?.join() }
        val conversation = repository.findConversation(id)
        if (generation != switchGeneration) return@launch
        if (conversation == null) {
            newConversationImpl()
            return@launch
        }
        if (targetMessageId != null && !repository.revealSearchMessage(id, targetMessageId)) {
            // 收藏指向的消息已彻底删除 / 不在可导航树里：打开会话即可，不把定位失败当加载失败。
            searchController.dismiss()
        }

        /*
         * P1-2b：上次进程被杀留下的 STREAMING 行先交给 ConversationRuntime 收尾——
         * load(turn=Cancelling) → finishTurn(Cancelled) 提交已收到的部分内容并落 Room。
         * 其它分支上的遗留流式行仍由 resolveDanglingStreams 清理。
         */
        val rawLoaded = repository.loadActivePath(id)
        val recovered = recoverDanglingTurnImpl(id, rawLoaded)
        repository.resolveDanglingStreams(id)
        // Any remaining STREAMING row (for example an older abandoned branch)
        // was just settled by resolveDanglingStreams; reflect that in the display.
        val settled = recovered.map { message ->
            if (message.status == MessageStatus.STREAMING) message.copy(status = MessageStatus.STOPPED) else message
        }
        // The previous conversation is still visible here. Persist the metadata, but do not
        // patch that visible list by message ID before this conversation is published.
        val loaded = backfillAttachmentSizesImpl(
            settled,
            stored,
            timeoutMillis = 5_000,
            syncVisible = false,
        )

        /*
         * 只认当前路径上生效的那份摘要。多份摘要可能来自不同分支，
         * 原先的 `lastOrNull()` 既没有排序、也不看 boundary，可能把别的分支的摘要
         * 当成当前摘要显示/使用。行本身不删：切回对应分支时还能重新选中。
         */
        val loadedCompaction = selectCompaction(loaded, repository.getCompactions(id))
        val loadedPresetIds = repository.getEnabledPresetIds(id)

        if (generation != switchGeneration) return@launch

        /*
         * ★ **先预热，再交给界面。**
         *
         * Markdown 解析是同步的（见 `MarkdownText` 的 `MarkdownStateCache`），
         * 一条长消息第一次组合会在**主线程**逐块解析 —— 五百条消息的会话里，
         * 这一步能吃掉几十毫秒，正好压在"侧边栏收起"和转圈动画上：
         * 动画自己也会卡，转圈就白转了。
         *
         * 所以把"打开就能看到的那几条"（贴底打开 = 尾部）在**后台**先解析好，
         * 再 publish 给界面。列表真正组合时只命中缓存，主线程保持空闲，
         * 转圈因此是顺的。
         */
        if (targetMessageId == null) withContext(Dispatchers.Default) {
            for (body in historyPrewarmBodies(loaded, before = loaded.size)) warmMarkdownCache(body)
        }

        if (generation != switchGeneration) return@launch

        /*
         * ⚠️ **列表是"先读回来、再整份替换"，不是"先清空"**。
         *
         * 早先是 `messages.clear()` 同步做、`addAll` 异步做 ——
         * 中间那一帧列表是空的，界面会闪一下空态（"一起创作吧"），
         * 快速连点会话时尤其明显。
         *
         * 代价是这一小段窗口里列表还是上一个会话的内容（几十毫秒）。
         * 用户在这个窗口里发消息基本不可能；真发生了也只会体现在画面上，
         * 数据是写进新会话的，下一次 reloadPath 就对齐了。
         */
        chatMessages.replaceAll(loaded)

        compaction = loadedCompaction
        openedMemoryEnabled = conversation.memoryEnabled
        restoreAgentSessionImpl(conversation)
        // 顺手填一次，避免标题晚一帧才出来；**真相仍是 observeTitle 那条流**
        currentConversationTitle = conversation.title
        settings = settings.copy(
            mode = conversation.mode.toConversationModeSafe(),
            systemPrompt = conversation.systemPrompt.orEmpty(),
            /*
             * ⚠️ 预设挂载**必须读回来**。
             *
             * 先前漏了这一步：预设只在内存里活着，切走再切回来
             * `enabledPresetIds` 就空了 —— 「最终提示词」里预设那一段
             * 凭空消失，请求也就少发了。
             */
            enabledPresetIds = loadedPresetIds,
        )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            if (generation == switchGeneration) {
                chatMessages.clear()
                banner = Res.get(R.string.conversation_load_failed, error.userMessage())
            }
        } finally {
            if (generation == switchGeneration) switching = false
        }
    }
}

internal fun ChatViewModel.newConversationImpl() {
    searchController.dismiss()
    stopImpl()
    cancelCompactionImpl()
    switchJob?.cancel()
    ++switchGeneration
    titleObserverJob?.cancel()
    currentConversationId = null
    chatAgentSession.clear()
    // 「新对话」的待用标题还在（与草稿一样，不因为点了新建就被吞掉）
    currentConversationTitle = pendingTitle
    compaction = null
    autoCompactArmed = true
    chatMessages.clear()
    banner = null
    imageSkipNotice = null
    retrySkipNotice = null
    switching = false
    settings = settings.copy(systemPrompt = "")
}

/**
 * 新建会话时冻结的工具契约。
 *
 * 三个工具与请求路由同源，不能各算各的：`web_search`（自动搜索或当前 profile 下手动
 * 开关实际生效）、`image_generation`（独立图片 API 或原生 Responses / Gemini 路由）与
 * `cross_chat_memory`（全局跨会话记忆开关）的判定归 Rust `agent_session_plan`。
 *
 * 其中 `web_search` 位仅记录创建时会话的联网状态（历史溯源），不再参与任何门控；
 * 联网的显示、可拨性与请求准入一律按当前模型 / 协议 / profile / 开关实时计算
 * （[effectiveWebSearch]，live）。`image_generation` / `cross_chat_memory` 仍按本快照冻结。
 * 调用前仍须先清掉旧快照（见 [ensureConversation]），否则图片/记忆会沿用上一会话的契约。
 */
internal fun ChatViewModel.buildAgentSessionSnapshotImpl(): AgentSessionSnapshot = AgentSessionSnapshot.freeze(
    providerId = stored.providerId,
    baseUrl = stored.baseUrl.ifBlank { providerKind.defaultBaseUrl },
    modelId = settings.model.id,
    apiStyle = apiStyle.name,
    webSearch = webSearch,
    hasConfiguredSearchApi = stored.hasConfiguredSearchApi,
    crossChatMemory = stored.crossChatMemory,
    imageGenEnabled = stored.imageGenApi.enabled,
    nativeResponsesEnabled = stored.imageGenApi.nativeResponsesEnabled,
)

/**
 * 取当前会话；**已被删除就当作新对话**。
 *
 * 用户在抽屉里删掉正在看的会话时，`currentConversationId` 会短暂指向
 * 一个不存在的 id —— 此时直接往它下面插消息会撞外键约束。
 * 这里顺手把内存状态清干净，界面也就自然回到空态。
 */
internal suspend fun ChatViewModel.ensureConversationImpl(generation: Int): String? {
    val existing = currentConversationId
    val exists = existing != null && repository.findConversation(existing) != null
    if (generation != switchGeneration) return null
    if (exists) return existing

    // 走到这里要么是新对话，要么原会话已被删除：先清掉上一会话的快照，再按当前设置
    // 重新冻结 —— 否则图片/记忆会读到旧快照，把旧契约写进新会话（联网已是 live，不受影响）。
    chatAgentSession.clear()
    chatMessages.clear()
    compaction = null
    val memoryEnabled = pendingMemoryEnabled
    val snapshot = buildAgentSessionSnapshotImpl()
    val id = repository.createConversation(
        mode = settings.mode,
        provider = providerKind.name,
        model = settings.model.id,
        systemPrompt = settings.systemPrompt,
        // 勾好的预设要跟着一起落库，否则第一条消息之后就再也找不回来了
        enabledPresetIds = settings.enabledPresetIds,
        // 用户在发第一条消息之前就起好了名 → 直接用它，不再让 AI 起
        title = pendingTitle ?: Res.get(R.string.conversation_default_title),
        memoryEnabled = memoryEnabled,
        agentSession = AgentSessionSnapshot.encode(snapshot),
    )
    // 建库期间用户可能已经切走：只有仍是同一世代时才把新契约放进内存，
    // 否则会覆盖刚恢复好的目标会话快照（旧代码在世代判断前就写了）。
    if (generation != switchGeneration) return null
    chatAgentSession.set(snapshot)
    if (pendingTitle != null) {
        // 名字是用户起的，`maybeGenerateTitle` 不该覆盖它
        titleGeneratedFor = id
        pendingTitle = null
        viewModelScope.launch {
            repository.saveDraftTitle(DraftEntity.NewConversation, null)
        }
    }
    openedMemoryEnabled = memoryEnabled
    currentConversationId = id
    pendingMemoryEnabled = true
    viewModelScope.launch { repository.saveNewConversationMemoryEnabled(true) }
    // 新会话刚建出来，标题也要开始观察（首条消息会触发库里自动命名）
    observeTitleImpl(id)
    val title = repository.findConversation(id)?.title
    if (generation != switchGeneration) return null
    currentConversationTitle = title
    return id
}

/**
 * 从库里重新读一遍活跃路径。
 *
 * 树的增删改一律走这里，而不是在内存列表上原地修补 ——
 * 切换版本会**整段替换下游**（旧分支的子树让位给新分支的），
 * 原地修补要处理的组合太多，读一遍反而又快又不会错。
 */
internal suspend fun ChatViewModel.reloadPathImpl(conversationId: String, beforePublish: () -> Unit = {}) {
    val generation = switchGeneration
    val path = repository.loadActivePath(conversationId)
    if (conversationId != currentConversationId || generation != switchGeneration) return
    /*
     * 路径变了，生效的摘要也可能变：分支 A 的摘要切到分支 B 后失效，
     * 切回 A 又该恢复。所以每次都按当前路径重选一份，而不是继续沿用旧引用。
     */
    val summaries = repository.getCompactions(conversationId)
    if (conversationId != currentConversationId || generation != switchGeneration) return
    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
        beforePublish()
        chatMessages.replaceAll(path)
        compaction = selectCompaction(path, summaries)
        pathRevision++
    }
}

private fun String.toConversationModeSafe(): ConversationMode =
    runCatching { ConversationMode.valueOf(this) }.getOrDefault(ConversationMode.CREATIVE)
