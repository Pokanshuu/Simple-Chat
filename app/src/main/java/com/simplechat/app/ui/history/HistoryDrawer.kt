package com.simplechat.app.ui.history

import com.simplechat.app.ui.common.fadeTopContent
import com.simplechat.app.ui.common.styledClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.db.ConversationEntity
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.RowMenuStateController
import com.simplechat.app.ui.common.SelectionAction
import com.simplechat.app.ui.common.SelectionActionBar
import com.simplechat.app.ui.common.SelectionCheckIcon
import com.simplechat.app.ui.common.SelectionCountLabel
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.surfaceShadow
import dev.chrisbanes.haze.HazePerformanceMode
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.LocalFloatingBaseOpacity
import com.simplechat.app.ui.theme.floatingSurface
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.footerGlassTintAlpha
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.sidebarFooterAcrylicActive
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.InterfaceControl


/**
 * 抽屉是否正在屏幕上（START reveal 已开始）。底栏按钮的 Haze 源只在该值为 true
 * 时建立：抽屉预热/关闭时保留 HistoryDrawerContent 的组合，但不再让隐藏的按钮
 * 持续持有 Haze source/effect（与 main 的 drawerVisible 门控一致）。
 */
internal val LocalDrawerFooterBlurActive = compositionLocalOf { true }

/** 无实时模糊能力时，底栏玻璃按钮的近似不透明底色（避免底下文字透出）。 */
private const val FooterBlurFallbackAlpha = .94f


/**
 * 抽屉内**所有全宽元素**共用的左右内边距。
 *
 * 搜索框、分组标题、会话行高亮都从它取值 —— 之前三处各写各的
 * （16 / 16 / 8dp），高亮块和搜索框左右对不齐，很显眼。
 */

internal val DrawerInset = Space.Screen

internal val FooterActionSize = 48.dp

internal val FooterGap = 8.dp

/**
 * 深色模式下底栏按钮底色在 `colors.card` 上混入的白量。
 *
 * 只提亮一档（7%）：与抽屉底色（设置页同款 #151517）拉开层次。默认深色
 * `card`（#1A1A1C）按 Oklab 混白 7% 后约为 #272729，`onSurface`（#E8E8EA）
 * 压在它上面仍有约 12.2:1 的对比度（原卡片上约 14.2:1）。
 */
internal const val DrawerFooterDarkLift = 0.07f

/**
 * 抽屉底栏按钮（设置 / 收藏胶囊、新对话圆钮）的底色。
 *
 * 浅色沿用卡片白（不做任何偏移）；深色在卡片色里混入少量白，让按钮比
 * 抽屉底色略亮一档，配合投影形成「浮起」的层次。抽成纯函数便于单测。
 */
internal fun drawerFooterTint(card: Color, dark: Boolean): Color =
    if (dark) lerp(card, Color.White, DrawerFooterDarkLift) else card


/** 块内文字的左边界（搜索框占位符、分组标题、会话标题共用，保证一条竖线对齐）。 */
internal val DrawerTextInset = Space.Screen + Space.Inline


/**
 * 侧拉会话列表。
 *
 * 结构（对齐 DeepSeek 抽屉）：
 * ```
 * [ 🔍 搜索对话内容… ]        ← 点击进入全屏搜索页
 * 置顶 ⌃
 *   会话 A
 * 今天
 *   会话 B …
 * ─────────────────
 * [ ⚙ 设置 ]  ┆  [ ★ 收藏 ]  ← 底部两个总入口：先设置、后收藏
 * ```
 */

