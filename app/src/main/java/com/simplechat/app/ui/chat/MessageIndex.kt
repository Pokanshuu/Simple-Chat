package com.simplechat.app.ui.chat

import dev.simpleui.android.CornerGeometry
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import com.simplechat.app.R
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.simpleRowClick
import com.simplechat.app.ui.theme.LocalChatColors

/*
 * 对话内消息索引（§34）。
 *
 * 面板由 ChatScreen 的右侧 reveal 展开；这里保留面板内容（只列用户消息、每条
 * 一行截断、当前所在的那条高亮，点一条就跳过去）和横向滚动优先登记。
 */

/** 面板上下边缘的渐隐高度（§34.2「文字在消失处渐隐」）。 */
private val IndexFadeHeight = 20.dp

/** 列表上下留白 —— 渐隐蒙在它上面，不留白会把第一行吃掉。 */
private val IndexEdgePadding = 12.dp

// ── 横滚优先：能横滚的块登记自己 ──────────────────────────────

/**
 * 一块"能横滚"的区域（代码块、宽表格）。[bounds] 是它在根坐标里的位置。
 *
 * 只有 [rect] 参与判断 —— bounds 由布局回调写入，读它的是手势处理器（不是组合），
 * 不需要是快照状态。
 */
internal class HorizontalScrollRegion {
    /** 没布局过就是 [Rect.Zero]，`contains` 恒假 —— 正是要的。 */
    var bounds: Rect = Rect.Zero

    fun contains(rootPoint: Offset): Boolean = bounds.contains(rootPoint)
}

/** 消息区内所有能横滚的块。横向滑出侧栏的手势处理器按落点查它，落在里面就让位（§34.4）。 */
internal val HorizontalScrollRegions = mutableListOf<HorizontalScrollRegion>()

/**
 * 声明"这一块能横滚，横滚优先于横向滑出侧栏"（§34.4）。
 *
 * ### 为什么必须显式登记
 *
 * 想当然的做法是靠 Compose 的主事件遍历"从子到父"让内层 `horizontalScroll`
 * 先消费 —— **实测不成立**：父层的手势节点先拿到事件并吃掉分步，内层横滚一次都
 * 试不上（把侧栏横向手势一关，代码立刻就能横滚，对照实验见 §34 的实现记录）。
 *
 * 所以改成按**落点**判：手指按下时落在登记过的横滚区域里，这次手势整段让给它。
 */
@Composable
internal fun Modifier.preferHorizontalScroll(): Modifier {
    val region = remember { HorizontalScrollRegion() }
    DisposableEffect(region) {
        HorizontalScrollRegions.add(region)
        onDispose { HorizontalScrollRegions.remove(region) }
    }
    return onGloballyPositioned { region.bounds = it.boundsInRoot() }
}

// ── 索引数据 ─────────────────────────────────────────────────

/** A new branch can be exactly as long as the previous one. Discard its old
 * headings immediately, but do not restart the producer for streaming text. */
@Composable
internal fun rememberMessageIndexEntries(
    messages: List<UiMessage>, conversationId: String?, revision: Int, favorites: Set<String>,
): List<MessageIndexEntry> = key(conversationId, revision) {
    val entries by produceState(emptyList<MessageIndexEntry>(), messages.size, favorites) {
        value = buildMessageIndexSnapshot(messages, favoriteIds = favorites)
    }
    entries
}

// ── 面板 ─────────────────────────────────────────────────

@Composable
internal fun MessageIndexContent(
    entries: List<MessageIndexEntry>,
    listState: LazyListState,
    rows: List<MessageListEntry>?,
    onJump: (MessageIndexEntry) -> Unit,
) {
    val indexListState = rememberLazyListState()
    val currentIndex by remember(entries, listState, rows) {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            entries.currentSection(if (rows == null) first else rows.getOrNull(first)?.messageIndex ?: -1)
        }
    }
    val currentId = entries.getOrNull(currentIndex)?.id
    Box(Modifier.fillMaxSize()) {
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.msg_index_no_messages),
                style = MaterialTheme.typography.bodyLarge,
                color = LocalChatColors.current.placeholder,
                modifier = Modifier.align(Alignment.Center).padding(Space.Inline),
            )
        } else {
            LaunchedEffect(currentId, entries) {
                if (currentIndex >= 0) indexListState.scrollToItem(currentIndex)
            }
            LazyColumn(
                state = indexListState,
                contentPadding = PaddingValues(vertical = IndexEdgePadding),
                modifier = Modifier.fillMaxSize().fadeOutlineEdges(),
            ) {
                items(items = entries, key = { it.id }) { entry ->
                    MessageIndexRow(entry, entry.id == currentId, onClick = { onJump(entry) })
                }
            }
        }
    }
}

/** Fade just the list pixels so the panel surface and wallpaper show through. */
private fun Modifier.fadeOutlineEdges(): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val edgeFraction = (IndexFadeHeight.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(0.5f)
    val mask = Brush.verticalGradient(
        0f to Color.Transparent,
        edgeFraction to Color.Black,
        (1f - edgeFraction) to Color.Black,
        1f to Color.Transparent,
    )
    onDrawWithContent {
        drawContent()
        drawRect(mask, blendMode = BlendMode.DstIn)
    }
}

/**
 * 索引的一行。
 *
 * 节奏与会话抽屉的行一致：[com.simplechat.app.ui.common.Space.Row]；Simple 用 [SoftShape]，
 * Liquid 按 INDEX 外圆角减行内缩计算同心圆角。当前条垫
 * [com.simplechat.app.ui.theme.ChatColors.fieldBackground]。**只放正文截断**，
 * 不带时间（§34.3）。
 */
@Composable
private fun MessageIndexRow(
    entry: MessageIndexEntry,
    current: Boolean,
    onClick: () -> Unit,
) {
    val rowShape = if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        RoundedCornerShape(CornerGeometry.insetRadius(SurfaceRole.INDEX.cornerDp.dp, Space.Gap))
    } else SoftShape
    Box(
        modifier = Modifier
            .padding(horizontal = Space.Gap)
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (current) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f) else Color.Transparent)
            .semantics { selected = current }
            .simpleRowClick(MaterialTheme.colorScheme.onSurface, onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Inline, vertical = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = entry.preview,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (entry.favorited) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_star_filled),
                    contentDescription = stringResource(R.string.favorites_added),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}
