package com.simplechat.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/*
 * B4 回迁：Simple_UI `FusedIconPair.kt` 的 Simple 路径（TopBar 自动朗读/新对话）。
 *
 * Simple：Row(spacedBy(2dp)) 的两个独立 48dp 圆形可点击 Box，各自保留
 * `stateDescription` 与内容自带的 accessible label，走普通平台波纹。
 * Liquid-only（LensProgram / LiquidLighting / 光学形变 / gap 与尺寸计算）整段不搬。
 */

/** One member of a two-action group. The content owns the accessible icon label. */
class FusedAction(
    val onClick: () -> Unit,
    val stateDescription: String? = null,
    val content: @Composable () -> Unit,
)

/** Two separate 48dp circular actions with the normal individual ripple indication. */
@Composable
fun FusedIconPair(
    first: FusedAction,
    second: FusedAction,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (action in listOf(first, second)) {
            Box(
                Modifier.size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = action.onClick)
                    .semantics { action.stateDescription?.let { stateDescription = it } },
                contentAlignment = Alignment.Center,
            ) { action.content() }
        }
    }
}
