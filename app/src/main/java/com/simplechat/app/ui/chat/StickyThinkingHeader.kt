package com.simplechat.app.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.resolveThinkingExpanded
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 思考块滚到顶部后吸附的「已思考」条 + 顶部渐变遮罩（docs/47 §47.8）。
 *
 * ### 它跟着什么走
 *
 * 吸附时长 = **思考内容的实际长度**，不是整条消息的长度：
 *
 * - 思考面板标题滚出视口顶部后 → 遮罩 + 胶囊淡入；
 * - 思考内容（面板底部）还压在顶部遮罩区域里 → 保持；
 * - 思考内容整体滑过顶部（面板底部越过遮罩高度）→ **遮罩和胶囊一起淡出**，
 *   用户此时已经读到正文，不该再被一个"已思考"钉住（之前按消息条目的滚动偏移判断，
 *   正文都翻过去好几屏了胶囊还挂着，是这次修掉的 bug）。
 *
 * 面板的窗口坐标由 `MessageList` 里每个思考面板的 `onGloballyPositioned` 上报，
 * 只上报"当前第一条可见消息"的那一个；这里只读取它，不做滚动偏移估算。
 */
@Composable
internal fun StickyThinkingHeader(
    rows: List<MessageListEntry>,
    thinkingBounds: Map<String, Rect>,
    /** 消息区（列表视口）顶边在窗口坐标里的 y。 */
    viewportTop: Float,
    firstVisibleMessageId: String?,
    policy: ThinkingDisplaySettings,
    overrides: Map<String, Boolean>,
    onCollapse: (UiMessage) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalChatColors.current
    val maskHeight = 76.dp
    val maskHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { maskHeight.toPx() }
    // 标题行还露在视口里时不吸附：先看到它从遮罩下面滑出去，再出现"吸住"的副本。
    val revealOffsetPx = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.toPx() }

    val message = rows.firstOrNull { it.message.id == firstVisibleMessageId }?.message
    val bounds = message?.let { thinkingBounds[it.id] }
    val pinned = if (
        enabled && message != null && bounds != null &&
        message.role == MessageRole.ASSISTANT && !message.streaming &&
        (message.hasReasoning || message.timeline.any { it is ReplyBlock.Thinking }) &&
        resolveThinkingExpanded(
            override = overrides[message.id],
            reasoningStreaming = false,
            policy = policy,
        )
    ) {
        bounds.top < viewportTop - revealOffsetPx && bounds.bottom > viewportTop + maskHeightPx
    } else {
        false
    }

    // 淡入淡出：长度变化时遮罩与胶囊一起收，不做硬切。
    val progress by animateFloatAsState(
        targetValue = if (pinned) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "stickyThinkingProgress",
    )

    if (progress <= 0.01f || message == null) return
    val collapseLabel = stringResource(R.string.process_collapse)
    val label = thinkingLabel(running = false, seconds = message.reasoningSeconds)

    Box(modifier = modifier.fillMaxWidth().height(maskHeight)) {
        // 顶部渐变遮罩：内容从遮罩下面淡出，而不是硬生生被一条横线截断。
        Box(
            Modifier
                .fillMaxWidth()
                .height(maskHeight)
                .graphicsLayer { alpha = progress }
                .background(
                    Brush.verticalGradient(
                        0f to colors.pageBackground.copy(alpha = 0.96f),
                        0.55f to colors.pageBackground.copy(alpha = 0.72f),
                        1f to Color.Transparent,
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .padding(start = 16.dp, top = 6.dp)
                .graphicsLayer { alpha = progress }
                .clip(PillShape)
                .background(colors.card)
                .border(1.dp, colors.outline, PillShape)
                .clickable(onClickLabel = collapseLabel, onClick = { onCollapse(message) })
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = AppIcons.Sparkles,
                contentDescription = null,
                tint = colors.processText,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = colors.processText,
            )
            Icon(
                imageVector = AppIcons.ChevronUp,
                contentDescription = collapseLabel,
                tint = colors.processText,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
