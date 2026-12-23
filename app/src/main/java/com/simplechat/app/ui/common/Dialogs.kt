package com.simplechat.app.ui.common

import dev.simpleui.android.CornerGeometry
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.dialogBackdropScene
import dev.simpleui.android.LensScene
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SimpleDialogActionButton
import dev.simpleui.android.SimpleDialogDefaults
import dev.simpleui.android.SimpleDialogMotion
import dev.simpleui.android.SimpleDialogTextAction
import dev.simpleui.android.SimpleGlassActionButton
import dev.simpleui.android.SimpleGlassDialogCard
import dev.simpleui.android.SimpleGlassSheetCard
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.liveWindowBackdrop
import dev.simpleui.android.neutralMenuSelectionFill
import dev.simpleui.android.rememberSimpleDialogMotion
import dev.simpleui.android.simpleDialogMotion
import dev.simpleui.android.styledSurface
import androidx.compose.ui.res.stringResource

/*
 * 通用弹窗 / 浮层与动作的通用「轮子」已迁到共享 Simple UI Android 库：
 *   dev.simpleui.android.SimpleDialogs.kt
 *     - SimpleDialogMotion / rememberSimpleDialogMotion / simpleDialogMotion
 *     - SimpleGlassDialogCard / SimpleGlassSheetCard
 *     - SimpleDialogTextAction / SimpleDialogActionButton / SimpleGlassActionButton
 * 本文件只保留 App 的配色、string、背景取样源（dialogBackdropScene /
 * rememberGlassPlate）与 Liquid 底卡内 LocalBackdropSource 的接线。
 */

internal typealias DialogMotion = SimpleDialogMotion

@Composable
internal fun rememberDialogMotion(): DialogMotion = rememberSimpleDialogMotion()

/** Compatibility alias for app call sites / dialogs that used the old name. */
internal fun Modifier.dialogMotion(motion: DialogMotion): Modifier = simpleDialogMotion(motion)

/**
 * 通用文本输入弹窗（重命名 / 编辑等）。
 *
 * Liquid 下卡片走 SurfaceRole.PANEL 实时玻璃、动作按钮走 ControlGlass 按压反馈；
 * Simple 保留原来的实色卡片、布局与原生编辑器。
 */
