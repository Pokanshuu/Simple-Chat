package com.simplechat.app.ui.chat

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.runtime.rememberUpdatedState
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
fun ThinkingPanelContent(
    settings: ConversationSettings,
    onSettingsChange: (ConversationSettings) -> Unit,
    models: List<ModelInfo>,
    onRefreshModels: () -> Unit,
    refreshing: Boolean = false,
    hint: String? = null,
    /** 当前通道是否支持智能搜索；不支持时不显示这一项。 */
    showWebSearch: Boolean = false,
    webSearchEnabled: Boolean = false,
    onToggleWebSearch: () -> Unit = {},
    modifier: Modifier = Modifier,
    supportsExplicitThinkingOff: Boolean = false,
    automaticWebSearch: Boolean = false,
    onConfigureApi: (() -> Unit)? = null,
    /** 损坏 / 不支持的契约：在面板顶部显示状态与“重建工具契约”出口（G12）。 */
    contractInvalid: Boolean = false,
    contractRebuildEnabled: Boolean = true,
    onRebuildContract: () -> Unit = {},
) {
    val colors = LocalChatColors.current
    val minimumRequiredEffort = settings.model.minimumRequiredEffort()
    val availableLevels = ReasoningLevel.forModel(settings.model)
    val levels = if (minimumRequiredEffort != null) availableLevels.filter { it.enabled }.ifEmpty {
        ReasoningLevel.entries.filter { it.apiValue == minimumRequiredEffort }.ifEmpty { availableLevels }
    } else availableLevels
    val selectedLevel = if (settings.reasoningLevel in levels) settings.reasoningLevel else {
        val effort = settings.model.resolveReasoningEffort(settings.reasoningLevel.apiValue) ?: minimumRequiredEffort
        levels.firstOrNull { it.apiValue == effort } ?: levels.first()
    }
    val selectedTick = levels.indexOf(selectedLevel)
    val defaultLabel = stringResource(R.string.reasoning_default)
    val labels = levels.map { level ->
        val usesDefault = level == ReasoningLevel.OFF && !supportsExplicitThinkingOff && settings.model.effortLevels?.none {
            it in com.simplechat.app.net.ReasoningWire.offLevels
        } == true
        if (usesDefault) defaultLabel else level.label
    }
    val supportsThinking = settings.model.supportsThinking

    Column(modifier = modifier.fillMaxWidth()) {

        /*
         * ── 工具契约修复（G12）────────────────────────────
         *
         * 仅在持久化快照损坏 / 版本不认识时出现（legacy 与合法快照不占位、不加解释）：
         * 说明哪些能力已因 fail-closed 停用，并提供“重建工具契约”——按当前模型/设置
         * 重新冻结并写库（Rust agent_session_plan）。联网是 live，不受契约损坏影响。
         */
        if (contractInvalid) {
            PanelSectionTitle(text = stringResource(R.string.tool_contract_section))
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.tool_contract_invalid),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(8.dp))
            CapsuleButton(
                text = stringResource(R.string.tool_contract_rebuild),
                leadingIcon = AppIcons.Refresh,
                enabled = contractRebuildEnabled,
                onClick = onRebuildContract,
            )
            Spacer(Modifier.size(16.dp))
            PanelDivider()
            Spacer(Modifier.size(16.dp))
        }

        /*
         * ── 智能搜索 ──────────────────────────────────────
         *
         * 放在**最前面**：它是这一轮"要不要联网"的开关，与下面的思考档位同属
         * "这一条消息怎么生成"。原先它在输入栏上是个独立图标，和思考入口并排时
         * 两个都是"打开面板"的形状，功能却不同类 —— 收进同一个面板后语义就清楚了。
         */
        if (showWebSearch) {
            PanelSectionTitle(text = stringResource(R.string.web_search))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .flatRowClick(
                        MaterialTheme.colorScheme.onSurface,
                        // 联网是 live 控制：仅自动搜索时不可拨；会话冻结快照不再禁用。
                        enabled = !automaticWebSearch,
                        onClick = onToggleWebSearch,
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.web_search),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                // 全应用同一个 AppSwitch —— 别在这里用 M3 的 Switch（52dp，比行标题还大）
                AppSwitch(
                    checked = automaticWebSearch || webSearchEnabled,
                    enabled = !automaticWebSearch,
                    onCheckedChange = { onToggleWebSearch() },
                )
            }
            Spacer(Modifier.size(12.dp))
        }

        // ── 思考档位 ──────────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.input_thinking),
            trailing = {
                Text(
                    text = if (supportsThinking) labels[selectedTick] else stringResource(R.string.input_model_unsupported),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (supportsThinking) MaterialTheme.colorScheme.primary else colors.placeholder,
                )
            },
        )

        Spacer(Modifier.size(4.dp))

        // 与「字体大小」页用**同一个** AppSlider：正圆指示器、按压缩放、点击可跳档
        if (levels.size > 1) AppSlider(
            value = selectedTick.toFloat(),
            onValueChange = { raw ->
                onSettingsChange(
                    settings.copy(
                        reasoningLevel = levels[raw.roundToInt().coerceIn(levels.indices)],
                    ),
                )
            },
            valueRange = 0f..levels.lastIndex.toFloat(),
            intervals = (levels.size - 1).coerceAtLeast(0),
            enabled = supportsThinking,
            // 文案交给滑块自己排，中心才会和刻度严格对齐
            tickLabels = labels,
            selectedTick = selectedTick,
        )

        Spacer(Modifier.size(8.dp))

        Text(
            text = when {
                !supportsThinking -> stringResource(R.string.input_thinking_unsupported)
                minimumRequiredEffort != null -> stringResource(R.string.input_thinking_minimum)
                else -> stringResource(R.string.input_thinking_hint)
            },
            style = MaterialTheme.typography.labelSmall,
            color = colors.placeholder,
        )

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── 模型列表 ──────────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.label_model),
            trailing = {
                CapsuleButton(
                    text = if (refreshing) stringResource(R.string.models_refreshing) else stringResource(R.string.models_refresh),
                    leadingIcon = AppIcons.Refresh,
                    enabled = !refreshing,
                    onClick = onRefreshModels,
                )
            },
        )

        hint?.let {
            Spacer(Modifier.size(6.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        }

        Spacer(Modifier.size(8.dp))

        if (models.isEmpty()) {
            Text(
                text = stringResource(R.string.models_empty),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        } else {
            models.forEach { model ->
                ModelRow(
                    model = model,
                    selected = model.id == settings.model.id,
                    onClick = { onSettingsChange(settings.copy(model = model)) },
                )
            }
        }
        if (onConfigureApi != null) {
            CapsuleButton(stringResource(R.string.input_configure_api), onClick = onConfigureApi,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp))
        }
    }
}


@Composable
internal fun ModelRow(
    model: ModelInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val shape = panelItemShape()
    val tagVision = stringResource(R.string.model_tag_vision)
    val tagThinking = stringResource(R.string.model_tag_thinking)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (selected) Modifier.background(colors.capsuleSelected) else Modifier,
            )
            .flatRowClick(MaterialTheme.colorScheme.onSurface, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(model.id)
                    if (model.supportsVision) append(" · $tagVision")
                    if (model.supportsThinking) append(" · $tagThinking")
                    append(" · ${model.contextWindow / 1000}K")
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = AppIcons.Check,
                contentDescription = stringResource(R.string.model_current),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}


// ══════════════════════════════════════════════════════════
//  面板二：对话统计 + 上下文压缩
// ══════════════════════════════════════════════════════════

/**
 * 统计面板。
 *
 * 所有 token 数都是**本地估算**（`TokenEstimate`），面板里会写明 ——
 * 让用户以为这是精确值，比给个粗略值更糟。
 */
