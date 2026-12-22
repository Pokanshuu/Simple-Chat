package com.simplechat.app.ui.common

import dev.simpleui.android.CornerGeometry
import com.simplechat.app.ui.theme.tokens.AppTheme


import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.dialogBackdropScene
import dev.simpleui.android.LensScene
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.styledSurface
import dev.simpleui.android.liveWindowBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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
                DialogTextAction(
                    text = stringResource(R.string.action_cancel),
                    onClick = { motion.run(onDismiss) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                )
                Spacer(Modifier.size(8.dp))
                DialogTextAction(
                    text = stringResource(R.string.action_save),
                    onClick = {
                        // 退场期间仍可打字；提交的是按下保存那一刻的内容。
                        val submitted = value
                        motion.run { onConfirm(submitted) }
                    },
                    primary = true,
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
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

            DialogActionButton(
                text = confirmText,
                textColor = Color.White,
                onClick = { motion.run(onConfirm) },
                enabled = !motion.closing,
                backdrop = plate ?: backdrop,
                container = confirmContainer,
            )

            val secondary = onSecondary
            if (secondaryText != null && secondary != null) {
                Spacer(Modifier.size(6.dp))
                DialogActionButton(
                    text = secondaryText,
                    textColor = colors.danger,
                    onClick = { motion.run(secondary) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                )
            }

            val tertiary = onTertiary
            if (tertiaryText != null && tertiary != null) {
                Spacer(Modifier.size(6.dp))
                DialogActionButton(
                    text = tertiaryText,
                    textColor = colors.danger,
                    onClick = { motion.run(tertiary) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
                )
            }

            if (showCancel) {
                Spacer(Modifier.size(6.dp))
                DialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    onClick = { motion.run(onDismiss) },
                    enabled = !motion.closing,
                    backdrop = plate ?: backdrop,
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
    if (LocalVisualStyle.current != VisualStyle.LIQUID) {
        Box(
            modifier = Modifier
                .clip(PillShape)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                color = ink,
            )
        }
        return
    }
    val press = rememberLiquidControlPress()
    Box(
        modifier = Modifier
            .controlPress(press)
            .then(if (press != null) Modifier.controlThumb(Color.Transparent, backdrop, press) else Modifier)
            .semantics { role = Role.Button }
            .simpleRowClick(ink, onClick, enabled)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = ink,
        )
    }
}

/**
 * AppConfirmDialog 的大按钮。
 *
 * Simple：原来的胶囊 + `clickable` + 可选实色底。
 * Liquid：静息保持实色（主按钮）或透明（次级 / 第三级 / 取消），按住时
 * [controlThumb] 才把底色淡成玻璃并给形变、面光与实时取样；文字颜色不动。
 */
@Composable
private fun DialogActionButton(
    text: String,
    textColor: Color,
    onClick: () -> Unit,
    enabled: Boolean,
    backdrop: LensScene?,
    container: Color? = null,
) {
    if (LocalVisualStyle.current != VisualStyle.LIQUID) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PillShape)
                .then(if (container != null) Modifier.background(container) else Modifier)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = text, style = MaterialTheme.typography.titleSmall, color = textColor)
        }
        return
    }
    val press = rememberLiquidControlPress()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .controlPress(press)
            .then(
                if (press != null) Modifier.controlThumb(container ?: Color.Transparent, backdrop, press)
                else Modifier,
            )
            .semantics { role = Role.Button }
            .simpleRowClick(textColor, onClick, enabled)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = MaterialTheme.typography.titleSmall, color = textColor)
    }
}

/**
 * 两个通用对话框共用的 Liquid 进出场状态。
 *
 * 父级会在回调里移除 Dialog，所以退场动画要在回调前播完。若回调并没有关窗
 * （例如收藏夹重命名 / 新建的异步校验失败，由调用方留在原窗口显示错误），
 * 等两帧确认卡片还在组合中后把它淡回来，不能让它停在透明态。
 */
@Stable
internal class DialogMotion(
    val liquid: Boolean,
    private val scope: CoroutineScope,
    val progress: Animatable<Float, AnimationVector1D>,
) {
    var closing by mutableStateOf(false)
        private set

    suspend fun enter() {
        if (!liquid) return
        // Dialog 窗口上屏也要一两帧；与底部面板 / AppMenu 一样等稳了再起动画。
        withFrameNanos { }
        withFrameNanos { }
        if (!closing) progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
    }

    fun run(action: () -> Unit) {
        if (!liquid) {
            action()
            return
        }
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(0f, tween(FoldAnimMs, easing = MotionEasing))
            action()
            withFrameNanos { }
            withFrameNanos { }
            progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
            closing = false
        }
    }
}

@Composable
internal fun rememberDialogMotion(): DialogMotion {
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val scope = rememberCoroutineScope()
    val motion = remember(liquid) { DialogMotion(liquid, scope, Animatable(if (liquid) 0f else 1f)) }
    LaunchedEffect(motion) { motion.enter() }
    return motion
}

/** Liquid 对话框进场 / 退场：沿用面板时长，只做淡入和轻微收放。 */
internal fun Modifier.dialogMotion(motion: DialogMotion): Modifier =
    if (!motion.liquid) {
        this
    } else {
        graphicsLayer {
            val phase = motion.progress.value
            alpha = phase
            val scale = .94f + .06f * phase
            scaleX = scale
            scaleY = scale
        }
    }

// ══════════════════════════════════════════════════════════
//  各 Liquid 浮层共用的玻璃容器 / 动作（Simple 由调用点保留原样）
// ══════════════════════════════════════════════════════════

