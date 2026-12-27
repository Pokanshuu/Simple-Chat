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
fun AttachmentPanelContent(
    onCapture: () -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onGenerateImage: (() -> Unit)? = null,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AttachmentTile(stringResource(R.string.attach_camera), AppIcons.Camera, onCapture, Modifier.weight(1f))
        AttachmentTile(stringResource(R.string.attach_gallery), AppIcons.Image, onPickImage, Modifier.weight(1f))
        AttachmentTile(stringResource(R.string.attach_file), AppIcons.FileText, onPickFile, Modifier.weight(1f))
        if (onGenerateImage != null) {
            AttachmentTile(stringResource(R.string.attach_generate_image), AppIcons.ImageEdit,
                onGenerateImage, Modifier.weight(1f))
        }
    }
}


@Composable
internal fun ImageOptionRows(
    title: String,
    options: List<Pair<String, String>>,
    selected: String?,
    showAspectRatioIcons: Boolean = false,
    onSelect: (String) -> Unit,
) {
    PanelSectionTitle(title)
    Spacer(Modifier.size(8.dp))
    options.forEach { (id, label) ->
        val current = id == selected
        Row(
            // 选图模型 / 比例列表位于加号面板内容区（距外壳 16dp）；Liquid 下与
            // InputPanels 的子卡片、导航行统一用同心内圆角 28 - 16 = 12dp。
            Modifier.fillMaxWidth().clip(panelItemShape())
                .background(if (current) LocalChatColors.current.capsuleSelected else Color.Transparent)
                .flatContentClick(MaterialTheme.colorScheme.onSurface) { onSelect(id) }
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            if (showAspectRatioIcons) {
                val width = id.substringBefore(':').toFloatOrNull() ?: 1f
                val height = id.substringAfter(':').toFloatOrNull() ?: 1f
                Canvas(Modifier.size(22.dp)) {
                    val extent = size.minDimension - 4.dp.toPx()
                    val scale = extent / maxOf(width, height)
                    val frame = androidx.compose.ui.geometry.Size(width * scale, height * scale)
                    drawRoundRect(
                        tint, topLeft = Offset((size.width - frame.width) / 2, (size.height - frame.height) / 2),
                        size = frame, cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                color = tint,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (current) Icon(AppIcons.Check, stringResource(R.string.model_current),
                Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}


@Composable
internal fun GeneratedImageContent(
    attachment: Attachment?,
    requestedRatio: Float?,
    stopped: Boolean,
    failed: Boolean,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (Attachment) -> Unit,
) {
    val density = LocalDensity.current
    val bitmap = attachment?.let { rememberAttachmentImage(it, with(density) { BubbleImageMaxHeight.roundToPx() }) }
    val actualRatio = attachment?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height }
    val ratio by animateFloatAsState(
        targetValue = (if (bitmap != null) actualRatio ?: requestedRatio else requestedRatio ?: actualRatio) ?: 1f,
        animationSpec = tween(220), label = "generatedImageRatio",
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Crossfade(
            targetState = bitmap,
            modifier = Modifier.widthIn(max = BubbleImageWidth).heightIn(max = BubbleImageMaxHeight)
                .aspectRatio(ratio).clip(SoftShape),
            animationSpec = tween(240),
            label = "generatedImageReveal",
        ) { image ->
            if (image == null) {
                ImageGenerationGrid(running = !stopped && !failed)
            } else {
                Image(image, attachment?.name,
                    Modifier.fillMaxSize().flatContentClick(MaterialTheme.colorScheme.onSurface) {
                        attachment?.let(onOpen)
                    },
                    contentScale = ContentScale.Fit)
            }
        }
        if (attachment == null) Row(
            Modifier.widthIn(max = BubbleImageWidth).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(when {
                failed -> R.string.image_generate_failed
                stopped -> R.string.image_generate_stopped
                else -> R.string.image_generating
            }), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (failed || stopped) {
                ImageGenerationTextButton(stringResource(R.string.image_generate_retry), onRetry)
            } else {
                ImageGenerationTextButton(stringResource(R.string.image_generate_stop), onStop)
            }
        }
    }
}


/**
 * 生成图的重试/停止是消息里的动作按钮；两种风格统一委托共享
 * [SimpleDialogTextAction]（Simple 胶囊文字动效 / Liquid 瞬时玻璃），App 只给主题 token。
 */

@Composable
internal fun ImageGenerationTextButton(text: String, onClick: () -> Unit) = SimpleDialogTextAction(
    text = text,
    ink = MaterialTheme.colorScheme.primary,
    onClick = onClick,
    backdrop = LocalBackdropSource.current?.scene,
    style = MaterialTheme.typography.labelLarge,
)


@Composable
internal fun ImageGenerationGrid(running: Boolean) {
    val color = MaterialTheme.colorScheme.onSurface
    val background = LocalChatColors.current.fieldBackground
    val phase = if (running) rememberInfiniteTransition(label = "imageGrid").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart), label = "imageGridPhase",
    ) else null
    Canvas(Modifier.fillMaxSize().background(background)) {
        val step = 8.dp.toPx()
        val columns = (size.width / step).toInt().coerceAtLeast(1)
        val rows = (size.height / step).toInt().coerceAtLeast(1)
        val insetX = (size.width - (columns - 1) * step) / 2f
        val insetY = (size.height - (rows - 1) * step) / 2f
        for (row in 0 until rows) for (column in 0 until columns) {
            val x = insetX + column * step
            val y = insetY + row * step
            val u = x / size.width
            val v = y / size.height
            val wave = ((1 + kotlin.math.cos(2 * Math.PI * ((phase?.value ?: .3f) - .85 * u - .55 * v))) / 2)
                .toFloat().let { it * it }
            val edge = .35f + .65f * minOf(1f, minOf(u, v, 1 - u, 1 - v) * 6)
            drawCircle(color.copy(alpha = (.10f + .28f * wave) * edge), (.55.dp.toPx() + .90.dp.toPx() * wave), Offset(x, y))
        }
    }
}


@Composable
internal fun AttachmentTile(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalChatColors.current
    val press = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    // 动作瓦片在面板内容区内缩 16dp：Liquid 为 28 - 16 = 12dp（与
    // InputPanels.panelItemShape 的一致）；Simple 保持既有的 24 - 16 = 8dp。
    val corner = CornerGeometry.insetRadius(AppTheme.tokens.shapes.container, InputPanelContentInset)
    val shape = RoundedCornerShape(corner)
    Column(
        modifier = modifier
            .controlPress(press)
            .then(if (press != null) Modifier.controlSurface(colors.fieldBackground, scene, press, corner = corner)
                else Modifier.clip(shape).background(colors.fieldBackground))
            .simpleRowClick(MaterialTheme.colorScheme.onSurface, onClick)
            .padding(vertical = 12.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.processText,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


// ══════════════════════════════════════════════════════════
//  全屏查看
// ══════════════════════════════════════════════════════════

/**
 * 点开看大图 —— **全屏**，纯查看，不做保存/分享（那是系统相册的事）。
 *
 * ### 为什么是整屏而不是对话框
 *
 * 先前是个居中的圆角卡片：图片被塞进固定高度的盒子里（min 160 / max 520），
 * 竖图两侧、横图上下都会留出一大块底色 —— 那块空白既不是图片也不是背景，
 * 看着就像"图没加载完"。看图这件事本来就是"尽量占满"，
 * 所以改成整屏铺满：图片按 `Fit` 缩放居中，点任意处关闭，
 * 多张时左右可翻。
 *
 * 背景用近黑而不是主题色：图片本身可能是浅底，深底才看得清边界。
 */
