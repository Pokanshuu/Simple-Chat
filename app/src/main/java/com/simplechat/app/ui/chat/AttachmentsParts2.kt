package com.simplechat.app.ui.chat

import android.graphics.BitmapFactory
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlSurface
import dev.simpleui.android.CornerGeometry
import dev.simpleui.android.controlThumb
import dev.simpleui.android.SimpleDialogTextAction
import com.simplechat.app.ui.theme.LocalBackdropSource
import com.simplechat.app.ui.theme.MenuBackdropHost
import dev.simpleui.android.simpleRowClick
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.simplechat.app.R
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.AttachmentFiles
import com.simplechat.app.data.Attachments
import com.simplechat.app.data.copyOriginalImage
import com.simplechat.app.data.originalImageMime
import com.simplechat.app.data.originalImageName
import com.simplechat.app.data.saveOriginalImageToGallery
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max


@Composable
fun AttachmentViewerDialog(
    images: List<Attachment>,
    initial: Attachment,
    onDismiss: () -> Unit,
    initialIndex: Int? = null,
    /** 非空 = 还没发出去的附件，顶栏显示「裁剪」（docs/32 §32.6.5）。 */
    onCrop: ((Attachment) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    // 全屏尺寸解码：屏幕最长边的像素数，够清楚又不至于把原图解进内存
    val target = with(density) { 1080.dp.roundToPx() }

    val pages = images.ifEmpty { listOf(initial) }
    val startIndex = initialIndex?.takeIf { it in pages.indices } ?: pages.indexOf(initial).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = startIndex) { pages.size }
    val current = pages.getOrNull(pagerState.currentPage) ?: initial
    val scope = rememberCoroutineScope()
    var menuPoint by remember { mutableStateOf<IntOffset?>(null) }
    var menuImage by remember { mutableStateOf<Attachment?>(null) }
    var pendingExport by remember { mutableStateOf<Attachment?>(null) }
    var saving by remember { mutableStateOf(false) }
    val saveLabel = stringResource(R.string.image_save_original)
    fun save(attachment: Attachment, target: android.net.Uri? = null) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (target != null) copyOriginalImage(context, attachment, target)
                    else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveOriginalImageToGallery(context, attachment)
                }
                Toast.makeText(context, R.string.image_original_saved, Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.image_original_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                saving = false
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val attachment = pendingExport
        pendingExport = null
        result.data?.data?.let { target -> if (attachment != null) save(attachment, target) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            // 自己处理系统栏：整屏看图不该被默认的 insets 再缩一圈
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ViewerBackground)
                .pointerInput(current, onDismiss) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onLongPress = { point ->
                            menuPoint = IntOffset(point.x.roundToInt(), point.y.roundToInt())
                            menuImage = current
                        },
                    )
                }
                .semantics {
                    onClick { onDismiss(); true }
                    onLongClick(label = saveLabel) {
                        menuPoint = null
                        menuImage = current
                        true
                    }
                },
        ) {
            // A Dialog lives in a different Window. The menu must only sample
            // the current image and viewer background, not the chat underneath.
            MenuBackdropHost {
                Box(Modifier.fillMaxSize().background(ViewerBackground)) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        val attachment = pages[page]
                        // 每页各解各的：Pager 只组合当前页与左右邻页，不会把整组图读进内存
                        val pageBitmap = rememberAttachmentImage(attachment, target)
                        var zoom by remember(page) { mutableStateOf(1f) }
                        var pan by remember(page) { mutableStateOf(Offset.Zero) }
                        Box(
                            modifier = Modifier.fillMaxSize().clipToBounds(),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (pageBitmap != null) {
                                Image(
                                    bitmap = pageBitmap,
                                    contentDescription = attachment.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 8.dp)
                                        // Keep pointer coordinates in the stationary viewport.
                                        .pointerInput(page, pageBitmap) {
                                            awaitEachGesture {
                                                awaitFirstDown(requireUnconsumed = false)
                                                var transforming = false
                                                do {
                                                    val event = awaitPointerEvent()
                                                    if (event.changes.any { it.isConsumed }) break
                                                    val twoFingers = event.changes.count { it.pressed } >= 2
                                                    val movement = event.calculatePan()
                                                    if (twoFingers || (zoom > 1f && movement != Offset.Zero)) {
                                                        transforming = true
                                                    }
                                                    if (transforming) {
                                                        val nextZoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                                        val ratio = nextZoom / zoom
                                                        val center = Offset(size.width / 2f, size.height / 2f)
                                                        val focus = event.calculateCentroid(useCurrent = false)
                                                        if (focus != Offset.Unspecified) {
                                                            val fit = minOf(
                                                                size.width.toFloat() / pageBitmap.width,
                                                                size.height.toFloat() / pageBitmap.height,
                                                            )
                                                            val maxX = ((pageBitmap.width * fit * nextZoom - size.width) / 2f).coerceAtLeast(0f)
                                                            val maxY = ((pageBitmap.height * fit * nextZoom - size.height) / 2f).coerceAtLeast(0f)
                                                            val nextPan = pan * ratio + (focus - center) * (1f - ratio) + movement
                                                            zoom = nextZoom
                                                            pan = Offset(nextPan.x.coerceIn(-maxX, maxX), nextPan.y.coerceIn(-maxY, maxY))
                                                        }
                                                        event.changes.forEach { it.consume() }
                                                    }
                                                } while (event.changes.any { it.pressed })
                                            }
                                        }
                                        .graphicsLayer {
                                            scaleX = zoom
                                            scaleY = zoom
                                            translationX = pan.x
                                            translationY = pan.y
                                        },
                                )
                            } else {
                                Icon(
                                    imageVector = AppIcons.Image,
                                    contentDescription = null,
                                    tint = ViewerTextDim,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }

                }
                AppMenu(
                    expanded = menuImage != null,
                    onDismissRequest = { menuImage = null },
                    touchPoint = menuPoint,
                ) {
                    AppMenuItem(label = saveLabel, icon = AppIcons.Download) {
                        val attachment = menuImage
                        menuImage = null
                        if (attachment != null && !saving && pendingExport == null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) save(attachment)
                            else {
                                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                    type = attachment.originalImageMime()
                                    putExtra(Intent.EXTRA_TITLE, attachment.originalImageName())
                                }
                                pendingExport = attachment
                                try {
                                    export.launch(intent)
                                } catch (_: android.content.ActivityNotFoundException) {
                                    pendingExport = null
                                    Toast.makeText(context, R.string.image_original_save_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                }

            }

            // ── 顶栏：关闭 + 计数 ──────────────────────────
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .systemBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = ViewerText,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (pages.size > 1) {
                    Text(
                        text = "${pagerState.currentPage + 1}/${pages.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = ViewerText,
                    )
                    Spacer(Modifier.size(12.dp))
                }
                if (onCrop != null) {
                    Box(
                        modifier = Modifier
                            .clip(com.simplechat.app.ui.common.PillShape)
                            .background(ViewerText.copy(alpha = 0.14f))
                            .clickable { onCrop(current) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.crop_attachment),
                            style = MaterialTheme.typography.labelLarge,
                            color = ViewerText,
                        )
                    }
                }
            }

            // ── 底栏：文件名 · 尺寸 · 大小 ─────────────────
            Text(
                text = buildString {
                    append(current.name)
                    if (current.width > 0) append(" · ${current.width}×${current.height}")
                    // 落盘的附件 `data` 是空的，字节数要问文件系统（否则显示成 0 B）
                    append(" · ${Attachments.formatSize(AttachmentFiles.sizeOf(context, current))}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = ViewerTextDim,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .systemBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                textAlign = TextAlign.Center,
            )
        }
    }
}


/** 全屏看图的底色：近黑。图片可能是浅底，深底才看得清边界。 */
internal val ViewerBackground = Color.Black


/** 顶栏 / 底栏文字。 */
internal val ViewerText = Color(0xFFEDEDED)


/** 次要文字（尺寸、大小）。 */
internal val ViewerTextDim = ViewerText.copy(alpha = 0.62f)
