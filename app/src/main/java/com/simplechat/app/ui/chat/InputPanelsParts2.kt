package com.simplechat.app.ui.chat

import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.runtime.CompositionLocalProvider
import com.simplechat.app.ui.theme.LocalBackdropSource
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.CornerGeometry
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.runtime.rememberUpdatedState
import dev.simpleui.android.simpleRowClick
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.GlassForeground
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.simplechat.app.R
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.InputSurfaceBorderAlpha
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.Pricing
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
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
    // 图例展开归 Rust `chat_ui::input_panel_ui_state`（第 38 个注册表）所有。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val legendExpanded = panelUi.legendExpanded
    val expandLabel = stringResource(R.string.context_legend_expand)
    val collapseLabel = stringResource(R.string.context_legend_collapse)

    Column(modifier = modifier.fillMaxWidth()) {

        // ── 占用 ──────────────────────────────────────────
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
            PanelSectionTitle(
                text = stringResource(R.string.stats_context_usage),
                trailing = {
                    Text(
                        text = "${stats.percent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            stats.ratio >= stats.dangerRatio -> colors.danger
                            stats.ratio >= stats.warningRatio -> colors.warning
                            else -> MaterialTheme.colorScheme.primary
                        },
                    )
                },
            )

            Spacer(Modifier.size(8.dp))

            SegmentedUsageBar(stats = stats)

            Spacer(Modifier.size(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.stats_tokens_estimate,
                            TokenEstimate.format(stats.usedTokens),
                            TokenEstimate.format(stats.windowTokens),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                    )

                    if (stats.unknownAttachmentCount > 0) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = stringResource(
                                R.string.context_unknown_attachments,
                                stats.unknownAttachmentCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.placeholder,
                        )
                    }

                    if (stats.ratio >= stats.warningRatio) {
                        Spacer(Modifier.size(4.dp))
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
                        Spacer(Modifier.size(6.dp))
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
                Spacer(Modifier.size(8.dp))
                Icon(
                    imageVector = if (legendExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                    contentDescription = null,
                    tint = if (legendExpanded) MaterialTheme.colorScheme.primary else colors.placeholder,
                    modifier = Modifier
                        .padding(bottom = 1.dp)
                        .size(16.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = legendExpanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(180, easing = MotionEasing)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160, easing = MotionEasing)),
        ) {
            ContextLegend(stats)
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
                Spacer(Modifier.size(4.dp))
                Text(
                    text = stringResource(R.string.stats_usage_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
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
 * 已占用类别按请求顺序排列，灰色预留和空闲空间排在后面。点击整条进度条展开图例；
 * 圆环与 `usedTokens` 仍然只看实际占用，不把预留算进去。
 */

@Composable
internal fun SegmentedUsageBar(
    stats: ContextStats,
) {
    val colors = LocalChatColors.current
    val segments = stats.segments.filter { it.tokens > 0 }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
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


@Composable
internal fun ContextLegend(stats: ContextStats) {
    val colors = LocalChatColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
    ) {
        Text(
            text = stringResource(R.string.context_legend_title),
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )
        Spacer(Modifier.size(4.dp))
        stats.segments.filter { it.tokens > 0 }.forEach { segment ->
            ContextLegendRow(
                segment = segment,
                windowTokens = stats.windowTokens,
            )
        }
    }
}


@Composable
internal fun ContextLegendRow(segment: ContextSegment, windowTokens: Int) {
    val colors = LocalChatColors.current
    val percent = if (windowTokens <= 0) 0f else segment.tokens.toFloat() / windowTokens * 100f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(contextSegmentColor(segment.kind)),
        )
        Spacer(Modifier.size(9.dp))
        Text(
            text = contextSegmentLabel(segment.kind),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = TokenEstimate.format(segment.tokens),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            textAlign = TextAlign.End,
            modifier = Modifier.width(58.dp),
        )
        Text(
            text = formatContextPercent(percent),
            style = MaterialTheme.typography.labelMedium,
            color = if (segment.isUsed) MaterialTheme.colorScheme.onSurface else colors.placeholder,
            textAlign = TextAlign.End,
            modifier = Modifier.width(58.dp),
        )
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
