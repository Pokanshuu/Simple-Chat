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



@Composable
internal fun FavoriteGroupHeader(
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
        Modifier.fillMaxWidth().testTag("favorites-group-header").clickable(onClick = onClick)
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
internal fun FavoritesEmptyState(searching: Boolean, folderEmpty: Boolean = false) {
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
internal fun FavoriteSearchField(query: String, onQueryChange: (String) -> Unit) {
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
