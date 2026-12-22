package com.simplechat.app.ui.chat

import dev.simpleui.android.CornerGeometry
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import com.simplechat.app.data.NativeCore
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.SurfaceRole
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.restingSurfaceClip
import com.simplechat.app.R
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.GlassForeground
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.common.simpleRowClick
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 对话内消息索引（§34）。
 *
 * 在消息区**左滑跟手**，从右侧滑出一张索引 —— 只列用户消息、每条一行截断、
 * 当前所在的那条高亮，点一条就跳过去。
 */

/** 面板宽度占消息区宽度的比例（§34.2）—— 瞄一眼跳过去，不是浏览。 */
private const val IndexWidthFraction = 0.36f

/** 松手落位阈值：露出不到面板宽度的这么多就弹回（§34.2）。 */
private const val OpenThresholdFraction = 0.25f

/** 甩动速度阈值（px/s）：甩得快就不看位移。 */
private const val FlingVelocityPx = 800f

/** 遮罩最暗时的不透明度。 */
private const val ScrimMaxAlpha = 0.32f

/** 面板上下边缘的渐隐高度（§34.2「文字在消失处渐隐」）。 */
private val IndexFadeHeight = 20.dp

/** 列表上下留白 —— 渐隐蒙在它上面，不留白会把第一行吃掉。 */
private val IndexEdgePadding = 12.dp

/** Simple／实色回退保留贴右缘的旧 docked 形状；Liquid 轮廓由 INDEX 角色绘制。 */
private val IndexPanelShape = RoundedCornerShape(
    topStart = SurfaceRole.INDEX.cornerDp.dp,
    bottomStart = SurfaceRole.INDEX.cornerDp.dp,
)

// ── 横滚优先：能横滚的块登记自己 ──────────────────────────────

/**
 * 一块"能横滚"的区域（代码块、宽表格）。[bounds] 是它在根坐标里的位置。
 *
 * 只有 [rect] 参与判断 —— bounds 由布局回调写入，读它的是手势处理器（不是组合），
 * 不需要是快照状态。
 */
internal class HorizontalScrollRegion {
    /** 没布局过就是 [Rect.Zero]，`contains` 恒假 —— 正是要的。 */
    var bounds: Rect = Rect.Zero

    fun contains(rootPoint: Offset): Boolean = bounds.contains(rootPoint)
}

/** 消息区内所有能横滚的块。手势处理器按落点查它，落在里面就让位（§34.4）。 */
internal val HorizontalScrollRegions = mutableListOf<HorizontalScrollRegion>()

/**
 * 声明"这一块能横滚，横滚优先于消息索引的左滑"（§34.4）。
 *
 * ### 为什么必须显式登记
 *
 * 想当然的做法是靠 Compose 的主事件遍历"从子到父"让内层 `horizontalScroll`
 * 先消费 —— **实测不成立**：父层的手势节点先拿到事件并吃掉分步，内层横滚一次都
 * 试不上（把索引手势一关，代码立刻就能横滚，对照实验见 §34 的实现记录）。
 *
 * 所以改成按**落点**判：手指按下时落在登记过的横滚区域里，这次手势整段让给它。
 */
@Composable
internal fun Modifier.preferHorizontalScroll(): Modifier {
    val region = remember { HorizontalScrollRegion() }
    DisposableEffect(region) {
        HorizontalScrollRegions.add(region)
        onDispose { HorizontalScrollRegions.remove(region) }
    }
    return onGloballyPositioned { region.bounds = it.boundsInRoot() }
}

// ── 手势 ─────────────────────────────────────────────────

/**
 * 索引的手势（§34）：水平拖动跟手，越过分步才开始认，落点在横滚块上就整段让位。
 *
 * 自己写而不是用 `Modifier.draggable` —— 后者抢内层横滚（见 [preferHorizontalScroll]）。
 * 只认越过分步的水平拖动，所以**不碰**点击（AI＝看元信息、用户＝编辑）与长按菜单。
 */
