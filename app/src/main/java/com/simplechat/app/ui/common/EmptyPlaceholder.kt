package com.simplechat.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 列表空态的唯一长相：**灰色线性图标 + 一行灰色小字，上下左右居中**。
 *
 * 之前各页各写一套：收藏页是「64dp 圆形底 + 26dp 图标 + titleMedium 黑字」，
 * 回收站是「危险色垃圾桶 + bodySmall」，搜索结果与侧边栏又是"只有一行灰字没图标"。
 * 同一类"这里暂时是空的"在 App 里出现好几种视觉语言，显得像是没做完。
 *
 * 约定（docs/47 §47.14）：
 * - 图标**没有圆形/圆角底色**，用正文里的次级灰（`placeholder`），40dp；
 * - 文字只有一行灰色小字（`bodySmall`），需要说明的内容控制在一句内；
 * - 文案宽度留 32dp 边距，居中；调用方给一个**有界高度**（`weight(1f)` / `fillMaxSize` 的容器），
 *   组件自己负责垂直居中。
 *
 * B1 回迁：与 Simple_UI `SimpleEmptyState` 的 Simple 路径同尺寸（40dp 图标 / 12dp 间距 /
 * 32dp 水平边距 / bodySmall + placeholder）；本文件不再依赖 Simple_UI。
 */
@Composable
fun EmptyPlaceholder(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.placeholder,
            textAlign = TextAlign.Center,
        )
    }
}
