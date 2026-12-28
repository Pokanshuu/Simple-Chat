package com.simplechat.app.db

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
 * 消息树的纯函数（Round 177 起全部由 Rust `chat-core::message_tree` 持有）。
 *
 * Kotlin 这里只做类型/骨架适配：把 `MessageEntity` / `MessageLight` 压成
 * `NativeTree` 的轻量行，调用 Rust 规则，再把返回的 id 映射回调用方对象。
 * 不再保留 `NativeCore.enabled` 的 Kotlin fallback 树遍历实现。
 *
 * 树的行走逻辑一旦错就是"顺序全乱 / 分支切错"这种极难查的问题，因此所有规则
 * 都由 Rust 单测 + `MessageTreeTest` 双层覆盖。
 */
object MessageTree {

    data class DeletionPlan(
        val deletedIds: Set<String>,
        val promoted: List<MessageLight>,
        val activateExisting: Set<String>,
        val clearActiveChildren: Set<String>,
        val replacementId: String?,
    )

    /** Root-to-target ancestry, including inactive branches. Invalid chains return empty. */
    fun ancestry(all: List<MessageLight>, targetId: String): List<MessageLight> {
        if (all.isEmpty()) return emptyList()
        val byId = all.associateBy { it.id }
        return NativeTree.ancestry(all, targetId).mapNotNull(byId::get)
    }

    /** Current conversation: the chain that follows active children from the root. */
    fun activePath(all: List<MessageEntity>): List<MessageEntity> {
        if (all.isEmpty()) return emptyList()
        val byId = all.associateBy { it.id }
        return NativeTree.query(all.map(NativeTree::lightOf), NativeTree.ACTIVE)
            .mapNotNull(byId::get)
    }

    /** `parentId` → number of siblings, used by the `‹ n/m ›` switcher. */
    fun siblingCounts(all: List<MessageEntity>): Map<String, Int> {
        if (all.isEmpty()) return emptyMap()
        return NativeTree.siblingCounts(all.map(NativeTree::lightOf))
    }

    /** Skeleton-only active path (ids) for opening large conversations. */
    fun activePathIds(all: List<MessageLight>): List<String> =
        NativeTree.query(all, NativeTree.ACTIVE)

    /** Projection path: keeps hidden bridges in the middle, trims a hidden tail. */
    fun activePathForProjection(all: List<MessageLight>): List<String> =
        NativeTree.query(all, NativeTree.DISPLAY)

    /** Counts siblings without loading message bodies. */
    fun siblingCountsOf(parentIds: List<String>): Map<String, Int> =
        NativeTree.siblingCountsOf(parentIds)

    /** Include hidden ancestors only while they still lead to a visible message. */
    fun reachable(all: List<MessageLight>, includeTrash: Boolean = false): Set<String> =
        NativeTree.reachable(all, includeTrash)

    fun navigable(all: List<MessageLight>): List<MessageLight> {
        val reachable = NativeTree.navigable(all)
        return all.filter { it.id in reachable }
    }

    /** Every generation version of a message, independent of the visible branch. */
    fun versionIds(all: List<MessageLight>, message: MessageLight): Set<String> =
        NativeTree.versionIds(all, message)

    /** Selected messages expanded to all generation versions (no visibility filter). */
    fun deletionIds(all: List<MessageLight>, selectedIds: Set<String>): Set<String> =
        if (selectedIds.isEmpty()) emptySet()
        else deletionIds(all, selectedIds, MessageDeletionScope.ALL_VERSIONS)

    /** Selected nodes and all descendants; neighbouring version branches stay. */
    fun descendantIds(all: List<MessageLight>, selectedIds: Set<String>): Set<String> =
        NativeTree.descendantIds(all, selectedIds)

    fun deletionIds(
        all: List<MessageLight>,
        selectedIds: Set<String>,
        scope: MessageDeletionScope,
    ): Set<String> {
        if (all.isEmpty() || selectedIds.isEmpty()) return emptySet()
        return NativeTree.query(all, NativeTree.deletion(scope), selectedIds).toSet()
    }

    /**
     * Legacy delete-and-splice plan (production delete uses [deletionIds]).
     * Topology rules live in Rust; this maps the promoted rows back onto the
     * original `MessageLight` objects so non-tree fields (status, timestamps)
     * stay unchanged.
     */
    fun deletionPlan(
        all: List<MessageLight>,
        selectedIds: Set<String>,
        allVersions: Boolean,
    ): DeletionPlan {
        if (all.isEmpty() || selectedIds.isEmpty()) {
            return DeletionPlan(emptySet(), emptyList(), emptySet(), emptySet(), null)
        }
        val plan = NativeTree.deletionPlan(all, selectedIds, allVersions)
        val byId = all.associateBy { it.id }
        val promoted = plan.promoted.mapNotNull { promotedRow ->
            byId[promotedRow.id]?.copy(
                parentId = promotedRow.parentId,
                variantIndex = promotedRow.variantIndex,
                active = promotedRow.active,
                versionGroup = promotedRow.versionGroup,
            )
        }
        return DeletionPlan(
            deletedIds = plan.deletedIds,
            promoted = promoted,
            activateExisting = plan.activateExisting,
            clearActiveChildren = plan.clearActiveChildren,
            replacementId = plan.replacementId,
        )
    }

    /** Sibling with the largest `variantIndex`; first one wins on ties. */
    fun lastSibling(all: List<MessageEntity>, parentId: String): MessageEntity? {
        val id = NativeTree.lastSiblingId(all.map(NativeTree::lightOf), parentId) ?: return null
        return all.firstOrNull { it.id == id }
    }

    /** Active path up to and including [messageId]; empty when it is off-path. */
    fun pathTo(all: List<MessageEntity>, messageId: String): List<MessageEntity> {
        if (all.isEmpty()) return emptyList()
        val byId = all.associateBy { it.id }
        return NativeTree.pathTo(all.map(NativeTree::lightOf), messageId).mapNotNull(byId::get)
    }

    /**
     * Copy a path into a new conversation: fresh IDs, parent chain rewired,
     * variants flattened to one active version. Only the first ID generator
     * call per path row crosses the bridge.
     */
    fun forkMessages(
        path: List<MessageEntity>,
        conversationId: String,
        newId: () -> String,
    ): List<MessageEntity> {
        if (path.isEmpty()) return emptyList()
        val links = NativeTree.forkLinks(path.map(NativeTree::lightOf), path.map { newId() })
        return path.mapIndexed { index, source ->
            val (id, parentId) = links[index]
            source.copy(
                id = id,
                conversationId = conversationId,
                parentId = parentId,
                versionGroup = null,
                variantIndex = 0,
                active = true,
            )
        }
    }
}
