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
import androidx.compose.material3.*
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

private enum class ShareExportTask {
    MARKDOWN, SHARE_MARKDOWN, COPY, IMAGES, SHARE_IMAGES, SAVE_MARKDOWN, SAVE_IMAGES, EXCERPT,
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
    val exportGate = remember { OperationGate() }
    var exportTask by remember { mutableStateOf<ShareExportTask?>(null) }
    val busy = exportTask != null
    var hint by remember { mutableStateOf<String?>(null) }
    var markdownFile by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var preview by remember { mutableStateOf(false) }
    var generatedWallpaper by remember { mutableStateOf(false) }
    var imageDocument by remember { mutableStateOf<MessageShareDocument?>(null) }
    var imageMode by rememberSaveable { mutableStateOf(ShareImageMode.LONG) }
    var hideBranding by rememberSaveable { mutableStateOf(false) }
    val app = context.applicationContext as App
    val stored by app.container.settingsStore.flow.collectAsStateWithLifecycle(initialValue = null)
    var personalizedChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val personalized = personalizedChoice ?: stored?.shareImage?.usePersonalizedStyle ?: true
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

    suspend fun performExport(task: ShareExportTask, requestId: Long, block: suspend (Long) -> Unit) {
        try {
            block(requestId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (exportGate.isActive(requestId)) {
                hint = resources.getString(R.string.share_failed, error.userMessage())
            }
        } finally {
            if (exportGate.finish(requestId) && exportTask == task) exportTask = null
        }
    }
    fun runExport(task: ShareExportTask, block: suspend (Long) -> Unit) {
        val requestId = exportGate.tryBegin() ?: return
        exportTask = task; hint = null
        scope.launch { performExport(task, requestId, block) }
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
                if (exportGate.isActive(requestId)) hint = resources.getString(R.string.share_saved)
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
            if (exportGate.isActive(requestId)) hint = resources.getString(R.string.share_saved)
        }
    }

    if (excerpt != null) {
        androidx.compose.runtime.LaunchedEffect(excerpt) {
            val requestId = exportGate.beginOrReplace()
            exportTask = ShareExportTask.EXCERPT
            hint = null
            performExport(ShareExportTask.EXCERPT, requestId) { id ->
                val exported = exportSharedImages(context, excerpt, ShareImageMode.LONG, accent,
                    typography = typography, typographyFonts = typographyFonts,
                    fontScale = globalFontScale, systemFontScale = systemFontScale, style = shareStyle())
                if (exportGate.isActive(id)) {
                    images = exported
                    generatedWallpaper = shareStyle()?.wallpaper != null
                    preview = true
                }
            }
        }
        if (!preview) AlertDialog(
            onDismissRequest = onCloseExcerpt,
            title = { Text(stringResource(R.string.share_excerpt)) },
            text = { if (hint != null) Text(hint!!) else LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { OutlinedButton(onClick = onCloseExcerpt) { Text(stringResource(R.string.action_close)) } },
        )
    }
    fun closePreview() {
        preview = false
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
                if (exportGate.isActive(requestId)) {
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
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(title, text))
                if (exportGate.isActive(requestId)) hint = resources.getString(R.string.share_copied)
            }
        },
        onShare = {
            val snapshot = document()
            runExport(ShareExportTask.SHARE_MARKDOWN) {
                val file = exportSharedMarkdown(context, snapshot)
                openChooser(messageShareIntent(context, listOf(file), "text/markdown", snapshot.title))
            }
        }, modifier = modifier,
    )

    imageDocument?.let { snapshot ->
        MessageShareImageOptions(
            mode = imageMode,
            onModeChange = { imageMode = it },
            hideBranding = hideBranding,
            onHideBrandingChange = { hideBranding = it },
            usePersonalizedStyle = personalized,
            onUsePersonalizedStyleChange = { enabled ->
                personalizedChoice = enabled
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
                val mode = imageMode
                val branding = hideBranding
                val style = shareStyle()
                imageDocument = null
                runExport(ShareExportTask.IMAGES) { requestId ->
                    val exported = exportSharedImages(context, snapshot, mode, accent, hideBranding = branding,
                        hideReasoning = hideReasoning, typography = typography, typographyFonts = typographyFonts,
                        fontScale = globalFontScale, systemFontScale = systemFontScale, style = style)
                    if (exportGate.isActive(requestId)) {
                        images = exported
                        generatedWallpaper = style?.wallpaper != null
                        preview = true
                    }
                }
            },
        )
    }

    if (preview) Dialog(onDismissRequest = { if (!busy) closePreview() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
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
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.share_image_preview, images.size) +
                        if (generatedWallpaper) " · " + stringResource(R.string.share_image_contains_wallpaper) else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconCircleButton(AppIcons.Close, stringResource(R.string.action_close), { if (!busy) closePreview() })
            }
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
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp)) {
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
            if (hint != null) Text(hint!!, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { saveImages.launch(null) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.share_save_images)) }
                Button(onClick = {
                    runExport(ShareExportTask.SHARE_IMAGES) {
                        openChooser(messageShareIntent(context, images, "image/png", title))
                    }
                },
                    enabled = !busy, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.action_share)) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private data class SharePreviewTile(val file: File, val width: Int, val top: Int, val height: Int, val last: Boolean)
