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
fun ConversationSettingsPanelContent(
    settings: ConversationSettings,
    onSettingsChange: (ConversationSettings) -> Unit,
    presets: List<Preset>,
    /** 当前会话 id；未落库的新对话为 null。 */
    conversationId: String?,
    /** 当前标题。**从库来**（见 `ChatViewModel.observeTitle`），不是本地副本。 */
    title: String,
    /** 改名回调；未落库的新对话传 null（还没有会话可改）。 */
    onTitleChange: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    /** 有会话可导出时为非空；未落库的新对话传 null。 */
    onWallpaperClick: (() -> Unit)? = null,
    onExportMarkdown: (() -> Unit)? = null,
    onExportJson: (() -> Unit)? = null,
    exportHint: String? = null,
    officialPro: Boolean = false,
    memoryEnabled: Boolean? = null,
    memoryToggleEnabled: Boolean = true,
    /** 记忆不可用的简短原因（全局关闭 / 契约冻结为否 / 契约损坏）；可用或加载中为 null。 */
    memoryUnavailableReason: MemoryUnavailableReason? = null,
    /** 损坏契约时“重建工具契约”按钮是否可点（只在 reason 为 CONTRACT_INVALID 时显示按钮）。 */
    memoryRepairEnabled: Boolean = false,
    onRebuildContract: (() -> Unit)? = null,
    onMemoryChange: (Boolean) -> Unit = {},
) {
    val colors = LocalChatColors.current
    // 提示词预览展开/导出菜单开关归纯 Kotlin `InputPanelUiStateMachine` 所有（原 Rust `chat_ui::input_panel_ui_state`）。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val promptPreviewExpanded = panelUi.promptPreviewExpanded
    val exportMenuOpen = panelUi.exportMenuOpen

    Column(modifier = modifier.fillMaxWidth()) {

        /*
         * ── ⓪ 对话名称 ────────────────────────────────────
         *
         * 放在**最上面**：它是这个面板里唯一"改完立刻在别处看得见"的项
         * （顶栏 + 抽屉），而下面的系统提示词、预设都只影响下一轮请求。
         *
         * 到这里为止，标题一共有**四种**确定方式：抽屉里重命名、AI 用 flash
         * 档起名、这个框、以及**「新对话」的待用标题**（发出第一条消息之前
         * 就起好的名，见 §35）。前三者都只写库、界面统一由 `observeTitle` 回流；
         * 待用标题是例外 —— 那时库里还没有行，内存里这份就是唯一的真相。
         */
        if (onTitleChange != null) {
            NameField(
                conversationId = conversationId,
                title = title,
                onTitleChange = onTitleChange,
            )
            Spacer(Modifier.size(12.dp))
        }

        if (memoryEnabled != null) {
            PanelSectionTitle(stringResource(R.string.input_conversation_memory))
            Spacer(Modifier.size(8.dp))
            val memoryLabel = stringResource(R.string.input_conversation_memory_toggle)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    memoryLabel,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    // 不可操作（全局关 / 契约冻结为否 / 契约损坏 / 加载中）时与开关一起置灰。
                    color = if (memoryToggleEnabled) MaterialTheme.colorScheme.onSurface else colors.placeholder,
                )
                AppSwitch(
                    checked = memoryEnabled,
                    onCheckedChange = onMemoryChange,
                    enabled = memoryToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = memoryLabel },
                )
            }
            Spacer(Modifier.size(4.dp))
            // 不可用时用一行短原因替代通用说明（少说话，但不留“可拨却无效”的假开关）。
            val memoryHint = when (memoryUnavailableReason) {
                MemoryUnavailableReason.GLOBAL_OFF -> stringResource(R.string.memory_unavailable_global_off)
                MemoryUnavailableReason.CONTRACT_DENIED -> stringResource(R.string.memory_unavailable_contract_denied)
                MemoryUnavailableReason.CONTRACT_INVALID -> stringResource(R.string.tool_contract_invalid_short)
                null -> stringResource(R.string.input_conversation_memory_hint)
            }
            Text(memoryHint, style = MaterialTheme.typography.labelSmall, color = colors.placeholder)
            if (memoryUnavailableReason == MemoryUnavailableReason.CONTRACT_INVALID && onRebuildContract != null) {
                Spacer(Modifier.size(8.dp))
                CapsuleButton(
                    text = stringResource(R.string.tool_contract_rebuild),
                    leadingIcon = AppIcons.Refresh,
                    enabled = memoryRepairEnabled,
                    onClick = onRebuildContract,
                )
            }
            Spacer(Modifier.size(12.dp))
        }

        /*
         * 对话模式切换**暂时撤下**：扮演模式是远期功能，现在把两个选项
         * 并列摆出来，等于让用户在两件当前不等价的事情之间做选择。
         * 默认创作模式，`ConversationMode` 与 `SegmentedSwitch` 都保留给以后。
         */

        // ── ① 系统提示词 ──────────────────────────────────
        PanelSectionTitle(
            text = stringResource(R.string.input_system_prompt),
            trailing = {
                Text(
                    text = stringResource(
                        R.string.input_preset_count,
                        settings.enabledPresetIds.size,
                        presets.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            },
        )

        Spacer(Modifier.size(8.dp))

        // 预设：可多选、按序拼接（扮演模式下每张预设即一个角色）
        presets.forEach { preset ->
            val enabled = preset.id in settings.enabledPresetIds
            val shape = panelItemShape()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .then(if (enabled) Modifier.background(colors.capsuleSelected) else Modifier)
                    .flatRowClick(MaterialTheme.colorScheme.onSurface) {
                        val next = if (enabled) {
                            settings.enabledPresetIds - preset.id
                        } else {
                            settings.enabledPresetIds + preset.id
                        }
                        onSettingsChange(settings.copy(enabledPresetIds = next))
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (enabled) AppIcons.CircleCheck else AppIcons.Circle,
                    contentDescription = null,
                    tint = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = preset.content,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.size(12.dp))

        PanelSectionTitle(text = stringResource(R.string.input_extra_prompt))
        Spacer(Modifier.size(8.dp))

        val fieldShape = panelItemShape()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(fieldShape)
                .background(colors.fieldBackground)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = settings.systemPrompt,
                onValueChange = { onSettingsChange(settings.copy(systemPrompt = it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp, max = 140.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    Box {
                        if (settings.systemPrompt.isEmpty()) {
                            Text(
                                text = stringResource(R.string.input_extra_prompt_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.placeholder,
                            )
                        }
                        inner()
                    }
                },
            )
        }

        // 最终提示词预览：创作工具最怕黑盒，必须能一眼看到实际发出去的内容
        Spacer(Modifier.size(10.dp))
        val composed = settings.composedSystemPrompt(presets)
        Row(
            modifier = Modifier
                .clip(PillShape)
                .flatRowClick(MaterialTheme.colorScheme.primary) { panelUi.togglePromptPreview() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (composed.isBlank()) {
                    stringResource(R.string.input_prompt_empty)
                } else {
                    stringResource(R.string.input_prompt_preview)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Icon(
                imageVector = if (promptPreviewExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }

        AnimatedVisibility(visible = promptPreviewExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(panelItemShape())
                    .background(colors.fieldBackground)
                    .padding(12.dp),
            ) {
                Text(
                    text = composed.ifBlank { stringResource(R.string.input_prompt_blank) },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.processText,
                )
            }
        }

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(16.dp))

        // ── ③ 采样参数 ────────────────────────────────────
        PanelSectionTitle(text = stringResource(R.string.input_sampling))

        Spacer(Modifier.size(8.dp))

        ParamSlider(
            label = stringResource(R.string.input_param_temperature),
            valueText = formatFloat(settings.temperature),
            value = settings.temperature,
            range = 0f..2f,
            enabled = !settings.thinkingEnabled,
            disabledHint = stringResource(R.string.input_param_temp_disabled),
            onValueChange = { onSettingsChange(settings.copy(temperature = it)) },
        )

        ParamSlider(
            label = "top_p",
            valueText = formatFloat(settings.topP),
            value = settings.topP,
            range = if (officialPro) 0.01f..1f else 0.95f..1f,
            enabled = if (officialPro) !settings.thinkingEnabled else settings.thinkingEnabled,
            disabledHint = stringResource(if (officialPro) R.string.pro_top_p_hint else R.string.input_param_top_p_disabled),
            onValueChange = { onSettingsChange(settings.copy(topP = it)) },
        )

        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.input_conversation_wallpaper), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (onWallpaperClick == null) R.string.input_conversation_wallpaper_unsaved else R.string.input_conversation_wallpaper_hint),
                    style = MaterialTheme.typography.labelSmall, color = colors.placeholder,
                )
            }
            if (onWallpaperClick != null) CapsuleButton(
                text = stringResource(R.string.input_conversation_wallpaper_edit),
                leadingIcon = AppIcons.Image,
                onClick = onWallpaperClick,
            )
        }

        // ── 导出当前对话 ──────────────────────────────────
        Spacer(Modifier.size(16.dp))
        PanelDivider()
        Spacer(Modifier.size(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.input_export_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (onExportMarkdown != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        colors.placeholder
                    },
                )
                Text(
                    text = exportHint ?: stringResource(R.string.input_export_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.placeholder,
                )
            }
            if (onExportMarkdown != null) {
                // 两种导出服务两种用途，用菜单分开（见仓库里 exportConversationMarkdown 的注释）
                Box {
                    CapsuleButton(
                        text = stringResource(R.string.input_export),
                        leadingIcon = AppIcons.Download,
                        onClick = { panelUi.setExportMenuOpen(true) },
                    )
                    AppMenu(
                        expanded = exportMenuOpen,
                        onDismissRequest = { panelUi.setExportMenuOpen(false) },
                    ) {
                        AppMenuItem(stringResource(R.string.input_export_markdown), AppIcons.Feather) {
                            panelUi.setExportMenuOpen(false)
                            onExportMarkdown()
                        }
                        AppMenuItem(stringResource(R.string.input_export_json), AppIcons.Database) {
                            panelUi.setExportMenuOpen(false)
                            onExportJson?.invoke()
                        }
                    }
                }
            }
        }
    }
}


/** 带条件说明的参数滑块。禁用时会明确写出原因，而不是只置灰。 */
@Composable
internal fun ParamSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    disabledHint: String,
    onValueChange: (Float) -> Unit,
) {
    val colors = LocalChatColors.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else colors.placeholder,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) MaterialTheme.colorScheme.primary else colors.placeholder,
            )
        }

        AppSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = enabled,
        )

        if (!enabled) {
            Text(
                text = disabledHint,
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(8.dp))
        }
    }
}


internal fun formatFloat(value: Float): String =
    ((value * 100f).roundToInt() / 100f).toString()
