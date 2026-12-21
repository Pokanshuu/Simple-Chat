package com.simplechat.app.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.ui.theme.LocalChatColors

/**
 * 多选界面的共用零件（抽屉会话列表 / 收藏页）。
 *
 * 两处的多选以前各写一套：抽屉是「行首圆圈 + 计数标签 + 图标文字底栏」，
 * 收藏页却是「标题变成计数 + 行首什么都没有 + 文字按钮底栏」。同一套动作
 * 在相邻两个页面长成两种样子，用户得重新学一遍。
 *
 * 结论：**抽屉那套是基准**，收藏页改成同款；两处共用下面三个组件，
 * 以后谁再改多选，改这里一处即可。
 */

/** 行首勾选圈：18dp（`Space.Icon`），与行首图标同一刻度。 */
@Composable
fun SelectionCheckIcon(selected: Boolean, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    Icon(
        imageVector = if (selected) AppIcons.CircleCheck else AppIcons.Circle,
        contentDescription = null,
        tint = if (selected) MaterialTheme.colorScheme.primary else colors.placeholder,
        modifier = modifier.size(Space.Icon),
    )
}

/** 多选态计数标签：`已选择 N 项`，主题色 `labelMedium`。 */
@Composable
fun SelectionCountLabel(count: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.hist_selected_count, count),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier,
    )
}

/** 多选底栏的一格：图标 19dp + `labelMedium` 文案，整格 `weight(1f)`。 */
data class SelectionAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    /** 危险操作用 `colors.danger`；不可逆操作才配红（§7.1）。 */
    val destructive: Boolean = false,
)

/**
 * 多选底部操作栏：图标 + 文案等宽三格（抽屉、收藏页共用）。
 *
 * 底色由调用方通过 [modifier] 决定：抽屉里直接铺在面板上，收藏页浮在列表上，
 * 需要自己铺一层 `colors.card`（顺序是「先 fillMaxWidth 再 padding」，所以
 * 传进来的 `background` 会铺满整条）。
 */
@Composable
fun SelectionActionBar(actions: List<SelectionAction>, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Space.Gap, vertical = Space.Gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { action ->
            val colors = LocalChatColors.current
            val tint = when {
                !action.enabled -> colors.placeholder
                action.destructive -> colors.danger
                else -> MaterialTheme.colorScheme.onSurface
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(PillShape)
                    .clickable(enabled = action.enabled, onClick = action.onClick)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = action.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    maxLines = 1,
                )
            }
        }
    }
}


