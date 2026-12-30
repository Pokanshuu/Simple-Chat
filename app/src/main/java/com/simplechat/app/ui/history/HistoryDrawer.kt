package com.simplechat.app.ui.history

import com.simplechat.app.ui.common.fadeTopContent
import com.simplechat.app.ui.common.styledClickable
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
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.tokens.AppTheme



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
    onOpenSettings: () -> Unit,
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
     * 普通态胶囊 / 圆钮与多选态卡片共用同一个颜色，切换时底部视觉重量一致。
     */
    val footerTint = drawerFooterTint(colors.card, dark)
    /*
     * 与输入栏同一个投影族（shadow.panel：16dp 大范围、5%/8% 淡黑 + 2dp 贴边层）。
     * 顺序必须是 surfaceShadow → clip → background：投影挂在形状外侧，先画影子再
     * 画不透明的按钮底色，才不会从按钮内部透出来。投影分别挂在胶囊、圆钮、多选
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
                    .padding(top = headerInset)
                    .fadeTopContent(SimpleSearchFadeHeight) { historyList.searchFadeCoverage(density) },
                state = historyList,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    top = 2.dp,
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
        Box(Modifier.matchParentSize()) {
            Box(Modifier.matchParentSize(), content = backdrop)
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

        val edge = Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, colors.card.copy(alpha = .94f))))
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
                                .background(footerTint)) {
                                DrawerFooterAction(AppIcons.Settings, stringResource(R.string.settings_title), onOpenSettings)
                                DrawerFooterAction(AppIcons.Star, stringResource(R.string.favorites_title), onOpenFavorites)
                            }
                            Box(Modifier.size(footerSize)
                                .surfaceShadow(
                                    shape = CircleShape,
                                    spec = footerShadow,
                                    opacity = footerTint.alpha,
                                )
                                .clip(CircleShape)
                                .background(footerTint)
                                .styledClickable(footerTint, onClick = onNewConversation),
                                contentAlignment = Alignment.Center) {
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
                maxLines = Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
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
