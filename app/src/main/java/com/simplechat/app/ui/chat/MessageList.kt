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



/**
 * 消息列表。
 *
 * 性能约定（§8）：
 * - 稳定 `key`（消息 id）
 * - 稳定 `contentType`（按角色区分），避免跨类型复用导致的重组
 *
 * 每条消息下方都有**同一套操作栏**（用户消息也有）：复制 / 重新生成 /
 * 编辑 / 删除，有多个版本时右侧补 `‹ n/m ›`。
 * 长按消息弹菜单 —— 与操作栏功能一致，但少一次精确点击（拇指友好）。
 */

@Composable
fun MessageList(
    messages: List<UiMessage>,
    modifier: Modifier = Modifier,
    rows: List<MessageListEntry> = messageListEntries(messages, false),
    /**
     * 压缩摘要覆盖到的最后一条消息 id。
     *
     * 在它下面画一个主题色小圆点：圆点之前的消息只存在于本地，
     * 摘要已经代替它们发给模型。传 null 表示当前没有生效的压缩。
     */
    compactionBoundaryId: String? = null,
    listState: LazyListState = rememberLazyListState(),
    /**
     * 上报「当前第一条可见消息」里思考面板的窗口坐标。
     *
     * 顶部吸附遮罩靠它判断"思考内容滑到哪了"（docs/47 §47.8）：只上报第一条可见消息，
     * 别的条目滚过去不算 —— 否则正文都读完了胶囊还挂着。
     */
    onThinkingPanelBounds: ((UiMessage, Rect) -> Unit)? = null,
    /**
     * 列表内边距。
     *
     * 底部要留给**浮在列表之上的输入栏** —— 输入栏不再占位、而是盖在消息区上面，
     * 不给这块留白的话最后一条消息会永远被压在输入栏底下，滚不出来。
     */
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    onCopy: (UiMessage) -> Unit = {},
    onRegenerate: (UiMessage) -> Unit = {},
    /** 继续生成：接着这条回复往下写（只有扩展通道能续，见 `ContinuePolicy`）。 */
    onContinue: (UiMessage) -> Unit = {},
    supportsContinuation: Boolean = true,
    /** 朗读这条回复（系统 / DeepSeek 官方 TTS）。 */
    onSpeak: (UiMessage) -> Unit = {},
    /**
     * 当前音色**能不能出声**。
     *
     * 官方音色只在「服务商 = DeepSeek 官方 + Key 已填」时可用；不可用时
     * 整颗朗读按钮不显示 —— 点下去再弹一句"不支持"是最差的两种体验的组合。
     */
    readAloudAvailable: Boolean = true,
    /** 正在朗读的那条消息 id。 */
    speakingId: String? = null,
    onEdit: (UiMessage) -> Unit = {},
    onFork: (UiMessage) -> Unit = {},
    onDelete: ((UiMessage) -> Unit)? = null,
    onVariantChange: (UiMessage, Int) -> Unit = { _, _ -> },
    onOpenImage: (UiMessage, Attachment) -> Unit = { _, _ -> },
    onRetry: (UiMessage) -> Unit = {},
    onStopImage: () -> Unit = {},
    onChooseModel: (() -> Unit)? = null,
    onRetryWithoutAttachmentsAndTools: ((UiMessage) -> Unit)? = null,
    /**
     * 用户展开 / 收起某个折叠块（思考面板、超长用户气泡）时调用。
     *
     * 只当**信号**用，不带数值 —— 具体怎么处理由调用方定（`ChatScreen` 用它
     * 停止自动跟底，见那里的说明）。早先这里是 `onFoldResize(Δpx)`，
     * 在"底部为原点"的时代给视口做开环补偿；改回顶部为原点后锚定天然正确，
     * 那份补偿已无用（调用方传的是 `{}`），只剩下这套 Δ 记账在空转。
     */
    onFoldToggle: () -> Unit = {},
    /**
     * 思考过程展示策略（设置页「对话行为」）。
     *
     * 只决定**没有手动覆盖时**的展开状态：生成中看 `effectiveDuring()`，
     * 思维链收口后看 `effectiveAfter()`。
     */
    thinkingDisplay: ThinkingDisplaySettings = ThinkingDisplaySettings(),
    /** 逐条手动展开状态：`messageId -> 是否展开`，由 ViewModel 持有（滑走再滑回不丢）。 */
    thinkingOverrides: Map<String, Boolean> = emptyMap(),
    /** 用户手动展开 / 折叠某条消息的思考面板（写回 ViewModel 的覆盖表）。 */
    onSetThinkingExpanded: (String, Boolean) -> Unit = { _, _ -> },
    searchTarget: SearchTarget? = null,
    onDismissSearch: () -> Unit = {},
    searchBottomObstructionPx: () -> Int = { 0 },
    searchPlacementReset: Long = 0,
    textSelection: MessageTextSelection = remember { MessageTextSelection() },
    shareSelection: MessageShareSelection? = null,
    onShare: ((UiMessage) -> Unit)? = null,
    onDeleteSelectionStart: ((UiMessage) -> Unit)? = null,
    onShareExcerpt: ((UiMessage, String) -> Unit)? = null,
    loadingLabelFor: (String) -> String? = { null },
    loadingWordsUseThemeColor: Boolean = true,
    favoriteIds: Set<String> = emptySet(),
    onFavorite: ((UiMessage) -> Unit)? = null,
    onFavoriteLongPress: ((UiMessage) -> Unit)? = null,
    /** 手指在滚动条命中带内时，消息行抑制自己的 hover/按压反馈，避免和滚动条抢手感。 */
    scrollBarTouchActive: Boolean = false,
) {
    /*
     * 「谁被碰过」。
     *
     * 碰一下 AI 回复，它的**模型名与 token 数**就出现在操作栏旁边；
     * 手指一动（开始滚动）或碰到别的消息就换人。
     *
     * 做成**瞬态**是刻意的：常驻会在每条回复下面都挂一行没人读的小字，
     * 而这两条信息属于"偶尔想看一眼"。
     *
     * 只给 AI 回复 —— 用户消息那行没有操作栏（本来就刻意不放图标），
     * 而且它的点击已经是「编辑」，没有余量再挂一个手势。
     */
    var peekedId by remember { mutableStateOf<String?>(null) }
    val shareMessages = if (onShare != null || shareSelection?.active == true) messages.toList() else emptyList()
    val shareGroups = remember(shareMessages) {
        messageShareGroups(shareMessages)
    }
    val shareGroupByMessage = remember(shareGroups) {
        shareGroups.flatMap { group -> group.messages.map { it.id to group } }.toMap()
    }
    // 气泡长按菜单目标归页面级 RowMenuStateController（纯 Kotlin 状态）所有（单句柄，不逐行创建）。
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                // 只有"碰一下看元信息"是即时的：手指一动就收起。
                if (scrolling) peekedId = null
            }
    }

    // Deletion / branch switches must not leave a selection mode with no message.
    val currentMessages by rememberUpdatedState(messages)
    LaunchedEffect(textSelection) {
        snapshotFlow { textSelection.messageId?.takeUnless { id -> currentMessages.any { it.id == id } } }
            .collect { missingId -> if (missingId != null) textSelection.dismiss(missingId) }
    }

    var viewport by remember { mutableStateOf(Rect.Zero) }
    /*
     * 只有**带搜索词**的定位才加"上下空出半屏、把命中内容摆中间"的搜索留白。
     * 收藏页跳转是 searchTarget(messageId, query = "")：它只需要把消息滚到可见位置，
     * 不该像搜索那样把整页撑出一大块空白（用户反馈的"从收藏跳过来上下多出空白"）。
     */
    val inlineSearch = searchTarget?.takeIf { it.query.isNotBlank() }
    val visibleBounds = if (searchTarget != null) {
        Rect(viewport.left, viewport.top, viewport.right,
            (viewport.bottom - searchBottomObstructionPx()).coerceAtLeast(viewport.top))
    } else viewport
    val searchViewport = remember(visibleBounds, listState) {
        SearchViewport(visibleBounds) { listState.scrollBy(it) }
    }
    // Allow first/last hits to reach the upper center. Keep room after fading until a new message/branch arrives.
    var searchSpacePx by remember(messages.lastOrNull()?.id, searchPlacementReset) { mutableStateOf(0f) }
    androidx.compose.runtime.SideEffect {
        if (inlineSearch != null) searchSpacePx = visibleBounds.height
    }
    val searchSpace = with(LocalDensity.current) { searchSpacePx.toDp() }
    val searchContentPadding = remember(contentPadding, searchSpace) {
        object : PaddingValues by contentPadding {
            override fun calculateTopPadding() = contentPadding.calculateTopPadding() + searchSpace * 0.38f
            override fun calculateBottomPadding() = contentPadding.calculateBottomPadding() + searchSpace * 0.62f
        }
    }
    HistoryPrewarmEffect(listState, messages) { rows.getOrNull(it)?.messageIndex ?: 0 }
    CompositionLocalProvider(LocalSearchViewport provides searchViewport) {
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { viewport = it.boundsInWindow() }
            .dismissMessageSelectionOnTap(textSelection),
        contentPadding = searchContentPadding,

        /*
         * ⚠️ **顶部为原点（对齐官方）。这一行是流式不滑动的根。**
         *
         * 锚点钉在条目的**顶边**，而流式消息永远是**最后一条** ——
         * 它长高是长在自己的**底边**，也就是长在视口**下方**：
         * 屏上已显示的内容**纹丝不动**，不需要任何补偿代码。
         *
         * 反过来用 `reverseLayout = true`（锚点钉**底边**）：同一条消息在底边
         * 继续长 = 把已显示内容整体往上顶。实测 0.5 秒滑走 861px 且手拦不住，
         * 这正是之前四轮都想"补偿掉"的那个现象 —— 它不该补，该换方向。
         *
         * 落点"点进对话就是底部"由 `LazyListState(initialFirstVisibleItemIndex =
         * Int.MAX_VALUE)` 解决（下标给到末尾之外，LazyList 自动夹到最后一条）。
         * 那是**布局参数**而不是一次滚动，所以首帧就在底部。
         */
        reverseLayout = false,
    ) {
        items(
            /*
             * 正序喂进去：最旧一条在下标 0（= 视觉顶部），最新的在最后。
             * 与列表方向一致，不再需要 `asReversed()`。
             */
            items = rows,
            key = { it.key },
            contentType = { if (it.footer) "actions" else it.message.role },
        ) { entry ->
            val message = entry.message
            val reportThinkingBounds: ((Rect) -> Unit)? = onThinkingPanelBounds?.let { report ->
                { rect ->
                    val firstId = rows.getOrNull(listState.firstVisibleItemIndex)?.message?.id
                    if (message.id == firstId) {
                        report(message, rect)
                    }
                }
            }
            val topGap = if (entry.footer) MessageGap else if (entry.messageIndex > 0) 18.dp else 0.dp
            // 边界只画一次：有操作栏时画在 footer 下面，没有时画在消息本体下面。
            val showCompactionBoundary = compactionBoundaryId != null &&
                message.id == compactionBoundaryId &&
                (entry.footer || !entry.separateActions) &&
                !message.deletedNavigation
            Column(Modifier.padding(top = topGap)) {
            if (entry.footer || message.deletedNavigation) {
                if (!message.deletedNavigation && message.role == MessageRole.ASSISTANT) {
                    MessageActions(
                        message, peekedId == message.id,
                        supportsContinuation && canContinueReply(message, entry.lastOnPath),
                        speakingId == message.id, readAloudAvailable,
                        { onCopy(message) }, { onRegenerate(message) }, { onContinue(message) },
                        { onSpeak(message) }, { onEdit(message) }, onDelete?.let { delete -> { delete(message) } },
                        onVariantChange = { onVariantChange(message, it) },
                        favorited = message.id in favoriteIds,
                        onFavorite = onFavorite?.let { { it(message) } },
                        onFavoriteLongPress = onFavoriteLongPress?.let { { it(message) } },
                    )
                } else if (message.variantCount > 1 && shareSelection?.active != true) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = if (message.role == MessageRole.USER) Arrangement.End else Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (message.deletedNavigation) {
                            Text(stringResource(R.string.msg_deleted_navigation), color = LocalChatColors.current.processText)
                        }
                        VariantSwitcher(message.variantIndex, message.variantCount, { onVariantChange(message, it) })
                    }
                }
            } else {
            val sharedGroup = shareGroupByMessage[message.id]
            val row: @Composable () -> Unit = {
            CompositionLocalProvider(LocalShareExcerpt provides onShareExcerpt?.let { share -> { text -> share(message, text) } }) {
            MessageRow(
                message = message,
                rowMenu = rowMenu,
                menuKey = "message:${message.id}",
                scrollBarTouchActive = scrollBarTouchActive,
                onThinkingPanelBounds = reportThinkingBounds,
                loadingLabel = if (message.streaming) loadingLabelFor(message.id) else null,
                loadingWordsUseThemeColor = message.streaming && loadingWordsUseThemeColor,
                search = searchTarget?.takeIf { it.messageId == message.id },
                onDismissSearch = onDismissSearch,
                peeked = peekedId == message.id,
                selecting = textSelection.messageId == message.id,
                selectionActive = textSelection.isActive || shareSelection?.active == true,
                sharing = shareSelection?.active == true,
                showActions = !entry.separateActions,
                onShare = if (onShare != null && sharedGroup?.available == true) ({ onShare(message) }) else null,
                onDeleteSelectionStart = if (onDeleteSelectionStart != null && sharedGroup?.available == true) {
                    { onDeleteSelectionStart(message) }
                } else null,
                onSelectingChange = { state ->
                    if (state != null) textSelection.begin(message.id, state)
                    else textSelection.dismiss(message.id)
                },
                /*
                 * 能不能续写由**位置 + 状态**共同决定（见 `ContinuePolicy`）。
                 * 「最后一条」在这里判最准：列表本身就是活跃路径。
                 */
                canContinue = supportsContinuation && canContinueReply(message, isLastOnPath = entry.lastOnPath),
                speakingId = speakingId,
                readAloudAvailable = readAloudAvailable,
                thinkingDisplay = thinkingDisplay,
                thinkingOverrides = thinkingOverrides,
                onSetThinkingExpanded = onSetThinkingExpanded,
                /*
                 * 折叠/展开**不需要任何视口补偿**（顶部为原点）。
                 *
                 * 锚点是"最上面那条可见项的顶边"，LazyList 按 (下标, 偏移) 保持不动：
                 * 展开的东西在锚点**之上** → 视口完全不动；在锚点**之下** → 往下长，
                 * 那正是展开该有的样子。
                 *
                 * 唯一会破坏它的是**自动跟底**：展开让内容变高，`canScrollForward`
                 * 立刻变真，跟底那一帧就把整屏往上推 —— 被点的那个按钮于是跑掉。
                 * 所以这里只需要通知外层"用户在看东西了，别再跟"，见 [onFoldToggle]。
                 */
                onFoldToggle = onFoldToggle,
                onTogglePeek = {
                    peekedId = if (peekedId == message.id) null else message.id
                },
                onCopy = { onCopy(message) },
                onRegenerate = { onRegenerate(message) },
                onContinue = { onContinue(message) },
                onSpeak = { onSpeak(message) },
                onEdit = { onEdit(message) },
                onFork = { onFork(message) },
                onDelete = onDelete?.let { delete -> { delete(message) } },
                favorited = message.id in favoriteIds,
                onFavorite = onFavorite?.let { favorite -> { favorite(message) } },
                onFavoriteLongPress = onFavoriteLongPress?.let { pick -> { pick(message) } },
                onOpenImage = { onOpenImage(message, it) },
                onRetry = { onRetry(message) },
                onStopImage = onStopImage,
                onChooseModel = onChooseModel,
                onRetryWithoutAttachmentsAndTools = onRetryWithoutAttachmentsAndTools?.let { retry -> { retry(message) } },
            )
            }
            }
            if (shareSelection?.active == true && sharedGroup != null) {
                ShareSelectableRow(sharedGroup, sharedGroup.id in shareSelection.selectedIds,
                    onToggle = { shareSelection.toggle(sharedGroup) }, content = row)
            } else row()
            }
            if (showCompactionBoundary) CompactionBoundaryMarker()
            }
        }
    }
    }
}


/**
 * 压缩边界：一个主题色小圆点 + 灰色「已压缩」。
 *
 * 点本身是分界，不占满整行；小字负责让这个点无需解释也能看懂。
 * 圆点以上（含圆点所在消息）的内容只存在于本地，发出去的请求里由摘要代替。
 */
