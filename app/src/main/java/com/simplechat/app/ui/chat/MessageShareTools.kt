package com.simplechat.app.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import com.simplechat.app.ui.common.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simplechat.app.App
import com.simplechat.app.R
import com.simplechat.app.data.ShareImageSettings
import com.simplechat.app.data.copyExportFile
import com.simplechat.app.data.userMessage
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.DialogTextAction
import com.simplechat.app.ui.common.GlassActionButton
import com.simplechat.app.ui.common.GlassDialogCard
import com.simplechat.app.ui.common.IconCircleButton
import dev.simpleui.android.blockPointerFallthrough
import com.simplechat.app.ui.common.rememberDialogMotion
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.LocalAccentColor
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalTypographySettings
import com.simplechat.app.ui.theme.LocalTypographyFonts
import com.simplechat.app.ui.theme.LocalTypographyGlobalScale
import com.simplechat.app.ui.theme.LocalSystemTextScale
import com.simplechat.app.ui.theme.LocalWallpaper
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MessageShareTools(
    selection: MessageShareSelection, groups: List<MessageShareGroup>, title: String, modifier: Modifier = Modifier,
    excerpt: MessageShareDocument? = null,
    onCloseExcerpt: () -> Unit = {},
) {
    val context = LocalContext.current
    val colors = LocalChatColors.current
    val liquid = LocalVisualStyle.current == VisualStyle.LIQUID
    val accent = LocalAccentColor.current
    val typography = LocalTypographySettings.current
    val typographyFonts = LocalTypographyFonts.current
    val globalFontScale = LocalTypographyGlobalScale.current
    val systemFontScale = LocalSystemTextScale.current ?: LocalDensity.current.fontScale
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // 分享/导出流程状态（busy/hint/preview/generatedWallpaper/imageMode/hideBranding/
    // personalizedChoice）归 Rust `chat_ui::message_share_tools`（第 33 个注册表）所有；
    // markdownFile/images/imageDocument 仍是临时文件资产，I/O 与 UI 留在 Compose。
    val tools = rememberSaveable(saver = MessageShareToolsController.saver) {
        MessageShareToolsController()
    }
    DisposableEffect(tools) { onDispose { tools.close() } }
    val busy = tools.busy
    val hint = tools.hint
    val preview = tools.preview
    val generatedWallpaper = tools.generatedWallpaper
    var markdownFile by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var imageDocument by remember { mutableStateOf<MessageShareDocument?>(null) }
    val app = context.applicationContext as App
    val stored by app.container.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
    val personalized = tools.personalizedChoice ?: stored?.shareImage?.usePersonalizedStyle ?: true
    val dark = LocalIsDarkTheme.current
    val wallpaper = LocalWallpaper.current
    fun shareStyle(): ShareImageStyle? = if (!personalized) null else ShareImageStyle(
        dark = dark,
        accent = accent,
        typography = typography,
        typographyFonts = typographyFonts,
        fontScale = globalFontScale,
        systemFontScale = systemFontScale,
        wallpaper = wallpaper.takeIf { it.active },
        showCatMark = stored?.useSimpleCatIcon ?: true,
    )

    fun runExport(block: suspend () -> Unit) {
        if (tools.busy) return
        tools.beginExport()
        scope.launch {
            try { block() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { tools.setHint(resources.getString(R.string.share_failed, error.userMessage())) }
            finally { tools.finishExport() }
        }
    }
    fun document() = MessageShareDocument(title, selection.selected(groups)).also { require(it.groups.isNotEmpty()) }
    fun openChooser(intent: Intent) {
        context.startActivity(Intent.createChooser(intent, resources.getString(R.string.action_share)))
    }
    val saveMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val file = markdownFile
        if (uri != null && file != null) runExport {
            try {
                withContext(Dispatchers.IO) { copyExportFile(file, { checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) }) }
                tools.setHint(resources.getString(R.string.share_saved))
            } catch (error: Exception) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
                throw error
            }
        }
    }
    val saveImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val snapshot = images
        if (tree != null && snapshot.isNotEmpty()) runExport {
            withContext(Dispatchers.IO) {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val created = mutableListOf<android.net.Uri>()
                try {
                    val stamp = System.currentTimeMillis()
                    snapshot.forEachIndexed { index, file ->
                        val uri = checkNotNull(DocumentsContract.createDocument(context.contentResolver, parent, "image/png", "SimpleChat-$stamp-${index + 1}.png"))
                        created += uri
                        copyExportFile(file, { checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) })
                    }
                } catch (error: Throwable) {
                    created.forEach { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                    throw error
                }
            }
            tools.setHint(resources.getString(R.string.share_saved))
        }
    }

    if (excerpt != null) {
        androidx.compose.runtime.LaunchedEffect(excerpt) {
            runExport {
                images = exportSharedImages(context, excerpt, ShareImageMode.LONG, accent,
                    typography = typography, typographyFonts = typographyFonts,
                    fontScale = globalFontScale, systemFontScale = systemFontScale, style = shareStyle())
                tools.showPreview(generatedWallpaper = shareStyle()?.wallpaper != null)
            }
        }
        if (!preview) {
            if (liquid) {
                // Liquid：与系统更新 / 输入弹窗同一套玻璃底卡与进出场；导出仍在
                // 原协程里跑，进度或错误提示原样显示，关闭只是回到调用方清掉 excerpt。
                ExcerptProgressDialog(hint = hint, onClose = onCloseExcerpt)
            } else {
                AlertDialog(
                    onDismissRequest = onCloseExcerpt,
                    title = { Text(stringResource(R.string.share_excerpt)) },
                    text = { if (hint != null) Text(hint!!) else LinearProgressIndicator(Modifier.fillMaxWidth()) },
                    confirmButton = { OutlinedButton(onClick = onCloseExcerpt) { Text(stringResource(R.string.action_close)) } },
                )
            }
        }
    }
    fun closePreview() {
        tools.closePreview()
        if (excerpt != null) onCloseExcerpt()
    }

    if (excerpt == null) MessageShareBottomBar(selection.selected(groups).size, busy, hint,
        onImage = {
            imageDocument = document()
        },
        onMarkdown = {
            val snapshot = document()
            runExport {
                val file = exportSharedMarkdown(context, snapshot)
                markdownFile = file
                saveMarkdown.launch(file.name)
            }
        },
        onCopy = {
            val snapshot = document()
            runExport {
                val text = withContext(Dispatchers.Default) {
                    require(snapshot.messages.sumOf { it.content.length.toLong() + it.attachments.filterNot { a -> a.isImage }.sumOf { a -> a.data.length.toLong() } } <= MAX_SHARE_TEXT_CHARS) {
                        resources.getString(R.string.share_copy_too_long)
                    }
                    sharedPlainText(snapshot, resources.getString(R.string.export_role_me), resources.getString(R.string.export_role_ai), resources.getString(R.string.share_image_attachment_note)).also {
                        require(it.length <= MAX_SHARE_TEXT_CHARS) { resources.getString(R.string.share_copy_too_long) }
                    }
                }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(title, text))
                tools.setHint(resources.getString(R.string.share_copied))
            }
        },
        onShare = {
            val snapshot = document()
            runExport {
                val file = exportSharedMarkdown(context, snapshot)
                openChooser(messageShareIntent(context, listOf(file), "text/markdown", snapshot.title))
            }
        }, modifier = modifier,
    )

    imageDocument?.let { snapshot ->
        /*
         * 这个弹窗是从输入区（composer slot）打开的：那里继承的 LocalBackdropSource 只是
         * 屏幕底部一条的取样带，拿去给居中弹窗会错位。这里显式清空，让 dialogBackdropScene()
         * 退回 MenuBackdropHost 录的整页场景（主窗口内容，不含本 Dialog，不会自采样）。
         */
        CompositionLocalProvider(LocalBackdropSource provides null) {
        MessageShareImageOptions(
            mode = tools.imageMode,
            onModeChange = { tools.setImageMode(it) },
            hideBranding = tools.hideBranding,
            onHideBrandingChange = { tools.setHideBranding(it) },
            usePersonalizedStyle = personalized,
            onUsePersonalizedStyleChange = { enabled ->
                tools.setPersonalizedChoice(enabled)
                scope.launch {
                    app.container.settingsStore.setShareImageSettings(
                        ShareImageSettings(usePersonalizedStyle = enabled),
                    )
                }
            },
            personalizedHint = if (personalized && wallpaper.file != null) {
                stringResource(R.string.share_image_personalized_wallpaper_hint)
            } else null,
            wallpaperHint = if (personalized && wallpaper.file?.exists() == false) {
                stringResource(R.string.share_image_wallpaper_missing)
            } else null,
            onDismiss = { imageDocument = null },
            onGenerate = { hideReasoning ->
                val mode = tools.imageMode
                val branding = tools.hideBranding
                val style = shareStyle()
                val hasWallpaper = style?.wallpaper != null
                imageDocument = null
                runExport {
                    images = exportSharedImages(context, snapshot, mode, accent, hideBranding = branding,
                        hideReasoning = hideReasoning, typography = typography, typographyFonts = typographyFonts,
                        fontScale = globalFontScale, systemFontScale = systemFontScale, style = style)
                    tools.showPreview(generatedWallpaper = hasWallpaper)
                }
            },
        )
        }
    }

    if (preview) {
        val motion = rememberDialogMotion()
        val requestClose: () -> Unit = { if (!tools.busy) motion.run { closePreview() } }
        val body: @Composable ColumnScope.() -> Unit = {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.share_image_preview, images.size) +
                        if (generatedWallpaper) " · " + stringResource(R.string.share_image_contains_wallpaper) else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconCircleButton(AppIcons.Close, stringResource(R.string.action_close), requestClose)
            }
            SharePreviewTiles(images, Modifier.weight(1f))
            if (hint != null) Text(hint!!, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (liquid) {
                    // Liquid：预览页本身是一张玻璃弹层（遮罩压暗聊天页、底卡按 PANEL
                    // 圆角玻璃化）；保存 = 透明胶囊，分享 = 主色胶囊，按住均转玻璃。
                    GlassActionButton(
                        text = stringResource(R.string.share_save_images),
                        onClick = { saveImages.launch(null) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        container = null,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        minHeight = 48.dp, horizontalPadding = 12.dp, verticalPadding = 12.dp,
                    )
                    GlassActionButton(
                        text = stringResource(R.string.action_share),
                        onClick = { runExport { openChooser(messageShareIntent(context, images, "image/png", title)) } },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        container = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        minHeight = 48.dp, horizontalPadding = 12.dp, verticalPadding = 12.dp,
                    )
                } else {
                    OutlinedButton(onClick = { saveImages.launch(null) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.share_save_images)) }
                    Button(onClick = { runExport { openChooser(messageShareIntent(context, images, "image/png", title)) } },
                        enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_share)) }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        // 同上：预览也是从 composer slot 打开的，玻璃取样必须是整页场景而不是底部一条带。
        CompositionLocalProvider(LocalBackdropSource provides null) {
        Dialog(
            onDismissRequest = { requestClose() },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val dialogView = LocalView.current
            val dark = LocalIsDarkTheme.current
            SideEffect {
                (dialogView.parent as? DialogWindowProvider)?.window?.let { window ->
                    WindowCompat.getInsetsController(window, dialogView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
            }
            if (liquid) {
                // 遮罩与底卡是兄弟：点遮罩 / 空白处关闭，带 blockPointerFallthrough 的
                // 玻璃卡吸收卡片内点击，不会让点图片 / 标题误触关闭。
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.matchParentSize()
                            .background(colors.scrim)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { requestClose() },
                            ),
                    )
                    GlassDialogCard(
                        motion = motion,
                        modifier = Modifier
                            .fillMaxSize()
                            .blockPointerFallthrough()
                            .systemBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        content = body,
                    )
                }
            } else {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding(), content = body)
            }
        }
        }
    }
}

