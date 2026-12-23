package com.simplechat.app.ui.common

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.tokens.AppTheme
import dev.simpleui.android.SimpleSegmentedSwitch
import dev.simpleui.android.rememberLiquidControlPress

/**
 * 分段控件（App 侧薄适配）：布局、拖动吸附、受控 pending 保持、指示器动画、
 * 选中语义与 Liquid 瞬态玻璃全部来自共享 Simple UI 的 [SimpleSegmentedSwitch]。
 * App 只注入主题调色板/字体/轨道纸面色、面板投影，以及本页录制的玻璃场景。
 *
 * @param options 选项列表
 * @param selected 当前选中项
 * @param label 选项文案
 * @param icon 选项图标（可为空）
 */
@Composable
fun <T> SegmentedSwitch(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    icon: (T) -> ImageVector? = { null },
    compact: Boolean = false,
) {
    val colors = LocalChatColors.current
    val pill = RoundedCornerShape(percent = 50)
    // 轨道是中性纸面，不是输入框灰底；深度在宽而淡的外投影里，不加贴边描边。
    val trackShadow = AppTheme.tokens.shadow.panel.copy(
        elevation = 18.dp,
        ambient = AppTheme.tokens.shadow.panel.ambient.copy(alpha = .04f),
        spot = AppTheme.tokens.shadow.panel.spot.copy(alpha = .05f),
        contactElevation = 0.dp,
    )
    val glassPress = rememberLiquidControlPress()
    val glassTrack = rememberBackdropSource(glassPress != null && rememberLiveBlurAvailable())
    SimpleSegmentedSwitch(
        options = options,
        selected = selected,
        onSelect = onSelect,
        label = label,
        palette = controlPalette(),
        trackFill = colors.card.copy(alpha = .80f),
        modifier = modifier,
        icon = icon,
        compact = compact,
        trackModifier = Modifier.surfaceShadow(pill, trackShadow),
        trackScene = glassTrack?.scene,
        parentScene = LocalBackdropSource.current?.scene,
        labelStyle = MaterialTheme.typography.bodyMedium,
    )
}

/** 分段控件下方的说明文字。 */
@Composable
fun SegmentCaption(text: String, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = colors.placeholder,
        modifier = modifier,
    )
}
