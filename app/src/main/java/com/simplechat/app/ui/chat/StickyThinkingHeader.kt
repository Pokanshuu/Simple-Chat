package com.simplechat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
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
 * 吸附在消息区顶部的「已思考」条（docs/47 §47.8）。
 *
 * 展开态的思考块可以有几屏高：往下读正文时，标题行早就滚出屏幕顶部了，
 * 想收起只能一路往回滚 —— 这里把它复制一份吸附在顶部，点一下就地折叠。
 *
 * 出现条件（全部满足）：
 * - 当前第一条可见消息的顶边已经滚出视口 [StickyHeaderRevealDistance] 以上
 *   （标题行本身已经看不见，吸附条才不会和它重复出现）；
 * - 这条是**已生成完**的 AI 回复（流式期间标题不可点，吸附折叠没有意义）；
 * - 它确实有思考内容（OpenAI 的 reasoning 或时间线里的 Thinking 块）；
 * - 思考面板当前是**展开**状态（折叠状态下标题本来就是一行，不需要吸附）。
 *
 * 状态只在 `derivedStateOf` 里读列表滚动位置，重绘范围限于这一个胶囊。
 */
@Composable
internal fun StickyThinkingHeader(
    listState: LazyListState,
    rows: List<MessageListEntry>,
    policy: ThinkingDisplaySettings,
    overrides: Map<String, Boolean>,
    onCollapse: (UiMessage) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalChatColors.current
    val thresholdPx = with(LocalDensity.current) { StickyHeaderRevealDistance.toPx() }
    val stickyMessage = remember(listState, rows, policy, overrides, thresholdPx, enabled) {
        derivedStateOf {
            if (!enabled) return@derivedStateOf null
            if (listState.firstVisibleItemScrollOffset <= thresholdPx) return@derivedStateOf null
            val message = rows.getOrNull(listState.firstVisibleItemIndex)?.message
                ?: return@derivedStateOf null
            if (message.role != MessageRole.ASSISTANT || message.streaming) return@derivedStateOf null
            val hasThinking = message.hasReasoning || message.timeline.any { it is ReplyBlock.Thinking }
            if (!hasThinking) return@derivedStateOf null
            val expanded = resolveThinkingExpanded(
                override = overrides[message.id],
                reasoningStreaming = false,
                policy = policy,
            )
            if (!expanded) return@derivedStateOf null
            message
        }
    }
    val message = stickyMessage.value ?: return
    val label = thinkingLabel(running = false, seconds = message.reasoningSeconds)
    val collapseLabel = stringResource(R.string.process_collapse)

    Row(
        modifier = modifier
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

/**
 * 消息顶边滚出视口多少之后才吸附。
 *
 * 小于这个距离时标题行多半还看得见：两条「已思考」同屏会让人以为思考被复制了一遍。
 */
private val StickyHeaderRevealDistance = 40.dp