@Composable
fun HistoryDrawerContent(
    conversations: List<ConversationEntity>,
    currentConversationId: String?,
    selectionMode: Boolean,
    selectedIds: List<String>,
    pinnedGroupExpanded: Boolean,
    onTogglePinnedGroup: () -> Unit,
    onSearchClick: () -> Unit,
    onClick: (ConversationEntity) -> Unit,
    onEnterSelection: (ConversationEntity) -> Unit,
    onToggleSelection: (String) -> Unit,
    onRename: (ConversationEntity) -> Unit,
    onTogglePin: (ConversationEntity) -> Unit,
    onDelete: (ConversationEntity) -> Unit,
    onExitSelection: () -> Unit,
    onPinSelected: (Boolean) -> Unit,
    onDeleteSelected: () -> Unit,
    onOpenFavorites: () -> Unit,
    onManageSelection: () -> Unit,
    onNewConversation: () -> Unit,
    /** 宽屏常驻侧栏不显示底部「新对话」（顶栏已有入口）；窄抽屉保持原样。 */
    showNewConversation: Boolean = true,
    /**
     * 底栏渐隐改用“内容 alpha 蒙版”，而不是在内容上再画一层 `colors.card` 实色渐变。
     *
     * 平板常驻侧栏 / 平板抽屉有壁纸透出时，原来的 card 渐变会在壁纸上压出一条白色/灰色
     * 白带；改成只把滚到 footer 附近的行本身淡出（DstIn 蒙版），露出的就是背后的
     * 壁纸/玻璃，footer 按钮保持不变。默认 false：手机窄抽屉仍走原 card 渐变，行为不变。
     */
    maskFooterContent: Boolean = false,
    onOpenSettings: () -> Unit,
    /**
     * 「复制对话」：长按会话行菜单的第一项（复制对话 / 重命名 / 置顶 / 多选 / 分隔线 / 删除）。
     *
     * 默认空实现只是为了让不提供复制能力的宿主（预览、回归 fixture）继续编译；
     * RootScreen 传 `{ historyViewModel.duplicate(it.id) }`。
     */
    onDuplicate: (ConversationEntity) -> Unit = {},
    modifier: Modifier = Modifier,
    backdrop: @Composable BoxScope.() -> Unit = {},
    /** Narrow drawers crossfade this content inside the one recorded plate. */
    showingSearch: Boolean = false,
    search: (@Composable () -> Unit)? = null,
) {
    val colors = LocalChatColors.current
    val dark = LocalIsDarkTheme.current
    /*
     * 底栏按钮底色：浅色 card（白），深色 card 混 7% 白略微提亮。
     * 普通态胶囊 / 圆钮以它为底色（可再按高级选项叠加不透明度 / 亚克力 /
     * 主题色），多选态卡片保持实色；切换时底部视觉重量一致。
     */
    val footerTint = drawerFooterTint(colors.card, dark)
    /*
     * 底栏三个按钮（设置 / 收藏 / 新对话）和输入栏、菜单等悬浮控件走同一套
     * 规则：底色 = footerTint 经「界面 → 高级选项 → 侧边栏底部按钮」行的
     * 不透明度 / 主题色处理。Round 36 按用户反馈把按钮的 Haze 源改回「列表行」：
     * 只采样壁纸会让按钮吃不到列表文字的模糊。手机窄抽屉**不再**给列表加提前
     * 淡出蒙版——上一版「屏幕行提前淡出、源里保留原文」会让按钮模糊一层屏幕上
     * 已经消失的文字，自相矛盾。现在行保持完整可见，直到真正滚到按钮下面；
     * 按钮的 Haze 源由「抽屉底板 + 屏幕上这份未遮罩的列表内容」组成：底板必须
     * 垫在源内部且不透明，否则模糊结果只有文字、背景透明，盖不住下方那份清晰
     * 列表（按钮看起来就像没模糊）。底板用与全屏静态底幕相同的 wallpaper 映射
     * 在 underlay 里再画一份，所以既无接缝，按钮吃的也确实是其下方的真实内容。
     * 手机窄抽屉的按钮源=本文件内层列表源；宽屏/平板仍用 RootScreen 的整块侧栏
     * 源（已含底板+列表）并保留原有的底部内容蒙版。仅在抽屉可见时建立/挂载，
     * 避免隐藏的预热抽屉拖慢全局。
     * 按钮压在已经着色的底板之上，若再叠完整的 78% 面板底色会变成双重着色，
     * 空行区域只剩 ~4% 壁纸；因此实时模糊路径的按钮底层用「与面板透明度互补」的
     * 薄底（默认 22%），空行处仍能透出底板的模糊壁纸，有行处则叠上模糊文字。
     * 无实时模糊能力/无源时退回高不透明度底色，避免透字。
     */
    val footerSurfaceColor = floatingSurface(footerTint, InterfaceControl.SIDEBAR_FOOTER)
    val footerAcrylicActive = sidebarFooterAcrylicActive()
    val footerLive = footerAcrylicActive &&
        LocalDrawerFooterBlurActive.current &&
        rememberLiveBlurAvailable()
    /*
     * 手机窄抽屉：单独录一份「抽屉底板 + 列表行」源，内容不淡出（见下方 scene 结构）。
     * 宽屏/平板：RootScreenParts1 的外层源已经覆盖壁纸+列表，直接沿用。
     */
    val footerListSource = rememberBackdropSource(footerLive && !maskFooterContent)
    val footerSource = when {
        !maskFooterContent -> footerListSource
        footerLive -> LocalBackdropSource.current
        else -> null
    }
    // 实时模糊按钮压在已着色的底板上，薄底让底板的模糊仍可见；随用户面板不透明度联动。
    val footerLiveTintAlpha = footerGlassTintAlpha(LocalFloatingBaseOpacity.current)
    val footerGlass = when {
        footerSource != null -> Modifier.floatingGlassBackground(
            base = footerTint,
            control = InterfaceControl.SIDEBAR_FOOTER,
            surface = footerSurfaceColor.copy(alpha = footerLiveTintAlpha),
            source = footerSource,
            performanceMode = HazePerformanceMode.Performance,
        )
        footerAcrylicActive -> Modifier.background(
            footerSurfaceColor.copy(alpha = maxOf(footerSurfaceColor.alpha, FooterBlurFallbackAlpha)),
        )
        else -> Modifier.background(footerTint)
    }
    /*
     * 与输入栏同一个投影族（shadow.panel：16dp 大范围、5%/8% 淡黑 + 2dp 贴边层）。
     * 顺序必须是 surfaceShadow → clip → 底色：投影挂在形状外侧，先画影子再
     * 画按钮底色（实色或玻璃），才不会从按钮内部透出来。投影分别挂在胶囊、圆钮、多选
     * 卡片上，不挂到整条 Row / Column（否则会连底栏留白一起投影）。
     *
     * 底栏的 AnimatedVisibility / Column / Row 都不裁剪绘制，所以影子可以从
     * 按钮下缘越出 8dp 的 footerGap 落到导航栏区域和渐变层之上（底栏渐变 Box
     * 在 Column 之前绘制，位于阴影下层）。左右两侧最多约 19dp 的半影，只有
     * 靠屏幕左缘的胶囊最外侧淡尾会被窗口裁掉。
     */
    val footerShadow = AppTheme.tokens.shadow.panel
    // 会话行长按菜单目标归页面级 RowMenuStateController 所有（单句柄）。
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }
    val historyList = rememberLazyListState()
    val density = LocalDensity.current
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerInset = with(density) { headerHeight.toDp() }
    var footerHeight by remember { mutableIntStateOf(0) }
    val measuredFooter = with(density) { footerHeight.toDp() }
    val footerSize = FooterActionSize
    val footerGap = FooterGap
    val footerInset = DrawerInset
    val footerClearance = maxOf(measuredFooter, footerSize + footerGap * 2)
    /*
     * 手机底栏亚克力：内容不提前淡出，但也不能一路画到导航栏下面。把列表
     * 视口在按钮下缘（导航栏之上）裁掉，行就能完整走到按钮顶边、在按钮带里
     * 被 Haze 模糊/从按钮间隙经过，最后在按钮下缘干净消失。
     */
    val navBarInsetDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val footerClipActive = footerAcrylicActive && !maskFooterContent
    val footerBottomClip = footerGap + navBarInsetDp
    val listBottomPadding = if (footerClipActive) {
        // 视口已少掉 footerBottomClip，底距同步减少，保持「最后一行停在按钮上方两格」。
        (footerClearance - navBarInsetDp).coerceAtLeast(footerSize + footerGap * 2)
    } else {
        footerClearance + footerGap
    }
    val searchOverlay = search
    val searchShown = showingSearch && searchOverlay != null
    // 与旧 edge 渐变同高：底栏净空 + 28dp 过渡带。
    val footerFadeHeight = footerClearance + 28.dp
    /*
     * 仅平板/宽屏（`maskFooterContent=true`）保留内容淡出蒙版。手机窄抽屉在
     * 底栏亚克力开启时不淡出也不铺 card 渐变：行直接滚到按钮下面，由按钮的
     * Haze 实时模糊；关闭该亚克力时仍铺原来的 card→94% 渐变。
     */
    val useFooterMask = maskFooterContent
    /*
     * 仅平板/宽屏启用：列表内容底部淡出蒙版。渐隐的是“行”本身，不是背景——
     * 这样壁纸/玻璃始终连续可见（与 ChatScreen 有壁纸时的底部渐隐同一套 DstIn 做法）。
     * `CompositingStrategy.Offscreen` 只套在滚动内容这层，不覆盖固定顶部搜索框和底栏按钮。
     */
    val footerContentMask = if (useFooterMask) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = footerFadeHeight.toPx().coerceAtMost(size.height)
                if (fade > 0f) {
                    val top = size.height - fade
                    drawRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.White,
                                0.35f to Color.White.copy(alpha = .72f),
                                0.68f to Color.White.copy(alpha = .32f),
                                1f to Color.Transparent,
                            ),
                            startY = top,
                            endY = size.height,
                        ),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, fade),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
    } else {
        Modifier
    }

    val historyBody: @Composable () -> Unit = {
        val grouped = remember(conversations) { groupConversations(conversations) }
        val noPinned = grouped.none { (group, _) -> group == HistoryGroup.PINNED }
        if (conversations.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(top = headerInset)) {
                if (selectionMode) SelectionHeader(count = selectedIds.size)
                // 空会话列表没有可折叠/可置顶的内容：不显示孤立的 Pinned 标题。
                EmptyPlaceholder(
                    icon = AppIcons.MessageSquare,
                    text = stringResource(R.string.hist_empty),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize()
                    .padding(top = headerInset)
                    .fadeTopContent(SimpleSearchFadeHeight) { historyList.searchFadeCoverage(density) },
                state = historyList,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    top = 2.dp,
                    bottom = listBottomPadding,
                ),
            ) {
                if (selectionMode) item(key = "selection-header") { SelectionHeader(count = selectedIds.size) }
                if (noPinned) item(key = "pinned-header") {
                    PinnedGroupHeader(pinnedGroupExpanded, false, onTogglePinnedGroup, onManageSelection.takeUnless { selectionMode })
                }
                grouped.forEach { (group, items) ->
                    val isPinnedGroup = group == HistoryGroup.PINNED
                    item(key = "header-${group.name}") {
                        if (isPinnedGroup) {
                            PinnedGroupHeader(
                                expanded = pinnedGroupExpanded,
                                hasPinned = true,
                                onClick = onTogglePinnedGroup,
                                onManage = onManageSelection.takeUnless { selectionMode },
                            )
                        } else {
                            GroupHeader(label = group.label)
                        }
                    }
                    /*
                     * 置顶分组的展开 / 收起动画。
                     *
                     * 置顶会话行**不再从 LazyColumn 里移除**：item 的 key、数量、顺序全程不变，
                     * 因此滚动锚点（firstVisibleItemIndex / offset）、长按菜单、多选与 footer
                     * 留白都不受影响。每行由 AnimatedVisibility 做「高度 + 淡入淡出」：
                     * 收起时高度收到 0（内容被裁掉并淡出），Today 等后续分组随高度逐帧自然
                     * 上移；展开时反向恢复。时长取全局折叠档 FoldAnimMs(220ms) + MotionEasing，
                     * 比 300ms 页面转场快一档，也短于回归测试 400ms 的 settle。
                     */
                    items(items = items, key = { it.id }) { conversation ->
                        val row: @Composable () -> Unit = {
                            ConversationRow(
                                conversation = conversation,
                                rowMenu = rowMenu,
                                menuKey = "history:${conversation.id}",
                                current = conversation.id == currentConversationId,
                                selectionMode = selectionMode,
                                selected = conversation.id in selectedIds,
                                onClick = {
                                    if (selectionMode) {
                                        onToggleSelection(conversation.id)
                                    } else {
                                        onClick(conversation)
                                    }
                                },
                                onEnterSelection = { onEnterSelection(conversation) },
                                onRename = { onRename(conversation) },
                                onTogglePin = { onTogglePin(conversation) },
                                onDelete = { onDelete(conversation) },
                                onDuplicate = onDuplicate,
                            )
                        }
                        if (isPinnedGroup) {
                            AnimatedVisibility(
                                visible = pinnedGroupExpanded,
                                enter = expandVertically(
                                    animationSpec = tween(FoldAnimMs, easing = MotionEasing),
                                    expandFrom = Alignment.Top,
                                ) + fadeIn(tween(FoldAnimMs, easing = MotionEasing)),
                                exit = shrinkVertically(
                                    animationSpec = tween(FoldAnimMs, easing = MotionEasing),
                                    shrinkTowards = Alignment.Top,
                                ) + fadeOut(tween(FoldAnimMs, easing = MotionEasing)),
                            ) { row() }
                        } else {
                            row()
                        }
                    }
                }
            }
        }
    }

    val sceneBody: @Composable () -> Unit = {
        if (searchOverlay == null) {
            historyBody()
        } else {
            Crossfade(
                targetState = showingSearch,
                modifier = Modifier.fillMaxSize(),
                animationSpec = tween(MotionDurationMs, easing = MotionEasing),
                label = "historySearchContent",
            ) { searching ->
                if (searching) {
                    Box(Modifier.fillMaxSize()) { searchOverlay() }
                } else {
                    historyBody()
                }
            }
        }
    }
    /*
     * 手机窄抽屉：把「底板 + 未遮罩的列表内容」登记为底栏按钮的 Haze 源；
     * 屏幕显示的列表与源是同一份内容（行保持完整可见，滚到按钮下面才被模糊）。
     * 列表视口在按钮下缘截止，内容不会伸进导航栏。
     */
    val sceneWithSource: @Composable () -> Unit = {
        /*
         * 底板必须画在 Haze 源**内部**：列表源带不透明底板，模糊结果才能盖住
         * 按钮下面那份清晰的列表文字。宽屏/平板的底板也走这里（其外层源已在
         * RootScreenParts1 包住整块侧栏）。
         *
         * 底板铺满整高、不跟着列表一起裁——否则抽屉移动时底栏下方会露出另一份
         * 不动的底幕，看起来像缺一块；只把列表视口在按钮下缘裁掉。
         */
        val content: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize(), content = backdrop)
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = if (footerClipActive && !searchShown) footerBottomClip else 0.dp),
            ) {
                sceneBody()
            }
        }
        if (footerListSource != null) {
            Box(Modifier.fillMaxSize().recordBackdrop(footerListSource)) { content() }
        } else {
            Box(Modifier.fillMaxSize()) { content() }
        }
    }

    Box(modifier.fillMaxSize()) {
        if (useFooterMask && !searchShown) {
            Box(Modifier.matchParentSize().then(footerContentMask)) { sceneWithSource() }
        } else {
            sceneWithSource()
        }

        AnimatedVisibility(
            visible = !searchShown,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            enter = fadeIn(tween(MotionDurationMs, easing = MotionEasing)),
            exit = fadeOut(tween(MotionDurationMs, easing = MotionEasing)),
        ) {
            Box(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        .onSizeChanged { headerHeight = it.height }
                        .statusBarsPadding(),
                ) {
                    // The fixed search field samples the recorded list + top
                    // blur composite; it is outside that recorded scene.
                    SearchBox(onClick = onSearchClick)
                }
            }
        }

        /*
         * 底栏渐隐：手机实色模式仍铺 card 渐变（原视觉）；平板/宽屏内容蒙版模式
         * 或手机底栏亚克力模式不再铺实色渐变，避免在壁纸/模糊按钮后压一条卡片色带。
         */
        val edge = if (useFooterMask || footerAcrylicActive) {
            Modifier
        } else {
            Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, colors.card.copy(alpha = .94f))))
        }
        AnimatedVisibility(
            visible = !searchShown,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            enter = fadeIn(tween(MotionDurationMs, easing = MotionEasing)),
            exit = fadeOut(tween(MotionDurationMs, easing = MotionEasing)),
        ) {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footerClearance + 28.dp).then(edge))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { footerHeight = it.height }
                    .navigationBarsPadding()) {
                    if (selectionMode) {
                        SelectionActionBar(
                            /*
                             * 多选底栏原先直接铺在顶部渐变 + 列表上，三格操作没有底色。
                             * 现在给它和普通态一致的卡片胶囊：左右与普通态同为
                             * footerInset，上下留 footerGap；圆角 + 卡片底色 + 同样的柔和
                             * 投影。SelectionActionBar 内部还会再套 8dp 内边距
                             * （fillMaxWidth → padding），所以三格落在卡片内部，可点区域
                             * 不受影响；收藏页的调用处不传这些 modifier，外观不变。
                             */
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = footerInset, vertical = footerGap)
                                .surfaceShadow(
                                    shape = PillShape,
                                    spec = footerShadow,
                                    opacity = footerTint.alpha,
                                )
                                .clip(PillShape)
                                .background(footerTint),
                            actions = listOf(
                                SelectionAction(
                                    label = stringResource(R.string.action_pin),
                                    icon = AppIcons.Pin,
                                    onClick = { onPinSelected(true) },
                                    enabled = selectedIds.isNotEmpty(),
                                ),
                                SelectionAction(
                                    label = stringResource(R.string.action_delete),
                                    icon = AppIcons.Trash,
                                    onClick = onDeleteSelected,
                                    enabled = selectedIds.isNotEmpty(),
                                    destructive = true,
                                ),
                                SelectionAction(
                                    label = stringResource(R.string.action_cancel),
                                    icon = AppIcons.Close,
                                    onClick = onExitSelection,
                                ),
                            ),
                        )
                    } else {
                        Row(Modifier.fillMaxWidth().padding(horizontal = footerInset, vertical = footerGap),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            // Mode-owned neutral surface, same as the header actions:
                            // dark card (lifted by 7% white) + light icon in dark mode,
                            // white card + dark icon in light mode.
                            Row(Modifier.height(footerSize)
                                .surfaceShadow(
                                    shape = PillShape,
                                    spec = footerShadow,
                                    opacity = footerTint.alpha,
                                )
                                .clip(PillShape)
                                .then(footerGlass)) {
                                GlassForeground(InterfaceControl.SIDEBAR_FOOTER, footerSurfaceColor) {
                                    DrawerFooterAction(AppIcons.Settings, stringResource(R.string.settings_title), onOpenSettings)
                                    DrawerFooterAction(AppIcons.Star, stringResource(R.string.favorites_title), onOpenFavorites)
                                }
                            }
                            if (showNewConversation) {
                                Box(Modifier.size(footerSize)
                                    .surfaceShadow(
                                        shape = CircleShape,
                                        spec = footerShadow,
                                        opacity = footerTint.alpha,
                                    )
                                    .clip(CircleShape)
                                    .then(footerGlass)
                                    .styledClickable(footerTint, onClick = onNewConversation),
                                    contentAlignment = Alignment.Center) {
                                    GlassForeground(InterfaceControl.SIDEBAR_FOOTER, footerSurfaceColor) {
                                        Icon(AppIcons.MessageSquarePlus, stringResource(R.string.topbar_new_chat),
                                            Modifier.size(19.dp),
                                            tint = MaterialTheme.colorScheme.onSurface)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
internal fun DrawerFooterAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(FooterActionSize).clip(CircleShape).styledClickable(ink, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(19.dp), tint = ink)
    }
}


@Composable
internal fun SearchBox(onClick: () -> Unit) {
    val colors = LocalChatColors.current
    @Composable fun Field(modifier: Modifier, surface: Modifier) {
        Row(
            modifier = modifier.then(surface),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(AppIcons.Search, contentDescription = null, tint = colors.placeholder,
                modifier = Modifier.size(17.dp))
            Text(
                text = stringResource(R.string.search_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.placeholder,
                // 宽屏常驻侧栏比手机抽屉窄：占位文案必须单行省略，不能折行把胶囊撑高。
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
    Field(Modifier.fillMaxWidth().padding(horizontal = DrawerInset, vertical = 8.dp),
        Modifier.clip(PillShape).background(colors.fieldBackground)
            .styledClickable(colors.placeholder, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = FieldThickness))
}


@Composable
internal fun SelectionHeader(count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionCountLabel(count = count)
    }
}


@Composable
internal fun GroupHeader(label: String) {
    val colors = LocalChatColors.current
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = colors.placeholder,
        modifier = Modifier.padding(start = DrawerTextInset, top = 12.dp, bottom = 4.dp),
    )
}
