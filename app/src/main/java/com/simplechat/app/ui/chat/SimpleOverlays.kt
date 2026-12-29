package com.simplechat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme

/**
 * chat 浮层使用的实色（非 Liquid）基础件。
 *
 * 原先这些位置委托 ui/common 的 Liquid 自适应包装（GlassDialogCard /
 * GlassSheetCard / GlassActionButton / SimpleDialogTextAction）；Simple 行为就是
 * 实色卡片 + 原生 Compose 点击。这里把 Simple 行为收回 chat 目录，浮层不再依赖
 * Simple_UI 的 Liquid 轮子。
 */

/** 居中对话框底卡：实色填充 + [shape] 裁切。 */
@Composable
internal fun SimpleDialogCard(
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    color: Color = LocalChatColors.current.card,
    shape: Shape = ContainerShape,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.clip(shape).background(color).then(contentModifier),
        content = content,
    )
}

/** 吸底卡片：与输入栏同一档顶部圆角，底部贴边。 */
@Composable
internal fun SimpleSheetCard(
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    color: Color = LocalChatColors.current.card,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(
        topStart = AppTheme.tokens.shapes.container,
        topEnd = AppTheme.tokens.shapes.container,
    )
    Column(
        modifier = modifier.clip(shape).background(color).then(contentModifier),
        content = content,
    )
}

/**
 * 浮层 / 底栏里的胶囊动作（非 Liquid）：有 [container] 时铺实色胶囊，否则是
 * 纯文字动作；禁用色取主题 placeholder。点击反馈走原生 Compose 水波纹，
 * `clip` 在 `clickable` 之前，水波纹才会被裁成胶囊。
 */
@Composable
internal fun SimpleCapsuleAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    minHeight: Dp = 0.dp,
    horizontalPadding: Dp = 18.dp,
    verticalPadding: Dp = 11.dp,
    textStyle: TextStyle = MaterialTheme.typography.titleSmall,
) {
    val ink = if (enabled) contentColor else LocalChatColors.current.placeholder
    val resting = if (enabled) container else null
    Box(
        modifier = modifier
            .heightIn(min = minHeight)
            .then(if (resting != null) Modifier.clip(PillShape).background(resting) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = textStyle.copy(color = ink),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 对话框 / 消息里的纯文字动作：胶囊裁切内的原生点击 + 文字。 */
@Composable
internal fun SimpleTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = LocalChatColors.current.processText,
    textStyle: TextStyle = TextStyle.Default,
) {
    Box(
        modifier = modifier
            .clip(PillShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        BasicText(
            text = text,
            style = textStyle.copy(color = color),
            maxLines = Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
