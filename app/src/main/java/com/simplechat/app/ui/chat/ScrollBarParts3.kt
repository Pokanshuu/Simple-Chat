package com.simplechat.app.ui.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.theme.LocalChatColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 可拖拽的对话滚动条 + 跟随胶囊（docs/41 §51）。
 *
 * 与旧版细滚动条的区别：
 * - 滚动时先出现「细条」（Thin，3dp）；持续滚动 ≥150ms 变粗成「Ready」（6dp），
 *   这时整条 32dp 宽度都是命中带、可以按住拖动；
 * - 拖动中用 `requestScrollToItem` O(1) 定位（绝不 `scrollBy(超大值)`，见
 *   `ScrollToBottom.kt` 里那次 ANR 的说明）；只有**目标行变化**才发一次请求，
 *   同一个行内继续移动不重复定位 —— 这是拖动跟手不"发涩"的关键；
 * - 拖动时右侧跟一枚胶囊，显示目标消息首行的前 13 个码点；胶囊让开整条命中带，
 *   按在条上的手不会把它盖住。
 *
 * 状态一律在**绘制期**读：`dragUnit` / `mode` 变化只让这一层重画，
 * 拖动每帧不触发重组。
 *
 * ⚠️ 这一层必须铺满消息区（`fillMaxSize`），但**不挂任何 pointerInput**：
 * 手势在父节点的 [scrollBarDrag] 上，这里只负责画。铺满才能让胶囊有横向空间。
 */

// ── 手势 ─────────────────────────────────────────────────

/**
 * 拖动 / 点轨道。挂在**父节点**上（与 `messageIndexDrag` 同一层，且放在它前面）：
 * 带 `pointerInput` 的兄弟浮层会挡住列表的命中路径（docs/07 §34.7），挂父节点则
 * 列表、输入栏都是后代，谁也不挡。
 */
