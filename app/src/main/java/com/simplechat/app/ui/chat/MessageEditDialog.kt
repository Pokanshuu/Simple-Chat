package com.simplechat.app.ui.chat

import dev.simpleui.android.CornerGeometry
import com.simplechat.app.ui.theme.UiStylePreset

import com.simplechat.app.ui.theme.LocalUiStyle

import com.simplechat.app.ui.theme.tokens.AppTheme


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.common.GlassActionButton
import com.simplechat.app.ui.common.GlassSheetCard
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.blockPointerFallthrough
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle

/**
 * 编辑 AI 回复。普通「编辑」只进入这一张卡片，底部按钮区分保存和修改并续写。
 * 有思维过程时可编辑；保存会原地更新正文与思维过程，续写会把修改后的思维过程作为
 * 沿用链展示，但该旧链不会回传给模型。用户消息使用输入栏编辑器。
 *
 * 样式对齐官方：吸底卡片、顶部一行小标题 + 圆形 ✕、浅灰填充的多行输入区、
 * 右下角胶囊主按钮。内容较多（尤其带思维过程编辑框）时卡片内部可滚动，按钮不会被键盘顶丢。
 * Liquid 下**整张底卡**是底部玻璃面板（含遮罩淡入 / 上滑进出场），
 * 动作换成共享的 ControlGlass 胶囊（仅保存 = 透明胶囊、保存并发送 = 主色胶囊）；
 * 输入区仍是可编辑的浅底多行框，`imePadding` / `decorFitsSystemWindows = false`
 * 保持原样，键盘弹起时按钮不会被盖住。Simple 完全保留原来的实色卡片与 Material 动作。
 */
