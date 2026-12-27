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
import androidx.compose.foundation.lazy.LazyListState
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

/** Favorites top bar + search + folder chip row. Extracted from FavoritesScreen to keep files <= 500 lines. */
@Composable
internal fun FavoritesHeader(
    liquid: Boolean,
    onHeaderHeightChange: (Int) -> Unit,
    selectionActive: Boolean,
    onBack: () -> Unit,
    selection: SelectionController,
    overlays: FavoriteOverlaysController,
    filterMenuOpen: Boolean,
    sortMode: FavoriteSort,
    vm: FavoritesViewModel,
    groupMode: FavoriteGroupMode,
    chipListState: LazyListState,
    folders: List<FavoriteFolderEntity>,
    selectedCount: Int,
) {
    val colors = LocalChatColors.current
        Column(Modifier.fillMaxWidth().onSizeChanged { onHeaderHeightChange(it.height) }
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
                count = selectedCount,
                modifier = Modifier.padding(start = Space.Screen, bottom = Space.Gap),
            )
        }

        }
}