@Composable
internal fun Modifier.scrollBarDrag(
    state: ChatScrollBarState,
    listState: LazyListState,
    rowsProvider: () -> List<MessageListEntry>,
    previewProvider: (MessageListEntry) -> String,
    onDetach: () -> Unit,
    onResume: () -> Unit,
    /** 拖到最末一行时用来触发"贴底"（`scrollToItem` 是挂起函数，手势作用域不能直接调）。 */
    scope: CoroutineScope,
    /** 拖动跨过一条消息时的刻度反馈（清脆小震动）。 */
    onDetent: () -> Unit = {},
    /** 在细条上按住变粗时的闷声确认震动。 */
    onHold: () -> Unit = {},
    /** 读取放在手势检测内（调用方可传 lambda），避免外层大页面因手势开关状态重组。 */
    enabled: () -> Boolean = { true },
    /** 会话 / 路径 / 行结构变化：取消进行中的拖动并改用最新行集合。 */
    contentKey: Any? = null,
): Modifier {
    val currentRowsProvider = rememberUpdatedState(rowsProvider)
    val currentPreviewProvider = rememberUpdatedState(previewProvider)
    val currentOnDetach = rememberUpdatedState(onDetach)
    val currentOnResume = rememberUpdatedState(onResume)
    val currentOnDetent = rememberUpdatedState(onDetent)
    val currentOnHold = rememberUpdatedState(onHold)
    val currentScope = rememberUpdatedState(scope)
    val currentEnabled = rememberUpdatedState(enabled)

    return this
        .pointerInput(state, listState, contentKey) {
        val hitWidthPx = ScrollBarHitWidth.toPx()
        val thinSlopPx = ScrollBarThinSlop.toPx()
        val minThumbPx = ScrollBarReadyMinThumb.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEnabled.value()) return@awaitEachGesture
            if (state.layoutHeightPx <= 0f) return@awaitEachGesture
            val geometry = scrollBarGeometry(
                listState = listState,
                track = (state.layoutHeightPx - state.bottomInsetPx).coerceAtLeast(1f),
                minThumb = minThumbPx,
                estimator = state.contentEstimator,
                // 命中只读已采集估值，不更新采样表 / 位置 tracker。
                positionTracker = null,
                fractionProvider = { raw, _ -> state.lockedFraction(raw) },
                updateEstimator = false,
            )
            if (listState.layoutInfo.totalItemsCount == 0) return@awaitEachGesture
            val hit = scrollBarHitTest(
                x = down.position.x,
                y = down.position.y,
                layoutWidth = state.layoutWidthPx,
                geometry = geometry,
                interactive = state.interactive,
                hitWidth = hitWidthPx,
                thinSlop = thinSlopPx,
            )
            val inBand = down.position.x >= state.layoutWidthPx - hitWidthPx &&
                down.position.y in 0f..geometry.track
            if (hit == ScrollBarHit.NONE && !inBand) return@awaitEachGesture
            val downTime = down.uptimeMillis
            var claimed = false
            var completed = false
            val trackTap = hit == ScrollBarHit.TRACK
            try {
            /*
             * 细条上**按住**：只有这一种方式会变粗。
             * 命中带（右侧 32dp）内任意位置都可长按；长按在父节点 Initial 遍里消费，
             * 避免底下消息行同时弹长按菜单，触发时给一次闷声震动。
             * 没按够时间就移动 → 让列表照常滚动（没有消费过任何事件）。
             */
            if (!state.interactive) {
                val held = awaitLongPressOrCancellation(down.id)
                if (held != null) {
                    held.consume()
                    claimed = true
                    state.mode = ScrollBarMode.DRAGGING
                    currentOnHold.value()
                    currentOnDetach.value()
                } else if (hit == ScrollBarHit.NONE) {
                    return@awaitEachGesture
                }
            }
            // 冻结几何：拖动期间列表在滚，滑块高度会变，不冻的话它会从手指下溜走。
            state.dragTrack = geometry.track
            state.dragThumbHeight = geometry.thumbHeight
            state.dragTravel = geometry.travel
            // 滑块内外都按"当前滑块顶部"对齐，按下不跳。
            val anchor = down.position.y - geometry.thumbTop
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed()) {
                    if (!claimed && trackTap) {
                        // 点轨道跳转：消费 UP，避免同时点到底下的消息。
                        change.consume()
                        currentOnDetach.value()
                        claimed = true
                        val unit = scrollBarTrackTap(down.position.y, geometry)
                        applyScrollBarTarget(
                            state = state,
                            listState = listState,
                            unit = unit,
                            rowsProvider = currentRowsProvider.value,
                            previewProvider = currentPreviewProvider.value,
                            scope = currentScope.value,
                            onDetent = currentOnDetent.value,
                        )
                    }
                    break
                }
                if (!claimed) {
                    if (change.uptimeMillis - downTime >= viewConfiguration.longPressTimeoutMillis) {
                        break // 长按让位给消息菜单
                    }
                    // 用**相对按下的累计位移**判 slop：逐事件位移在慢速拖动时很小，
                    // 用 delta 会永远判不到超过 slop。
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (kotlin.math.hypot(dx, dy) > viewConfiguration.touchSlop) {
                        if (abs(dx) > abs(dy)) break // 横向让位（系统返回等）
                        claimed = true
                        state.mode = ScrollBarMode.DRAGGING
                        change.consume()
                        currentOnDetach.value()
                    }
                }
                if (claimed) {
                    change.consume()
                    val raw = (change.position.y - anchor) / geometry.travel.coerceAtLeast(1f)
                    applyScrollBarTarget(
                        state = state,
                        listState = listState,
                        unit = scrollBarDampedUnit(raw),
                        rowsProvider = currentRowsProvider.value,
                        previewProvider = currentPreviewProvider.value,
                        scope = currentScope.value,
                        onDetent = currentOnDetent.value,
                    )
                }
            }
            completed = true
            } finally {
                // 路径 / 行结构变化会取消 pointerInput：取消时也必须清掉胶囊和拖动态。
                if (completed && claimed) {
                    flushScrollBarJump(
                        state,
                        listState,
                        currentRowsProvider.value,
                        currentScope.value,
                    )
                }
                state.endDrag()
                if (completed && claimed) currentOnResume.value()
            }
        }
        }
}

