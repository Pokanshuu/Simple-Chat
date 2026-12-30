package com.simplechat.app.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.SimpleDialogTextAction
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.controlPalette
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.tokens.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * `ChatScreen.kt` 拆出的独立辅助 composable / helper：滚动条插槽、回到底部按钮与
 * 生成中进度环、剪贴板复制、顶部错误条、右侧抽屉返回键处理。
 *
 * 全部为文件尾部与 `ChatScreen` 主体零共享闭包的叶子节点：只依赖显式参数与主题
 * Local。`ChatScrollBarSlot`、`copyToClipboard`、`RevealEndBackHandler` 原为文件
 * 私有，移到本文件后改为 internal 供 `ChatScreen.kt` 调用；`BackToBottomButton`
 * 与 `BannerBar` 保持 internal（`CustomThemeEditor` 等仍按原包路径引用）。
 */

/**
 * Isolate the composer-height read from the large recorded message subtree.
 * Expanding the composer then recomposes only the scroll-bar overlay instead
 * of the message viewport behind it.
 */
@Composable
internal fun ChatScrollBarSlot(
    state: ChatScrollBarState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    bottomInsetPx: () -> Int,
    contentKey: Any? = null,
) {
    ChatScrollBar(
        state = state,
        listState = listState,
        modifier = modifier,
        bottomInsetPx = bottomInsetPx(),
        contentKey = contentKey,
    )
}

/**
 * 「回到底部」悬浮按钮。
 *
 * 抽成独立组件而不是内联写：内联时它处在根 `Column` 的作用域里，
 * `AnimatedVisibility` 会解析到 **`ColumnScope` 的那个扩展**，
 * 而这里需要的是顶层版本（我们要的是"在 Box 里对齐"而不是"在 Column 里换行"）。
 */
@Composable
internal fun BackToBottomButton(
    visible: Boolean,
    generating: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassForeground(InterfaceControl.SCROLL_BUTTON) {
        val colors = LocalChatColors.current
        val surface = floatingPanelSurface(InterfaceControl.SCROLL_BUTTON)
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(120)) +
                scaleIn(initialScale = 0.85f, animationSpec = tween(180, easing = MotionEasing)),
            exit = fadeOut(tween(90)) +
                scaleOut(targetScale = 0.85f, animationSpec = tween(120)),
            modifier = modifier,
        ) {
            /*
             * 外层只负责"尺寸恒定为 32dp"。环画在它里面、但**不裁剪**，
             * 于是可以压到按钮边上；节点尺寸不变，环出现/消失时按钮落点一动不动。
             */
            Box(modifier = Modifier.size(32.dp)) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .surfaceShadow(
                            shape = CircleShape,
                            spec = AppTheme.tokens.shadow.floating,
                            opacity = surface.alpha,
                        )
                        .clip(CircleShape)
                        .floatingGlassBackground(colors.card, InterfaceControl.SCROLL_BUTTON, surface)
                        .border(1.dp, colors.outline, CircleShape)
                        .clickable(onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.ArrowDown,
                        contentDescription = stringResource(R.string.chat_scroll_bottom),
                        tint = colors.processText,
                        modifier = Modifier.size(16.dp),
                    )
                }

                /*
                 * 环是**后面那个兄弟** → 画在按钮上层。
                 * 这一条是"能压住按钮边缘"的前提，见 [GeneratingRing]。
                 * 它没有手势修饰符，不会挡住按钮的点击。
                 */
                if (generating) {
                    GeneratingRing(Modifier.matchParentSize())
                }
            }
        }
    }
}

/**
 * 进度环的几何。
 *
 * [RingOffset] 是环的**中心线**相对按钮边缘的外移量：
 * - `0` = 中心线正好压在边缘上（里侧一半压在按钮上、外侧一半露出来）
 * - 正值 = 往外让开（越大越松）
 * - 负值 = 往里压得更深
 *
 * 现在取 `0`：**不留空隙，且有一半压在按钮沿上** —— 环看着是"长在按钮边上"的。
 */
private val RingOffset = 0.dp
private val RingStroke = 2.dp

/** 进度环转一圈的时间。和 Material 的不确定进度环一个量级 —— 不慌不忙。 */
private const val RingSpinMs = 1100

/**
 * 生成中：一圈转动的进度环，画在按钮的**上层**。
 *
 * ### 两个几何上的坎
 *
 * 1. **节点尺寸必须是按钮那一份（32dp）。** 把盒子撑大再把按钮居中，盒子的右下角
 *    是钉在屏幕上的，按钮就会跟着往左上挪 —— 环一出现按钮跳一下。所以这里用
 *    `matchParentSize()`，环靠 `DrawScope` 默认**不裁剪**画到节点外面去。
 * 2. **必须画在按钮的后面那个兄弟位**（见调用处）。画在下面的话，按钮不透明的底
 *    和描边会把环压住，"压着按钮边缘"就做不到，只能往外让 —— 看着就是"有空隙"。
 *
 * 画法是「一圈淡色轨道 + 一段约 90° 的实色弧」：轨道让"环"始终完整，
 * 弧负责转。只画弧的话视觉上是一小段线在绕圈，读起来不像"进度"。
 */