/**
 * 预览图块：按 1600px 分段只解码可见区域 —— 看长截图不能把整张再解进内存。
 * 预览外壳（玻璃 / 实色、按钮）变了，这套解码与滚动保持原样。
 */
@Composable
private fun SharePreviewTiles(images: List<File>, modifier: Modifier = Modifier) {
    // Decode visible regions only: previewing a long screenshot must not allocate it again.
    val tiles by produceState<List<SharePreviewTile>>(emptyList(), images) {
        value = withContext(Dispatchers.IO) {
            images.flatMap { file ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                (0 until bounds.outHeight step 1600).map { top ->
                    SharePreviewTile(file, bounds.outWidth, top, minOf(1600, bounds.outHeight - top), top + 1600 >= bounds.outHeight)
                }
            }
        }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp)) {
        items(tiles, key = { "${it.file.absolutePath}:${it.top}" }) { tile ->
            val image by produceState<android.graphics.Bitmap?>(null, tile) {
                value = withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    val decoder = checkNotNull(BitmapRegionDecoder.newInstance(tile.file.path, false))
                    try { decoder.decodeRegion(Rect(0, tile.top, tile.width, tile.top + tile.height), BitmapFactory.Options()) }
                    finally { decoder.recycle() }
                }
            }
            Box(Modifier.fillMaxWidth().aspectRatio(tile.width.toFloat() / tile.height)) {
                image?.let { Image(it.asImageBitmap(), stringResource(R.string.share_image),
                    Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            }
            if (tile.last) Spacer(Modifier.height(16.dp))
        }
    }
}

/** 摘录导出中的 Liquid 玻璃进度 / 错误弹窗（Simple 仍用 Material AlertDialog）。 */
@Composable
private fun ExcerptProgressDialog(hint: String?, onClose: () -> Unit) {
    val motion = rememberDialogMotion()
    Dialog(onDismissRequest = { motion.run(onClose) }) {
        GlassDialogCard(
            motion = motion,
            modifier = Modifier.fillMaxWidth(),
            contentModifier = Modifier.padding(horizontal = 20.dp, vertical = 22.dp),
        ) {
            Text(
                text = stringResource(R.string.share_excerpt),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.size(14.dp))
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodyMedium, color = LocalChatColors.current.processText)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.size(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DialogTextAction(
                    text = stringResource(R.string.action_close),
                    onClick = { motion.run(onClose) },
                    primary = true,
                    enabled = !motion.closing,
                )
            }
        }
    }
}

private data class SharePreviewTile(val file: File, val width: Int, val top: Int, val height: Int, val last: Boolean)