internal fun Modifier.messageIndexDrag(state: MessageIndexDragState): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }

    onGloballyPositioned { origin = it.boundsInRoot().topLeft }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val rootPoint = origin + down.position

                if (HorizontalScrollRegions.any { it.contains(rootPoint) }) {
                    // 这次手势交给底下的横滚 —— **完全不等事件**，别挡着它
                    return@awaitEachGesture
                }

                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)

                val slop = viewConfiguration.touchSlop
                var gesture = IndexGesture.Waiting
                var released = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed()) {
                            released = !change.isConsumed
                            break
                        }
                        if (change.isConsumed) break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        gesture = gesture.move(state.panelWidthPx, state.revealed, change.positionChange().x, slop)
                        if (gesture.yielded) break // 右滑让给会话抽屉，不消费后续事件。
                        if (gesture.claimed) {
                            change.consume()
                            state.dragTo(gesture.value)
                        }
                    }
                } finally {
                    // 遮罩点击不触发落位；丢失指针或手势取消则回到拖动前的端点。
                    if (gesture.claimed) {
                        if (released) state.onDragStopped(tracker.calculateVelocity().x)
                        else state.cancelDrag()
                    }
                }
            }
        }
}

/** JNI transports a value, not a pointer: tag + accumulated dx / revealed pixels. */
@JvmInline
internal value class IndexGesture(private val bits: Long) {
    val claimed get() = (bits ushr 32) == 1L
    val yielded get() = (bits ushr 32) == 2L
    val value get() = Float.fromBits(bits.toInt())

    fun move(width: Float, visible: Float, dx: Float, slop: Float): IndexGesture {
        if (NativeCore.enabled) return IndexGesture(NativeCore.indexMove(bits, width, visible, dx, slop))
        if (yielded || width <= 0f) return Yield
        val delta = if (claimed) dx else {
            val acc = value + dx
            if (visible <= 0f && acc > 0f) return Yield
            if (abs(acc) < slop || acc == 0f) return IndexGesture(acc.toRawBits().toUInt().toLong())
            acc - if (acc > 0f) slop else -slop
        }
        return IndexGesture(Drag.bits or (visible - delta).coerceIn(0f, width).toRawBits().toUInt().toLong())
    }

    companion object {
        val Waiting = IndexGesture(0L)
        val Drag = IndexGesture(1L shl 32)
        private val Yield = IndexGesture(2L shl 32)
    }
}

// ── 状态 ─────────────────────────────────────────────────

/**
 * 索引面板的手势状态（§34）。
 *
 * 开索引是**导航**动作，不碰 `detached`；只有真的跳走（视口离开底部）才停跟随，
 * 回到 `atBottom` 自动恢复（§34.4）。跳转由调用方做。
 */
@Stable
class MessageIndexDragState internal constructor(
    private val scope: CoroutineScope,
) {
    // Store a fraction so a window resize cannot leave the sheet half-open.
    var progress by mutableFloatStateOf(0f)
        private set
    var panelWidthPx by mutableFloatStateOf(0f)
    val revealed get() = progress * panelWidthPx
    var isOpen by mutableStateOf(false)
        private set
    private var settleJob: Job? = null

    internal fun dragTo(px: Float) {
        if (panelWidthPx <= 0f) return
        settleJob?.cancel()
        progress = (px / panelWidthPx).coerceIn(0f, 1f)
    }

    fun onDragDelta(delta: Float) {
        val next = IndexGesture.Drag.move(panelWidthPx, revealed, delta, 0f)
        if (next.claimed) dragTo(next.value)
    }

    fun onDragStopped(velocity: Float) {
        if (panelWidthPx <= 0f) return cancelDrag()
        val open = if (NativeCore.enabled) NativeCore.indexOpen(panelWidthPx, revealed, velocity)
        else when {
            velocity <= -FlingVelocityPx -> true
            velocity >= FlingVelocityPx -> false
            else -> progress >= OpenThresholdFraction
        }
        settle(open)
    }

    fun collapse() = settle(false)
    internal fun cancelDrag() = settle(isOpen)

    private fun settle(open: Boolean) {
        settleJob?.cancel()
        isOpen = open
        val target = if (open) 1f else 0f
        val start = progress
        if (start == target) return
        settleJob = scope.launch {
            if (!NativeCore.enabled) {
                val width = panelWidthPx.coerceAtLeast(1f)
                animate(start * width, target * width, animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow,
                )) { value, _ -> progress = value / width }
                return@launch
            }
            val duration = coroutineContext[MotionDurationScale]
            var last = 0L
            var elapsed = 0.0
            while (progress != target) {
                val scale = duration?.scaleFactor ?: 1f
                if (scale <= 0f) {
                    progress = target
                    break
                }
                withFrameNanos { now ->
                    if (last != 0L) elapsed += (now - last) / (1e9 * scale)
                    last = now
                    progress = NativeCore.indexFrame(start, open, panelWidthPx, elapsed.toFloat())
                }
            }
        }
    }
}

