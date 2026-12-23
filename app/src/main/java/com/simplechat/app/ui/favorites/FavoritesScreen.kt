package com.simplechat.app.ui.favorites

import dev.simpleui.android.CornerGeometry
import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LiquidGrid
import com.simplechat.app.ui.common.neutralSelectionFill
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.styledSurface
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.liveWindowBackdrop
import com.simplechat.app.ui.theme.LocalWallpaper
import com.simplechat.app.ui.theme.rememberWallpaperBitmap
import com.simplechat.app.ui.theme.drawWallpaper
import androidx.compose.ui.draw.drawBehind
import dev.simpleui.android.progressiveGlassEdge
import dev.simpleui.android.ViewportEdge
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.rememberBackdropSource
import com.simplechat.app.ui.theme.recordBackdrop
import com.simplechat.app.ui.theme.rememberLiveBlurAvailable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simplechat.app.R
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.Attachments
import com.simplechat.app.data.FavoriteContent
import com.simplechat.app.data.FavoriteGroupMode
import com.simplechat.app.data.FavoriteSort
import com.simplechat.app.data.sortFavorites
import com.simplechat.app.db.FavoriteEntity
import com.simplechat.app.db.FavoriteFolderEntity
import com.simplechat.app.ui.chat.AttachmentViewerDialog
import com.simplechat.app.ui.chat.rememberAttachmentImage
import com.simplechat.app.ui.common.AppConfirmDialog
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.AppTextInputDialog
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.EmptyPlaceholder
import com.simplechat.app.ui.common.FieldThickness
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.PageHeaderAction
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SelectionAction
import com.simplechat.app.ui.common.SelectionActionBar
import com.simplechat.app.ui.common.SelectionCheckIcon
import com.simplechat.app.ui.common.SelectionCountLabel
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.common.rememberPressPosition
import com.simplechat.app.ui.common.simpleRowClick
import com.simplechat.app.ui.selection.SelectionController
import com.simplechat.app.ui.theme.BackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * 收藏页（docs/37 §48.10，本轮打磨见 docs/46）。
 *
 * 这一页的组织方式：
 * ```
 * [←] 收藏                              [分组]
 * [🔍 搜索收藏内容…]
 * [全部] [默认收藏夹] [我] …
 * ▾ 会话 / 收藏夹标题                    N 条
 *   我 · 11-27  那句话是这么写的…       ┌────┐
 *   备注 …                              │ 图 │
 *                                       └────┘
 * ```
 *
 * 三条交互约定（与抽屉会话列表统一）：
 * - **点按** = 打开原消息；**长按** = 跟手菜单（选择收藏夹 / 编辑备注 / 多选 / 取消收藏）；
 * - 条目上**没有**三点、没有装饰星标 —— 行内只放内容本身；
 * - 多选态 = 行首勾选圈 + 计数标签 + 图标文字底栏，与抽屉同一套零件（`ui/common/Selection.kt`）。
 *
 * 收藏夹的**选择**与**管理**是同一个底部面板（[FavoriteFoldersSheet]）：
 * 标题行右侧「＋」新建，行**长按**弹出重命名 / 删除。管理入口在顶栏的收藏夹图标，
 * 打开时同一面板换成「列表 + 长按管理」的形态，不再单独做一个对话框。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FavoritesScreen(
    vm: FavoritesViewModel,
    onBack: () -> Unit,
    onOpen: (FavoriteEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val context = LocalContext.current
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val memberships by vm.memberships.collectAsStateWithLifecycle()
    // 分组 / 排序由 Rust FavoritesUiState 持有：getter 读取 controller.state
    // （Compose 快照 state），这里直接读即订阅重组，无需再 collect StateFlow。
    val groupMode = vm.groupMode
    val sortMode = vm.sortMode
    val defaultName = stringResource(R.string.favorites_default)
    var sheetRequest by remember { mutableStateOf<FolderSheetRequest?>(null) }
    var filterMenuOpen by remember { mutableStateOf(false) }
    var creatingFolder by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<FavoriteEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<FavoriteEntity?>(null) }
    var viewer by remember { mutableStateOf<Pair<List<Attachment>, Attachment>?>(null) }
    /*
     * 多选状态只由 Rust `chat_ui::selection::SelectionState` 持有：页面没有本地
     * `selectionMode` / `selectedIds` shadow state。`selectionActive` 与 `selected`
     * 是本次组合对 Rust 快照的派生读取；controller 的 `state` 是 Compose state，
     * 所以分发事件后这里会带着新快照重组。
     */
    val selection = remember { SelectionController() }
    DisposableEffect(selection) { onDispose { selection.close() } }
    val selectionActive = selection.active
    val selected = selection.selectedIds.toSet()
    var batchDeleteOpen by remember { mutableStateOf(false) }
    val chipListState = rememberLazyListState()

    LaunchedEffect(Unit) { vm.ensureDefault(defaultName) }
    /*
     * 切筛选 / 切分组 / 改搜索词都会改变"可见集合"：
     * 不清空多选的话，批量操作会作用到屏幕上看不见的条目（§48.10.5）。
     */
    LaunchedEffect(vm.folderFilter, vm.query, groupMode) {
        // 可见集合变了就退出多选（Rust Exit 同时清空 owner / ids 并关闭模式；
        // 未进入时幂等，不会留下一条「已选择 0 项」的空操作栏）。
        selection.exit()
    }
    BackHandler(enabled = selectionActive) {
        selection.exit()
    }

    val folderNames = remember(folders) { folders.associate { it.id to it.name } }
    val unfiledTitle = stringResource(R.string.favorites_uncategorized)
    val membershipsByFavorite = remember(memberships) { memberships.groupBy { it.favoriteId } }
    /*
     * 可见集合 = 搜索/筛选结果 → 排序。排序放在分组之前：分组内部顺序、
     * 以及「按会话分组」时的组顺序都由它决定（docs/47）。
     */
    val visible = remember(favorites, vm.results, vm.folderFilter, membershipsByFavorite, sortMode) {
        val filter = vm.folderFilter
        val filtered = (vm.results ?: favorites).filter { favorite ->
            filter == null || membershipsByFavorite[favorite.id].orEmpty().any { it.folderId == filter }
        }
        sortFavorites(filtered, sortMode)
    }
    val groups = remember(visible, groupMode, folders, folderNames, membershipsByFavorite, vm.folderFilter) {
        when (groupMode) {
            FavoriteGroupMode.CONVERSATION -> visible
                .groupBy { it.conversationId }
                .map { (conversationId, items) ->
                    FavoriteGroup(
                        key = conversationId,
                        title = items.first().conversationTitle.takeIf { it.isNotBlank() }
                            ?: "",
                        items = items,
                    )
                }

            FavoriteGroupMode.FOLDER -> {
                val folderIds = folders.mapTo(HashSet()) { it.id }
                val groupsInFolders = folders
                    .filter { folder -> vm.folderFilter == null || folder.id == vm.folderFilter }
                    .map { folder ->
                        FavoriteGroup(
                            key = folder.id,
                            title = folder.name,
                            items = visible.filter { favorite ->
                                membershipsByFavorite[favorite.id].orEmpty().any { it.folderId == folder.id }
                            },
                            folderId = folder.id,
                        )
                    }
                /*
                 * 兜底分组：归属指向已不存在的夹（导入/手改数据库）或根本没有归属的收藏，
                 * 在"按收藏夹分组"下不能凭空消失 —— 用户只会看到"我的收藏不见了"。
                 * 它们只在「全部」下出现；选中某个夹时本来就不属于那个夹。
                 */
                val unfiled = if (vm.folderFilter == null) {
                    visible.filter { favorite ->
                        membershipsByFavorite[favorite.id].orEmpty().none { it.folderId in folderIds }
                    }
                } else {
                    emptyList()
                }
                if (unfiled.isEmpty()) groupsInFolders
                else groupsInFolders + FavoriteGroup(
                    key = "__unfiled__",
                    title = unfiledTitle,
                    items = unfiled,
                )
            }
        }
    }
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val live = liquid && rememberLiveBlurAvailable()
    val sheetBackdrop = rememberBackdropSource(live)
    val scene = rememberBackdropSource(live)
    val wallSource = rememberBackdropSource(live)
    val wallpaper = LocalWallpaper.current
    val bitmap = rememberWallpaperBitmap(wallpaper)
    val titleScene = rememberBackdropSource(live)
    val listState = rememberLazyListState()
    // Before the list has scrolled there is no veil to compose into titleScene:
    // the header can sample the raw scene directly and the edge can skip its
    // full-width optical record entirely.
    val hasTopCoverage by remember(listState) {
        androidx.compose.runtime.derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerInset = with(LocalDensity.current) { headerHeight.toDp() }
    val header: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().onSizeChanged { headerHeight = it.height }
            .then(if (liquid) Modifier.statusBarsPadding() else Modifier)) {
        /*
         * 顶栏与设置页同一套骨架：返回在左、标题居中、动作在右（docs/47）。
         *
         * 原来的两个图标都搬走了：
         * - 排序方式 + 分类方式 → 右侧「筛选」菜单；
         * - 新建收藏夹 / 管理收藏夹 → 收藏夹胶囊行右端。
         */
        Box(Modifier.fillMaxWidth().height(if (liquid) LiquidGrid.headerHeight else 56.dp)) {
            val back: () -> Unit = {
                if (selectionActive) {
                    selection.exit()
                } else {
                    onBack()
                }
            }
            PageHeaderAction(
                icon = AppIcons.ChevronLeft,
                contentDescription = stringResource(R.string.action_back),
                onClick = back,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = if (liquid) LiquidGrid.headerTargetInset else 10.dp),
            )
            Text(
                text = stringResource(R.string.favorites_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.Center),
            )
            // 多选态下顶栏不放动作：进入多选只能从长按菜单来，退出靠返回 / 底栏「取消」。
            if (!selectionActive) {
                Box(Modifier.align(Alignment.CenterEnd).padding(end = if (liquid) LiquidGrid.headerTargetInset else 10.dp)) {
                    PageHeaderAction(
                        icon = AppIcons.Filter,
                        contentDescription = stringResource(R.string.favorites_filter),
                        onClick = { filterMenuOpen = true },
                    )
                    AppMenu(expanded = filterMenuOpen, onDismissRequest = { filterMenuOpen = false }) {
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_newest),
                            selected = sortMode == FavoriteSort.NEWEST,
                        ) { filterMenuOpen = false; vm.setSortMode(FavoriteSort.NEWEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_oldest),
                            selected = sortMode == FavoriteSort.OLDEST,
                        ) { filterMenuOpen = false; vm.setSortMode(FavoriteSort.OLDEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_message_newest),
                            selected = sortMode == FavoriteSort.MESSAGE_NEWEST,
                        ) { filterMenuOpen = false; vm.setSortMode(FavoriteSort.MESSAGE_NEWEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_message_oldest),
                            selected = sortMode == FavoriteSort.MESSAGE_OLDEST,
                        ) { filterMenuOpen = false; vm.setSortMode(FavoriteSort.MESSAGE_OLDEST) }
                        // 红线把"怎么排"和"怎么分组"分开，结构不随数据变化（§15.5）
                        AppMenuDivider()
                        AppMenuItem(
                            label = stringResource(R.string.favorites_group_conversation),
                            icon = AppIcons.MessageSquare,
                            selected = groupMode == FavoriteGroupMode.CONVERSATION,
                        ) { filterMenuOpen = false; vm.setGroupMode(FavoriteGroupMode.CONVERSATION) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_group_folder),
                            icon = AppIcons.FolderStar,
                            selected = groupMode == FavoriteGroupMode.FOLDER,
                        ) { filterMenuOpen = false; vm.setGroupMode(FavoriteGroupMode.FOLDER) }
                    }
                }
            }
        }

        FavoriteSearchField(
            query = vm.query,
            onQueryChange = vm::updateQuery,
        )

        /*
         * 收藏夹筛选行：左半边是可横滑的胶囊（夹多了就滑），右端固定两个动作 ——
         * 新建 / 管理收藏夹。横滑区右缘画一条向页面底色过渡的渐隐：
         * 既提示"后面还有夹"，又让胶囊不会硬切在按钮旁边。
         */
        Row(
            Modifier.fillMaxWidth()
                .padding(start = Space.Screen, end = Space.Screen, bottom = Space.Gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    // Liquid fades only this row's own pixels in an offscreen layer.
                    // The real page/wallpaper underneath is never touched.
                    .then(
                        if (liquid) Modifier.graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                        } else Modifier,
                    )
                    .drawWithContent {
                        drawContent()
                        // 还能往右滑才画：到底之后不再挡最后一个胶囊。
                        if (chipListState.canScrollForward) {
                            val fadeWidth = 32.dp.toPx()
                            val topLeft = Offset(size.width - fadeWidth, 0f)
                            val fadeSize = Size(fadeWidth, size.height)
                            if (liquid) {
                                // DstOut affects only the offscreen row content: it reveals the
                                // recorded wallpaper/backdrop instead of painting pageBackground.
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, Color.Black),
                                        startX = size.width - fadeWidth,
                                        endX = size.width,
                                    ),
                                    topLeft = topLeft,
                                    size = fadeSize,
                                    blendMode = BlendMode.DstOut,
                                )
                            } else {
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, colors.pageBackground),
                                        startX = size.width - fadeWidth,
                                        endX = size.width,
                                    ),
                                    topLeft = topLeft,
                                    size = fadeSize,
                                )
                            }
                        }
                    },
            ) {
                LazyRow(
                    state = chipListState,
                    horizontalArrangement = Arrangement.spacedBy(Space.Gap),
                ) {
                    item {
                        CapsuleButton(
                            text = stringResource(R.string.favorites_all),
                            onClick = { vm.selectFolder(null) },
                            selected = vm.folderFilter == null,
                        )
                    }
                    items(folders, key = { it.id }) { folder ->
                        CapsuleButton(
                            text = folder.name,
                            onClick = { vm.selectFolder(folder.id) },
                            selected = vm.folderFilter == folder.id,
                        )
                    }
                }
            }
            IconCircleButton(
                icon = AppIcons.FolderPlus,
                contentDescription = stringResource(R.string.favorites_new_folder),
                onClick = { creatingFolder = true },
                modifier = Modifier.padding(start = Space.Gap),
                size = 32.dp,
                iconSize = 16.dp,
            )
            IconCircleButton(
                icon = AppIcons.FolderStar,
                contentDescription = stringResource(R.string.favorites_manage),
                onClick = { sheetRequest = FolderSheetRequest.Manage },
                modifier = Modifier.padding(start = Space.Gap),
                size = 32.dp,
                iconSize = 16.dp,
            )
        }

        if (selectionActive) {
            SelectionCountLabel(
                count = selected.size,
                modifier = Modifier.padding(start = Space.Screen, bottom = Space.Gap),
            )
        }

        }
    }
    // Only record the full-page source while a folder sheet is actually open.
    // Recording a second full-page texture for every idle/drag frame made the
    // Favorites route twice as expensive to composite as the Settings route.
    Column(modifier.fillMaxSize()
        .then(if (sheetRequest != null) Modifier.recordBackdrop(sheetBackdrop) else Modifier)
        .background(colors.pageBackground)
        .then(if (!liquid) Modifier.statusBarsPadding() else Modifier).navigationBarsPadding()) {
        if (!liquid) header()
        Box(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalBackdropSource provides wallSource) {
            // Record the wallpaper underlay with the list content for the top edge.
            // Child controls keep sampling wallSource; the edge, header and selection bar stay outside.
            Box(Modifier.fillMaxSize().recordBackdrop(scene)) {
                Box(Modifier.matchParentSize().recordBackdrop(wallSource).drawBehind {
                    drawRect(colors.pageBackground)
                    if (liquid) bitmap?.let { drawWallpaper(it, wallpaper, colors.pageBackground) }
                })
                Box(Modifier.fillMaxSize()
                    .then(if (liquid) Modifier else Modifier.background(colors.pageBackground))) {
            if (favorites.isEmpty() && vm.query.isBlank()) {
                FavoritesEmptyState(searching = false)
            } else if (visible.isEmpty()) {
                FavoritesEmptyState(searching = vm.query.isNotBlank(), folderEmpty = vm.folderFilter != null)
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(), state = listState,
                    contentPadding = PaddingValues(top = if (liquid) headerInset else 0.dp, bottom = if (selectionActive) 96.dp else 24.dp),
                ) {
                    groups.forEach { group ->
                        /*
                         * 分组折叠状态由 Rust FavoritesUiState.collapsedGroupKeys 持有
                         * （默认展开，只存已折叠的 key；组 key 与旧 remember map 一致）。
                         * isGroupCollapsed 读的是 controller.state 这个 Compose 快照
                         * state，折叠/展开会触发本项重组；Rust toggle 不改查询、不改
                         * generation，也不会重新查库。
                         */
                        val collapseKey = "${groupMode.id}:${group.key}"
                        val expanded = !vm.isGroupCollapsed(collapseKey)
                        /*
                         * 组头**吸附**在列表顶部：长的分组滑到一半时仍能看见组名与折叠箭头，
                         * 也随时能把这一组收起来（与对话里吸附的「已思考」同一条规则，docs/47 §47.8）。
                         */
                        stickyHeader(key = "header-${groupMode.id}-${group.key}") {
                            FavoriteGroupHeader(
                                title = group.title.ifBlank { stringResource(R.string.favorites_untitled) },
                                count = group.items.size,
                                expanded = expanded,
                                onClick = {
                                    vm.toggleGroupCollapsed(collapseKey)
                                },
                            )
                        }
                        if (expanded) {
                            items(group.items, key = { "${group.key}:${it.id}" }) { favorite ->
                                val folderIds = membershipsByFavorite[favorite.id].orEmpty().map { it.folderId }
                                val isSelected = favorite.id in selected
                                FavoriteRow(
                                    favorite = favorite,
                                    folderNames = folderIds.mapNotNull { folderNames[it] },
                                    groupsInFolder = groupMode == FavoriteGroupMode.FOLDER,
                                    selectionMode = selectionActive,
                                    selected = isSelected,
                                    onClick = {
                                        if (selectionActive) {
                                            selection.toggle(favorite.id)
                                        } else {
                                            onOpen(favorite)
                                        }
                                    },
                                    onChooseFolders = { sheetRequest = FolderSheetRequest.Single(favorite) },
                                    onEditNote = { noteTarget = favorite },
                                    onEnterSelection = {
                                        // 以这条收藏为初始选中进入 Rust 多选会话。
                                        selection.enter(SelectionController.OWNER_FAVORITES, favorite.id)
                                    },
                                    onDelete = { deleteTarget = favorite },
                                    onOpenImages = { images, initial -> viewer = images to initial },
                                )
                            }
                        }
                    }
                }
            }
            }
            }
            }
            if (liquid && headerHeight > 0) Box(Modifier.fillMaxWidth().height(headerInset + LiquidGrid.headerInset)
                .progressiveGlassEdge(
                    scene?.scene, ViewportEdge.TOP, colors.pageBackground,
                    if (hasTopCoverage) titleScene?.scene else null,
                ) {
                    if (listState.firstVisibleItemIndex > 0) 1f else (listState.firstVisibleItemScrollOffset / 28f).coerceIn(0f, 1f)
                })
            if (liquid) CompositionLocalProvider(
                LocalBackdropSource provides (if (hasTopCoverage) titleScene else scene),
            ) { header() }
            if (selectionActive) {
                Column(Modifier.align(Alignment.BottomCenter)) {
                    HorizontalDivider(color = colors.divider)
                    SelectionActionBar(
                        modifier = Modifier.background(colors.card),
                        actions = listOf(
                            SelectionAction(
                                label = stringResource(R.string.favorites_choose_short),
                                icon = AppIcons.FolderStar,
                                onClick = { sheetRequest = FolderSheetRequest.Batch },
                                enabled = selected.isNotEmpty(),
                            ),
                            SelectionAction(
                                label = stringResource(R.string.favorites_remove_short),
                                icon = AppIcons.Trash,
                                onClick = { batchDeleteOpen = true },
                                enabled = selected.isNotEmpty(),
                                destructive = true,
                            ),
                            SelectionAction(
                                label = stringResource(R.string.action_cancel),
                                icon = AppIcons.Close,
                                onClick = { selection.exit() },
                            ),
                        ),
                    )
                }
            }
        }
    }

    sheetRequest?.let { request ->
        FavoriteFoldersSheet(
            folders = folders,
            counts = memberships.groupingBy { it.folderId }.eachCount(),
            manageOnly = request is FolderSheetRequest.Manage,
            selected = (request as? FolderSheetRequest.Single)?.let { vm.folderIdsOf(it.favorite.id) }.orEmpty(),
            confirmText = if (request is FolderSheetRequest.Batch) {
                stringResource(R.string.favorites_done)
            } else {
                stringResource(R.string.action_save)
            },
            onDismiss = { sheetRequest = null },
            onApply = { ids ->
                when (request) {
                    is FolderSheetRequest.Single -> vm.setFolders(request.favorite.id, ids)
                    FolderSheetRequest.Batch -> {
                        vm.addFoldersToFavorites(selected, ids)
                        selection.exit()
                    }
                    FolderSheetRequest.Manage -> Unit
                }
                sheetRequest = null
            },
            onCreate = { name, done -> vm.createFolder(name, done) },
            onRename = { id, name, done -> vm.renameFolder(id, name, done) },
            onDelete = vm::deleteFolder,
            // 面板在独立 Dialog 窗口里，不继承内容区的 CompositionLocal。显式传收藏页
            // 自己的页面背景源（底色 + 壁纸，不透明；那块只含列表文字的透明 scene 层
            // 不足以做玻璃底），它只录页面背景，不含 Dialog，因此不会自取样。
            backdrop = sheetBackdrop,
        )
    }
    noteTarget?.let { favorite ->
        AppTextInputDialog(
            title = stringResource(R.string.favorites_edit_note),
            initial = favorite.note.orEmpty(),
            placeholder = stringResource(R.string.favorites_note_hint),
            onDismiss = { noteTarget = null },
            onConfirm = { note -> vm.updateNote(favorite.id, note); noteTarget = null },
        )
    }
    deleteTarget?.let { favorite ->
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_title),
            message = stringResource(R.string.favorites_delete_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { deleteTarget = null },
            onConfirm = { vm.deleteFavorite(favorite.id); deleteTarget = null },
        )
    }
    if (batchDeleteOpen) {
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_title),
            message = stringResource(R.string.favorites_batch_delete_body, selected.size),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { batchDeleteOpen = false },
            onConfirm = {
                vm.deleteFavorites(selected)
                batchDeleteOpen = false
                selection.exit()
            },
        )
    }
    if (creatingFolder) {
        AppTextInputDialog(
            title = stringResource(R.string.favorites_new_folder),
            initial = "",
            onDismiss = { creatingFolder = false },
            onConfirm = { name ->
                vm.createFolder(name) { ok ->
                    /*
                     * 成功就关窗；失败（重名 / 非法 / 超过上限）留在窗口里让用户改 ——
                     * 用 Toast 给原因，不改输入框里的内容，重输一次也就几秒。
                     */
                    if (ok) creatingFolder = false
                    else Toast.makeText(context, R.string.favorites_folder_error, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
    viewer?.let { (images, initial) ->
        AttachmentViewerDialog(images = images, initial = initial, onDismiss = { viewer = null })
    }
}

/** 底部收藏夹面板这次要干什么。 */
private sealed interface FolderSheetRequest {
    /** 从顶栏进入：只管理（重命名 / 删除 / 新建），行点按弹出菜单。 */
    data object Manage : FolderSheetRequest

    /** 为单条收藏选择归属。 */
    data class Single(val favorite: FavoriteEntity) : FolderSheetRequest

    /** 批量把选中的收藏加入收藏夹（只加不减）。 */
    data object Batch : FolderSheetRequest
}

private data class FavoriteGroup(
    val key: String,
    val title: String,
    val items: List<FavoriteEntity>,
    val folderId: String? = null,
)

@Composable
private fun FavoriteGroupHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val stateLabel = stringResource(
        if (expanded) R.string.favorites_group_expanded else R.string.favorites_group_collapsed,
    )
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(colors.pageBackground)
            .semantics {
                heading()
                stateDescription = stateLabel
            }
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Screen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.Gap),
    ) {
        Icon(
            if (expanded) AppIcons.ChevronDown else AppIcons.ChevronRight,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(16.dp),
        )
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.processText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            pluralStringResource(R.plurals.favorites_folder_items, count, count),
            style = MaterialTheme.typography.labelMedium,
            color = colors.placeholder,
        )
    }
}

