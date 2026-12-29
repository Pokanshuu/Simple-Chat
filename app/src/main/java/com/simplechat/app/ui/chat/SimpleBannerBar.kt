package com.simplechat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SimpleControlPalette
import com.simplechat.app.ui.common.SimpleIconCircleButton

/**
 * Shared dismissible notice bar (the app's `BannerBar`): a rounded tonal row
 * with one message line and a compact circular close action.
 *
 * B4 回迁：Simple_UI `SimpleBannerBar.kt` 的 Simple 路径。宿主提供形状（App
 * soft shape）、容器/文字/关闭颜色、字体、关闭图标与无障碍文案；可选的 [action]
 * 槽位排在关闭钮之前。Liquid-only 的 `backdrop` 形参已删除（无调用点传它）；
 * 关闭钮复用本地 [SimpleIconCircleButton]（26dp 圆 / 15dp 图标 / native 采样波纹）。
 */
@Composable
fun SimpleBannerBar(
    message: String,
    onDismiss: () -> Unit,
    closeIcon: ImageVector,
    closeContentDescription: String,
    palette: SimpleControlPalette,
    modifier: Modifier = Modifier,
    shape: Shape = PillShape,
    containerColor: Color,
    textColor: Color = palette.onSurface,
    closeTint: Color = palette.onSurface,
    textStyle: TextStyle = TextStyle.Default,
    action: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(shape)
            .background(containerColor)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = message,
            style = textStyle.copy(color = textColor),
            modifier = Modifier.weight(1f),
        )
        if (action != null) action()
        Spacer(Modifier.size(6.dp))
        SimpleIconCircleButton(
            icon = closeIcon,
            contentDescription = closeContentDescription,
            onClick = onDismiss,
            palette = palette,
            size = 26.dp,
            iconSize = 15.dp,
            tint = closeTint,
        )
    }
}
