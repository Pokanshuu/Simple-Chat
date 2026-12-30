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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.OperationGate
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.LocalAccentColor
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.LocalTypographySettings
import com.simplechat.app.ui.theme.LocalTypographyFonts
import com.simplechat.app.ui.theme.LocalTypographyGlobalScale
import com.simplechat.app.ui.theme.LocalSystemTextScale
import com.simplechat.app.ui.theme.LocalWallpaper
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which share/export flow owns the current [ShareExportRunner] ticket. */
internal enum class ShareExportTask {
    MARKDOWN,
    SHARE_MARKDOWN,
    COPY,
    IMAGES,
    SHARE_IMAGES,
    SAVE_MARKDOWN,
    SAVE_IMAGES,
    EXCERPT,
}

/**
 * Single-flight guard for the share/export coroutines (ported from main e49c4a2).
 *
 * Every export acquires a request id from [OperationGate] and stores it alongside
 * the workflow state in [MessageShareToolsController] (`busy`/`hint`/`preview`).
 * Async results, result hints, error hints and the `finally` cleanup may only
 * commit while `isActive(requestId)` / `commit(requestId)` / `finish(requestId)`
 * still own the gate:
 *
 * - a second export cannot start while one is running (`begin` returns null);
 * - opening an excerpt can replace an in-flight export (`beginOrReplace`);
 * - an old request's late result or late `finally` cannot clear the newer
 *   `busy`, cannot overwrite the newer hint, and cannot open a preview/chooser.
 *
 * The state machine (`busy`, `hint`, `preview`, ...) stays in the controller;
 * this class only coordinates tickets and controller commits.
 */
internal class ShareExportRunner(
    private val tools: MessageShareToolsController,
    private val gate: OperationGate = OperationGate(),
) {
    /** Task currently owning the gate, or `null` when no export is in flight. */
    var activeTask: ShareExportTask? = null
        private set

    /** Starts a single-flight export; returns `null` while another export is active. */
    fun begin(task: ShareExportTask): Long? {
        val requestId = gate.tryBegin() ?: return null
        activeTask = task
        tools.beginExport()
        return requestId
    }

    /**
     * Starts an export that replaces any in-flight one (the excerpt effect):
     * the previous ticket is revoked before it can submit anything further.
     */
    fun beginOrReplace(task: ShareExportTask): Long {
        val requestId = gate.beginOrReplace()
        activeTask = task
        tools.beginExport()
        return requestId
    }

    fun isActive(requestId: Long): Boolean = gate.isActive(requestId)

    /** Commits an async result/UI transition only while [requestId] is the current owner. */
    fun commit(requestId: Long, block: () -> Unit): Boolean {
        if (!gate.isActive(requestId)) return false
        block()
        return true
    }

    /** Commits a failure hint only while [requestId] is the current owner. */
    fun fail(requestId: Long, message: String): Boolean {
        if (!gate.isActive(requestId)) return false
        tools.setHint(message)
        return true
    }

    /**
     * Runs one export [block] and releases its ticket in `finally`.
     * Cancellation is rethrown unchanged; other exceptions become the failure
     * hint only for the active owner. A stale ticket's late `finally` leaves a
     * newer busy flag/task untouched.
     */
    suspend fun execute(
        requestId: Long,
        onError: (Exception) -> String,
        block: suspend (Long) -> Unit,
    ) {
        try {
            block(requestId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isActive(requestId)) fail(requestId, onError(error))
        } finally {
            finish(requestId)
        }
    }

    /**
     * Releases [requestId] and clears the controller's busy flag. Returns
     * `false` (changing nothing) when [requestId] is no longer the active owner.
     */
    fun finish(requestId: Long): Boolean {
        if (!gate.finish(requestId)) return false
        activeTask = null
        tools.finishExport()
        return true
    }
}

