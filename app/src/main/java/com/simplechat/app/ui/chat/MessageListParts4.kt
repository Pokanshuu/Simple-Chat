package com.simplechat.app.ui.chat

import android.content.res.Configuration

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import dev.simpleui.android.rememberPressWindowPosition
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Rect
import com.simplechat.app.ui.markdown.LocalSearchViewport
import com.simplechat.app.ui.markdown.SearchViewport
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.resolveThinkingExpanded
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.ui.common.ReadAloudEnabled
import com.simplechat.app.ui.common.RowMenuStateController
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.BubbleShapeOut
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.CopyIconButton
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.SoftShape
import dev.simpleui.android.rememberPressPosition
import com.simplechat.app.ui.markdown.MarkdownText
import com.simplechat.app.ui.markdown.LocalCitationClick
import com.simplechat.app.ui.markdown.MarkdownWithMath
import com.simplechat.app.ui.markdown.SearchHighlightHost
import com.simplechat.app.ui.markdown.LocalSearchHighlight
import com.simplechat.app.ui.markdown.rememberSearchTextDecoration
import com.simplechat.app.ui.theme.ChatColors
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.userBubbleBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.glassContrastForeground
import com.simplechat.app.ui.theme.LocalAssistantFontFamily
import com.simplechat.app.ui.theme.LocalUserFontFamily
import com.simplechat.app.ui.theme.LocalTypographySettings
import com.simplechat.app.ui.theme.LocalTypographyFonts
import com.simplechat.app.ui.theme.LocalTypographyTextColor
import com.simplechat.app.ui.theme.TypographyCategory
import com.simplechat.app.data.FontSlot
import com.simplechat.app.ui.common.PillShape
import androidx.compose.animation.animateContentSize
import com.simplechat.app.ui.common.MotionEasing
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.compose.foundation.lazy.items


/** 消息下方操作栏：复制 / 续写 / 朗读 / 编辑 / 删除，以及版本切换器。 */
@Composable
internal fun MessageActions(
    message: UiMessage,
    peeked: Boolean,
    canContinue: Boolean,
    speaking: Boolean,
    readAloudAvailable: Boolean,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onSpeak: () -> Unit,
    onEdit: () -> Unit,
    onDelete: (() -> Unit)?,
    onVariantChange: ((Int) -> Unit)? = null,
    favorited: Boolean = false,
    onFavorite: (() -> Unit)? = null,
    onFavoriteLongPress: (() -> Unit)? = null,
) {
    val colors = LocalChatColors.current

    /*
     * 一整行按钮**同一个尺寸、同一个节奏**。
     *
     * 先前的毛病是版本切换器用 26dp/14dp、操作图标用 30dp/16dp，
     * 同一行里两种大小并排，chevron 明显小一圈、还挤在一起。
     *
     * ★ 「重新生成」放在**行尾最右**（对齐官方：其余操作靠左，刷新单独压右边）。
     * 位置本身就是语义：它是对整条回复的动作，不是"又一个编辑按钮"。
     */
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        if (onVariantChange != null) {
            VariantSwitcher(message.variantIndex, message.variantCount, onVariantChange)
            Spacer(Modifier.size(ActionGap))
        }
        CopyIconButton(ActionButtonSize, ActionIconSize, colors.processText, stringResource(R.string.action_copy), onCopy)
        if (message.role == MessageRole.ASSISTANT) {
            // 续写紧挨着「重新生成」原本的位置，两者是同一件事的两个方向（重来 / 接着写）
            if (canContinue) {
                ActionIcon(AppIcons.Play, stringResource(R.string.msg_continue), onContinue, colors)
            }
            // 朗读：进行中换成停止图标，按同一下即停。
            // 不可用时整颗按钮不出现（见 ReadAloudEnabled / readAloudAvailable）——
            // 留着但点了没反应更糟；弹一句"不支持"也一样糟。
            if (ReadAloudEnabled && readAloudAvailable) {
                ActionIcon(
                    if (speaking) AppIcons.Stop else AppIcons.Volume,
                    stringResource(if (speaking) R.string.tts_stop else R.string.tts_speak),
                    onSpeak,
                    colors,
                )
            }
        }
        ActionIcon(AppIcons.Edit, stringResource(R.string.action_edit), onEdit, colors)
        if (onDelete != null) ActionIcon(AppIcons.Trash, stringResource(R.string.action_delete), onDelete, colors)
        if (onFavorite != null) {
            IconCircleButton(
                icon = if (favorited) AppIcons.StarFilled else AppIcons.Star,
                contentDescription = stringResource(
                    if (favorited) R.string.favorites_remove else R.string.favorites_add,
                ),
                onClick = onFavorite,
                size = ActionButtonSize,
                iconSize = ActionIconSize,
                tint = if (favorited) MaterialTheme.colorScheme.primary else colors.processText,
                onLongClick = onFavoriteLongPress,
                onLongClickLabel = stringResource(R.string.favorites_choose),
            )
        }

        /*
         * 中间这块是**弹性空白**：碰一下消息时模型名 · token 数出现在这，
         * 不碰就留空 —— 而右边的刷新按钮因此永远钉在同一处。
         *
         * ⚠️ 权重必须挂在**普通 Box** 上，不能挂在 `AnimatedVisibility` 上：
         * 后者在没有内容时（peeked = false）不占位，刷新按钮就会滑到按钮旁边，
         * 表现是"只有显示模型信息时才居右"。
         */
        Box(modifier = Modifier.weight(1f)) {
            MessageMetaSlot(peeked = peeked, message = message)
        }

        if (message.role == MessageRole.ASSISTANT) {
            ActionIcon(AppIcons.Refresh, stringResource(R.string.msg_regenerate), onRegenerate, colors)
        }
    }
}

