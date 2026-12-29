package com.simplechat.app.data.import

import com.simplechat.app.data.BackupConversation
import kotlinx.serialization.json.JsonObject

/** 没有标题的会话用首条提问的前若干字当标题。 */
private const val FallbackTitleChars = 24

internal fun planDeepSeekSession(
    scan: DeepSeekHistory.SessionScan,
    sessionId: String,
    naming: ExternalBackup.ImportNaming,
): DeepSeekHistory.SessionPlan? {
    val head = deepSeekHeaderOf(scan.header) ?: JsonObject(emptyMap())

    val byNumber = LinkedHashMap<Long, DeepSeekHistory.LightMessage>()
    for (message in scan.messages) {
        require(message.number !in byNumber) { "Duplicate message id: ${message.number}" }
        byNumber[message.number] = message
    }
    var repairs = 0
    val parents = LinkedHashMap<Long, Long?>()
    for ((id, message) in byNumber) {
        parents[id] = message.parentNumber?.takeIf { it in byNumber }
        if (message.parentNumber != null && parents[id] == null) repairs++
    }
    // Preserve orphaned and cyclic branches. Break only the edge that prevents reaching a root.
    val resolved = HashSet<Long>()
    for (id in byNumber.keys) {
        val chain = LinkedHashSet<Long>()
        var cursor: Long? = id
        while (cursor != null && cursor !in resolved) {
            if (!chain.add(cursor)) { parents[cursor] = null; repairs++; break }
            cursor = parents[cursor]
        }
        resolved += chain
    }

    /*
     * ★ **整棵树都导，不只当前分支。**
     *
     * 归档里每条消息都带 `parent_id`（官方 README 也写明"按 id / parent_id 还原"），
     * 所以分支本来就在数据里 —— 早先只导当前分支是**我们的取舍**，不是包的限制。
     * 我们的树模型（`parentId` + `variantIndex` + `active`）能原样表达它：
     * 同父下按 id 升序编 `variantIndex`，当前正看着的那条标 `active`；
     * 不在当前路径上的分支，按官方规则"默认选中 id 最大的子消息"。
     */
    val childrenOf = LinkedHashMap<Long?, MutableList<Long>>()
    for ((id, message) in byNumber) {
        val parent = parents[id]
        childrenOf.getOrPut(parent) { mutableListOf() } += id
    }
    childrenOf.values.forEach { it.sort() }

    // BFS 出全树顺序（父在子前；同时把"连不到根"的孤儿筛掉，与被跳过的断链一致）
    val ordered = ArrayList<Long>(byNumber.size)
    val visited = HashSet<Long>()
    val queue = ArrayDeque<Long>()
    childrenOf[null]?.let { queue.addAll(it) }
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        if (!visited.add(id)) continue
        ordered += id
        childrenOf[id]?.let { queue.addAll(it) }
    }
    check(ordered.size == byNumber.size) { "Not all source messages are reachable" }

    // 当前分支：既用来判定"哪一条是选中的版本"，也用来取首条提问当标题
    val branchIds = deepSeekBranchOf(byNumber, head.long("current_message_id")).toHashSet()

    // 同父下的序号 = 变体号；选中的那条 = 当前分支上的那条，否则 id 最大的那条
    val variantIndexOf = HashMap<Long, Int>()
    val selectedNumbers = HashSet<Long>()
    for ((_, siblings) in childrenOf) {
        siblings.forEachIndexed { index, id -> variantIndexOf[id] = index }
        selectedNumbers += siblings.firstOrNull { it in branchIds } ?: siblings.last()
    }

    val title = head.str("title")?.takeIf { it.isNotBlank() }
        ?: scan.messages.asSequence()
            .filter { it.role == "USER" && it.number in branchIds && !it.requestHead.isNullOrBlank() }
            .map { it.requestHead!!.trim().take(FallbackTitleChars) }
            .firstOrNull { it.isNotEmpty() }
        ?: naming.conversationFallbackTitle()

    val insertedAt = deepSeekParseIso(head.str("inserted_at")) ?: System.currentTimeMillis()
    val updatedAt = deepSeekParseIso(head.str("updated_at")) ?: insertedAt

    val kept = LinkedHashMap<Long, Long?>(ordered.size)
    for (number in ordered) kept[number] = parents[number]

    val pinned = head.str("pinned") == "true"
    val conversation = BackupConversation(
        id = "$DeepSeekIdPrefix$sessionId",
        title = title,
        mode = "CREATIVE",
        provider = "DEEPSEEK",
        model = "",
        pinned = pinned,
        /*
         * 归档里只有"是否置顶"，没有置顶时间。我们的列表按 `pinnedAt` 排序，
         * 留 null 会让导入的置顶会话排到所有置顶项的**最后** ——
         * 用户看到的就是"置顶那一组里少了一个、顺序也乱了"。
         * 拿更新时间顶上：至少与 DeepSeek 里"最近聊的在前"的观感一致。
         */
        pinnedAt = if (pinned) updatedAt else null,
        createdAt = insertedAt,
        updatedAt = updatedAt,
        messages = emptyList(),
    )

    return DeepSeekHistory.SessionPlan(
        header = conversation,
        kept = kept,
        variantIndex = variantIndexOf,
        active = selectedNumbers,
        createdAt = insertedAt,
        repairs = repairs,
    )
}

/**
 * 把消息树线性化成"当前这一条分支"（只用来判选中版本与标题）。
 *
 * 从 `current_message_id` 沿 `parent_id` 往上走，再反转 —— 用户当时看到的就是这条链。
 * `current_message_id` 缺失或不认识时退回"id 最大的那条"（导出工具都会写它，
 * 这里只是不让数据异常导致整条会话丢失）。
 */
internal fun deepSeekBranchOf(byNumber: Map<Long, DeepSeekHistory.LightMessage>, currentId: Long?): List<Long> {
    if (byNumber.isEmpty()) return emptyList()
    var cursor = currentId?.takeIf { byNumber.containsKey(it) } ?: byNumber.keys.maxOrNull()
    val chain = ArrayList<Long>()
    val guard = HashSet<Long>()
    while (cursor != null) {
        val message = byNumber[cursor] ?: break
        // 环保护：坏数据不该把导入卡死
        if (!guard.add(cursor)) break
        chain += cursor
        cursor = message.parentNumber
    }
    chain.reverse()
    return chain
}