@Composable
private fun FavoritesEmptyState(searching: Boolean, folderEmpty: Boolean = false) {
    EmptyPlaceholder(
        icon = when {
            searching -> AppIcons.Search
            folderEmpty -> AppIcons.FolderStar
            else -> AppIcons.Star
        },
        text = stringResource(
            when {
                searching -> R.string.favorites_no_match
                folderEmpty -> R.string.favorites_empty_folder
                else -> R.string.favorites_empty
            },
        ),
    )
}

/**
 * 收藏页搜索框。
 *
 * Simple 保留 §48.10.3：`PillShape` + `colors.fieldBackground` + 纵向 [FieldThickness]（12dp）
 * + 左右 14dp。Liquid 用 [LiquidGrid] 的 48dp 命中层包住 36dp SEARCH 玻璃，图标和
 * 清除区也取公共尺寸。**不要换回 Material 的 `OutlinedTextField`** ——
 * 它自带 56dp 高度和 16dp 图标槽，会让搜索框比胶囊高一截、文字左边界也对不上栅格。
 */
@Composable
private fun FavoriteSearchField(query: String, onQueryChange: (String) -> Unit) {
    val colors = LocalChatColors.current
    val source = LocalBackdropSource.current?.scene
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun focusInput() {
        focusRequester.requestFocus()
        keyboard?.show()
    }

    if (liquid) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = LiquidGrid.headerInset,
                    end = LiquidGrid.headerInset,
                    top = 2.dp,
                    bottom = Space.Gap,
                )
                .height(LiquidGrid.headerTarget)
                .testTag("favorites-search-target")
                // Do not wrap the editable field in a clickable semantics node: taps on
                // the 48dp padding focus it without replacing the text-field semantics.
                .pointerInput(focusRequester) {
                    detectTapGestures { focusInput() }
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LiquidGrid.headerSurface)
                    .testTag("favorites-search-surface")
                    .styledSurface(
                        colors.card.copy(alpha = LiquidGrid.headerTintAlpha),
                        SurfaceRole.SEARCH,
                        source,
                    )
                    .padding(horizontal = LiquidGrid.searchInset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LiquidGrid.searchTextGap),
            ) {
                Icon(
                    AppIcons.Search,
                    contentDescription = null,
                    tint = colors.placeholder,
                    modifier = Modifier.size(LiquidGrid.headerIcon),
                )
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.favorites_search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.placeholder,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.fillMaxWidth().testTag("favorites-search-editor").focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        singleLine = true,
                    )
                }
                if (query.isNotEmpty()) {
                    IconCircleButton(
                        icon = AppIcons.Close,
                        contentDescription = stringResource(R.string.action_clear),
                        onClick = {
                            onQueryChange("")
                            focusInput()
                        },
                        size = LiquidGrid.searchAccessory,
                        iconSize = LiquidGrid.searchAccessoryIcon,
                        tint = colors.placeholder,
                    )
                }
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Space.Screen, end = Space.Screen, top = 2.dp, bottom = Space.Gap)
            .clip(PillShape)
            .background(colors.fieldBackground)
            .padding(horizontal = 14.dp, vertical = FieldThickness),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.Gap),
    ) {
        Icon(
            AppIcons.Search,
            contentDescription = null,
            tint = colors.placeholder,
            modifier = Modifier.size(17.dp),
        )
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.favorites_search_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.placeholder,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                singleLine = true,
            )
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.Close,
                    contentDescription = stringResource(R.string.action_clear),
                    tint = colors.placeholder,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * 收藏条目。
 *
 * 行内**只有内容**：第 1 行角色 · 日期（+ 所在收藏夹），第 2 行摘要，第 3 行备注，
 * 右侧在有图时才是 64dp 缩略图。纯文本收藏不画占位方块、不画装饰星标 ——
 * 那一格没有信息，只是在提醒"这里本来可以有张图"。
 *
 * 操作全部收进长按菜单（跟手弹出，与抽屉会话行同一套）：
 * 选择收藏夹 / 编辑备注 / 多选 / 取消收藏。
 */
