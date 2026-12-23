package com.simplechat.app.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.SimpleEmptyState

/**
 * 列表空态的唯一长相：**灰色线性图标 + 一行灰色小字，上下左右居中**。
 *
 * 布局、40dp 图标、居中与 32dp 文案边距全部来自共享 Simple UI 的
 * [SimpleEmptyState]；App 只注入 placeholder 配色与 bodySmall 字体。
 * 调用方仍给一个**有界高度**（`weight(1f)` / `fillMaxSize` 的容器），
 * 组件自身负责垂直居中。
 */
@Composable
fun EmptyPlaceholder(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
) {
    SimpleEmptyState(
        icon = icon,
        text = text,
        color = LocalChatColors.current.placeholder,
        modifier = modifier,
        textStyle = MaterialTheme.typography.bodySmall,
    )
}