/** A new branch can be exactly as long as the previous one. Discard its old
 * headings immediately, but do not restart the producer for streaming text. */
@Composable
internal fun rememberMessageIndexEntries(
    messages: List<UiMessage>, conversationId: String?, revision: Int, favorites: Set<String>,
): List<MessageIndexEntry> = key(conversationId, revision) {
    val entries by produceState(emptyList<MessageIndexEntry>(), messages.size, favorites) {
        value = buildMessageIndexSnapshot(messages, favoriteIds = favorites)
    }
    entries
}

@Composable
fun rememberMessageIndexDragState(): MessageIndexDragState {
    val scope = rememberCoroutineScope()
    return remember(scope) { MessageIndexDragState(scope) }
}

// ── 面板 ─────────────────────────────────────────────────

/**
 * 消息索引的遮罩 + 面板（§34）。
 *
 * 整层盖在消息区**最上面**：索引开着的时候别的都按不动，面板占满高度、贴右缘。
 *
 * ⚠️ 全收起时**不参与组合**（只留手势那一条）—— 否则一块透明的整屏节点会把底下的
 * 消息点击吃掉（AI＝看元信息、用户＝编辑、长按＝菜单，§34.4）。
 */
@Composable
fun MessageIndexOverlay(
    state: MessageIndexDragState,
    entries: List<MessageIndexEntry>,
    listState: LazyListState,
    onJump: (MessageIndexEntry) -> Unit,
    modifier: Modifier = Modifier,
    rows: List<MessageListEntry>? = null,
) {
    val colors = LocalChatColors.current
    val surface = floatingPanelSurface(InterfaceControl.MESSAGE_INDEX)
    val liquidGlass = LocalVisualStyle.current == VisualStyle.LIQUID && surface.alpha < 1f
    val shadowShape = if (liquidGlass) {
        RoundedCornerShape(SurfaceRole.INDEX.cornerDp.dp)
    } else IndexPanelShape

    // 只在可见性切换时重组。跟手坐标和遮罩透明度推迟到布局和绘制阶段读取。
    val visible by remember(state) { derivedStateOf { state.progress > 0f } }

    BoxWithConstraints(
        modifier = modifier,
    ) {
        // 面板宽度由约束算出来 —— 收起时面板不组合，不能靠量
        val panelWidthPx = constraints.maxWidth * IndexWidthFraction
        SideEffect { state.panelWidthPx = panelWidthPx }

        if (visible) {
            /*
             * 遮罩。透明度跟展开度走，写在 `graphicsLayer` 里 —— 拖动一帧改一次，
             * 写进组合状态会让这一层连带 LazyColumn 每帧重组。
             */
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = ScrimMaxAlpha * state.progress }
                    .background(colors.scrim)
                    .clickable { state.collapse() },
            )

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(IndexWidthFraction)
                    // 跟手：露出多少就挪进来多少
                    .offset { IntOffset((panelWidthPx - state.revealed).roundToInt(), 0) }
                    .surfaceShadow(
                        shape = shadowShape,
                        spec = AppTheme.tokens.shadow.raised,
                        opacity = surface.alpha,
                    )
                    // Liquid translucent glass owns its contour; Simple and the solid
                    // opacity fallback retain the legacy docked clip.
                    .restingSurfaceClip(IndexPanelShape, surface)
                    .floatingGlassBackground(colors.card, InterfaceControl.MESSAGE_INDEX, surface),
            ) {
                GlassForeground(InterfaceControl.MESSAGE_INDEX) {
                    MessageIndexContent(entries, listState, rows, onJump)
                }
            }
        }
    }
}

