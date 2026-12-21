package com.simplechat.app.db

import com.simplechat.app.data.NativeCore

/**
 * 单条消息删除的作用域。
 *
 * 三种模式都只把消息移入回收站，不重写父链；下游仍存在时仍能沿隐藏桥节点保持
 * 可达，恢复时原树结构因此可以原样回来。
 */
enum class MessageDeletionScope {
    CURRENT_KEEP_BRANCHES,
    ALL_VERSIONS,
    CURRENT_AND_DESCENDANTS,
}

/**
 * 消息树的纯函数。
 *
 * 刻意不做成递归 SQL：会话规模就几百条，一次读回来在内存里走更简单 ——
 * 可读、可测、不受 SQLite 方言影响。抽成纯函数是为了能直接单测
 * （见 `MessageTreeTest`），树的行走逻辑一旦错就是"顺序全乱"这种极难查的问题。
 */
object MessageTree {

    data class DeletionPlan(
        val deletedIds: Set<String>,
        val promoted: List<MessageLight>,
        val activateExisting: Set<String>,
        val clearActiveChildren: Set<String>,
        val replacementId: String?,
    )

    /** Root-to-target ancestry, including inactive branches. Invalid chains cannot be activated. */
    fun ancestry(all: List<MessageLight>, targetId: String): List<MessageLight> {
        val byId = all.associateBy { it.id }
        val path = ArrayList<MessageLight>()
        val seen = HashSet<String>()
        var id = targetId
        while (id != MessageEntity.ROOT_PARENT) {
            val node = byId[id] ?: return emptyList()
            if (!seen.add(id)) return emptyList()
            path += node
            id = node.parentId
        }
        path.reverse()
        return path
    }

    /**
     * 当前对话 = 从根沿 `active` 一路走到底的那条路径。
     *
     * 遇到环就停（数据损坏时的防御，正常不会出现）——
     * 这是个会用在 UI 线程上的函数，宁可少显示也不能死循环。
     */
    fun activePath(all: List<MessageEntity>): List<MessageEntity> {
        val byParent = all.groupBy { it.parentId }
        val path = ArrayList<MessageEntity>()
        val visited = HashSet<String>()

        var parentId: String = MessageEntity.ROOT_PARENT
        while (true) {
            val next = byParent[parentId]?.firstOrNull { it.active } ?: break
            if (!visited.add(next.id)) break
            path += next
            parentId = next.id
        }
        return path
    }

    /** `parentId` → 兄弟数量。用于渲染 `‹ n/m ›`。 */
    fun siblingCounts(all: List<MessageEntity>): Map<String, Int> =
        siblingCountsOf(all.map { it.parentId })

    /**
     * 同 [activePath]，但只吃**骨架**（[MessageLight]）并只返回 id。
     *
     * 打开长会话时先读骨架（每行几十字节）走出路径，再按 id 只取这条路径的正文 ——
     * 被放弃的分支因此一次都不会被读出来（见 `ChatRepository.loadActivePath`）。
     */
    fun activePathIds(all: List<MessageLight>): List<String> {
        if (NativeCore.enabled) return NativeTree.query(all, NativeTree.ACTIVE)
        val byParent = all.groupBy { it.parentId }
        val path = ArrayList<String>()
        val visited = HashSet<String>()

        var parentId: String = MessageEntity.ROOT_PARENT
        while (true) {
            val next = byParent[parentId]?.firstOrNull { it.active } ?: break
            if (!visited.add(next.id)) break
            path += next.id
            parentId = next.id
        }
        return path
    }

    /**
     * 给界面投影用的活跃路径：保留中间隐藏桥节点，但裁掉末尾整段隐藏节点。
     *
     * “删除当前版本并保留分支”要求隐藏节点仍能把可见子分支接回根；而“删除当前
     * 版本和后续分支”删完后，末尾只剩隐藏节点，不应继续显示一串“消息已删除”。
     * 因此截到最后一个可见节点为止，隐藏桥仍留在路径中间。
     */
    fun activePathForProjection(all: List<MessageLight>): List<String> {
        if (NativeCore.enabled) return NativeTree.query(all, NativeTree.DISPLAY)
        val byParent = all.groupBy { it.parentId }
        val path = ArrayList<String>()
        val visited = HashSet<String>()
        var parentId: String = MessageEntity.ROOT_PARENT
        while (true) {
            val children = byParent[parentId].orEmpty()
            if (children.isEmpty()) break
            val current = children.firstOrNull { it.active && it.visible }
                // A hidden active node stays as a bridge only when it still leads to a visible descendant.
                ?: children.firstOrNull { it.active && byParent[it.id].orEmpty().isNotEmpty() }
                // If the active version had no visible continuation, show a surviving sibling branch.
                ?: children.filter { it.visible }.minWithOrNull(
                    compareBy<MessageLight> { it.variantIndex }.thenBy { it.id },
                )
                ?: break
            if (!visited.add(current.id)) break
            path += current.id
            parentId = current.id
        }
        return path
    }