@Composable
private fun GeneratingRing(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "generatingRing")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(RingSpinMs, easing = LinearEasing)),
        label = "generatingRingAngle",
    )
    val density = LocalDensity.current
    val offset = with(density) { RingOffset.toPx() }
    val stroke = with(density) { RingStroke.toPx() }

    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f + offset
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
            color = color.copy(alpha = 0.18f),
            radius = radius,
            center = center,
            style = Stroke(width = stroke),
        )
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/** 复制到系统剪贴板。用平台 API 而不是 Compose 的剪贴板封装 —— 后者近年改过两轮签名。 */
internal fun copyToClipboard(context: android.content.Context, text: String) {
    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager ?: return
    manager.setPrimaryClip(android.content.ClipData.newPlainText("message", text))
}

/** 顶部错误条。可手动关闭，避免一直占据视线。 */
@Composable
internal fun BannerBar(message: String, onDismiss: () -> Unit, onNeverRemind: (() -> Unit)? = null) {
    val colors = LocalChatColors.current
    // 提示条布局、圆角底色、消息单行权重与小型圆形关闭钮全部来自共享
    // SimpleBannerBar；App 只注入主题色/字体、关闭文案与“不再提醒”Material 按钮槽位。
    SimpleBannerBar(
        message = message,
        onDismiss = onDismiss,
        closeIcon = AppIcons.Close,
        closeContentDescription = stringResource(R.string.chat_banner_close),
        palette = controlPalette(),
        shape = SoftShape,
        containerColor = colors.capsuleSelected,
        textColor = MaterialTheme.colorScheme.onSurface,
        closeTint = colors.processText,
        textStyle = MaterialTheme.typography.labelMedium,
        action = if (onNeverRemind != null) {
            {
                SimpleDialogTextAction(
                    text = stringResource(R.string.images_never_remind),
                    ink = MaterialTheme.colorScheme.primary,
                    onClick = onNeverRemind,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        } else {
            null
        },
    )
}

/** 右侧会话抽屉打开时返回键先收起抽屉。只在本小组件内读取 `reveal.target`。 */
@Composable
internal fun RevealEndBackHandler(reveal: RevealState) {
    BackHandler(enabled = reveal.target == RevealSide.END) { reveal.close() }
}

/**
 * 「回到底部」悬浮按钮的布局槽位（`ChatScreen` 根 `Layout` 的独立子槽）。
 *
 * 从 `ChatScreen` 主体整块抽出，只读取显式传入的 `panel` / `shareSelection` /
 * `detached` / `inputAreaHeight`；按钮本体仍由 [BackToBottomButton] 绘制。
 * 显隐判据、点击后"恢复跟随并滚到底"的时序（先 `onResumeFollowing()`，等一帧再
 * `scrollToBottom()`，清掉搜索态的额外底部留白）与原实现逐行一致。
 */
@Composable
internal fun ChatBackToBottomSlot(
    vm: ChatViewModel,
    listState: LazyListState,
    panel: InputPanelState,
    shareSelection: MessageShareSelection,
    detached: Boolean,
    inputAreaHeight: State<Int>,
    onResumeFollowing: () -> Unit,
    scope: CoroutineScope,
) {
    Box(Modifier.fillMaxSize()) {
        // Outside the recorded scene: this button samples that scene itself.
        val atBottom by rememberIsAtBottom(listState)
        BackToBottomButton(
            /*
             * ★ 显隐判据里必须有 `detached`（用户主动离开底部），**不能只有 `!atBottom`**。
             *
             * `!atBottom` 在**跟随过程中**会以内容到达的节奏来回翻：每来一批字
             * `canScrollForward` 变真 → 按钮冒出来；跟底把它吃掉 → 又变假 → 按钮消失。
             * 表现就是"一触发跟底，按钮就不停闪烁"。
             *
             * `detached` 是**意图**而不是**位置**：跟随期间它一直是假，
             * 所以跟底时这个按钮压根不存在 —— 正是要的。
             * 留 `!atBottom` 只是为了避免"明明已经在底部还挂着一个回到底部"。
             */
            visible = panel == InputPanelState.NONE && !shareSelection.active && vm.messages.isNotEmpty() && detached && !atBottom,
            // 生成中在按钮外圈转一圈进度环；生成完自动消失
            generating = vm.isStreaming,
            onClick = {
                // 用户显式要"看最新的" —— 这是少数几个该主动滚动的地方之一
                onResumeFollowing()
                scope.launch {
                    // Remove the search-only padding before computing the normal content bottom.
                    withFrameNanos { }
                    listState.scrollToBottom()
                }
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 12.dp)
                .offset { IntOffset(0, -inputAreaHeight.value) },
        )
    }
}
