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
    /*
     * 面板内部 UI 状态（临时勾选、新建/重命名/删除目标、失败提示、退出锁存）归 Rust
     * `chat_ui::favorite_folders_sheet` 所有（第 21 个有状态 UI 注册表）。Compose
     * 仍按实时 `folders` 解析目标、播放 Liquid 折叠动画并执行 onCreate/onRename/onDelete/onApply。
     */
    val sheetUi = remember(selected) { FavoriteFoldersSheetController.seeded(selected) }
    DisposableEffect(sheetUi) { onDispose { sheetUi.close() } }
    val rowMenu = remember { RowMenuStateController() }
    DisposableEffect(rowMenu) { onDispose { rowMenu.close() } }
    val checked = sheetUi.checked
    val creating = sheetUi.creating
    val renameTarget = sheetUi.renameTargetId?.let { id -> folders.firstOrNull { it.id == id } }
    val deleteTarget = sheetUi.deleteTargetId?.let { id -> folders.firstOrNull { it.id == id } }
    val error = sheetUi.nameError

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
    fun closeThen(action: () -> Unit) {
        if (sheetUi.closing) return
        sheetUi.beginClosing()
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
            if (!sheetUi.closing) progress.animateTo(1f, tween(MotionDurationMs, easing = MotionEasing))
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
                            onClick = { if (!sheetUi.closing) sheetUi.openCreate() },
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
                            rowMenu = rowMenu,
                            menuKey = "folder:${folder.id}",
                            count = counts[folder.id] ?: 0,
                            manageOnly = manageOnly,
                            checked = folder.id in checked,
                            enabled = !sheetUi.closing,
                            onClick = {
                                if (manageOnly) return@FolderSheetRow
                                sheetUi.toggle(folder.id)
                            },
                            onRename = onRename?.let { { if (!sheetUi.closing) sheetUi.openRename(folder.id) } },
                            onDelete = onDelete?.let { { if (!sheetUi.closing) sheetUi.openDelete(folder.id) } },
                        )
                    }
                }
                SimpleSettingsRowDivider(
                    color = colors.divider,
                    inset = 0.dp,
                    modifier = Modifier.padding(horizontal = Space.Screen),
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
                            val ids = sheetUi.checked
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
            onDismiss = { sheetUi.closeCreate() },
            onConfirm = { name -> onCreate(name) { ok -> sheetUi.setNameError(!ok); if (ok) sheetUi.closeCreate() } },
        )
    }
    renameTarget?.let { folder -> onRename?.let { rename ->
        AppTextInputDialog(
            title = stringResource(R.string.action_rename),
            initial = folder.name,
            onDismiss = { sheetUi.closeRename() },
            onConfirm = { name -> rename(folder.id, name) { ok -> sheetUi.setNameError(!ok); if (ok) sheetUi.closeRename() } },
        )
    } }
    deleteTarget?.let { folder -> onDelete?.let { delete ->
        AppConfirmDialog(
            title = stringResource(R.string.favorites_delete_folder),
            message = stringResource(R.string.favorites_delete_folder_body),
            confirmText = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { sheetUi.closeDelete() },
            onConfirm = { delete(folder.id); sheetUi.closeDelete() },
        )
    } }
}


/** 面板底部文字动作：委托共享 [SimpleDialogTextAction]（Simple 文字动作 / Liquid 瞬时玻璃）。 */
@Composable
internal fun SheetTextButton(text: String, onClick: () -> Unit) {
    SimpleDialogTextAction(
        text = text,
        ink = MaterialTheme.colorScheme.primary,
        onClick = onClick,
        backdrop = LocalBackdropSource.current?.scene,
        style = MaterialTheme.typography.labelLarge,
    )
}


/** 面板底部主按钮：委托共享 [SimpleGlassActionButton]（Simple 实心胶囊 / Liquid 按住瞬时玻璃）。 */
@Composable
internal fun SheetPrimaryButton(text: String, onClick: () -> Unit) {
    SimpleGlassActionButton(
        text = text,
        onClick = onClick,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        container = MaterialTheme.colorScheme.primary,
        minHeight = Space.Row,
        horizontalPadding = 24.dp,
        verticalPadding = 0.dp,
        backdrop = LocalBackdropSource.current?.scene,
        textStyle = MaterialTheme.typography.labelLarge,
    )
}


/**
 * 面板里的一行收藏夹。
 *
 * - 选择模式：点按切换归属；管理模式下点按直接弹出管理菜单（长按同样弹出）。
 * - 长按菜单跟手，含「重命名」「删除」；默认收藏夹不可删除 —— 危险操作前才画分隔线，
 *   结构不随数据变化（§15.5）。
 */
