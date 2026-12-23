package com.simplechat.app.ui.chat

/**
 * 路径重建前的一条可见消息行：key + 它在视口内的布局偏移。
 *
 * LazyList 的 `item.offset` 不含顶部 contentPadding，且允许为负（条目顶边已滚出视口）。
 * 重建后把同一个值取反交给带符号的 `requestScrollToItem`，就能让该行回到原来的
 * 屏幕位置；内容不够时由 LazyList 自己夹到列表边界。
 */
internal data class PathRowAnchor(
    val key: String,
    val itemOffset: Int,
)

/** 路径重建的滚动状态机：平时空闲，只在一次锚定重建期间等待消费。 */
internal sealed interface PathScrollState {
    data object Idle : PathScrollState
    data class Pending(val candidates: List<PathRowAnchor>) : PathScrollState
}

/** 真正要执行的 LazyList 定位请求。 */
internal data class PathScrollRequest(
    val rowKey: String,
    val scrollOffset: Int,
)

/**
 * 替换同一位置的消息（切版本）时，按用户关心的优先级排候选行。
 *
 * 1. 操作栏行（footer）优先：用户刚点的就是它，连点切版本时它不应移动；
 * 2. 被替换的主消息行映射到新消息 id，作为没有 footer 时的回退；
 * 3. 其余旧可见行按原顺序保留，用于布局变化后的兜底。
 */
internal fun replacementPathAnchors(
    messageId: String,
    branchKey: String,
    replacementId: String,
    visibleRows: List<PathRowAnchor>,
): List<PathRowAnchor> = buildList {
    val seen = HashSet<String>()
    fun addUnique(anchor: PathRowAnchor) {
        if (seen.add(anchor.key)) add(anchor)
    }

    visibleRows.firstOrNull { it.key == branchKey }?.let(::addUnique)
    visibleRows.firstOrNull { it.key == messageId }?.let {
        addUnique(PathRowAnchor(replacementId, it.itemOffset))
    }
    visibleRows.forEach { row ->
        if (row.key != messageId && row.key != branchKey) addUnique(row)
    }
}

/**
 * 删除消息时，按旧视口从上到下保留仍存活的可见行。
 *
 * 第一条在重建后仍存在的行会被放回旧位置：它上面的内容不动，删除位置以下的
 * 内容自然上移。若视口内所有行都被删掉则没有锚点，交给 LazyList 按新列表处理。
 */
internal fun deletionPathAnchors(visibleRows: List<PathRowAnchor>): List<PathRowAnchor> {
    val seen = HashSet<String>()
    return visibleRows.filter { seen.add(it.key) }
}

/**
 * 在 `pathRevision` 提交后的新行集合里消费一次待定锚点。
 *
 * 找不到候选时返回 null；调用方只清空状态，不滚动。
 */
internal fun resolvePathScroll(
    state: PathScrollState,
    newRowKeys: List<String>,
): PathScrollRequest? {
    val pending = state as? PathScrollState.Pending ?: return null
    val available = newRowKeys.toHashSet()
    val anchor = pending.candidates.firstOrNull { it.key in available } ?: return null
    return PathScrollRequest(
        rowKey = anchor.key,
        scrollOffset = -anchor.itemOffset,
    )
}