@Composable
internal fun MessageShareTools(
    selection: MessageShareSelection, groups: List<MessageShareGroup>, title: String, modifier: Modifier = Modifier,
    excerpt: MessageShareDocument? = null,
    onCloseExcerpt: () -> Unit = {},
) {
    val context = LocalContext.current
    val accent = LocalAccentColor.current
    val typography = LocalTypographySettings.current
    val typographyFonts = LocalTypographyFonts.current
    val globalFontScale = LocalTypographyGlobalScale.current
    val systemFontScale = LocalSystemTextScale.current ?: LocalDensity.current.fontScale
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // 分享/导出流程状态（busy/hint/preview/generatedWallpaper/imageMode/hideBranding/
    // personalizedChoice）归纯 Kotlin `MessageShareToolsMachine`（原 Rust
    // `chat_ui::message_share_tools`，第 33 个注册表）所有；markdownFile/images/
    // imageDocument 仍是临时文件资产，I/O 与 UI 留在 Compose。
    val tools = rememberSaveable(saver = MessageShareToolsController.saver) {
        MessageShareToolsController()
    }
    DisposableEffect(tools) { onDispose { tools.close() } }
    // 导出单飞闸门：旧 ticket 的迟到结果/错误/finally 不能清掉新 busy 或覆盖新结果。
    val exportRunner = remember(tools) { ShareExportRunner(tools) }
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

    val failedHint: (Exception) -> String = { error ->
        resources.getString(R.string.share_failed, error.userMessage())
    }

    fun runExport(task: ShareExportTask, block: suspend (Long) -> Unit) {
        val requestId = exportRunner.begin(task) ?: return
        scope.launch {
            exportRunner.execute(requestId, onError = failedHint, block = block)
        }
    }
    fun document() = MessageShareDocument(title, selection.selected(groups)).also { require(it.groups.isNotEmpty()) }
    fun openChooser(intent: Intent) {
        context.startActivity(Intent.createChooser(intent, resources.getString(R.string.action_share)))
    }
    val saveMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val file = markdownFile
        if (uri != null && file != null) runExport(ShareExportTask.SAVE_MARKDOWN) { requestId ->
            try {
                withContext(Dispatchers.IO) { copyExportFile(file, { checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) }) }
                exportRunner.commit(requestId) { tools.setHint(resources.getString(R.string.share_saved)) }
            } catch (error: Exception) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
                throw error
            }
        }
    }
    val saveImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val snapshot = images
        if (tree != null && snapshot.isNotEmpty()) runExport(ShareExportTask.SAVE_IMAGES) { requestId ->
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
            exportRunner.commit(requestId) { tools.setHint(resources.getString(R.string.share_saved)) }
        }
    }

    if (excerpt != null) {
        androidx.compose.runtime.LaunchedEffect(excerpt) {
            val requestId = exportRunner.beginOrReplace(ShareExportTask.EXCERPT)
            exportRunner.execute(requestId, onError = failedHint) { id ->
                val exported = exportSharedImages(context, excerpt, ShareImageMode.LONG, accent,
                    typography = typography, typographyFonts = typographyFonts,
                    fontScale = globalFontScale, systemFontScale = systemFontScale, style = shareStyle())
                exportRunner.commit(id) {
                    images = exported
                    tools.showPreview(generatedWallpaper = shareStyle()?.wallpaper != null)
                }
            }
        }
        if (!preview) {
            // 导出仍在原协程跑，进度或错误提示原样显示，关闭回到调用方清掉 excerpt。
            ExcerptProgressDialog(hint = hint, onClose = onCloseExcerpt)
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
            runExport(ShareExportTask.MARKDOWN) { requestId ->
                val file = exportSharedMarkdown(context, snapshot)
                exportRunner.commit(requestId) {
                    markdownFile = file
                    saveMarkdown.launch(file.name)
                }
            }
        },
        onCopy = {
            val snapshot = document()
            runExport(ShareExportTask.COPY) { requestId ->
                val text = withContext(Dispatchers.Default) {
                    require(snapshot.messages.sumOf { it.content.length.toLong() + it.attachments.filterNot { a -> a.isImage }.sumOf { a -> a.data.length.toLong() } } <= MAX_SHARE_TEXT_CHARS) {
                        resources.getString(R.string.share_copy_too_long)
                    }
                    sharedPlainText(snapshot, resources.getString(R.string.export_role_me), resources.getString(R.string.export_role_ai), resources.getString(R.string.share_image_attachment_note)).also {
                        require(it.length <= MAX_SHARE_TEXT_CHARS) { resources.getString(R.string.share_copy_too_long) }
                    }
                }
                exportRunner.commit(requestId) {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(title, text))
                    tools.setHint(resources.getString(R.string.share_copied))
                }
            }
        },
        onShare = {
            val snapshot = document()
            runExport(ShareExportTask.SHARE_MARKDOWN) { requestId ->
                val file = exportSharedMarkdown(context, snapshot)
                exportRunner.commit(requestId) {
                    openChooser(messageShareIntent(context, listOf(file), "text/markdown", snapshot.title))
                }
            }
        }, modifier = modifier,
    )

    imageDocument?.let { snapshot ->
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
                runExport(ShareExportTask.IMAGES) { requestId ->
                    val exported = exportSharedImages(context, snapshot, mode, accent, hideBranding = branding,
                        hideReasoning = hideReasoning, typography = typography, typographyFonts = typographyFonts,
                        fontScale = globalFontScale, systemFontScale = systemFontScale, style = style)
                    exportRunner.commit(requestId) {
                        images = exported
                        tools.showPreview(generatedWallpaper = hasWallpaper)
                    }
                }
            },
        )
    }

    if (preview) {
        val requestClose: () -> Unit = { if (!tools.busy) closePreview() }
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
                // 保存 = 透明胶囊，分享 = 主色胶囊。
                SimpleCapsuleAction(
                    text = stringResource(R.string.share_save_images),
                    onClick = { saveImages.launch(null) },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    container = null,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    textStyle = MaterialTheme.typography.labelLarge,
                    minHeight = 48.dp, horizontalPadding = 12.dp, verticalPadding = 12.dp,
                )
                SimpleCapsuleAction(
                    text = stringResource(R.string.action_share),
                    onClick = {
                        runExport(ShareExportTask.SHARE_IMAGES) { requestId ->
                            exportRunner.commit(requestId) {
                                openChooser(messageShareIntent(context, images, "image/png", title))
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    container = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    textStyle = MaterialTheme.typography.labelLarge,
                    minHeight = 48.dp, horizontalPadding = 12.dp, verticalPadding = 12.dp,
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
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
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding(), content = body)
        }
    }
}

/**
 * 预览图块：按 1600px 分段只解码可见区域 —— 看长截图不能把整张再解进内存。
 * 预览外壳（实色卡片、按钮）变了，这套解码与滚动保持原样。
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

/** 摘录导出进度 / 错误弹窗：实色卡片 + 文字动作。 */
@Composable
private fun ExcerptProgressDialog(hint: String?, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        SimpleDialogCard(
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
                SimpleTextAction(
                    text = stringResource(R.string.action_close),
                    onClick = onClose,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private data class SharePreviewTile(val file: File, val width: Int, val top: Int, val height: Int, val last: Boolean)