/**
 * 弹性空白里的元信息（模型名 · token 数）。
 *
 * 单独抽成 Composable 而不是内联：内联时它处在 `RowScope` 里，
 * `AnimatedVisibility` 会解析成 **`RowScope` 的扩展**（要求有剩余宽度才看得见），
 * 而这里要的是顶层版本 —— 放进自己的作用域，解析结果就确定了。
 */

@Composable
internal fun MessageMetaSlot(peeked: Boolean, message: UiMessage) {
    AnimatedVisibility(
        visible = peeked,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(120)),
    ) {
        MessageMeta(
            message = message,
            modifier = Modifier.padding(start = ActionGap + 8.dp),
        )
    }
}

/**
 * 「选择文本」态的内容包装。
 *
 * 只在用户从长按菜单里**明确进入**选择态时才套 `SelectionContainer`：
 * 平时套着的话，长按会被选区抢走，而长按是这条消息的菜单入口。
 *
 * [state] 由外层持有 —— 进入选择态时要用它做一次 `clear()`，
 * 这样点空白处退出时选区不会残留在下一次。
 */

internal object ShareExcerptMenuKey

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SelectableText(
    selecting: Boolean,
    state: SelectionState,
    content: @Composable () -> Unit,
) {
    // Moving into/out of the registrar must preserve the current page and expanded code blocks.
    val currentContent by rememberUpdatedState(content)
    val body = remember { movableContentOf { currentContent() } }
    if (selecting) {
        val onShareExcerpt = LocalShareExcerpt.current
        val label = stringResource(R.string.share_excerpt)
        SelectionContainer(
            state = state,
            modifier = Modifier.appendTextContextMenuComponents {
                if (onShareExcerpt != null && state.selectedTexts.isNotEmpty()) {
                    item(ShareExcerptMenuKey, label) {
                        val text = state.selectedTexts.joinToString("\n") { it.text }.trim()
                        close()
                        if (text.isNotEmpty()) onShareExcerpt(text)
                    }
                }
            },
        ) { body() }
    } else body()
}

/**
 * 在 [windowPoint] 处**合成一次长按**，让选区从用户按下去的地方开始。
 *
 * 为什么要合成：Compose 没有"按坐标设置选区"的公开接口 —— `SelectionState`
 * 只接受**全局字符偏移**（多段文本还要自己算累计长度），而这里只知道手指落在
 * 屏幕上的哪个点。与其把一套排版几何抄一遍，不如把同一个点上的长按重放一次：
 * 命中测试、行内定位、选区手柄全都走系统原本那条路。
 *
 * 时长 ≥ 系统的长按阈值，否则会被判成"点了一下"（那会把选择态立刻关掉）。
 * 注入的事件只发给本进程的 Compose 视图，不经过窗口路由，也不影响其他 App。
 */

internal suspend fun startSelectionAt(view: View, windowPoint: IntOffset, holdMillis: Long) {
    if (!view.isShown) return
    val origin = IntArray(2)
    view.getLocationInWindow(origin)
    val x = (windowPoint.x - origin[0]).toFloat()
    val y = (windowPoint.y - origin[1]).toFloat()
    val downTime = SystemClock.uptimeMillis()
    val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
    view.dispatchTouchEvent(down)
    down.recycle()
    var completed = false
    try {
        delay(holdMillis)
        completed = true
    } finally {
        // Cancellation (navigation / dismissal) must terminate the injected pointer too.
        val action = if (completed) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL
        val end = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        view.dispatchTouchEvent(end)
        end.recycle()
    }
}