@Composable
private fun FavoriteRow(
    favorite: FavoriteEntity,
    folderNames: List<String>,
    groupsInFolder: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onChooseFolders: () -> Unit,
    onEditNote: () -> Unit,
    onEnterSelection: () -> Unit,
    onDelete: () -> Unit,
    onOpenImages: (List<Attachment>, Attachment) -> Unit,
) {
    val colors = LocalChatColors.current
    val previewBadgeShape = if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        RoundedCornerShape(CornerGeometry.insetRadius(AppTheme.tokens.shapes.soft, 4.dp))
    } else RoundedCornerShape(6.dp)
    val density = LocalDensity.current
    var menuOpen by remember { mutableStateOf(false) }
    val (pressPosition, pressListener) = rememberPressPosition()
    val images = remember(favorite.attachments) { Attachments.decode(favorite.attachments) }
    val cover = remember(favorite.coverImage, images) {
        images.firstOrNull() ?: Attachments.decode(favorite.coverImage).firstOrNull()
    }
    val targetPx = with(density) { 64.dp.roundToPx() }
    val bitmap = cover?.let { rememberAttachmentImage(it, targetPx) }
    val date = remember(favorite.messageCreatedAt) {
        SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(favorite.messageCreatedAt))
    }
    val roleMe = stringResource(R.string.export_role_me)
    val roleAi = stringResource(R.string.export_role_ai)
    val imageNote = stringResource(R.string.favorites_image_preview)
    val emptyNote = stringResource(R.string.favorites_empty_preview)
    val attachmentNote = stringResource(R.string.favorites_attachment_unsaved)
    val thumbnailLabel = cover?.let {
        stringResource(R.string.favorites_view_images, favorite.imageCount.coerceAtLeast(1))
    }
    val otherFolders = (folderNames.size - if (groupsInFolder) 1 else 0).coerceAtLeast(0)
    val trailing = when {
        groupsInFolder && otherFolders > 0 -> stringResource(R.string.favorites_other_folders, otherFolders)
        folderNames.isNotEmpty() -> folderNames.joinToString(" / ")
        else -> ""
    }
    val names = FavoriteContent.decodeNames(favorite.attachmentNames)
    val summary = when {
        favorite.preview.isNotBlank() -> favorite.preview
        favorite.imageCount > 0 || images.isNotEmpty() -> imageNote
        names.isNotEmpty() -> String.format(attachmentNote, names.joinToString("，"))
        else -> emptyNote
    }
    // 有图才留 64dp 的格子；纯文本收藏不画空方块（那一格没有信息）。
    val showThumbnail = cover != null || favorite.imageCount > 0

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(pressListener),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(if (selected) colors.fieldBackground else Color.Transparent)
                .combinedClickable(
                    interactionSource = null,
                    indication = dev.simpleui.android.styledIndication(MaterialTheme.colorScheme.onSurface),
                    onClickLabel = stringResource(R.string.favorites_open_original),
                    onClick = onClick,
                    onLongClick = {
                        // 多选态下长按＝切换勾选；否则弹出跟手菜单（不再直接进多选）
                        if (selectionMode) onClick() else menuOpen = true
                    },
                )
                .padding(horizontal = Space.Screen, vertical = Space.RowPadY),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                // 多行内容 + 缩略图：整行垂直居中，多选圈才对得上文字块的中心
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.Inline),
            ) {
                if (selectionMode) {
                    SelectionCheckIcon(selected = selected)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${if (favorite.role == "user") roleMe else roleAi} · $date",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.placeholder,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (trailing.isNotEmpty()) {
                            Text(
                                trailing,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.placeholder,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.processText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    favorite.note?.takeIf { it.isNotBlank() }?.let { note ->
                        Text(
                            note,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.placeholder,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (showThumbnail) {
                    Box(
                        Modifier.size(64.dp).then(
                            if (cover != null) {
                                Modifier
                                    .clip(SoftShape)
                                    .background(colors.fieldBackground)
                                    .semantics { contentDescription = thumbnailLabel.orEmpty() }
                                    .clickable(role = Role.Button, enabled = !selectionMode) {
                                        onOpenImages(images.ifEmpty { listOf(cover) }, cover)
                                    }
                            } else {
                                // 有登记但原件缺失：留格子 + 图片符号，表示"这里本来有图"。
                                Modifier.clip(SoftShape).background(colors.fieldBackground)
                            },
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bitmap != null) {
                            Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(
                                AppIcons.Image,
                                contentDescription = null,
                                tint = colors.placeholder,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (favorite.imageCount > 1) {
                            Box(
                                Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                    .clip(previewBadgeShape).background(colors.scrim)
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    "+${favorite.imageCount - 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(
            Modifier.padding(start = Space.Screen, end = Space.Screen),
            color = colors.divider,
        )

        // 长按菜单：与抽屉会话行、对话页同一个 AppMenu（同宽、同行高、同内边距）
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            touchPoint = pressPosition(),
        ) {
            AppMenuItem(stringResource(R.string.favorites_choose), AppIcons.FolderStar) {
                menuOpen = false
                onChooseFolders()
            }
            AppMenuItem(stringResource(R.string.favorites_edit_note), AppIcons.Edit) {
                menuOpen = false
                onEditNote()
            }
            AppMenuItem(stringResource(R.string.hist_multi_select), AppIcons.ListChecks) {
                menuOpen = false
                onEnterSelection()
            }
            AppMenuDivider()
            AppMenuItem(stringResource(R.string.favorites_remove), AppIcons.Trash, destructive = true) {
                menuOpen = false
                onDelete()
            }
        }
    }
}

/**
 * 收藏夹底部面板：选择归属与管理**共用一个实现**（docs/46 §46.4）。
 *
 * 网格：面板左右内容从 `Space.Screen` 起；行块再内缩 `Space.Gap`、行内再留 `Space.Gap`，
 * 因此行首图标左缘 = 16dp、行块水波纹不顶到面板边缘；行高 `Space.Row`、
 * 图标 `Space.Icon`、图标与文字 `Space.IconGap` —— 和抽屉、设置页同一把尺子。
 * 勾选态用 `CircleCheck` / `Circle`（不再是 Material 的 48dp `Checkbox`，
 * 它会把文字挤到 48dp 之外，整列对不上）。
 *
 * Liquid 下改走 `SurfaceRole.PANEL` 的实时玻璃：轮廓取 role 的共用圆角 token，
 * 取样源来自面板之外（收藏页显式传完整页面源）；内部圆钮与底部按钮保留
 * ControlGlass 的按压形变 / 指针面光，行保持静态，不做嵌套的整行玻璃。
 * Simple 仍是原来的实色面板、裁切与 Material 按钮反馈。
 */
@Composable
internal fun FavoriteFoldersSheet(
    folders: List<FavoriteFolderEntity>,
    counts: Map<String, Int>,
    selected: List<String>,
    confirmText: String,
    onDismiss: () -> Unit,
    onApply: (List<String>) -> Unit,
    /** true = 只管理（重命名 / 删除 / 新建），行点按弹出管理菜单。 */
    manageOnly: Boolean = false,
    onCreate: ((String, (Boolean) -> Unit) -> Unit)? = null,
    onRename: ((String, String, (Boolean) -> Unit) -> Unit)? = null,
    onDelete: ((String) -> Unit)? = null,
    /**
     * 面板玻璃的独立取样源，来自面板下方的真实页面。收藏页与聊天页显式传入。
     * 面板与内部控件始终排除在这个场景之外。
     */
    backdrop: BackdropSource? = LocalBackdropSource.current,
) {
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val panelFill = LocalLiquidSettings.current.fillPercent * .01f
    val sheetFallbackShape = RoundedCornerShape(
        topStart = AppTheme.tokens.shapes.container,
        topEnd = AppTheme.tokens.shapes.container,
    )
    val liquidSheetShape = RoundedCornerShape(SurfaceRole.PANEL.cornerDp.dp)
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.7f).dp
    var checked by remember(selected) { mutableStateOf(selected.toSet()) }
    var creating by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FavoriteFolderEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<FavoriteFolderEntity?>(null) }
    var error by remember { mutableStateOf(false) }

    // The source is the page below this Dialog, never its scrim or contents.
    val surfaceBackdrop = backdrop
    val backdropScene = surfaceBackdrop?.scene

    /*
     * Liquid 的进场 / 退场沿用输入工具面板的时长与缓动（进入 MotionDurationMs，
     * 退出 FoldAnimMs）。退场必须在本组件里播完再通知调用方，否则父级一置 null
     * Dialog 就瞬消。Simple 的 progress 固定为 1、closeThen 直接回调，语义与原先一致。
     */
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(if (liquid) 0f else 1f) }
    var closing by remember { mutableStateOf(false) }
    fun closeThen(action: () -> Unit) {
        if (closing) return
        closing = true
        if (!liquid) {
            action()
            return
        }
        scope.launch {
            progress.animateTo(0f, tween(FoldAnimMs, easing = MotionEasing))
            action()
        }
    }
    LaunchedEffect(Unit) {
        if (liquid) {
            // 新建的 Dialog 窗口要一两帧才上屏；不等的话进场动画会在不可见时跑掉一截。
            withFrameNanos { }
            withFrameNanos { }
            if (!closing) progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
        }
    }

    Dialog(
        onDismissRequest = { closeThen(onDismiss) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val plate = rememberGlassPlate()
        CompositionLocalProvider(LocalBackdropSource provides (plate ?: surfaceBackdrop)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                // 遮罩：点一下关面板（卡片自己吞掉点击）
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = if (liquid) progress.value else 1f }
                        .background(colors.scrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { closeThen(onDismiss) },
                        ),
                )
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .then(
                            if (liquid) {
                                // Liquid 圆角由 SurfaceRole.PANEL 的共用 token 接管（与 Liquid 主题
                                // 的 container 同值），不再提前 clip 死；半透明底色才走玻璃路径。
                                Modifier
                                    .graphicsLayer {
                                        val phase = progress.value
                                        translationY = (1f - phase) * size.height
                                        alpha = phase
                                    }
                                    .liveWindowBackdrop(backdropScene)
                                    // styledSurface uses the same role radius; when the user
                                    // selects full opacity it falls back to a plain background,
                                    // so retain the shared role shape for that solid path too.
                                    .restingSurfaceClip(liquidSheetShape, colors.card.copy(alpha = panelFill))
                                    .styledSurface(colors.card.copy(alpha = panelFill), SurfaceRole.PANEL, backdropScene, plate?.scene)
                            } else {
                                Modifier
                                    .clip(sheetFallbackShape)
                                    .background(colors.card)
                            },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .navigationBarsPadding()
                        .padding(top = Space.Gap, bottom = Space.Gap),
                ) {
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = Space.Row)
                        .padding(start = Space.Screen, end = Space.Gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(if (manageOnly) R.string.favorites_manage else R.string.favorites_choose),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (onCreate != null) {
                        IconCircleButton(
                            AppIcons.PlusCircle,
                            stringResource(R.string.favorites_new_folder),
                            onClick = { if (!closing) creating = true },
                            size = 30.dp,
                            iconSize = 16.dp,
                        )
                    }
                    IconCircleButton(
                        AppIcons.Close,
                        stringResource(R.string.action_close),
                        onClick = { closeThen(onDismiss) },
                        size = 30.dp,
                        iconSize = 16.dp,
                    )
                }
                if (error) {
                    Text(
                        stringResource(R.string.favorites_folder_error),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger,
                        modifier = Modifier.padding(horizontal = Space.Screen, vertical = 4.dp),
                    )
                }
                Column(
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    folders.forEach { folder ->
                        FolderSheetRow(
                            folder = folder,
                            count = counts[folder.id] ?: 0,
                            manageOnly = manageOnly,
                            checked = folder.id in checked,
                            enabled = !closing,
                            onClick = {
                                if (manageOnly) return@FolderSheetRow
                                checked = if (folder.id in checked) checked - folder.id else checked + folder.id
                            },
                            onRename = onRename?.let { { if (!closing) renameTarget = folder } },
                            onDelete = onDelete?.let { { if (!closing) deleteTarget = folder } },
                        )
                    }
                }
                HorizontalDivider(
                    Modifier.padding(horizontal = Space.Screen),
                    color = colors.divider,
                )
                Row(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = Space.Screen, vertical = Space.Gap),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.Gap),
                ) {
                    Spacer(Modifier.weight(1f))
                    if (!manageOnly) {
                        SheetTextButton(stringResource(R.string.action_cancel)) {
                            closeThen(onDismiss)
                        }
                        SheetPrimaryButton(confirmText) {
                            val ids = checked.toList()
                            closeThen { onApply(ids) }
                        }
                    } else {
                        SheetTextButton(stringResource(R.string.favorites_done)) {
                            closeThen(onDismiss)
                        }
                    }
                }
            }
        }
        }
    }

    if (creating && onCreate != null) {
        AppTextInputDialog(
            title = stringResource(R.string.favorites_new_folder),
            initial = "",
            onDismiss = { creating = false },
            onConfirm = { name -> onCreate(name) { ok -> error = !ok; if (ok) creating = false } },
        )
    }
    renameTarget?.let { folder -> onRename?.let { rename ->
        AppTextInputDialog(
            title = stringResource(R.string.action_rename),
            initial = folder.name,
            onDismiss = { renameTarget = null },
            onConfirm = { name -> rename(folder.id, name) { ok -> error = !ok; if (ok) renameTarget = null } },
        )
    } }
    deleteTarget?.let { folder -> onDelete?.let { delete ->
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_folder),
            message = stringResource(R.string.favorites_delete_folder_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { deleteTarget = null },
            onConfirm = { delete(folder.id); deleteTarget = null },
        )
    } }
}