/** 拖动/点轨道 → 写状态 + O(1) 定位 + 更新胶囊文本（行变化才更新）。 */
internal fun applyScrollBarTarget(
    state: ChatScrollBarState,
    listState: LazyListState,
    unit: Float,
    rowsProvider: () -> List<MessageListEntry>,
    previewProvider: (MessageListEntry) -> String,
    scope: CoroutineScope,
    onDetent: () -> Unit = {},
) {
    val clamped = unit.coerceIn(0f, 1f)
    state.dragUnit = clamped
    val rows = rowsProvider()
    if (rows.isEmpty()) return
    val row = scrollBarRowForUnit(clamped, rows.size)
    // 同一行内继续移动：滑块照常跟手，不重复更新预览/请求列表。
    if (row == state.dragRow) return
    state.dragRow = row
    state.previewText = rows.getOrNull(row)?.let(previewProvider)
    // 跨过一条消息：给一次"刻度"式的清脆小震动；快速拖动时限频。
    val now = SystemClock.uptimeMillis()
    if (now - state.lastDetentAt >= ScrollBarDetentIntervalMs) {
        state.lastDetentAt = now
        onDetent()
    }
    /*
     * 列表重排是拖动中最贵的一步（长消息行重排可达 20–80ms，实测单次跳转帧
     * 100–150ms）。滑块和预览胶囊逐事件跟手；列表不在连续滑动时逐行重排，
     * 而是等手指停在同一目标行 160ms 后再跳一次，松手时立即补上最终目标。
     */
    state.pendingRow = row
    state.jumpJob?.cancel()
    state.jumpJob = scope.launch {
        delay(ScrollBarIdleCommitMs)
        val target = state.pendingRow
        if (target >= 0) {
            state.pendingRow = -1
            applyScrollBarRow(state, listState, target, rows, scope)
        }
    }
}

/** Apply one coalesced target row to the list (never on the pointer-event hot path). */
private fun applyScrollBarRow(
    state: ChatScrollBarState,
    listState: LazyListState,
    row: Int,
    rows: List<MessageListEntry>,
    scope: CoroutineScope,
) {
    if (row == state.appliedRow) return
    state.appliedRow = row
    when {
        /*
         * 最后一条按「底对齐」落地，而不是顶对齐。
         *
         * 顶对齐只是把最后一条摆到视口顶部：它下面还有"读完它"的那一屏，
         * 拖到端点也永远差一截 —— 用户反馈的"拖不回最底部"就是这么来的。
         * `scrollToBottom` 本身就是 O(1)：跳到最后一条，再补最后那一点。
         * 它是挂起函数，而手势作用域（`awaitEachGesture`）不允许直接调用，
         * 所以丢给外部 scope 跑 —— 拖动本身不等它，滑块继续跟手。
         */
        row == rows.lastIndex -> scope.launch { listState.scrollToBottom() }
        /*
         * 其余行用 `requestScrollToItem`：它把落点排进**下一次测量**，不挂协程、
         * 不抢滚动 mutex、也不会取消/重建上一段惯性滑动 —— 比每帧
         * `scrollToItem`（suspending，新事件会取消旧调用）跟手得多。
         */
        row in 0 until listState.layoutInfo.totalItemsCount ->
            listState.requestScrollToItem(row, 0)
    }
}

/** On release, apply the latest pending target immediately (no throttled tail). */
internal fun flushScrollBarJump(
    state: ChatScrollBarState,
    listState: LazyListState,
    rowsProvider: () -> List<MessageListEntry>,
    scope: CoroutineScope,
) {
    val target = state.pendingRow
    state.jumpJob?.cancel()
    state.jumpJob = null
    state.pendingRow = -1
    if (target < 0) return
    val rows = rowsProvider()
    if (rows.isEmpty()) return
    applyScrollBarRow(state, listState, target, rows, scope)
}