/**
 * 进入选择态后、注入长按前的等待。
 *
 * 要盖住两件事：`SelectionContainer` 得先挂上，菜单的**关闭动画**（140ms）也得走完 ——
 * 菜单还是个 focusable 的独立窗口，没关干净时注入的按下有可能被它吃掉。
 */

internal const val SelectionMenuDismissDelayMs = 160L

/**
 * 「这条是谁写的、占多少 token」。
 *
 * token 数**算的是它进上下文的那部分**：正文 + 附件。
 * 思维链不计 —— 它只在本地展示，构造请求时不回传（§11.1），
 * 算进去会让这个数字与实际占用对不上。
 */

@Composable
internal fun MessageMeta(message: UiMessage, modifier: Modifier = Modifier) {
    val colors = LocalChatColors.current
    val attachmentSummary = attachmentTokenSummary(message.attachments)
    val tokens = TokenEstimate.of(message.content) + attachmentSummary.tokens
    val unknown = attachmentSummary.unknownCount.takeIf { it > 0 }?.let {
        stringResource(R.string.message_unknown_attachments, it)
    }

    // 老数据（v3 以前）没有 model 这一列 → 只显示 token 数，不猜一个模型填上去
    val label = listOfNotNull(
        message.model?.takeIf { it.isNotBlank() },
        "$tokens tokens",
        unknown,
    ).joinToString(" · ")

    Text(
        text = label,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = colors.placeholder,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 操作栏统一尺寸 —— 改这里一处，整行跟着变。 */
internal val ActionButtonSize = 30.dp

internal val ActionIconSize = 16.dp

internal val ActionGap = 2.dp

/**
 * 消息内部各段之间的间距：思考栏 ↔ 正文 ↔ 操作栏。
 *
 * **只有一个值** —— 上下两处用同一常量，间距才是真的统一。
 * 先前是「思考栏→正文 14dp、正文→操作栏 6dp」，两头不一致。
 */

internal val MessageGap = 12.dp

/** 用户消息收起时显示几行。超过就折叠 —— 参照官方。 */
internal val UserBubbleCollapsedLines = 10

/** 折叠时右下角渐隐的半径。要够大才有"化开"的感觉，太小就成了一条硬边。 */
internal val UserBubbleFadeRadius = 140.dp

/*
 * 折叠刻度（行数 / 渐隐半径 / 胶囊尺寸）见各自调用点；
 * 折叠**时长**在 `ui/common/Motion.kt` 的 `FoldAnimMs` —— 思考面板用的是同一个。
 */

/** 折叠按钮的高。比操作栏的图标按钮小一档 —— 它是挂在气泡里的，不该抢戏。 */
internal val UserBubbleFoldButtonSize = 22.dp

/** 折叠按钮的宽。比高宽出一截 —— 做成**胶囊**，不是圆。 */
internal val UserBubbleFoldButtonWidth = 40.dp

@Composable
internal fun ActionIcon(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    colors: ChatColors,
    destructive: Boolean = false,
) {
    IconCircleButton(
        icon = icon,
        contentDescription = description,
        onClick = onClick,
        size = ActionButtonSize,
        iconSize = ActionIconSize,
        tint = if (destructive) colors.danger else colors.processText,
    )
}

/** 版本切换器 `‹ 2/3 ›`，对应槽位模型的多版本。 */
@Composable
fun VariantSwitcher(
    index: Int,
    count: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val counterStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widestCounter = "${count.coerceAtLeast(1)}/${count.coerceAtLeast(1)}"
    val counterWidth = remember(count, counterStyle, measurer, density) {
        with(density) {
            measurer.measure(text = widestCounter, style = counterStyle).size.width.toDp() + 4.dp
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 与操作栏同一尺寸规格，不再自成一套
        IconCircleButton(
            icon = AppIcons.ChevronLeft,
            contentDescription = stringResource(R.string.msg_variant_prev),
            onClick = { onChange(index - 1) },
            size = ActionButtonSize,
            iconSize = ActionIconSize,
            enabled = index > 0,
            tint = if (index > 0) {
                MaterialTheme.colorScheme.onBackground
            } else {
                colors.placeholder
            },
        )
        Text(
            text = "${index + 1}/$count",
            style = counterStyle,
            color = colors.processText,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(counterWidth)
                .padding(horizontal = 2.dp),
        )
        IconCircleButton(
            icon = AppIcons.ChevronRight,
            contentDescription = stringResource(R.string.msg_variant_next),
            onClick = { onChange(index + 1) },
            size = ActionButtonSize,
            iconSize = ActionIconSize,
            enabled = index < count - 1,
            tint = if (index < count - 1) {
                MaterialTheme.colorScheme.onBackground
            } else {
                colors.placeholder
            },
        )
    }
}
