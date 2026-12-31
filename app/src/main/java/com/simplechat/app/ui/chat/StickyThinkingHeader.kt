package com.simplechat.app.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.resolveThinkingExpanded
import com.simplechat.app.net.ReplyBlock
import com.simplechat.app.ui.common.Space

/**
 * 思考块滚到顶部后吸附的「已思考」标题条（docs/47 §47.8）。
 *
 * 视觉对齐官方 App：**纯文字标题条**吸在消息区顶部，不套胶囊底/边框，也不盖任何
 * 实色/渐变遮罩 —— 那层遮罩会把聊天壁纸糊掉。
 *
 * 内容是"从标题条下面被裁掉"的，而不是被一层颜色盖住：
 * 本组件通过 [onClipInsetChange] 告诉 `MessageList` 当前要裁掉多少顶部高度
 * （标题条高度 × 渐显透明度），列表在自己的绘制层里 `clipRect` 掉这段
 * —— 壁纸/页面底色原样透出来，标题文字就落在壁纸上看；
 * 内容滚到裁切线处自然消失（官方也是这样的硬切，而不是白雾渐变）。
 *
 * 吸附时长 = 思考内容实际长度：标题行滑出顶部时渐显，思考内容快结束时整体淡出，
 * 裁切高度跟着淡出一起收，读正文时已经没有任何遮挡。
 */
@Composable
internal fun StickyThinkingHeader(
    rows: List<MessageListEntry>,
    thinkingBounds: Map<String, Rect>,
    /** 消息区（列表视口）顶边在窗口坐标里的 y。 */
    viewportTop: Float,
    /**
     * Lazy read of the first visible message id. Kept as a lambda so the large
     * message-area composition does not subscribe to `firstVisibleItemIndex`;
     * only this small sticky header recomposes at row boundaries.
     */
    firstVisibleMessageId: () -> String?,
    policy: ThinkingDisplaySettings,
    overrides: Map<String, Boolean>,
    onCollapse: (UiMessage) -> Unit,
    /** 需要从消息列表顶部裁掉的高度（px）：标题条高度 × 透明度。 */
    onClipInsetChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** 读取放在本组件内（调用方可传 lambda），避免外层大页面因手势开关状态重组。 */
    enabled: () -> Boolean = { true },
) {
    val density = LocalDensity.current
    val headerHeightPx = with(density) { StickyHeaderHeight.toPx() }
    val fadeInPx = with(density) { 18.dp.toPx() }
    val fadeOutPx = with(density) { 56.dp.toPx() }

    val message = rows.firstOrNull { it.message.id == firstVisibleMessageId() }?.message
    val bounds = message?.let { thinkingBounds[it.id] }
    val thinkingBlock = message != null && bounds != null &&
        message.role == MessageRole.ASSISTANT && !message.streaming &&
        (message.hasReasoning || message.timeline.any { it is ReplyBlock.Thinking }) &&
        resolveThinkingExpanded(
            override = overrides[message.id],
            reasoningStreaming = false,
            policy = policy,
        )

    /*
     * 连续透明度：标题行从视口顶滑出去时渐显；思考内容（面板底部）滑到标题条底部附近时渐隐。
     *
     * 直接算，不要包 derivedStateOf：bounds/viewportTop 都是普通值，derivedStateOf 里
     * 没有可跟踪的 State 读取，算过一次就会被永久缓存成 0（实测踩过这个坑）。
     */
    val alpha = if (!enabled() || !thinkingBlock || bounds == null) {
        0f
    } else {
        val enter = ((viewportTop - bounds.top) / fadeInPx).coerceIn(0f, 1f)
        val leave = ((bounds.bottom - (viewportTop + headerHeightPx)) / fadeOutPx).coerceIn(0f, 1f)
        minOf(enter, leave)
    }
    SideEffect { onClipInsetChange(headerHeightPx * alpha) }

    if (alpha <= 0.01f || message == null) return
    val label = thinkingLabel(running = false, seconds = message.reasoningSeconds)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = StickyHeaderHeight)
            .alpha(alpha)
            .padding(start = Space.Screen, end = Space.Gap),
    ) {
        ThinkingHeader(
            label = label,
            expanded = true,
            enabled = true,
            onToggle = { onCollapse(message) },
            modifier = Modifier.heightIn(min = StickyHeaderHeight),
        )
    }
}

/** 吸附标题条的行高：与消息里那行标题一致（32dp 内容 + 上下各 4dp 内边距）。 */
private val StickyHeaderHeight = 40.dp
