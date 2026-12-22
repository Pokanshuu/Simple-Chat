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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import com.simplechat.app.ui.common.blockPointerFallthrough
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle

/**
 * 编辑 AI 回复。
 *
 * 只有**这里**需要区分两个出口：
 * - 「保存」——**原地**改这条的文字：不新增版本、不动分支、下游照旧
 * - 「保存并发送」——新增版本后，据此继续往下生成（旧版本连同子树留着，可切回）
 *
 * 用户消息不弹这个 —— 它走输入栏的「修改输入」，一个发送键就够（官方做法）。
 *
 * 样式对齐官方：吸底卡片、顶部一行小标题 + 圆形 ✕、浅灰填充的多行输入区、
 * 右下角一排胶囊按钮。Liquid 下**整张底卡**是底部玻璃面板（含遮罩淡入 / 上滑进出场），
 * 动作换成共享的 ControlGlass 胶囊（保存 = 透明胶囊、保存并发送 = 主色胶囊）；
 * 输入区仍是可编辑的浅底多行框，`imePadding` / `decorFitsSystemWindows = false`
 * 保持原样，键盘弹起时按钮不会被盖住。Simple 完全保留原来的实色卡片与 Material 动作。
 */
@Composable
fun AiEditDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onSaveAndSend: (String) -> Unit,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    var value by remember { mutableStateOf(initial) }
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
             * 「保存 / 保存并发送」盖住，用户根本点不到。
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
            GlassSheetCard(
                motion = motion,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        // 吸掉卡片内的点击，避免落到遮罩 / 外层关闭层上。
                        if (liquid) Modifier.blockPointerFallthrough()
                        else Modifier.clickable(enabled = false) {},
                    ),
                contentModifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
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

                // ── 输入区 ────────────────────────────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(if (LocalUiStyle.current == UiStylePreset.LIQUID)
                            RoundedCornerShape(CornerGeometry.insetRadius(
                                AppTheme.tokens.shapes.container, 16.dp,
                            )) else MenuShape)
                        .background(colors.fieldBackground)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp, max = 300.dp)
                            .focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    )
                }

                Spacer(Modifier.size(14.dp))

                // ── 动作 ──────────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (liquid) {
                        // 共用 Liquid 动作：保存 = 透明胶囊（次要语义），保存并发送 = 主色胶囊。
                        // 退场期间仍可打字；提交的是按下那一刻的内容（与 AppTextInputDialog 一致）。
                        GlassActionButton(
                            text = stringResource(R.string.action_save),
                            onClick = {
                                val submitted = value
                                motion.run { onSave(submitted) }
                            },
                            enabled = value.isNotBlank(),
                            container = null,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            horizontalPadding = 18.dp,
                            verticalPadding = 11.dp,
                        )
                        Spacer(Modifier.size(8.dp))
                        GlassActionButton(
                            text = stringResource(R.string.msg_save_and_send),
                            onClick = {
                                val submitted = value
                                motion.run { onSaveAndSend(submitted) }
                            },
                            enabled = value.isNotBlank(),
                            container = MaterialTheme.colorScheme.primary,
                            contentColor = Color.White,
                            horizontalPadding = 18.dp,
                            verticalPadding = 11.dp,
                        )
                    } else {
                        SheetAction(
                            text = stringResource(R.string.action_save),
                            enabled = value.isNotBlank(),
                            onClick = { onSave(value) },
                        )
                        Spacer(Modifier.size(8.dp))
                        SheetAction(
                            text = stringResource(R.string.msg_save_and_send),
                            primary = true,
                            enabled = value.isNotBlank(),
                            onClick = { onSaveAndSend(value) },
                        )
                    }
                }
            }
        }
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