@Composable
fun AiEditDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (text: String, reasoning: String?) -> Unit,
    onContinue: (text: String, reasoning: String?) -> Unit,
    initialReasoning: String? = null,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    var value by remember { mutableStateOf(initial) }
    var reasoning by remember { mutableStateOf(initialReasoning.orEmpty()) }
    val showReasoningEditor = initialReasoning != null
    val focusRequester = remember { FocusRequester() }
    val motion = rememberDialogMotion()

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    Dialog(
        onDismissRequest = { motion.run(onDismiss) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            /*
             * ⚠️ 这一行是关键，不能省。
             *
             * 默认（`true`）时对话框窗口会**自己吃掉**系统栏 / 输入法的内边距，
             * 于是里面的 `imePadding()` 拿到的是 0 —— 键盘弹起来直接把底部的
             * 确认按钮盖住，用户根本点不到。
             *
             * 置为 false 让窗口铺到边到边，inset 才会往下传。
             */
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Simple：点空白处关闭（原样）。Liquid 的遮罩是下面的兄弟节点，
                // 需要淡出 + 退场动画，所以不挂在整张根布局上。
                .then(if (liquid) Modifier else Modifier.clickable(onClick = onDismiss))
                .imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (liquid) {
                // 遮罩：随面板一起淡入淡出；点在卡片外才关闭。
                Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = motion.progress.value }
                        .background(colors.scrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { motion.run(onDismiss) },
                        ),
                )
            }
            /*
             * 键盘弹出时仍限制卡片的最大高度，别让顶部顶到状态栏或刘海。
             * 安全区 / 顶部留白包在卡片外层：只约束并下移卡片，不缩小 Liquid 的遮罩。
             */
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(top = Space.Gap),
                contentAlignment = Alignment.BottomCenter,
            ) {
                GlassSheetCard(
                    motion = motion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            // 吸掉卡片内的点击，避免落到遮罩 / 外层关闭层上。
                            if (liquid) Modifier.blockPointerFallthrough()
                            else Modifier.clickable(enabled = false) {},
                        ),
                    contentModifier = Modifier
                        .navigationBarsPadding()
                        // 带思维过程编辑框时卡片可能高于键盘上方空间：卡片内部可滚动，按钮不会被顶丢。
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    // ── 标题行：修改回复 · ✕ ───────────────────
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.msg_edit_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconCircleButton(
                            icon = AppIcons.Close,
                            contentDescription = stringResource(R.string.action_cancel),
                            onClick = { motion.run(onDismiss) },
                            size = 30.dp,
                            iconSize = 16.dp,
                            // Liquid 的圆形按钮自己带 ControlGlass 按压；静息保持透明，
                            // 不在玻璃面板上再叠一颗常驻圆底。Simple 仍用原来的浅灰圆底。
                            background = if (liquid) null else colors.fieldBackground,
                            tint = if (liquid) MaterialTheme.colorScheme.onSurface else colors.processText,
                        )
                    }

                    Spacer(Modifier.size(12.dp))

                    // ── 回复正文输入区 ──────────────────────────
                    if (showReasoningEditor) {
                        SectionLabel(stringResource(R.string.msg_edit_content_label))
                        Spacer(Modifier.size(6.dp))
                    }
                    EditorField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(
                                min = if (showReasoningEditor) 88.dp else 110.dp,
                                max = if (showReasoningEditor) 180.dp else 300.dp,
                            )
                            .focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    )

                    // ── 思维过程输入区（仅当原回复带思考时出现）────────
                    if (showReasoningEditor) {
                        Spacer(Modifier.size(12.dp))
                        SectionLabel(stringResource(R.string.msg_edit_reasoning_label))
                        Spacer(Modifier.size(6.dp))
                        EditorField(
                            value = reasoning,
                            onValueChange = { reasoning = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 88.dp, max = 180.dp),
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.processText),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        )
                    }

                    Spacer(Modifier.size(14.dp))

                    // ── 动作 ──────────────────────────────────
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    ) {
                        if (liquid) {
                            // 共用 Liquid 动作：仅保存 = 透明胶囊（次要语义），保存并发送 = 主色胶囊。
                            // 退场期间仍可打字；提交的是按下那一刻的内容（与 AppTextInputDialog 一致）。
                            GlassActionButton(
                                text = stringResource(R.string.msg_edit_save_only),
                                onClick = {
                                    val submitted = value
                                    motion.run { onSave(submitted, if (showReasoningEditor) reasoning else null) }
                                },
                                enabled = value.isNotBlank(),
                                container = null,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                horizontalPadding = 18.dp,
                                verticalPadding = 11.dp,
                            )
                            GlassActionButton(
                                text = stringResource(R.string.msg_save_and_send),
                                onClick = {
                                    val submitted = value
                                    motion.run { onContinue(submitted, if (showReasoningEditor) reasoning else null) }
                                },
                                enabled = value.isNotBlank(),
                                container = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                                horizontalPadding = 18.dp,
                                verticalPadding = 11.dp,
                            )
                        } else {
                            SheetAction(
                                text = stringResource(R.string.msg_edit_save_only),
                                enabled = value.isNotBlank(),
                                onClick = { onSave(value, if (showReasoningEditor) reasoning else null) },
                            )
                            SheetAction(
                                text = stringResource(R.string.msg_save_and_send),
                                primary = true,
                                enabled = value.isNotBlank(),
                                onClick = { onContinue(value, if (showReasoningEditor) reasoning else null) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 输入区小标题：仅在同时展示「回复正文」与「思维过程」两个输入框时出现。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalChatColors.current.processText,
    )
}

/**
 * 浅灰底的可编辑多行输入框。Simple 沿用 [MenuShape]；Liquid 用面板内缩圆角，
 * 与加号面板子卡的圆角规则一致。
 */
@Composable
private fun EditorField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    textStyle: androidx.compose.ui.text.TextStyle,
    cursorBrush: SolidColor,
) {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(
                if (LocalUiStyle.current == UiStylePreset.LIQUID) {
                    RoundedCornerShape(
                        CornerGeometry.insetRadius(
                            AppTheme.tokens.shapes.container, 16.dp,
                        ),
                    )
                } else {
                    MenuShape
                },
            )
            .background(colors.fieldBackground)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            textStyle = textStyle,
            cursorBrush = cursorBrush,
        )
    }
}

/**
 * Simple 下吸底卡片里的胶囊按钮（原来的 Material 实现，保持不变）。
 *
 * `clip` 在 `clickable` **之前** —— 水波纹才会被裁成胶囊；
 * 反过来会得到一个方角的水波纹，和按钮形状对不上。
 * Liquid 的同位置动作走 [GlassActionButton]（ControlGlass 按压）。
 */
@Composable
private fun SheetAction(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = LocalChatColors.current
    val container = when {
        !enabled -> colors.fieldBackground
        primary -> MaterialTheme.colorScheme.primary
        else -> colors.card
    }
    val content = when {
        !enabled -> colors.placeholder
        primary -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = Modifier
            .clip(PillShape)
            .background(container)
            .then(
                if (primary) {
                    Modifier
                } else {
                    Modifier.border(1.dp, colors.outline, PillShape)
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = content,
        )
    }
}
