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
import com.simplechat.app.ui.common.rememberPressWindowPosition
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
import androidx.compose.runtime.derivedStateOf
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
import com.simplechat.app.ui.common.rememberPressPosition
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


/*
 * Long-press menu-open hover for AI replies: one flat wash over the content,
 * gap and action bar. Full width (bleeds over the list's 16dp horizontal
 * content padding) and square corners.
 */
private const val MessageHoverAlpha = .08f
private val MessageHoverBleed = 16.dp

@Composable
internal fun CompactionBoundaryMarker() {
    val label = stringResource(R.string.compact_boundary_marker)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            // 读屏只读这一整句，不再重复念可见的「已压缩」。
            .clearAndSetSemantics { contentDescription = label },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.size(6.dp))
        Text(
            text = stringResource(R.string.compact_boundary_label),
            style = MaterialTheme.typography.labelSmall,
            color = LocalChatColors.current.placeholder,
        )
    }
}


/**
 * 单条消息 = 内容 + 操作栏。
 *
 * 操作栏对用户消息**右对齐**、对 AI 消息左对齐，跟随内容方向，
 * 免得用户消息下面挂一排左边距对齐的图标，视觉上"跑偏"。
 */

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageRow(
    message: UiMessage,
    rowMenu: RowMenuStateController,
    menuKey: String,
    loadingLabel: String?,
    loadingWordsUseThemeColor: Boolean,
    search: SearchTarget?,
    onDismissSearch: () -> Unit,
    peeked: Boolean,
    /** 这条是否处于「选择文本」态（由列表统一持有，见 `MessageList`）。 */
    selecting: Boolean,
    selectionActive: Boolean,
    sharing: Boolean,
    showActions: Boolean,
    onShare: (() -> Unit)?,
    onDeleteSelectionStart: (() -> Unit)?,
    onSelectingChange: (SelectionState?) -> Unit,
    canContinue: Boolean,
    speakingId: String?,
    readAloudAvailable: Boolean,
    thinkingDisplay: ThinkingDisplaySettings,
    thinkingOverrides: Map<String, Boolean>,
    onSetThinkingExpanded: (String, Boolean) -> Unit,
    onTogglePeek: () -> Unit,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onSpeak: () -> Unit,
    onEdit: () -> Unit,
    onFork: () -> Unit,
    onDelete: (() -> Unit)?,
    favorited: Boolean,
    onFavorite: (() -> Unit)?,
    onFavoriteLongPress: (() -> Unit)? = null,
    onOpenImage: (Attachment) -> Unit,
    onRetry: () -> Unit,
    onStopImage: () -> Unit,
    onChooseModel: (() -> Unit)?,
    onRetryWithoutAttachmentsAndTools: (() -> Unit)?,
    onFoldToggle: () -> Unit,
    onThinkingPanelBounds: ((Rect) -> Unit)? = null,
    /** Fingers on the scrollbar band: suppress row/hover feedback so the bar owns the gesture. */
    scrollBarTouchActive: Boolean = false,
) {
    // Per-row derived state: opening row A's menu must only recompose A (and the
    // previously open row), not every visible message row.
    val menuOpen by remember(rowMenu, menuKey) { derivedStateOf { rowMenu.isOpen(menuKey) } }
    /*
     * 「选择文本」= 让这一条的正文变成可选，**不留任何界面痕迹**：
     * 没有提示条、没有「完成」按钮，点空白处就退出（见
     * `dismissMessageSelectionOnTap`）。为什么不能常驻：`SelectionContainer` 自己也要用
     * **长按**起选，而长按是这一条的菜单入口，两者会抢同一个手势。
     */
    val selectionState = remember(message.id) { SelectionState() }
    val selectionHits = remember(message.id) { com.simplechat.app.ui.markdown.SelectionTextHits() }
    var selectionFromMenu by remember(message.id) { mutableStateOf(false) }
    val view = LocalView.current
    val viewConfiguration = LocalViewConfiguration.current
    val onSelectionChange by rememberUpdatedState(onSelectingChange)
    // Keep just the selected row composed, including its page, registrar and Text nodes.
    // A state object alone cannot preserve anchors after a lazy item is disposed.
    val pinnableContainer = LocalPinnableContainer.current
    DisposableEffect(selecting, pinnableContainer) {
        val pinned = if (selecting) pinnableContainer?.pin() else null
        onDispose { pinned?.release() }
    }
    // 长按落点（窗口坐标）：进入选择态后要在这同一个点上合成一次长按，
    // 让选区**从用户按下去的地方**开始，而不是"先进入模式，再自己长按一次"。
    val (windowPressPosition, windowPressListener) = rememberPressWindowPosition()

    LaunchedEffect(selecting) {
        if (!selecting) {
            selectionState.clear()
            return@LaunchedEffect
        }
        val point = windowPressPosition()
        if (point == null) {
            onSelectionChange(null)
            return@LaunchedEffect
        }
        // 等这一帧把 SelectionContainer 真正挂上（菜单的关闭动画也在同一帧里），再注入
        withFrameNanos { }
        if (selectionFromMenu) delay(SelectionMenuDismissDelayMs)
        if (!selectionHits.selectAt(point, selectionState)) {
            startSelectionAt(view, point, viewConfiguration.longPressTimeoutMillis + 60L)
        }
        if (selectionState.selectedTexts.isEmpty()) onSelectionChange(null)
    }
    LaunchedEffect(selecting, selectionState) {
        if (!selecting) return@LaunchedEffect
        var hadSelection = false
        snapshotFlow { selectionState.selectedTexts.isNotEmpty() }.collect { hasSelection ->
            if (hasSelection) hadSelection = true
            // Native Copy / focus loss also ends the mode. Never leave a hidden gate behind.
            else if (hadSelection) onSelectionChange(null)
        }
    }
    val isUser = message.role == MessageRole.USER
    // 流式未结束时不对这条给出编辑/删除入口，避免和落库打架
    val actionable = !message.streaming

    // 长按落点：菜单跟手从这里弹出，而不是从内容左边缘
    val (pressPosition, pressListener) = rememberPressPosition()
    /*
     * 只有 AI 回复有整行 hover：长按进入菜单时，从内容区到操作栏盖一层很淡的
     * 全宽直角矩形。用户气泡不参与整行蒙版，只在自己的气泡形状内做深浅过渡
     * （见 UserBubble 的按下滑块，已无 Material 水波纹）。AI 回复自己的按下底色
     * 在 AssistantBlock 里关闭，由这一层统一承担，避免两层叠加。
     * 矩形横向补齐列表的 16dp contentPadding，使其贴到屏幕/聊天 pane 两侧；
     * 用 drawWithContent 叠加，不产生裁剪层，超长消息命中不受影响。
     */
    val assistantInteraction = remember { MutableInteractionSource() }
    val assistantPressed by assistantInteraction.collectIsPressedAsState()
    val assistantHover = !isUser && !scrollBarTouchActive && (menuOpen || assistantPressed)
    val hoverAlpha by animateFloatAsState(
        targetValue = if (assistantHover) 1f else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "messageHover",
    )
    val hoverTint = MaterialTheme.colorScheme.onSurface

    // 菜单作为**插槽**注入内容内部：Popup 以父节点为锚，
    // 落点坐标因此与锚点同坐标系，直接相加即可。
    val menu: @Composable () -> Unit = {
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { rowMenu.dismiss() },
            touchPoint = pressPosition(),
        ) {
            AppMenuItem(stringResource(R.string.action_copy), AppIcons.Copy) {
                rowMenu.dismiss()
                onCopy()
            }
            AppMenuItem(stringResource(R.string.action_select_text), AppIcons.TextSelect) {
                rowMenu.dismiss()
                selectionFromMenu = true
                onSelectingChange(selectionState)
            }
            /*
             * 未收藏 → 「收藏」；已收藏 → 只给「管理收藏」（打开收藏夹面板），
             * 不再把「取消收藏」放在长按菜单里 —— 取消走操作栏的星标，
             * 长按菜单里放一个和"管理"挨着的危险项，很容易点错（docs/47 §47.10）。
             */
            if (onFavorite != null && !favorited) AppMenuItem(
                stringResource(R.string.favorites_add),
                AppIcons.Star,
            ) {
                rowMenu.dismiss()
                onFavorite()
            }
            if (favorited && onFavoriteLongPress != null) AppMenuItem(
                stringResource(R.string.favorites_choose),
                AppIcons.FolderStar,
            ) {
                rowMenu.dismiss()
                onFavoriteLongPress()
            }
            if (onShare != null) AppMenuItem(stringResource(R.string.action_share), AppIcons.Share) {
                rowMenu.dismiss()
                onShare()
            }
            if (!isUser) {
                AppMenuItem(stringResource(R.string.msg_regenerate), AppIcons.Refresh) {
                    rowMenu.dismiss()
                    onRegenerate()
                }
                // 续写：只在真能续的时候出现（见 ContinuePolicy 的五条否决）
                if (canContinue) {
                    AppMenuItem(stringResource(R.string.msg_continue), AppIcons.Play) {
                        rowMenu.dismiss()
                        onContinue()
                    }
                }
            }
            AppMenuItem(stringResource(R.string.action_edit), AppIcons.Edit) {
                rowMenu.dismiss()
                onEdit()
            }
            // 建设性操作，放在危险操作分隔线之前
            AppMenuItem(stringResource(R.string.msg_fork_from_here), AppIcons.MessageSquarePlus) {
                rowMenu.dismiss()
                onFork()
            }
            if (onDelete != null || onDeleteSelectionStart != null) AppMenuDivider()
            if (onDelete != null) {
                AppMenuItem(stringResource(R.string.action_delete), AppIcons.Trash, destructive = true) {
                    rowMenu.dismiss()
                    onDelete()
                }
            }
            if (onDeleteSelectionStart != null) {
                AppMenuItem(stringResource(R.string.share_select_delete), AppIcons.ListChecks) {
                    rowMenu.dismiss()
                    onDeleteSelectionStart()
                }
            }
        }
    }

    // Coordinate tracking is needed only after this row enters selection, not during normal scrolling.
    CompositionLocalProvider(com.simplechat.app.ui.markdown.LocalSelectionTextHits provides selectionHits.takeIf { selecting }) {
    SearchHighlightHost(search, onDismissSearch) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(windowPressListener)
            .then(
                if (isUser) Modifier else Modifier.drawWithContent {
                    drawContent()
                    if (hoverAlpha > 0f) {
                        val bleed = MessageHoverBleed.toPx()
                        drawRect(
                            color = hoverTint.copy(alpha = MessageHoverAlpha * hoverAlpha),
                            topLeft = Offset(-bleed, 0f),
                            size = Size(size.width + bleed * 2f, size.height),
                        )
                    }
                },
            ),
    ) {
        when (message.role) {
            MessageRole.USER -> {
                val userContent: @Composable () -> Unit = {
                    UserBubble(
                        message = message,
                        interactive = actionable && !selectionActive,
                        selecting = selecting,
                        selectionState = selectionState,
                        // 点一下就进「修改输入」（对齐官方入口习惯）
                        onClick = onEdit,
                        onLongClick = { rowMenu.open(menuKey) },
                        onOpenImage = onOpenImage,
                        menu = menu,
                        pressListener = pressListener,
                        hovered = menuOpen && !scrollBarTouchActive,
                        suppressPressFeedback = scrollBarTouchActive,
                        onFoldToggle = onFoldToggle,
                    )
                }
                if (LocalTypographySettings.current == null) userContent()
                else TypographyCategory(FontSlot.USER, userContent)
            }

            MessageRole.ASSISTANT -> {
                val assistantContent: @Composable () -> Unit = { AssistantBlock(
                message = message,
                onThinkingPanelBounds = onThinkingPanelBounds,
                loadingLabel = loadingLabel,
                loadingWordsUseThemeColor = loadingWordsUseThemeColor,
                interactive = actionable && !selectionActive,
                selecting = selecting,
                selectionState = selectionState,
                thinkingDisplay = thinkingDisplay,
                thinkingOverrides = thinkingOverrides,
                onSetThinkingExpanded = onSetThinkingExpanded,
                reasoningSearchRequest = search?.takeIf { it.reasoningMatch }?.request,
                // 点一下 = 看这条是谁写的、占多少 token（再点收起）
                onClick = onTogglePeek,
                onLongClick = { rowMenu.open(menuKey) },
                onDoubleClick = { selectionFromMenu = false; onSelectingChange(selectionState) },
                onOpenImage = onOpenImage,
                onRetry = onRetry,
                onStopImage = onStopImage,
                onChooseModel = onChooseModel,
                onRetryWithoutAttachmentsAndTools = onRetryWithoutAttachmentsAndTools,
                menu = menu,
                pressListener = pressListener,
                interactionSource = assistantInteraction,
                pressFeedback = false,
                // 与用户气泡同一条补偿：展开思考内容时"上方固定、向下展开"
                onFoldToggle = onFoldToggle,
                ) }
                if (LocalTypographySettings.current == null) assistantContent()
                else TypographyCategory(FontSlot.ASSISTANT, assistantContent)
            }
        }

        if (showActions && !sharing && !isUser) {
            Spacer(Modifier.size(MessageGap))
            if (actionable) {
                MessageActions(
                    message = message,
                    peeked = peeked,
                    canContinue = canContinue,
                    speaking = speakingId == message.id,
                    readAloudAvailable = readAloudAvailable,
                    onCopy = onCopy,
                    onRegenerate = onRegenerate,
                    onContinue = onContinue,
                    onSpeak = onSpeak,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    favorited = favorited,
                    onFavorite = onFavorite,
                    onFavoriteLongPress = onFavoriteLongPress,
                )
            } else {
                /*
                 * 流式结束后操作栏会原地出现。这里先占住与 MessageActions 等高的位置，
                 * 避免结束时尾条突然增高，跟底滚动把正在读的正文整体往上顶。
                 */
                Spacer(Modifier.height(ActionButtonSize))
            }
        }
    }
    }
    }
}


/**
 * 用户消息：右对齐浅蓝气泡，黑字。最大宽度约屏宽 82%。
 *
 * 交互（点击进编辑 / 长按出菜单）挂在**气泡自己**身上，且 `clip` 在
 * `combinedClickable` **之前** —— 水波纹才会被裁成气泡的形状。
 * 之前把点击挂在整行 `fillMaxWidth()` 的 Box 上，水波纹横贯全屏，
 * 和气泡形状完全对不上。
 */