/**
 * 通用 Liquid 玻璃对话框底卡（居中弹窗）。
 *
 * 与 [AppTextInputDialog] / [AppConfirmDialog] 走同一条路径：`dialogBackdropScene()`
 * 只取调用页已经录好的背景源（没有就退回独立 plate），`liveWindowBackdrop` 负责刷新，
 * [SurfaceRole] 的共用圆角 + `styledSurface` 画实时玻璃，[DialogMotion] 负责进出场。
 * Dialog 自己永远不会被录进源里。
 *
 * - [modifier] 在玻璃 / 实色底之前（宽度、滚动容器外的尺寸约束）。
 * - [contentModifier] 在底卡之后（内边距、`verticalScroll` 等）。
 * - Simple 仍是原来的 `clip(simpleShape).background(color)`；Liquid 的圆角由 role 接管，
 *   不再提前 clip 死，只有全不透明回退才用 `restingSurfaceClip` 补一次裁剪。
 * - 内部控件通过 [LocalBackdropSource] 拿到同一块只含材质的 plate（不含文字 / 子控件），
 *   所以按下形变不会自采样。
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
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val backdrop = dialogBackdropScene()
    val plateSource = rememberGlassPlate()
    val fill = color.copy(alpha = LocalLiquidSettings.current.fillPercent * .01f)
    val surface = if (liquid) {
        Modifier
            .dialogMotion(motion)
            .liveWindowBackdrop(backdrop)
            .restingSurfaceClip(RoundedCornerShape(role.cornerDp.dp), fill)
            .styledSurface(fill, role, backdrop, plateSource?.scene)
    } else {
        Modifier.clip(simpleShape).background(color)
    }
    CompositionLocalProvider(LocalBackdropSource provides (plateSource ?: LocalBackdropSource.current)) {
        Column(modifier = modifier.then(surface).then(contentModifier), content = content)
    }
}

/**
 * 通用 Liquid 底部玻璃面板（吸底弹层，来源 / 编辑回复等）。
 *
 * 与收藏夹底部面板同一套：遮罩由调用方画并淡出；这里负责玻璃面板本身 ——
 * Liquid 下从底部滑入 + 淡入，玻璃按 [role] 的共用圆角走实时玻璃，圆角由 role 接管；
 * Simple 仍是原来的顶部圆角实色卡。吸收点击（不让点卡片穿透到遮罩）由调用方
 * 在 [modifier] 里挂一个无反馈的 clickable，和改造前的位置一致。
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
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val backdrop = dialogBackdropScene()
    val plateSource = rememberGlassPlate()
    val fill = color.copy(alpha = LocalLiquidSettings.current.fillPercent * .01f)
    val surface = if (liquid) {
        Modifier
            .graphicsLayer {
                val phase = motion.progress.value
                translationY = (1f - phase) * size.height
                alpha = phase
            }
            .liveWindowBackdrop(backdrop)
            .restingSurfaceClip(RoundedCornerShape(role.cornerDp.dp), fill)
            .styledSurface(fill, role, backdrop, plateSource?.scene)
    } else {
        Modifier.clip(simpleShape).background(color)
    }
    CompositionLocalProvider(LocalBackdropSource provides (plateSource ?: LocalBackdropSource.current)) {
        Column(modifier = modifier.then(surface).then(contentModifier), content = content)
    }
}

/**
 * Liquid 弹层 / 底栏里的胶囊动作（静息实色 → 按住转玻璃）。
 *
 * [container] 非空时静息就是实色胶囊：主按钮传主题色、危险操作用 `colors.danger`；
 * 为 null 时静息只有文字，按住才出现 ControlGlass 的形变 / 面光。文字颜色由调用方
 * 按语义给（危险操作白色、取消用正文色），[enabled] 为 false 时统一落到占位色且不派发。
 *
 * 只用于 Liquid 分支；Simple 仍走调用点原来的 Material 按钮。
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
    val press = rememberLiquidControlPress()
    val ink = if (enabled) contentColor else LocalChatColors.current.placeholder
    val resting = if (enabled) container else null
    Box(
        modifier = modifier
            .heightIn(min = minHeight)
            .controlPress(press)
            .then(
                when {
                    press != null -> Modifier.controlThumb(resting ?: Color.Transparent, backdrop, press)
                    resting != null -> Modifier.clip(PillShape).background(resting)
                    else -> Modifier
                },
            )
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
            }
            .simpleRowClick(ink, onClick, enabled)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, null, tint = ink, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
        }
        Text(
            text = text,
            style = textStyle,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Liquid 普通可点行 / 选项的中性按压（与指针悬停）反馈。
 *
 * 不恢复 Simple 水波纹，也不给整行套 lens：只在 [shape] 内叠一层中性灰
 * （[neutralSelectionFill]），选中行保持同一层灰不跳变。调用方用同一个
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
    val base = neutralSelectionFill()
    val fill = when {
        !enabled -> Color.Transparent
        pressed || selected -> base
        hovered -> base.copy(alpha = base.alpha * .55f)
        else -> Color.Transparent
    }
    return this.clip(shape).background(fill)
}

/**
 * 浮层底卡的“吸收点击”节点：让指针命中停在卡片上（点卡片空白处不会穿透到
 * 兄弟遮罩），但不消费事件、不加点击语义 —— 卡片里的滚动、按钮照常工作。
 * 遮罩与卡片是兄弟节点时（居中 / 吸底弹层）才需要；Simple 的遮罩在父级时不用。
 */
internal fun Modifier.blockPointerFallthrough(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}
