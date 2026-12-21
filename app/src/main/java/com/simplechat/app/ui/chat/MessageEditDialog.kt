package com.simplechat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.common.MenuShape
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 编辑 AI 回复。入口已拆成两个独立动作，共用这一张吸底卡片：
 *
 * - **普通「编辑」→「保存」**（[continueAfterEdit] = false）：**纯编辑**。原地改正文，
 *   不新增版本、不动分支、不发起任何生成。若这条回复有思维过程，[initialReasoning] 非空，
 *   卡片下半部会出现可编辑的「思维过程」输入框，一起保存；清空即移除思考块。
 * - **「修改并续写」**（[continueAfterEdit] = true，来自长按菜单里「编辑」下方的独立入口）：
 *   只改回复正文，确认后新建修改版本并据此续写；旧思维链由 ViewModel 原样沿用到修改版本上。
 *   主按钮文字随动作变为「修改并续写」，[onConfirm] 的 reasoning 参数为 null（不编辑思维过程）。
 *
 * 用户消息不弹这个 —— 它走输入栏的「修改输入」，一个发送键就够（官方做法）。
 *
 * 样式对齐官方：吸底卡片、顶部一行小标题 + 圆形 ✕、浅灰填充的多行输入区、
 * 右下角胶囊主按钮。内容较多（尤其带思维过程编辑框）时卡片内部可滚动，按钮不会被键盘顶丢。
 */
@Composable
fun AiEditDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (text: String, reasoning: String?) -> Unit,
    initialReasoning: String? = null,
    continueAfterEdit: Boolean = false,
) {
    val colors = LocalChatColors.current
    var value by remember { mutableStateOf(initial) }
    var reasoning by remember { mutableStateOf(initialReasoning.orEmpty()) }
    val showReasoningEditor = !continueAfterEdit && initialReasoning != null
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    Dialog(
        onDismissRequest = onDismiss,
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
                // 点空白处关闭
                .clickable(onClick = onDismiss)
                .imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(colors.card)
                    // 吞掉卡片内的点击，避免落到外面的关闭层上
                    .clickable(enabled = false) {}
                    .navigationBarsPadding()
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
                        onClick = onDismiss,
                        size = 30.dp,
                        iconSize = 16.dp,
                        background = colors.fieldBackground,
                        tint = colors.processText,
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
                        .heightIn(min = if (showReasoningEditor) 88.dp else 110.dp, max = if (showReasoningEditor) 180.dp else 300.dp)
                        .focusRequester(focusRequester),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                )

                // ── 思维过程输入区（只有普通「纯编辑」且原回复带思考时出现）──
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
                    horizontalArrangement = Arrangement.End,
                ) {
                    SheetAction(
                        text = stringResource(
                            if (continueAfterEdit) R.string.msg_edit_and_continue else R.string.action_save,
                        ),
                        primary = true,
                        enabled = value.isNotBlank(),
                        onClick = { onConfirm(value, if (showReasoningEditor) reasoning else null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalChatColors.current.processText,
    )
}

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
            .clip(MenuShape)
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
 * 吸底卡片里的胶囊按钮。
 *
 * `clip` 在 `clickable` **之前** —— 水波纹才会被裁成胶囊；
 * 反过来会得到一个方角的水波纹，和按钮形状对不上。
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
        primary -> androidx.compose.ui.graphics.Color.White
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
