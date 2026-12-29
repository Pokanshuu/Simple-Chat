package com.simplechat.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simplechat.app.R
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.SimpleDialogActionButton
import dev.simpleui.android.SimpleDialogTextAction

/*
 * 通用弹窗 / 浮层与动作的通用「轮子」在共享 Simple UI Android 库
 * （dev.simpleui.android.SimpleDialogs.kt）；本文件只保留 App 的配色与 string 适配。
 */

/** 通用文本输入弹窗（重命名 / 编辑等）：实色卡片与原生编辑器。 */
@Composable
fun AppTextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String = "",
) {
    val colors = LocalChatColors.current
    var value by remember { mutableStateOf(initial) }
    val focusRequester = remember { FocusRequester() }
    val shape = PillShape

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Dialog(
        onDismissRequest = onDismiss,
        // 见 AiEditDialog 里同一处的注释：不吃掉 inset，imePadding() 才有值
        properties = DialogProperties(decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .clip(ContainerShape)
                .background(colors.card)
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
                    .background(colors.fieldBackground)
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
                    onClick = onDismiss,
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.size(8.dp))
                SimpleDialogTextAction(
                    text = stringResource(R.string.action_save),
                    ink = MaterialTheme.colorScheme.primary,
                    onClick = { onConfirm(value) },
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/** 通用确认弹窗（删除等破坏性操作）：实色卡片与原生按钮。 */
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
    val confirmContainer = if (destructive) colors.danger else MaterialTheme.colorScheme.primary
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ContainerShape)
                .background(colors.card)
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
                onClick = onConfirm,
                enabled = true,
                backdrop = null,
                container = confirmContainer,
                style = MaterialTheme.typography.titleSmall,
            )

            val secondary = onSecondary
            if (secondaryText != null && secondary != null) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = secondaryText,
                    textColor = colors.danger,
                    onClick = secondary,
                    enabled = true,
                    backdrop = null,
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            val tertiary = onTertiary
            if (tertiaryText != null && tertiary != null) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = tertiaryText,
                    textColor = colors.danger,
                    onClick = tertiary,
                    enabled = true,
                    backdrop = null,
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            if (showCancel) {
                Spacer(Modifier.size(6.dp))
                SimpleDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    onClick = onDismiss,
                    enabled = true,
                    backdrop = null,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/** App 配色的文字动作：转交共享 [SimpleDialogTextAction]。 */
@Composable
internal fun DialogTextAction(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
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
    )
}
