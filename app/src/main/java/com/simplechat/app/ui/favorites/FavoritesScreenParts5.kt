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
internal fun FolderSheetRow(
    folder: FavoriteFolderEntity,
    rowMenu: RowMenuStateController,
    menuKey: String,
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
    val menuOpen = rowMenu.isOpen(menuKey)
    val (pressPosition, pressListener) = rememberPressPosition()
    val stateLabel = stringResource(
        if (checked) R.string.favorites_included else R.string.favorites_not_included,
    )
    val isDefault = folder.id == com.simplechat.app.data.FavoriteFolders.DefaultId
    // 没有管理回调（对话页里"收藏到收藏夹"面板）时，这一行不弹菜单。
    val manageable = onRename != null || onDelete != null
    val fill = when {
        manageOnly || !checked -> Color.Transparent
        LocalVisualStyle.current == VisualStyle.LIQUID -> neutralMenuSelectionFill()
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
                        if (manageOnly) rowMenu.open(menuKey) else onClick()
                    },
                    onLongClick = if (manageable) ({ rowMenu.open(menuKey) }) else null,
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
                onDismissRequest = { rowMenu.dismiss() },
                touchPoint = pressPosition(),
            ) {
                onRename?.let { rename ->
                    AppMenuItem(stringResource(R.string.action_rename), AppIcons.Edit) {
                        rowMenu.dismiss()
                        rename()
                    }
                }
                onDelete?.let { delete ->
                    if (!isDefault) {
                        AppMenuDivider()
                        AppMenuItem(stringResource(R.string.action_delete), AppIcons.Trash, destructive = true) {
                            rowMenu.dismiss()
                            delete()
                        }
                    }
                }
            }
        }
    }
}