@Composable
internal fun MessageIndexContent(
    entries: List<MessageIndexEntry>,
    listState: LazyListState,
    rows: List<MessageListEntry>?,
    onJump: (MessageIndexEntry) -> Unit,
) {
    val indexListState = rememberLazyListState()
    val currentIndex by remember(entries, listState, rows) {
        derivedStateOf {
            val first = listState.firstVisibleItemIndex
            entries.currentSection(if (rows == null) first else rows.getOrNull(first)?.messageIndex ?: -1)
        }
    }
    val currentId = entries.getOrNull(currentIndex)?.id
    Box(Modifier.fillMaxSize()) {
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.msg_index_no_messages),
                style = MaterialTheme.typography.bodyLarge,
                color = LocalChatColors.current.placeholder,
                modifier = Modifier.align(Alignment.Center).padding(Space.Inline),
            )
        } else {
            LaunchedEffect(currentId, entries) {
                if (currentIndex >= 0) indexListState.scrollToItem(currentIndex)
            }
            LazyColumn(
                state = indexListState,
                contentPadding = PaddingValues(vertical = IndexEdgePadding),
                modifier = Modifier.fillMaxSize().fadeOutlineEdges(),
            ) {
                items(items = entries, key = { it.id }) { entry ->
                    MessageIndexRow(entry, entry.id == currentId, onClick = { onJump(entry) })
                }
            }
        }
    }
}

/** Fade just the list pixels so the panel surface and wallpaper show through. */
private fun Modifier.fadeOutlineEdges(): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val edgeFraction = (IndexFadeHeight.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(0.5f)
    val mask = Brush.verticalGradient(
        0f to Color.Transparent,
        edgeFraction to Color.Black,
        (1f - edgeFraction) to Color.Black,
        1f to Color.Transparent,
    )
    onDrawWithContent {
        drawContent()
        drawRect(mask, blendMode = BlendMode.DstIn)
    }
}

/**
 * 索引的一行。
 *
 * 节奏与会话抽屉的行一致：[com.simplechat.app.ui.common.Space.Row]；Simple 用 [SoftShape]，
 * Liquid 按 INDEX 外圆角减行内缩计算同心圆角。当前条垫
 * [com.simplechat.app.ui.theme.ChatColors.fieldBackground]。**只放正文截断**，
 * 不带时间（§34.3）。
 */
@Composable
private fun MessageIndexRow(
    entry: MessageIndexEntry,
    current: Boolean,
    onClick: () -> Unit,
) {
    val rowShape = if (LocalVisualStyle.current == VisualStyle.LIQUID) {
        RoundedCornerShape(CornerGeometry.insetRadius(SurfaceRole.INDEX.cornerDp.dp, Space.Gap))
    } else SoftShape
    Box(
        modifier = Modifier
            .padding(horizontal = Space.Gap)
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (current) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f) else Color.Transparent)
            .semantics { selected = current }
            .simpleRowClick(MaterialTheme.colorScheme.onSurface, onClick)
            .heightIn(min = Space.Row)
            .padding(horizontal = Space.Inline, vertical = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = entry.preview,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (entry.favorited) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_star_filled),
                    contentDescription = stringResource(R.string.favorites_added),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}
