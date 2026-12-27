package com.simplechat.app.ui.history

import dev.simpleui.android.styledIconAction
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.neutralMenuSelectionFill
import androidx.compose.ui.platform.testTag
import dev.simpleui.android.styledSurface
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.ViewportEdge
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.fadeTopContent
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.styledClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import dev.simpleui.android.rememberPressPosition
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalUiStyle
import com.simplechat.app.ui.theme.UiStylePreset



/**
 * 抽屉内**所有全宽元素**共用的左右内边距。
 *
 * 搜索框、分组标题、会话行高亮都从它取值 —— 之前三处各写各的
 * （16 / 16 / 8dp），高亮块和搜索框左右对不齐，很显眼。
 */

internal val DrawerInset = Space.Screen

internal val FooterActionSize = 48.dp

internal val FooterGap = 8.dp


/** 块内文字的左边界（搜索框占位符、分组标题、会话标题共用，保证一条竖线对齐）。 */
internal val DrawerTextInset = Space.Screen + Space.Inline


/** Gentle start/stop for an edge veil; avoids a derivative jump at 0 and 1. */
internal fun smoothCoverage(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}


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
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: @Composable BoxScope.() -> Unit = {},
    /** Narrow drawers crossfade this content inside the one recorded plate. */
    showingSearch: Boolean = false,
    search: (@Composable () -> Unit)? = null,
) {
    val colors = LocalChatColors.current
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    // 会话行长按菜单目标归 Rust `chat_ui::row_menu_state` 所有（页面级单句柄）。
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }
    val live = liquid && rememberLiveBlurAvailable()
    val historyScene = rememberBackdropSource(live)
    val footerScene = rememberBackdropSource(live)
    val titleScene = rememberBackdropSource(live)
    val searchBase = rememberBackdropSource(live && search != null && showingSearch)
    val historyList = rememberLazyListState()
    val density = LocalDensity.current
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerInset = with(density) { headerHeight.toDp() }
    var footerHeight by remember { mutableIntStateOf(0) }
    val measuredFooter = with(density) { footerHeight.toDp() }
    // Liquid 的底栏尺寸统一取公共网格；Simple 仍用原来的 48 / 8 / 16 / 19 档位。
    val footerSize = if (liquid) LiquidGrid.footerSurface else FooterActionSize
    val footerGap = if (liquid) LiquidGrid.footerGap else FooterGap
    val footerInset = if (liquid) LiquidGrid.footerInset else DrawerInset
    val footerClearance = maxOf(measuredFooter, footerSize + footerGap * 2)
    val searchOverlay = search
    val searchShown = showingSearch && searchOverlay != null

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
                    .then(if (liquid) Modifier else Modifier.padding(top = headerInset)
                        .fadeTopContent(SimpleSearchFadeHeight) { historyList.searchFadeCoverage(density) }),
                state = historyList,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    top = if (liquid) headerInset + 2.dp else 2.dp,
                    bottom = footerClearance + footerGap,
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
                    if (isPinnedGroup && !pinnedGroupExpanded) return@forEach
                    items(items = items, key = { it.id }) { conversation ->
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
                        )
                    }
                }
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        // Capture the whole rendered plate and its rows, never the overlay.
        Box(Modifier.matchParentSize().recordBackdrop(historyScene)) {
            Box(Modifier.matchParentSize().recordBackdrop(searchBase), content = backdrop)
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
                        CompositionLocalProvider(LocalBackdropSource provides (searchBase ?: LocalBackdropSource.current)) {
                            Box(Modifier.fillMaxSize()) { searchOverlay() }
                        }
                    } else {
                        historyBody()
                    }
                }
            }
        }

        val topCoverage = {
            val raw = if (historyList.firstVisibleItemIndex > 0) 1f
            else (historyList.firstVisibleItemScrollOffset / with(density) { LiquidGrid.dockEdgeRamp.toPx() }).coerceIn(0f, 1f)
            smoothCoverage(raw)
        }
        val topEdge = if (liquid) {
            Modifier.progressiveGlassEdge(
                scene = historyScene?.scene,
                edge = ViewportEdge.TOP,
                canvas = colors.card.copy(alpha = LiquidGrid.dockEdgeTintAlpha),
                opticalScene = titleScene?.scene,
                maxBlur = LiquidGrid.dockEdgeBlur,
                coverage = topCoverage,
            )
        } else Modifier
        AnimatedVisibility(
            visible = !searchShown,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            enter = fadeIn(tween(MotionDurationMs, easing = MotionEasing)),
            exit = fadeOut(tween(MotionDurationMs, easing = MotionEasing)),
        ) {
            Box(Modifier.fillMaxWidth()) {
                if (liquid && headerHeight > 0) {
                    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(headerInset + LiquidGrid.headerInset).then(topEdge))
                }
                Box(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        .onSizeChanged { headerHeight = it.height }
                        .statusBarsPadding(),
                ) {
                    // The fixed search field samples the recorded list + top
                    // blur composite; it is outside that recorded scene.
                    CompositionLocalProvider(LocalBackdropSource provides titleScene) {
                        SearchBox(onClick = onSearchClick)
                    }
                }
            }
        }

        val edge = if (liquid) {
            Modifier.progressiveGlassEdge(historyScene?.scene, ViewportEdge.BOTTOM,
                colors.card.copy(alpha = LiquidGrid.dockEdgeTintAlpha), footerScene?.scene, maxBlur = LiquidGrid.dockEdgeBlur) { 1f }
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
                    val scene = footerScene?.scene ?: LocalBackdropSource.current?.scene
                    if (selectionMode) {
                        SelectionActionBar(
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
                            // dark card + light icon in dark mode, white card + dark icon in light mode.
                            val footerTint = if (liquid) colors.card.copy(alpha = LiquidGrid.headerTintAlpha) else colors.card
                            Row(Modifier.height(footerSize)
                                .restingSurfaceClip(PillShape, footerTint)
                                // ActionGroup 是一块共享背景：两个入口仍是独立点击，不再各自叠第二层玻璃。
                                .then(if (liquid) Modifier.styledSurface(footerTint, SurfaceRole.ACTION_GROUP, scene) else Modifier.background(footerTint))) {
                                DrawerFooterAction(AppIcons.Settings, stringResource(R.string.settings_title), onOpenSettings)
                                DrawerFooterAction(AppIcons.Star, stringResource(R.string.favorites_title), onOpenFavorites)
                            }
                            Box(Modifier.size(footerSize)
                                .styledIconAction(footerTint, scene,
                                    glassOnPress = !liquid, onClick = onNewConversation),
                                contentAlignment = Alignment.Center) {
                                Icon(AppIcons.MessageSquarePlus, stringResource(R.string.topbar_new_chat),
                                    Modifier.size(if (liquid) LiquidGrid.footerIcon else 19.dp),
                                    tint = MaterialTheme.colorScheme.onSurface)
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
    val style = LocalUiStyle.current
    val liquid = style == UiStylePreset.LIQUID
    val size = if (liquid) LiquidGrid.footerSurface else FooterActionSize
    val iconSize = if (liquid) LiquidGrid.footerIcon else 19.dp
    Box(Modifier.size(size).then(if (liquid)
        Modifier.styledClickable(ink, onClick = onClick)
        else Modifier.clip(CircleShape).styledClickable(ink, onClick = onClick)),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(iconSize), tint = ink)
    }
}


@Composable
internal fun SearchBox(onClick: () -> Unit) {
    val colors = LocalChatColors.current
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val scene = LocalBackdropSource.current?.scene
    @Composable fun Field(modifier: Modifier, surface: Modifier) {
        Row(
            modifier = modifier.then(surface),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (liquid) LiquidGrid.searchTextGap else 8.dp),
        ) {
            Icon(AppIcons.Search, contentDescription = null, tint = colors.placeholder,
                modifier = Modifier.size(if (liquid) LiquidGrid.headerIcon else 17.dp))
            Text(
                text = stringResource(R.string.search_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.placeholder,
                maxLines = if (liquid) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (liquid) {
        Box(Modifier.fillMaxWidth().height(LiquidGrid.headerHeight).testTag("history-search-row")
            .padding(horizontal = LiquidGrid.headerInset), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxWidth().height(LiquidGrid.headerTarget)
                    .testTag("history-search-hit")
                    .styledClickable(colors.placeholder, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Field(
                    Modifier.fillMaxWidth().height(LiquidGrid.headerSurface).testTag("history-search-surface"),
                    Modifier.styledSurface(colors.card.copy(alpha = LiquidGrid.headerTintAlpha), SurfaceRole.SEARCH, scene)
                        .padding(horizontal = LiquidGrid.searchInset),
                )
            }
        }
    } else {
        Field(Modifier.fillMaxWidth().padding(horizontal = DrawerInset, vertical = 8.dp),
            Modifier.clip(PillShape).background(colors.fieldBackground)
                .styledClickable(colors.placeholder, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = FieldThickness))
    }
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