/**
 * 面板底部的文字动作。
 *
 * Simple 仍是原来的 Material [TextButton]（水波纹、配色、最小高度都不动）；
 * Liquid 换成 ControlGlass 的按压胶囊：静止只有主色文字，按住才出现透镜形变与面光，
 * 不在面板玻璃上再常驻一层玻璃。
 */
@Composable
private fun SheetTextButton(text: String, onClick: () -> Unit) {
    if (LocalVisualStyle.current != VisualStyle.LIQUID) {
        TextButton(onClick = onClick, modifier = Modifier.heightIn(min = Space.Row)) { Text(text) }
        return
    }
    val ink = MaterialTheme.colorScheme.primary
    val glassPress = rememberLiquidControlPress()
    val backdrop = LocalBackdropSource.current?.scene
    Box(
        modifier = Modifier
            .widthIn(min = 58.dp)
            .heightIn(min = Space.Row)
            .controlPress(glassPress)
            .then(if (glassPress != null) Modifier.controlThumb(Color.Transparent, backdrop, glassPress) else Modifier)
            .semantics { role = Role.Button }
            .simpleRowClick(ink, onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

/**
 * 面板底部的主按钮。
 *
 * Simple 保留原 Material [Button] + [PillShape]；Liquid 静息是实心主色胶囊，
 * 按住由 [controlThumb] 过渡成玻璃（面光、折射、轻微放大），松手回到实心。
 */
@Composable
private fun SheetPrimaryButton(text: String, onClick: () -> Unit) {
    if (LocalVisualStyle.current != VisualStyle.LIQUID) {
        Button(
            onClick = onClick,
            shape = PillShape,
            modifier = Modifier.heightIn(min = Space.Row),
        ) { Text(text) }
        return
    }
    val container = MaterialTheme.colorScheme.primary
    val content = MaterialTheme.colorScheme.onPrimary
    val glassPress = rememberLiquidControlPress()
    val backdrop = LocalBackdropSource.current?.scene
    Box(
        modifier = Modifier
            .widthIn(min = 58.dp)
            .heightIn(min = Space.Row)
            .controlPress(glassPress)
            .then(if (glassPress != null) Modifier.controlThumb(container, backdrop, glassPress) else Modifier)
            .semantics { role = Role.Button }
            .simpleRowClick(content, onClick)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = content)
    }
}

/**
 * 面板里的一行收藏夹。
 *
 * - 选择模式：点按切换归属；管理模式下点按直接弹出管理菜单（长按同样弹出）。
 * - 长按菜单跟手，含「重命名」「删除」；默认收藏夹不可删除 —— 危险操作前才画分隔线，
 *   结构不随数据变化（§15.5）。
 */
@Composable
private fun FolderSheetRow(
    folder: FavoriteFolderEntity,
    count: Int,
    manageOnly: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    val colors = LocalChatColors.current
    val rowShape = if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        RoundedCornerShape(CornerGeometry.insetRadius(AppTheme.tokens.shapes.container, Space.Gap))
    } else SoftShape
    var menuOpen by remember { mutableStateOf(false) }
    val (pressPosition, pressListener) = rememberPressPosition()
    val stateLabel = stringResource(
        if (checked) R.string.favorites_included else R.string.favorites_not_included,
    )
    val isDefault = folder.id == com.simplechat.app.data.FavoriteFolders.DefaultId
    // 没有管理回调（对话页里"收藏到收藏夹"面板）时，这一行不弹菜单。
    val manageable = onRename != null || onDelete != null
    val fill = when {
        manageOnly || !checked -> Color.Transparent
        LocalVisualStyle.current == VisualStyle.LIQUID -> neutralSelectionFill()
        else -> colors.capsuleSelected
    }

    Box(Modifier.fillMaxWidth().then(pressListener)) {
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = Space.Gap)
                .clip(rowShape).background(fill)
                .combinedClickable(
                    interactionSource = null,
                    indication = dev.simpleui.android.styledIndication(MaterialTheme.colorScheme.onSurface),
                    enabled = enabled,
                    role = if (manageOnly) null else Role.Checkbox,
                    onClickLabel = if (manageOnly) {
                        stringResource(R.string.favorites_manage)
                    } else {
                        stringResource(R.string.favorites_choose)
                    },
                    onClick = {
                        if (manageOnly) menuOpen = true else onClick()
                    },
                    onLongClick = if (manageable) ({ menuOpen = true }) else null,
                )
                .semantics { if (!manageOnly) stateDescription = stateLabel }
                .heightIn(min = Space.Row)
                .padding(horizontal = Space.Gap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.IconGap),
        ) {
            if (manageOnly) {
                Icon(
                    AppIcons.FolderStar,
                    contentDescription = null,
                    tint = colors.placeholder,
                    modifier = Modifier.size(Space.Icon),
                )
            } else {
                SelectionCheckIcon(selected = checked)
            }
            Text(
                folder.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                pluralStringResource(R.plurals.favorites_folder_items, count, count),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
                maxLines = 1,
            )
        }
        if (manageable) {
            AppMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                touchPoint = pressPosition(),
            ) {
                onRename?.let { rename ->
                    AppMenuItem(stringResource(R.string.action_rename), AppIcons.Edit) {
                        menuOpen = false
                        rename()
                    }
                }
                onDelete?.let { delete ->
                    if (!isDefault) {
                        AppMenuDivider()
                        AppMenuItem(stringResource(R.string.action_delete), AppIcons.Trash, destructive = true) {
                            menuOpen = false
                            delete()
                        }
                    }
                }
            }
        }
    }
}
