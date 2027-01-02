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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.ProgressRing
import com.simplechat.app.ui.common.simpleRowClick
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 输入栏（`InputBar.kt`）的叶子控件：思考档位 / 智能搜索 / 上下文占用 / 发送按钮 /
 * 圆形图标按钮，以及第二行工具栏与「修改输入」标题行的独立小节点。
 *
 * 这些 composable 只依赖显式参数与主题 Local，不读取 [InputBar] 的局部闭包，
 * 因此从主文件抽出后行为与重组范围均保持不变（原先在 `InputBar` 内联读取的状态
 * 仍以参数传入；移到独立节点后只缩小了各自的重组范围）。对外仍保持原可见性：
 * [IconAction] 为 public，其余为 internal（原为文件私有）。
 */

/** 输入栏第二行的统一控件高度。 */
internal val RowButtonSize = 32.dp

// ── Moved verbatim from InputBar.kt (visible for testing / main file) ────────

/**
 * 思考档位入口。
 *
 * 只留**图标 + 箭头**，不带文字 —— 输入栏第二行本来就窄，
 * 图标（Bubble/Brain）已足够表意，箭头单独承担"可展开"的提示。
 *
 * [enabled] 表示思考已开启；[expanded] 表示面板正在展开 ——
 * 两者独立，因为「面板打开」和「思考已开启」是两件事。
 */
@Composable
internal fun ThinkingToggle(
    enabled: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    // 未开启也画**黑**（原来是灰的），与 ⊕ / 发送键统一
    val content = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .clip(PillShape)
            .background(if (enabled) colors.capsuleSelected else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (enabled) MaterialTheme.colorScheme.primary else colors.outline,
                shape = PillShape,
            )
            .simpleRowClick(content, onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_sparkles),
            contentDescription = stringResource(R.string.input_thinking),
            tint = content,
            modifier = Modifier.size(17.dp),
        )
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_chevron_down),
            contentDescription = null,
            tint = content,
            // 展开时箭头翻转，给出明确的方向反馈
            modifier = Modifier
                .size(14.dp)
                .rotate(if (expanded) 180f else 0f),
        )
    }
}

/**
 * 智能搜索入口。
 *
 * 与 [ThinkingToggle] 同一套视觉（同高、同圆角、同激活样式），
 * 但**没有箭头**：它是个开关，不是面板入口 —— 点了就开/关，没有下一层。
 *
 * 开启态用「淡底 + 品牌色描边 + 品牌色图标」，与旁边的思考档位一致；
 * 关闭态用描边 + 黑色图标，与 ⊕ / 发送键一致。
 */
@Composable
internal fun WebSearchToggle(enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    val content = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    val label = stringResource(R.string.web_search)

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .clip(PillShape)
            .background(if (enabled) colors.capsuleSelected else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (enabled) MaterialTheme.colorScheme.primary else colors.outline,
                shape = PillShape,
            )
            .simpleRowClick(content, onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
                stateDescription = if (enabled) {
                    Res.get(R.string.web_search_on)
                } else {
                    Res.get(R.string.web_search_off)
                }
            }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = AppIcons.Globe,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(17.dp),
        )
    }
}

/**
 * 上下文占用入口：圆环 + 长度（如 `12k`）。
 *
 * 颜色按占用分三档，让"该压缩了"在**不点开面板**的情况下也看得见：
 * 常规 / 接近阈值（≥70%）/ 逼近上限（≥90%）。
 *
 * 压缩生效时环上会出现一个品牌色的小标，提示"发出去的和本地看到的不一样"。
 */
