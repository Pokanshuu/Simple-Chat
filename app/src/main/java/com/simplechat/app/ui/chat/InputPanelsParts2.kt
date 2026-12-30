package com.simplechat.app.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.Pricing
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.theme.LocalChatColors
import kotlin.math.roundToInt

@Composable
fun ContextPanelContent(
    stats: ContextStats,
    compaction: CompactionEntity?,
    compacting: Boolean,
    onCompact: () -> Unit,
    onCompactWithDetail: (CompactionDetailLevel) -> Unit = { onCompact() },
    onCancelCompact: () -> Unit,
    onClearCompaction: () -> Unit,
    onUpdateSummary: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** 服务端回报的**最近一次**请求用量；没发过请求时为 null。 */
    usage: RequestUsage? = null,
    showUsageCost: Boolean = false,
    compactionStatus: String? = null,
) {
    val colors = LocalChatColors.current
    // 图例展开归纯 Kotlin `InputPanelUiStateMachine` 所有（原 Rust `chat_ui::input_panel_ui_state`，第 38 个注册表）。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val legendExpanded = panelUi.legendExpanded
    val expandLabel = stringResource(R.string.context_legend_expand)
    val collapseLabel = stringResource(R.string.context_legend_collapse)
    val accent = contextUsageAccent(stats)
    // Latest provider-reported hit rate first; cumulative only when a hit was actually reported.
    val cacheRatio = usage?.cacheHitRatio ?: stats.usageCacheHitRatio

    Column(modifier = modifier.fillMaxWidth()) {

        // ── 总览：占用、余量、缓存命中 ─────────────────────
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(panelItemShape())
                .flatRowClick(MaterialTheme.colorScheme.onSurface) { panelUi.toggleLegend() }
                .semantics {
                    contentDescription = if (legendExpanded) collapseLabel else expandLabel
                    stateDescription = if (legendExpanded) collapseLabel else expandLabel
                    role = Role.Button
                }
                .padding(vertical = 3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.stats_context_usage),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.placeholder,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = formatUsagePercent(stats),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = accent,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            R.string.stats_tokens_estimate,
                            TokenEstimate.format(stats.usedTokens),
                            TokenEstimate.format(stats.windowTokens),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (cacheRatio != null) {
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = stringResource(R.string.context_stats_cache_hit),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.placeholder,
                        )
                        Text(
                            text = formatCacheHitRatio(cacheRatio),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (legendExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                    contentDescription = null,
                    tint = if (legendExpanded) MaterialTheme.colorScheme.primary else colors.placeholder,
                    modifier = Modifier.size(18.dp),
                )
            }

            Spacer(Modifier.height(10.dp))

            SegmentedUsageBar(stats)

            if (stats.ratio >= stats.warningRatio) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (stats.usedTokens >= stats.windowTokens) {
                            R.string.context_usage_overflow
                        } else {
                            R.string.context_usage_warning
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (stats.usedTokens >= stats.windowTokens) colors.danger else colors.warning,
                )
            }

            if (stats.compactedTokenSaving > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(
                        R.string.stats_compacted_saving,
                        TokenEstimate.format(stats.compactedTokenSaving),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        AnimatedVisibility(
            visible = legendExpanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(180, easing = MotionEasing)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160, easing = MotionEasing)),
        ) {
            ContextBreakdownDetails(stats)
        }

        if (stats.unknownAttachmentCount > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    R.string.context_unknown_attachments,
                    stats.unknownAttachmentCount,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                modifier = Modifier.padding(start = 2.dp),
            )
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 统计 ──────────────────────────────────────────
        PanelSectionTitle(text = stringResource(R.string.stats_title))

        Spacer(Modifier.size(10.dp))

        StatRow(stringResource(R.string.stats_total_tokens), "${TokenEstimate.format(stats.totalTokens)} tokens")
        StatRow(stringResource(R.string.stats_message_count), stringResource(R.string.stats_messages, stats.messageCount))
        StatRow(
            label = stringResource(R.string.stats_avg_ttft),
            value = stats.avgTtftMs?.let { "$it ms" } ?: "—",
        )
        StatRow(
            label = stringResource(R.string.stats_avg_tps),
            value = stats.avgTps?.let { "${it.roundToInt()} tok/s" } ?: "—",
        )
        StatRow(
            label = stringResource(R.string.stats_total_thinking),
            value = stats.totalThinkingSeconds?.let { stringResource(R.string.stats_seconds, it) } ?: "—",
        )

        /*
         * 缓存命中率：**服务端回报的真实数字**，只代表最近一次请求。
         *
         * 与上面几行的口径不同 —— 那些是本地估算，这一行是服务端说的。所以措辞里
         * 明确写「最近一次」，避免被读成"这条会话的平均值"。
         * 服务端没报缓存字段（部分兼容网关）时整行不出现，不显示假的 0%。
         */
        usage?.cacheHitRatio?.let { ratio ->
            StatRow(
                label = stringResource(R.string.stats_cache_hit),
                value = stringResource(
                    R.string.stats_cache_hit_value,
                    TokenEstimate.format(usage.cacheHitTokens ?: 0),
                    TokenEstimate.format(usage.promptTokens),
                    (ratio * 100).roundToInt(),
                ),
            )
        }

        /*
         * 本会话消耗：服务端回报的 usage 逐轮累加。
         *
         * 口径与上面「最近一次」不同：这里每轮请求的 prompt 都计入（那才是真实计费，
         * 上下文每轮都要重发）。老数据没有 usage，则整块不出现，不显示一堆 0。
         */
        if (stats.usageReplies > 0) {
            StatRow(
                label = stringResource(R.string.stats_usage_requests),
                value = stringResource(R.string.stats_usage_requests_value, stats.usageReplies),
            )
            StatRow(
                label = stringResource(R.string.stats_usage_input),
                value = "${TokenEstimate.format(stats.usagePromptTokens)} tokens",
            )
            StatRow(
                label = stringResource(R.string.stats_usage_output),
                value = "${TokenEstimate.format(stats.usageCompletionTokens)} tokens",
            )
            if (stats.usageCacheHitTokens > 0) {
                StatRow(
                    label = stringResource(R.string.stats_usage_cache_hit),
                    value = "${TokenEstimate.format(stats.usageCacheHitTokens)} tokens",
                )
            }
            if (showUsageCost) {
                StatRow(
                    label = stringResource(R.string.stats_usage_cost),
                    value = Pricing.format(stats.usageCost),
                )
            }
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 压缩 ──────────────────────────────────────────
        CompactionSection(
            compaction = compaction,
            compacting = compacting,
            onCompact = onCompact,
            onCompactWithDetail = onCompactWithDetail,
            onCancelCompact = onCancelCompact,
            onClearCompaction = onClearCompaction,
            onUpdateSummary = onUpdateSummary,
            compactionStatus = compactionStatus,
            autoCompactRemainingTokens = stats.autoCompactRemainingTokens,
            autoCompactThresholdReached = stats.usedTokens >= stats.autoCompactThresholdTokens,
        )
    }
}

/**
 * 分段占用条。
 *
 * 已占用类别按请求顺序排列，灰色预留和空闲空间排在后面。圆环与 `usedTokens`
 * 仍然只看实际占用，不把预留算进去。
 */
@Composable
internal fun SegmentedUsageBar(stats: ContextStats) {
    val colors = LocalChatColors.current
    val segments = stats.segments.filter { it.tokens > 0 }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(PillShape)
                .background(colors.outline),
        ) {
            segments.forEach { segment ->
                val color = contextSegmentColor(segment.kind)
                Box(
                    modifier = Modifier
                        .weight(segment.tokens.toFloat())
                        .fillMaxHeight()
                        .background(color),
                )
            }
        }
    }
}

internal fun formatContextPercent(percent: Float): String = when {
    percent <= 0f -> "0%"
    percent < 0.1f -> "<0.1%"
    percent >= 10f -> "${percent.roundToInt()}%"
    else -> "${(percent * 10f).roundToInt() / 10f}%"
}

@Composable
internal fun StatRow(label: String, value: String) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
