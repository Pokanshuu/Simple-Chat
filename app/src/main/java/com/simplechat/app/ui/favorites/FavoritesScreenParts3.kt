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
internal fun FavoriteRow(
    favorite: FavoriteEntity,
    rowMenu: RowMenuStateController,
    menuKey: String,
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
    val menuOpen = rowMenu.isOpen(menuKey)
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
                        if (selectionMode) onClick() else rowMenu.open(menuKey)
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
        SimpleSettingsRowDivider(
            color = colors.divider,
            inset = 0.dp,
            modifier = Modifier.padding(start = Space.Screen, end = Space.Screen),
        )

        // 长按菜单：与抽屉会话行、对话页同一个 AppMenu（同宽、同行高、同内边距）
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { rowMenu.dismiss() },
            touchPoint = pressPosition(),
        ) {
            AppMenuItem(stringResource(R.string.favorites_choose), AppIcons.FolderStar) {
                rowMenu.dismiss()
                onChooseFolders()
            }
            AppMenuItem(stringResource(R.string.favorites_edit_note), AppIcons.Edit) {
                rowMenu.dismiss()
                onEditNote()
            }
            AppMenuItem(stringResource(R.string.hist_multi_select), AppIcons.ListChecks) {
                rowMenu.dismiss()
                onEnterSelection()
            }
            AppMenuDivider()
            AppMenuItem(stringResource(R.string.favorites_remove), AppIcons.Trash, destructive = true) {
                rowMenu.dismiss()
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
