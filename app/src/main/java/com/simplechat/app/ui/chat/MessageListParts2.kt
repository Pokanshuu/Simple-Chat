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
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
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


@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserBubble(
    message: UiMessage,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    /** 「选择文本」态：正文外包一层 `SelectionContainer`（见 `MessageRow`）。 */
    selecting: Boolean = false,
    selectionState: SelectionState = remember { SelectionState() },
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onOpenImage: (Attachment) -> Unit = {},
    menu: @Composable () -> Unit = {},
    /** 旁听落点用（不消费事件），菜单据此跟手弹出。 */
    pressListener: Modifier = Modifier,
    /**
     * 长按菜单是否打开中。用户气泡不做整行 hover，只在自身气泡形状内做
     * 深浅过渡（菜单打开期间保持；父级整行 hover 只给 AI 回复）。
     */
    hovered: Boolean = false,
    /** true = 气泡不画自己的按下/hover 过渡（手指在滚动条命中带内）。 */
    suppressPressFeedback: Boolean = false,
    /** 用户展开 / 收起这条气泡时调用 —— 原样转达给外层（见 `MessageList` 的 `onFoldToggle`）。 */
    onFoldToggle: () -> Unit = {},
) {
    val palette = LocalChatColors.current
    val surface = floatingPanelSurface(InterfaceControl.USER_BUBBLE)
    val bubbleShape = BubbleShapeOut
    val foreground = glassContrastForeground(surface, palette.pageBackground, MaterialTheme.colorScheme.onSurface)
    val colors = palette.copy(onUserBubble = foreground)
    /*
     * 用户发言层的自定义字体（设置 → 外观 → 字体 → 我的发言）。
     * 未选择时直接用全局排版本身，不 copy —— 保持原来的常量语义。
     */
    val userFont = LocalTypographyFonts.current.user ?: LocalUserFontFamily.current
    val baseBodyStyle = MaterialTheme.typography.bodyLarge
    val categoryTextColor = LocalTypographyTextColor.current
    val userTextStyle = if (userFont == null) baseBodyStyle else baseBodyStyle.copy(fontFamily = userFont)

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxBubbleWidth = maxWidth * 0.82f
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            /*
             * ⚠️ 这里**不能用 `clip`** —— 见设计文档 §31。
             *
             * `clip` 会给气泡挂一层**带裁剪的图形层**。超长消息的气泡能有几十万像素高，
             * 一旦超过平台的图形层上限，这层就废了：内容照画，
             * **命中测试却只认到某个高度为止** —— 表现正是"气泡上半能点、下半点不动"，
             * 长按同样没反应。
             *
             * 实测（1 万行刻度消息，13.6 万 px 深处）：
             * `clip` 在 → 点不动；去掉 `clip` → 立刻点得动；只去水波纹 → 仍点不动。
             * 也就是说：**凶手是裁剪层，水波纹是清白的。**
             *
             * 形状改由 `background(color, shape)` 画 —— 画一个圆角矩形，**不产生图形层**，
             * 视觉与 `clip` 完全一致。按压反馈同理：水波纹要靠 `clip` 才能裁成圆角，
             * 于是换成**按下时铺一层同形状的浅色** —— 形状天然正确，也不需要层。
             */
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val hoverActive = (pressed || hovered) && !suppressPressFeedback
            val hoverAlpha by animateFloatAsState(
                targetValue = if (hoverActive) 1f else 0f,
                animationSpec = tween(durationMillis = 120),
                label = "userBubbleHover",
            )
            /*
             * 按下反馈统一用 main 的「按下铺底色」，不挂 Material ripple / `clip` 层：
             * - Material ripple 会在整个长按期间持续请求重绘，和菜单弹出动画叠加后
             *   实测长按弹菜单约 90 帧、p99 117–150ms；改成按下底色后仅 19 帧、p99 57ms
             *   （与 main 一致）。
             * - 不挂 `clip` 也避免超长气泡的裁剪图形层导致下半部分点击/长按失效
             *   （实测 1 万行 / 13.6 万 px；见本段注释与设计文档 §31）。
             */
            val fadePx = with(LocalDensity.current) { UserBubbleFadeRadius.toPx() }
            /*
             * 折叠状态要在**气泡这一层**就用到（底部那条渐隐画在气泡上），
             * 所以提到最外面声明 —— 放进正文块里的话这里够不着。
             */
            var expanded by remember(message.id) { mutableStateOf(false) }
            var folded by remember(message.id) { mutableStateOf(false) }
            val search = LocalSearchHighlight.current
            LaunchedEffect(search?.request) {
                if (search != null && message.content.contains(search.query, ignoreCase = true)) expanded = true
            }

            Box(
                modifier = Modifier
                    .widthIn(max = maxBubbleWidth)
                    .userBubbleBackground(bubbleShape, surface)
                    // 覆盖整个气泡（含 padding 圆角区）的按压/hover 浅色层：
                    // 用透明度做深浅过渡；不用 Material ripple / clip，长按期间不持续重绘。
                    .drawWithCache {
                        val hoverPath = Path().apply {
                            addOutline(bubbleShape.createOutline(size, layoutDirection, this@drawWithCache))
                        }
                        onDrawBehind {
                            if (hoverAlpha > 0f) {
                                drawPath(hoverPath, colors.onUserBubble.copy(alpha = 0.07f * hoverAlpha))
                            }
                        }
                    }
                    .then(pressListener)
                    .combinedClickable(
                        interactionSource = interaction,
                        // No Material ripple: its long-press invalidation loop stalls the menu animation.
                        indication = null,
                        enabled = interactive,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    /*
                     * 附件排在文字**上面**：图片是"我给它看的东西"，
                     * 文字是"我要说的话"，从上往下读正好是这个顺序。
                     *
                     * 图片自己带点击（放大查看），会吃掉这一下 ——
                     * 不会顺手把整条消息带进编辑态。
                     */
                    CompositionLocalProvider(LocalChatColors provides colors) {
                        MessageAttachments(
                            attachments = message.attachments,
                            onOpenImage = onOpenImage,
                            inUserBubble = true,
                        )
                    }
                    if (message.content.length > LARGE_MESSAGE_CHARS) {
                        LargeMessageBody(message.content, userFont)
                    } else if (message.content.isNotBlank()) {
                        /*
                         * 超长正文的**两态渲染**（根因与实测见设计文档 §31）：
                         *
                         * - **收起态**：`maxLines` 卡住高度 —— 高度有界，命中测试就不会丢；
                         * - **展开态**：切成多块 `Text` 渲染（`textChunks`），
                         *   和 AI 回复走同一套路子，几十万像素也整条点得动。
                         *
                         * ⚠️ 顺带记住那条判据：**别给高度无界的节点挂 `clip` / `graphicsLayer`** ——
                         * 超长气泡上那层图形层会失效，命中测试只认到某个高度为止。
                         */
                        val chunks = remember(message.content) { textChunks(message.content) }

                        Box {
                            Column(
                                modifier = Modifier
                                    /*
                                     * 展开 / 缩回的动画。
                                     *
                                     * 挂在这一层（正文容器）上：外层气泡尺寸跟着它走，
                                     * 于是整条气泡平滑地长高 / 收回。
                                     *
                                     * `animateContentSize` 只是把**量出来的尺寸**做插值并裁剪，
                                     * 文字本身不重排 —— 所以 20 万字也是一次"掀开"，
                                     * 而不是让眼睛去追一段疯狂滚动的文字。
                                     *
                                     * ⚠️ **只在可折叠的长消息上挂**：普通消息的高度不需要插值，
                                     * 而高度被插值意味着列表在动画期间反复重锚 —— 那是另一种"跳"。
                                     */
                                    .then(
                                        if (folded) {
                                            Modifier.animateContentSize(
                                                animationSpec = tween(
                                                    durationMillis = FoldAnimMs,
                                                    easing = MotionEasing,
                                                ),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                            ) {
                                /*
                                 * 选择态：正文外面套一层 `SelectionContainer`，长按即可起选、
                                 * 拖动拉选区，系统工具栏自带复制 / 全选。
                                 *
                                 * 平时不套：那样长按会被选区抢走，而本行的长按是**菜单**。
                                 */
                                SelectableText(selecting, selectionState) {
                                    if (expanded) {
                                        /*
                                         * 展开态：切成多块。
                                         * 外面套一个**无间距**的 Column —— 外层那个
                                         * `spacedBy(8.dp)` 是给"附件 ↔ 正文"用的，
                                         * 块之间加间距会凭空多出一堆空行。
                                         */
                                        Column {
                                            // SelectionContainer places direct children at (0, 0).
                                            // Keep chunks in one vertical layout in both modes.
                                            chunks.forEach { chunk ->
                                                val (searchModifier, onSearchLayout) = rememberSearchTextDecoration(chunk)
                                                Text(
                                                    text = chunk,
                                                    modifier = searchModifier,
                                                    onTextLayout = onSearchLayout,
                                                    style = userTextStyle,
                                                    color = categoryTextColor ?: colors.onUserBubble,
                                                )
                                            }
                                        }
                                    } else {
                                        /*
                                         * ⚠️ 收起态这个 `Text` **必须始终被组合**。
                                         *
                                         * 它的 `onTextLayout` 是唯一能判定"是否超行"的
                                         * 信号源。先前把它放在 `if (folded)` 里，
                                         * 而 `folded` 初始为 false —— 于是这个 Text
                                         * 永远不会被组合、`folded` 永远是 false，
                                         * 折叠功能**从来没生效过**（一个自锁的死循环）。
                                         */
                                        Text(
                                            text = message.content,
                                            modifier = if (folded) Modifier.graphicsLayer {
                                                compositingStrategy = CompositingStrategy.Offscreen
                                            }.drawWithContent {
                                                drawContent()
                                                drawRect(
                                                    brush = Brush.radialGradient(
                                                        colors = listOf(Color.Black, Color.Transparent),
                                                        center = Offset(size.width, size.height),
                                                        radius = fadePx,
                                                    ),
                                                    blendMode = BlendMode.DstOut,
                                                )
                                            } else Modifier,
                                            style = userTextStyle,
                                            color = categoryTextColor ?: colors.onUserBubble,
                                            maxLines = UserBubbleCollapsedLines,
                                            overflow = TextOverflow.Clip,
                                            onTextLayout = { folded = it.didOverflowHeight },
                                        )
                                    }
                                }
                            }

                            if (folded) {
                                /*
                                 * 右下角折叠按钮：**半透明胶囊**。
                                 *
                                 * 用半透明而不是实心底 —— 实心圆贴在气泡角上像一块硬片，太丑；
                                 * 半透明让下面的气泡与淡出的正文透出来，边缘自然化开。
                                 *
                                 * ⚠️ 但它必须有底色（哪怕半透明）：右下角正是渐隐最深的地方，
                                 * 只剩一根线的话会糊在淡出的文字里，看着像被盖住。
                                 * 它在渐隐**之后**绘制（是渐隐那一层的下一个兄弟），所以压在遮罩上方。
                                 */
                                Box(modifier = Modifier.align(Alignment.BottomEnd)) {
                                    IconCircleButton(
                                        icon = if (expanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
                                        contentDescription = if (expanded) stringResource(R.string.md_collapse) else stringResource(R.string.msg_expand_all),
                                        onClick = {
                                            expanded = !expanded
                                            // 先通知外层别跟底，否则展开的高度立刻被吃掉、按钮跑掉
                                            onFoldToggle()
                                        },
                                        size = UserBubbleFoldButtonSize,
                                        width = UserBubbleFoldButtonWidth,
                                        shape = PillShape,
                                        iconSize = 14.dp,
                                        background = colors.card.copy(alpha = 0.72f),
                                        tint = foreground,
                                    )
                                }
                            }
                        }
                    }
                }
                menu()
            }
        }
    }
}


/**
 * AI 消息：左对齐、无气泡，过程面板 + 正文。
 *
 * 长按出菜单，水波纹裁成圆角块（不再是整行矩形）。
 */
