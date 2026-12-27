package com.simplechat.app.ui.chat

import androidx.compose.animation.AnimatedContent
import com.simplechat.app.ui.markdown.rememberSearchTextDecoration
import com.simplechat.app.ui.markdown.rememberSmoothReveal
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.Res
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalFloatingBaseOpacity
import com.simplechat.app.ui.theme.ProcessTextStyle



@Composable
internal fun Chip(
    text: String,
    failed: Boolean = false,
    leadingCheck: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalChatColors.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.card)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingCheck) {
            Icon(
                imageVector = if (failed) AppIcons.Close else AppIcons.Check,
                contentDescription = null,
                tint = if (failed) colors.danger else colors.processText,
                modifier = Modifier.size(12.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (failed) colors.danger else colors.processText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


/**
 * 正文下方的来源胶囊：叠放的站点图标 + 「N 个来源」，点开是完整的搜索结果面板。
 *
 * 原先是一排横向滚动的「编号 + 站点名」小块，来源一多就挤出屏幕，
 * 而且每块只能打开一条。现在收成一枚胶囊：前几个站点的图标叠在一起，
 * 告诉用户"参考了哪些网站"，要看细节就点开面板。
 * 具体某一条仍可以从正文角标直接点 —— 两条路用的是同一套编号。
 */

@Composable
fun SourcesStrip(
    sources: List<SourceRef>,
    onOpenSources: (List<SourceRef>) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return
    val colors = LocalChatColors.current
    val fill = colors.card.copy(alpha = LocalFloatingBaseOpacity.current)
    // 同一站点只露一次图标：搜索结果常有同站多页
    val faces = remember(sources) { sources.distinctBy { it.siteName.ifBlank { it.url } }.take(MaxStackedIcons) }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(fill)
            .clickable { onOpenSources(sources) }
            .padding(start = 5.dp, end = 11.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            faces.forEachIndexed { i, source ->
                SiteIcon(
                    source = source,
                    size = StackedIconSize,
                    ring = fill,
                    modifier = Modifier
                        .padding(start = StackedIconStep * i)
                        // 先出现的压在上面：从左往右读，第一个最完整
                        .zIndex((faces.size - i).toFloat()),
                )
            }
        }
        Spacer(Modifier.width(7.dp))
        Text(
            text = pluralStringResource(R.plurals.search_sources, sources.size, sources.size),
            style = MaterialTheme.typography.labelMedium,
            color = colors.processText,
            maxLines = 1,
        )
    }
}


internal const val MaxStackedIcons = 4

internal val StackedIconSize = 18.dp

internal val StackedIconStep = 12.dp