    /**
     * 同上，但只吃 `parentId` 列表。
     *
     * 给数据库用：数版本号不需要把整条消息（可能带着图片 base64）读出来。
     */
    fun siblingCountsOf(parentIds: List<String>): Map<String, Int> =
        parentIds.groupingBy { it }.eachCount()

    /** Include hidden ancestors only while they still lead to a visible message. */
    fun reachable(all: List<MessageLight>, includeTrash: Boolean = false): Set<String> {
        val byId = all.associateBy { it.id }
        val reachable = HashSet<String>()
        for (row in all) {
            if (!row.visible && !(includeTrash && row.trashedAt != null)) continue
            var node: MessageLight? = row
            while (node != null && reachable.add(node.id)) node = byId[node.parentId]
        }
        return reachable
    }

    fun navigable(all: List<MessageLight>): List<MessageLight> {
        val reachable = reachable(all)
        return all.filter { it.id in reachable }
    }

    /**
     * 一条消息的**全部生成版本**（不是"当前可见的那一版"）。
     *
     * 「重新生成」「编辑并重发」都是往**同一个父节点**下挂一个新兄弟，所以
     * `parentId` 相同 + `role` 相同就是同一个版本组 —— 这条关系是树结构本身保证的，
     * 不依赖 `versionGroup` 列是否被正确写过。
     *
     * `versionGroup` 只作为**补充线索**：消息被删过一轮之后，它的子节点会被重挂到
     * 更上层的父节点，此时同组版本可能散落在两个父节点下。旧实现直接用
     * `versionGroup ?: parentId` 作组键，一旦这一列是空串（历史导入）或过期的旧父 id，
     * 同组就会裂成好几组，删除时**只删掉其中一组，其余版本留在原地** ——
     * 用户看到的就是"同一条回复还有版本没删掉"。
     */
    fun versionIds(all: List<MessageLight>, message: MessageLight): Set<String> {
        val key = message.versionGroup
        return all.filter { candidate ->
            candidate.role == message.role && (
                candidate.parentId == message.parentId ||
                    (key != null && key.isNotEmpty() && candidate.versionGroup == key)
                )
        }.mapTo(LinkedHashSet()) { it.id }
    }

    /**
     * 多选删除时**真正要移入回收站**的 id 集合。
     *
     * 规则：选中任意消息 → 连同它的**所有生成版本**一起删。界面上的"选中提问就删整轮"
     * 由 `deletionMessageIds`（`ui/chat/MessageShare.kt`）在可见列表上展开，它会把
     * 该轮的那条回复一并交给这里；这里只负责**版本组**，不再做整轮展开 ——
     * 否则删一个提问版本会连带删掉其它提问版本下的回复，把"其他分支留在原会话"
     * 的承诺破掉。
     *
     * 结果**不按可见性过滤**：调用方负责只写可见行（已进回收站的版本再写一次会把
     * 它并进新的操作批次，撤销时会跟着复活）。
     */
    fun deletionIds(all: List<MessageLight>, selectedIds: Set<String>): Set<String> {
        if (selectedIds.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        all.filter { it.id in selectedIds }.forEach { out += versionIds(all, it) }
        return out
    }

    /** 选中节点及其全部后代；同一层的其他生成版本分支继续保留。 */
    fun descendantIds(all: List<MessageLight>, selectedIds: Set<String>): Set<String> {
        if (selectedIds.isEmpty()) return emptySet()
        val children = all.groupBy { it.parentId }
        val out = LinkedHashSet<String>()
        val pending = ArrayDeque(all.filter { it.id in selectedIds })
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            if (!out.add(node.id)) continue
            children[node.id].orEmpty().forEach(pending::addLast)
        }
        return out
    }

    fun deletionIds(
        all: List<MessageLight>,
        selectedIds: Set<String>,
        scope: MessageDeletionScope,
    ): Set<String> = if (NativeCore.enabled) {
        NativeTree.query(all, NativeTree.deletion(scope), selectedIds).toSet()
    } else when (scope) {
        MessageDeletionScope.CURRENT_KEEP_BRANCHES ->
            all.asSequence().filter { it.id in selectedIds }.mapTo(LinkedHashSet()) { it.id }
        MessageDeletionScope.ALL_VERSIONS -> deletionIds(all, selectedIds)
        MessageDeletionScope.CURRENT_AND_DESCENDANTS -> descendantIds(all, selectedIds)
    }