@Composable
internal fun ContextMeterPill(
    stats: ContextStats,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val accent = when {
        stats.ratio >= stats.dangerRatio -> colors.danger
        stats.ratio >= stats.warningRatio -> colors.warning
        else -> MaterialTheme.colorScheme.primary
    }
    val content = when {
        expanded -> MaterialTheme.colorScheme.primary
        // 接近阈值 / 逼近上限：数字跟着变色。这个信号只留在环上太容易被忽略
        stats.ratio >= stats.warningRatio -> accent
        // 常规态也画**黑**（原来是灰的），与旁边几个按钮统一
        else -> MaterialTheme.colorScheme.onSurface
    }
    val contextUsageLabel = stringResource(R.string.stats_context_usage)

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .clip(PillShape)
            .background(if (expanded) colors.capsuleSelected else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (expanded) MaterialTheme.colorScheme.primary else colors.outline,
                shape = PillShape,
            )
            .simpleRowClick(content, onClick)
            .semantics {
                contentDescription = contextUsageLabel
                role = Role.Button
            }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ProgressRing(
            progress = stats.ratio,
            color = accent,
            trackColor = colors.outline,
            size = 15.dp,
            strokeWidth = 2.dp,
        )
        Text(
            text = TokenEstimate.format(stats.usedTokens),
            style = MaterialTheme.typography.labelMedium,
            color = content,
        )
        if (stats.hasCompaction) {
            // 一个极小的小圆点：说明"上下文已被压缩过"
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/**
 * 发送按钮。三态：
 * - 空闲且无内容：浅灰，不可点
 * - 有内容：品牌蓝实心，向上箭头
 * - 流式中：品牌蓝实心，停止方块
 */
@Composable
internal fun SendButton(
    streaming: Boolean,
    large: Boolean,
    imageMode: Boolean,
    editAndSend: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val background = if (enabled) MaterialTheme.colorScheme.primary else colors.fieldBackground
    val content = if (enabled) Color.White else colors.placeholder

    Box(
        modifier = Modifier
            .size(if (large) 36.dp else RowButtonSize)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (streaming) AppIcons.Stop else ImageVector.vectorResource(R.drawable.ic_lucide_arrow_up),
            contentDescription = stringResource(when {
                streaming -> R.string.input_stop
                imageMode -> R.string.image_generate_action
                editAndSend -> R.string.msg_edit_and_send
                else -> R.string.input_send
            }),
            tint = content,
            modifier = Modifier.size(if (streaming) 16.dp else 19.dp),
        )
    }
}

/** 无背景的圆形图标按钮，48dp 触控目标。等价于 [IconCircleButton] 的大尺寸预设。 */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    modifier: Modifier = Modifier,
) {
    IconCircleButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        size = 48.dp,
        iconSize = 24.dp,
        tint = tint,
    )
}

// ── Leaf nodes extracted from the InputBar toolbar/editor (closure-free) ─────

/**
 * 「修改输入」标题行：左侧标题 + 右侧圆形取消按钮。
 *
 * 从 `InputBar` 主体抽出：只依赖标题、图片模式与取消回调，不接触输入栏其余状态。
 */
@Composable
internal fun ComposerEditingHeader(
    editingLabel: String,
    imageMode: Boolean,
    onCancelEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            editingLabel,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
        )
        IconCircleButton(
            icon = AppIcons.Close,
            contentDescription = stringResource(if (imageMode) R.string.image_exit_mode else R.string.input_cancel_edit),
            onClick = onCancelEdit,
            size = 26.dp,
            iconSize = 14.dp,
            tint = colors.processText,
        )
    }
}

/**
 * 输入栏第二行的「对话设置」入口（⚙）。
 *
 * 激活时淡底 + 品牌色描边 + 品牌色图标；未激活也画黑（与 ⊕ / 发送键统一）。
 */
@Composable
internal fun SettingsToolbarButton(
    settingsPanelOpen: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    IconCircleButton(
        icon = ImageVector.vectorResource(R.drawable.ic_lucide_settings),
        contentDescription = stringResource(R.string.input_settings),
        onClick = onClick,
        size = RowButtonSize,
        iconSize = 18.dp,
        background = if (settingsPanelOpen) colors.capsuleSelected else null,
        tint = if (settingsPanelOpen) {
            MaterialTheme.colorScheme.primary
        } else {
            // 未激活也画**黑**（原来是灰的）—— 与 ⊕ / 发送键统一，对齐官方
            MaterialTheme.colorScheme.onSurface
        },
        /*
         * 描边**常驻**，激活时换成品牌色。
         *
         * 官方那套激活样式是「淡底 + 同色描边 + 同色内容」；
         * 原来激活态把描边去掉只铺底，在并排的几个按钮里会显得"矮一层"。
         */
        outlined = true,
        outlineColor = if (settingsPanelOpen) {
            MaterialTheme.colorScheme.primary
        } else {
            null
        },
    )
}

/**
 * 输入栏第二行的附件入口（⊕；GPT 风格下是 +，展开时旋转 45° 成 ✕）。
 *
 * 是否显示（`canShowAttachmentEntry(canAttach, editingUserMessage) || gpt`）仍由
 * 调用方判断；本节点只负责外观与点击。
 */
@Composable
internal fun AttachToolbarButton(
    gpt: Boolean,
    attachPanelOpen: Boolean,
    onClick: () -> Unit,
    /** Concise edit reuses the classic 32dp row but keeps the plain plus icon. */
    compact: Boolean = false,
) {
    val spin by animateFloatAsState(
        targetValue = if (attachPanelOpen) 45f else 0f,
        animationSpec = tween(200, easing = MotionEasing),
        label = "attachSpin",
    )
    val icon = ImageVector.vectorResource(
        if (gpt || compact) R.drawable.ic_lucide_plus else R.drawable.ic_lucide_circle_plus,
    )
    val label = stringResource(when {
        attachPanelOpen -> R.string.input_attach_collapse
        gpt && !compact -> R.string.input_tools
        else -> R.string.input_attach_add
    })
    Box(
        Modifier.size(if (gpt && !compact) 44.dp else RowButtonSize)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(24.dp).rotate(spin),
            tint = MaterialTheme.colorScheme.onSurface)
    }
}
