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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.LocalLiquidSettings
import dev.simpleui.android.LiquidGrid
import dev.simpleui.android.SimpleSettingsRowDivider
import dev.simpleui.android.SimpleDialogTextAction
import dev.simpleui.android.SimpleGlassActionButton
import dev.simpleui.android.neutralMenuSelectionFill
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
import com.simplechat.app.ui.common.RowMenuStateController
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
import dev.simpleui.android.rememberPressPosition
import dev.simpleui.android.simpleRowClick
import com.simplechat.app.ui.selection.SelectionController
import com.simplechat.app.ui.theme.BackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.tokens.AppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch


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
    /*
     * 收藏页弹窗/面板目标（收藏夹面板模式、筛选菜单、新建夹、备注、单删、图片查看器、
     * 批量删除确认）归 Rust `chat_ui::favorites_overlays` 所有（第 20 个有状态 UI
     * 注册表）。Compose 只把 controller 快照里的收藏 id 解析为实时列表里的 FavoriteEntity，
     * 按附件解码图片查看器内容并执行 VM 副作用。
     */
    val overlays = remember { FavoriteOverlaysController() }
    DisposableEffect(overlays) { onDispose { overlays.close() } }
    val sheetRequest = overlays.sheet
    val filterMenuOpen = overlays.filterMenuOpen
    val creatingFolder = overlays.creatingFolder
    val noteTarget = overlays.noteTargetId?.let { id -> favorites.firstOrNull { it.id == id } }
    val deleteTarget = overlays.deleteTargetId?.let { id -> favorites.firstOrNull { it.id == id } }
    val viewerFavorite = overlays.viewerFavoriteId?.let { id -> favorites.firstOrNull { it.id == id } }
    /*
     * 多选状态只由 Rust `chat_ui::selection::SelectionState` 持有：页面没有本地
     * `selectionMode` / `selectedIds` shadow state。`selectionActive` 与 `selected`
     * 是本次组合对 Rust 快照的派生读取；controller 的 `state` 是 Compose state，
     * 所以分发事件后这里会带着新快照重组。
     */
    val selection = remember { SelectionController() }
    DisposableEffect(selection) { onDispose { selection.close() } }
    // 收藏行/收藏夹面板行的长按菜单目标归 Rust `chat_ui::row_menu_state` 所有（页面级单句柄）。
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }
    val selectionActive = selection.active
    val selected = selection.selectedIds.toSet()
    val batchDeleteOpen = overlays.batchDeleteOpen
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
     * 可见集合 = 搜索/筛选结果 → 排序；分组 = 按会话 / 按收藏夹 + 未归类兜底。
     * 这两步都是纯派生，整体由 Rust `chat_ui::favorites_view` 经无状态 JNI
     * `NativeCore.favoritesView` 计算（不新增 UI 状态注册表）：排序放在分组
     * 之前，分组内部顺序、以及「按会话分组」时的组顺序都由它决定（docs/47）。
     *
     * `view.visibleIds` 只用于复刻旧的 `visible.isEmpty()` 空态判断：folder
     * 模式下筛选指向不存在的夹时，旧页面 groups 为空但 visible 非空，会渲染
     * 空列表而不是空态。
     */
    val view = remember(
        favorites, vm.results, vm.folderFilter, memberships, sortMode, groupMode, folders, unfiledTitle,
    ) {
        favoritesView(
            favorites = favorites,
            searchResults = vm.results,
            folders = folders,
            memberships = memberships,
            folderFilter = vm.folderFilter,
            groupMode = groupMode,
            sortMode = sortMode,
            unfiledTitle = unfiledTitle,
        )
    }
    val groups = view.groups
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
                        onClick = { overlays.openFilterMenu() },
                    )
                    AppMenu(expanded = filterMenuOpen, onDismissRequest = { overlays.closeFilterMenu() }) {
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_newest),
                            selected = sortMode == FavoriteSort.NEWEST,
                        ) { overlays.closeFilterMenu(); vm.setSortMode(FavoriteSort.NEWEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_oldest),
                            selected = sortMode == FavoriteSort.OLDEST,
                        ) { overlays.closeFilterMenu(); vm.setSortMode(FavoriteSort.OLDEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_message_newest),
                            selected = sortMode == FavoriteSort.MESSAGE_NEWEST,
                        ) { overlays.closeFilterMenu(); vm.setSortMode(FavoriteSort.MESSAGE_NEWEST) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_sort_message_oldest),
                            selected = sortMode == FavoriteSort.MESSAGE_OLDEST,
                        ) { overlays.closeFilterMenu(); vm.setSortMode(FavoriteSort.MESSAGE_OLDEST) }
                        // 红线把"怎么排"和"怎么分组"分开，结构不随数据变化（§15.5）
                        AppMenuDivider()
                        AppMenuItem(
                            label = stringResource(R.string.favorites_group_conversation),
                            icon = AppIcons.MessageSquare,
                            selected = groupMode == FavoriteGroupMode.CONVERSATION,
                        ) { overlays.closeFilterMenu(); vm.setGroupMode(FavoriteGroupMode.CONVERSATION) }
                        AppMenuItem(
                            label = stringResource(R.string.favorites_group_folder),
                            icon = AppIcons.FolderStar,
                            selected = groupMode == FavoriteGroupMode.FOLDER,
                        ) { overlays.closeFilterMenu(); vm.setGroupMode(FavoriteGroupMode.FOLDER) }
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
                onClick = { overlays.openCreateFolder() },
                modifier = Modifier.padding(start = Space.Gap),
                size = 32.dp,
                iconSize = 16.dp,
            )
            IconCircleButton(
                icon = AppIcons.FolderStar,
                contentDescription = stringResource(R.string.favorites_manage),
                onClick = { overlays.openSheetManage() },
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
            } else if (view.visibleIds.isEmpty()) {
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
                                    rowMenu = rowMenu,
                                    menuKey = "favorite:${favorite.id}",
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
                                    onChooseFolders = { overlays.openSheetSingle(favorite.id) },
                                    onEditNote = { overlays.openNote(favorite.id) },
                                    onEnterSelection = {
                                        // 以这条收藏为初始选中进入 Rust 多选会话。
                                        selection.enter(SelectionController.OWNER_FAVORITES, favorite.id)
                                    },
                                    onDelete = { overlays.openDelete(favorite.id) },
                                    onOpenImages = { _, _ -> overlays.openViewer(favorite.id) },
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
                    SimpleSettingsRowDivider(color = colors.divider, inset = 0.dp)
                    SelectionActionBar(
                        modifier = Modifier.background(colors.card),
                        actions = listOf(
                            SelectionAction(
                                label = stringResource(R.string.favorites_choose_short),
                                icon = AppIcons.FolderStar,
                                onClick = { overlays.openSheetBatch() },
                                enabled = selected.isNotEmpty(),
                            ),
                            SelectionAction(
                                label = stringResource(R.string.favorites_remove_short),
                                icon = AppIcons.Trash,
                                onClick = { overlays.openBatchDelete() },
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
        val singleFavoriteId = request.favoriteId?.takeIf { request.kind == "single" }
        FavoriteFoldersSheet(
            folders = folders,
            counts = memberships.groupingBy { it.folderId }.eachCount(),
            manageOnly = request.kind == "manage",
            selected = singleFavoriteId?.let { vm.folderIdsOf(it) }.orEmpty(),
            confirmText = if (request.kind == "batch") {
                stringResource(R.string.favorites_done)
            } else {
                stringResource(R.string.action_save)
            },
            onDismiss = { overlays.closeSheet() },
            onApply = { ids ->
                when (request.kind) {
                    "single" -> singleFavoriteId?.let { vm.setFolders(it, ids) }
                    "batch" -> {
                        vm.addFoldersToFavorites(selected, ids)
                        selection.exit()
                    }
                    else -> Unit
                }
                overlays.closeSheet()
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
            onDismiss = { overlays.closeNote() },
            onConfirm = { note -> vm.updateNote(favorite.id, note); overlays.closeNote() },
        )
    }
    deleteTarget?.let { favorite ->
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_title),
            message = stringResource(R.string.favorites_delete_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { overlays.closeDelete() },
            onConfirm = { vm.deleteFavorite(favorite.id); overlays.closeDelete() },
        )
    }
    if (batchDeleteOpen) {
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_title),
            message = stringResource(R.string.favorites_batch_delete_body, selected.size),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { overlays.closeBatchDelete() },
            onConfirm = {
                vm.deleteFavorites(selected)
                overlays.closeBatchDelete()
                selection.exit()
            },
        )
    }
    if (creatingFolder) {
        AppTextInputDialog(
            title = stringResource(R.string.favorites_new_folder),
            initial = "",
            onDismiss = { overlays.closeCreateFolder() },
            onConfirm = { name ->
                vm.createFolder(name) { ok ->
                    /*
                     * 成功就关窗；失败（重名 / 非法 / 超过上限）留在窗口里让用户改 ——
                     * 用 Toast 给原因，不改输入框里的内容，重输一次也就几秒。
                     */
                    if (ok) overlays.closeCreateFolder()
                    else Toast.makeText(context, R.string.favorites_folder_error, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
    viewerFavorite?.let { favorite ->
        val images = remember(favorite.attachments) { Attachments.decode(favorite.attachments) }
        val cover = remember(favorite.coverImage, images) {
            images.firstOrNull() ?: Attachments.decode(favorite.coverImage).firstOrNull()
        }
        cover?.let { initial ->
            AttachmentViewerDialog(
                images = images.ifEmpty { listOf(initial) },
                initial = initial,
                onDismiss = { overlays.closeViewer() },
            )
        }
    }
}