    /**
     * Remove selected message versions and splice their direct surviving continuations into place.
     *
     * ⚠️ 生产删除**不走这里**（见 [deletionIds]）：本函数是"删除 + 把下游接上来"的
     * 拼接方案，保留它是因为单测已经把它的行为钉住了；真要接上生产路径前，先把它
     * 的版本组判定换成 [versionIds]，别再用 `versionGroup ?: parentId` 当组键。
     */
    fun deletionPlan(
        all: List<MessageLight>,
        selectedIds: Set<String>,
        allVersions: Boolean,
    ): DeletionPlan {
        val selectedNodes = all.filter { it.id in selectedIds }
        val deletedIds = if (allVersions) {
            val selectedGroups = selectedNodes.mapTo(HashSet()) { it.versionGroup ?: it.parentId }
            all.filter { (it.versionGroup ?: it.parentId) in selectedGroups }.mapTo(LinkedHashSet()) { it.id }
        } else selectedNodes.mapTo(LinkedHashSet()) { it.id }
        val childrenByParent = all.sortedBy { it.variantIndex }.groupBy { it.parentId }

        // Replacing the visible version must keep both its siblings and the current continuation visible.
        val deletedVersion = selectedNodes.singleOrNull()?.takeIf { !allVersions && it.active }
        val replacement = deletedVersion?.let { target ->
            val versions = childrenByParent[target.parentId].orEmpty().filter {
                it.id !in deletedIds && (it.versionGroup ?: it.parentId) == (target.versionGroup ?: target.parentId)
            }
            versions.lastOrNull { it.variantIndex < target.variantIndex } ?: versions.firstOrNull()
        }

        val boundaryByParent = LinkedHashMap<String, MutableList<Pair<MessageLight, Boolean>>>()
        val activeParents = LinkedHashSet<String>()
        val visited = HashSet<String>()
        val roots = all.filter { it.id in deletedIds && it.parentId !in deletedIds }.sortedBy { it.variantIndex }
        roots.forEach { root ->
            if (root.active) activeParents += root.parentId
            val destination = replacement?.id ?: root.parentId
            val pending = ArrayDeque<Pair<MessageLight, Boolean>>()
            pending.addLast(root to root.active)
            while (pending.isNotEmpty()) {
                val (node, onPath) = pending.removeLast()
                if (!visited.add(node.id)) continue
                if (node.id !in deletedIds) {
                    boundaryByParent.getOrPut(destination) { mutableListOf() } += node to onPath
                    continue
                }
                childrenByParent[node.id].orEmpty().asReversed().forEach { child ->
                    pending.addLast(child to (onPath && child.active))
                }
            }
        }

        val promoted = mutableListOf<MessageLight>()
        val activateExisting = mutableSetOf<String>()
        val clearActiveChildren = mutableSetOf<String>()
        replacement?.let { activateExisting += it.id }
        (roots.map { it.parentId } + boundaryByParent.keys).distinct().forEach { parentId ->
            val candidates = boundaryByParent[parentId].orEmpty()
            val survivingSibling = childrenByParent[parentId].orEmpty().lastOrNull { it.id !in deletedIds }
            val firstIndex = (survivingSibling?.variantIndex ?: -1) + 1
            var activeCandidate = candidates.firstOrNull { it.second }?.first
            if (parentId in activeParents && activeCandidate == null && replacement == null) {
                if (survivingSibling != null) activateExisting += survivingSibling.id
                else activeCandidate = (candidates.firstOrNull { it.first.active } ?: candidates.firstOrNull())?.first
            }
            if (parentId == replacement?.id && activeCandidate != null) clearActiveChildren += parentId
            candidates.forEachIndexed { index, (message, _) ->
                promoted += message.copy(
                    parentId = parentId,
                    variantIndex = firstIndex + index,
                    active = message.id == activeCandidate?.id,
                    versionGroup = message.versionGroup ?: message.parentId,
                )
            }
        }
        return DeletionPlan(deletedIds, promoted, activateExisting, clearActiveChildren, replacement?.id)
    }

    /** 某个父节点下，`variantIndex` 最大的那个兄弟（删除后用来接管 active）。 */
    fun lastSibling(all: List<MessageEntity>, parentId: String): MessageEntity? =
        all.filter { it.parentId == parentId }.maxByOrNull { it.variantIndex }

    /**
     * 活跃路径上**到 [messageId] 为止**（含）的那一段。
     *
     * 供「从这里新建对话」用：把那一段复制成另一个会话（§21）。
     * 目标不在当前路径上（理论上不可能，菜单只挂在当前列表上）时返回空列表。
     */
    fun pathTo(all: List<MessageEntity>, messageId: String): List<MessageEntity> {
        val path = activePath(all)
        val end = path.indexOfFirst { it.id == messageId }
        return if (end < 0) emptyList() else path.subList(0, end + 1).toList()
    }

    /**
     * 把一段路径复制成**另一个会话**的消息：id 与 `parentId` 全部重挂。
     *
     * 抽成纯函数是为了能单测 —— 这条链错一处，表现就是"打开新会话一片空白"，
     * 从界面上几乎看不出是哪一环断的。
     *
     * - 每条都取一个新 id（沿用旧 id 会撞主键）
     * - `parentId` 指向**新链上的前一条**，首条指向 [MessageEntity.ROOT_PARENT]
     * - `variantIndex` 归零、`active` 置真 —— 新会话里全是单版本
     *   （只复制当前选中的那一版，不搬兄弟，见 §21.4）
     */
    fun forkMessages(
        path: List<MessageEntity>,
        conversationId: String,
        newId: () -> String,
    ): List<MessageEntity> {
        val out = ArrayList<MessageEntity>(path.size)
        var parentId: String = MessageEntity.ROOT_PARENT

        for (source in path) {
            val id = newId()
            out += source.copy(
                id = id,
                conversationId = conversationId,
                parentId = parentId,
                versionGroup = null,
                variantIndex = 0,
                active = true,
            )
            parentId = id
        }
        return out
    }
}