@Composable
fun AppTextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String = "",
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val panelFill = LocalLiquidSettings.current.fillPercent * .01f
    val backdrop = dialogBackdropScene()
    val plate = rememberGlassPlate()?.scene
    val motion = rememberDialogMotion()
    var value by remember { mutableStateOf(initial) }
    val focusRequester = remember { FocusRequester() }
    val shape = if (liquid) RoundedCornerShape(CornerGeometry.insetRadius(
        AppTheme.tokens.shapes.container, 20.dp,
    )) else PillShape

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        // 见 AiEditDialog 里同一处的注释：不吃掉 inset，imePadding() 才有值
        properties = DialogProperties(decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .then(
                    if (liquid) {
                        // 圆角交给 SurfaceRole.PANEL 的共用 token，不再在外面 clip 一层。
                        Modifier
                            .dialogMotion(motion)
                            .liveWindowBackdrop(backdrop)
                            .styledSurface(colors.card.copy(alpha = panelFill), SurfaceRole.PANEL, backdrop, plate)
                    } else {
                        Modifier.clip(ContainerShape).background(colors.card)
                    },
                )
                .padding(20.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(14.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(
                        colors.fieldBackground,
                    )
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = true,
                    decorationBox = { inner ->
                        Box {
                            if (value.isEmpty() && placeholder.isNotEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.placeholder,
                                )
                            }
                            inner()
                        }
                    },
                )
            }

            Spacer(Modifier.size(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                SimpleDialogTextAction(
                    text = stringResource(R.string.action_cancel),
                    ink = colors.processText,
                    onClick = { motion.run(onDismiss) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.size(8.dp))
                SimpleDialogTextAction(
                    text = stringResource(R.string.action_save),
                    ink = MaterialTheme.colorScheme.primary,
                    onClick = {
                        // 退场期间仍可打字；提交的是按下保存那一刻的内容。
                        val submitted = value
                        motion.run { onConfirm(submitted) }
                    },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/** 通用确认弹窗（删除等破坏性操作）。Liquid 下卡片玻璃化，按钮按住才变玻璃，危险色不变。 */
@Composable
fun AppConfirmDialog(
    title: String,
    message: String? = null,
    confirmText: String,
    secondaryText: String? = null,
    tertiaryText: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onSecondary: (() -> Unit)? = null,
    onTertiary: (() -> Unit)? = null,
    destructive: Boolean = false,
    showCancel: Boolean = true,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val panelFill = LocalLiquidSettings.current.fillPercent * .01f
    val backdrop = dialogBackdropScene()
    val plate = rememberGlassPlate()?.scene
    val motion = rememberDialogMotion()
    val confirmContainer = if (destructive) colors.danger else MaterialTheme.colorScheme.primary
    Dialog(onDismissRequest = { motion.run(onDismiss) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (liquid) {
                        // 圆角交给 SurfaceRole.PANEL 的共用 token，不再在外面 clip 一层。
                        Modifier
                            .dialogMotion(motion)
                            .liveWindowBackdrop(backdrop)
                            .styledSurface(colors.card.copy(alpha = panelFill), SurfaceRole.PANEL, backdrop, plate)
                    } else {
                        Modifier.clip(ContainerShape).background(colors.card)
                    },
                )
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            message?.let {
                Spacer(Modifier.size(8.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.placeholder,
                )
            }

            Spacer(Modifier.size(20.dp))

            SimpleDialogActionButton(
                text = confirmText,
                textColor = Color.White,
                onClick = { motion.run(onConfirm) },
                enabled = !motion.closing,
                backdrop = plate ?: backdrop,
                container = confirmContainer,
                style = MaterialTheme.typography.titleSmall,
            )

            val secondary = onSecondary
            if (secondaryText != null && secondary != null) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = secondaryText,
                    textColor = colors.danger,
                    onClick = { motion.run(secondary) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            val tertiary = onTertiary
            if (tertiaryText != null && tertiary != null) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = tertiaryText,
                    textColor = colors.danger,
                    onClick = { motion.run(tertiary) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            if (showCancel) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    onClick = { motion.run(onDismiss) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

@Composable
internal fun DialogTextAction(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    backdrop: LensScene? = null,
) {
    val colors = LocalChatColors.current
    val ink = when {
        danger -> colors.danger
        primary -> MaterialTheme.colorScheme.primary
        else -> colors.processText
    }
    SimpleDialogTextAction(
        text = text,
        ink = ink,
        onClick = onClick,
        enabled = enabled,
        backdrop = backdrop,
    )
}

// ══════════════════════════════════════════════════════════
//  各 Liquid 浮层共用的玻璃容器 / 动作（Simple 由调用点保留原样）
// ══════════════════════════════════════════════════════════

/**
 * 通用 Liquid 玻璃对话框底卡（居中弹窗）。
 *
 * 渲染与进出场由 Simple UI 的 [SimpleGlassDialogCard] 负责；这里补上 App 的
 * 主题色、`dialogBackdropScene()` 取样源与只含材质的 plate，并把 plate 提供给
 * 底卡内的控件（`LocalBackdropSource`），避免按下形变自采样。
 */
@Composable
internal fun GlassDialogCard(
    motion: DialogMotion,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    color: Color = LocalChatColors.current.card,
    role: SurfaceRole = SurfaceRole.PANEL,
    simpleShape: Shape = ContainerShape,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdrop = dialogBackdropScene()
    val plateSource = rememberGlassPlate()
    CompositionLocalProvider(LocalBackdropSource provides (plateSource ?: LocalBackdropSource.current)) {
        SimpleGlassDialogCard(
            motion = motion,
            modifier = modifier,
            contentModifier = contentModifier,
            color = color,
            role = role,
            simpleShape = simpleShape,
            backdrop = backdrop,
            plate = plateSource?.scene,
            content = content,
        )
    }
}

/**
 * 通用 Liquid 底部玻璃面板（吸底弹层，来源 / 编辑回复等）。
 *
 * 共享的 [SimpleGlassSheetCard] 负责滑入 / 淡入与实时玻璃；这里只注入 App
 * 主题色、取样源与 plate，以及给底卡内控件的 `LocalBackdropSource`。
 */
@Composable
internal fun GlassSheetCard(
    motion: DialogMotion,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    color: Color = LocalChatColors.current.card,
    role: SurfaceRole = SurfaceRole.PANEL,
    simpleShape: Shape = RoundedCornerShape(
        topStart = AppTheme.tokens.shapes.container,
        topEnd = AppTheme.tokens.shapes.container,
    ),
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdrop = dialogBackdropScene()
    val plateSource = rememberGlassPlate()
    CompositionLocalProvider(LocalBackdropSource provides (plateSource ?: LocalBackdropSource.current)) {
        SimpleGlassSheetCard(
            motion = motion,
            modifier = modifier,
            contentModifier = contentModifier,
            color = color,
            role = role,
            simpleShape = simpleShape,
            backdrop = backdrop,
            plate = plateSource?.scene,
            content = content,
        )
    }
}

/**
 * Liquid 弹层 / 底栏里的胶囊动作（静息实色 → 按住转玻璃）。
 *
 * 轮子本体在 Simple UI 的 [SimpleGlassActionButton]；这里传 App 的禁用色
 * （`colors.placeholder`）并保留原默认值（backdrop 从 `LocalBackdropSource` 取）。
 */
@Composable
internal fun GlassActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    minHeight: Dp = 0.dp,
    horizontalPadding: Dp = 18.dp,
    verticalPadding: Dp = 11.dp,
    leadingIcon: ImageVector? = null,
    backdrop: LensScene? = LocalBackdropSource.current?.scene,
    textStyle: TextStyle = MaterialTheme.typography.titleSmall,
) {
    SimpleGlassActionButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        container = container,
        contentColor = contentColor,
        disabledColor = LocalChatColors.current.placeholder,
        minHeight = minHeight,
        horizontalPadding = horizontalPadding,
        verticalPadding = verticalPadding,
        leadingIcon = leadingIcon,
        backdrop = backdrop,
        textStyle = textStyle,
    )
}

/**
 * Liquid 普通可点行 / 选项的中性按压（与指针悬停）反馈。
 *
 * 不恢复 Simple 水波纹，也不给整行套 lens：只在 [shape] 内叠一层中性灰
 * （[neutralMenuSelectionFill]），选中行保持同一层灰不跳变。调用方用同一个
 * [interaction] 挂 `clickable` / `selectable` / `toggleable`（`indication = null`），
 * Simple 下本函数原样返回，调用方继续走原来的点击与反馈。
 */
@Composable
internal fun Modifier.neutralPressFeedback(
    interaction: MutableInteractionSource,
    shape: Shape,
    selected: Boolean = false,
    enabled: Boolean = true,
): Modifier {
    if (LocalVisualStyle.current != VisualStyle.LIQUID) return this
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val base = neutralMenuSelectionFill()
    val fill = when {
        !enabled -> Color.Transparent
        pressed || selected -> base
        hovered -> base.copy(alpha = base.alpha * .55f)
        else -> Color.Transparent
    }
    return this.clip(shape).background(fill)
}
