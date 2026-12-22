package com.simplechat.app.ui.common

import dev.simpleui.android.CornerGeometry
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.simplechat.app.ui.theme.LocalIsDarkTheme
import com.simplechat.app.ui.theme.tokens.AppTheme
import dev.simpleui.android.LiquidGrid
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * One Liquid menu owns one selection gesture. Items only publish their real
 * layout bounds and their activation; they never install a row-sized lens.
 */
@Stable
internal class LiquidMenuState {
    private class Entry(val id: Any) {
        var coordinates: LayoutCoordinates? = null
        var boundsInMenu: Rect = Rect.Zero
        var enabled: Boolean = true
        var action: (() -> Unit)? = null
    }

    private val entries = HashMap<Any, Entry>()
    private var menuCoordinates: LayoutCoordinates? = null
    private var generation = 0
    private var highlightedId: Any? = null
    private var downPosition: Offset = Offset.Zero

    /** Target bounds in the menu Column's coordinate space, or null outside an enabled item. */
    var highlightRect: Rect? by mutableStateOf(null)
        private set

    /**
     * Snapshot state read by `AppMenu`'s single outer graphics layer. Together
     * with [drag] it lets the whole popup (glass shell, labels, icons and the
     * selection mask) move as one group without recomposing the menu rows.
     */
    var pressing: Boolean by mutableStateOf(false)
        private set

    /** Pointer travel from the down position, in menu coordinates. Zero when idle. */
    var drag: Offset by mutableStateOf(Offset.Zero)
        private set

    fun register(id: Any, enabled: Boolean, action: () -> Unit) {
        val entry = entries.getOrPut(id) { Entry(id) }
        val wasHighlighted = highlightedId == id
        entry.enabled = enabled
        entry.action = action
        if (wasHighlighted && !enabled) reset()
    }

    fun unregister(id: Any) {
        entries.remove(id)
        if (highlightedId == id) reset()
    }

    fun bind(id: Any, coordinates: LayoutCoordinates) {
        val entry = entries[id] ?: return
        entry.coordinates = coordinates
        refreshBounds(entry)
    }

    fun onMenuPositioned(coordinates: LayoutCoordinates) {
        menuCoordinates = coordinates
        entries.values.forEach(::refreshBounds)
    }

    private fun refreshBounds(entry: Entry) {
        val item = entry.coordinates ?: return
        val menu = menuCoordinates ?: return
        if (!item.isAttached || !menu.isAttached) return
        val topLeft = menu.localPositionOf(item, Offset.Zero)
        val next = Rect(
            topLeft.x,
            topLeft.y,
            topLeft.x + item.size.width.toFloat(),
            topLeft.y + item.size.height.toFloat(),
        )
        if (entry.boundsInMenu == next) return
        entry.boundsInMenu = next
        if (highlightedId == entry.id) highlightRect = next
    }

    private fun hitTest(positionInMenu: Offset): Entry? =
        entries.values.lastOrNull { entry ->
            entry.enabled && entry.boundsInMenu.contains(positionInMenu)
        }

    fun hover(positionInMenu: Offset?) {
        if (pressing) return
        val hit = positionInMenu?.let(::hitTest)
        highlightedId = hit?.id
        highlightRect = hit?.boundsInMenu
    }

    fun beginGesture(positionInMenu: Offset): Int? {
        val hit = hitTest(positionInMenu) ?: return null
        generation += 1
        pressing = true
        downPosition = positionInMenu
        drag = Offset.Zero
        highlightedId = hit.id
        highlightRect = hit.boundsInMenu
        return generation
    }

    fun moveGesture(token: Int, positionInMenu: Offset) {
        if (token != generation) return
        val nextDrag = positionInMenu - downPosition
        if (drag != nextDrag) drag = nextDrag
        val hit = hitTest(positionInMenu)
        highlightedId = hit?.id
        val next = hit?.boundsInMenu
        if (highlightRect != next) highlightRect = next
    }

    fun finishGesture(token: Int, positionInMenu: Offset): Boolean {
        if (token != generation) return false
        val hit = hitTest(positionInMenu)
        if (hit == null) {
            reset()
            return false
        }
        val action = hit.action
        reset()
        action?.invoke()
        return action != null
    }

    fun cancelGesture(token: Int) {
        if (token == generation) reset()
    }

    fun reset() {
        generation += 1
        pressing = false
        downPosition = Offset.Zero
        if (drag != Offset.Zero) drag = Offset.Zero
        highlightedId = null
        if (highlightRect != null) highlightRect = null
    }
}

/** Foreground opacity, not a tint derived from the accent. */
@Composable
internal fun neutralSelectionFill(): Color =
    (if (LocalIsDarkTheme.current) Color.White else Color.Black).copy(alpha = LiquidGrid.selectionAlpha)

/** Null in Simple and for a standalone [AppMenuItem] outside [AppMenu]. */
internal val LocalLiquidMenuState = staticCompositionLocalOf<LiquidMenuState?> { null }

/**
 * Liquid menu surface: one press-drag gesture selects enabled items by actual
 * measured bounds, paints one moving soft mask, and leaves child scrolling
 * intact. Main-pass dispatch lets a scrollable descendant consume first.
 */
@Composable
internal fun Modifier.liquidMenuInteraction(
    state: LiquidMenuState,
    highlightColor: Color,
): Modifier {
    val corner = CornerGeometry.insetRadius(
        AppTheme.tokens.shapes.menu, LiquidGrid.menuInset,
    )
    val target = state.highlightRect
    val left = remember { Animatable(0f) }
    val top = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }
    val bottom = remember { Animatable(0f) }
    val alpha = remember { Animatable(0f) }
    val movement = remember { spring<Float>(dampingRatio = .86f, stiffness = 650f) }
    val fade = remember { tween<Float>(durationMillis = 80) }

    LaunchedEffect(target) {
        if (target == null) {
            alpha.animateTo(0f, fade)
        } else {
            // Appear at the first item without flying in from the menu origin.
            if (alpha.value <= .01f) {
                left.snapTo(target.left)
                top.snapTo(target.top)
                right.snapTo(target.right)
                bottom.snapTo(target.bottom)
            }
            coroutineScope {
                launch { left.animateTo(target.left, movement) }
                launch { top.animateTo(target.top, movement) }
                launch { right.animateTo(target.right, movement) }
                launch { bottom.animateTo(target.bottom, movement) }
                launch { alpha.animateTo(1f, fade) }
            }
        }
    }

    return this
        .onGloballyPositioned(state::onMenuPositioned)
        .pointerInput(state) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val pointer = event.changes.firstOrNull {
                        (it.type == PointerType.Mouse || it.type == PointerType.Stylus) && !it.pressed && !it.previousPressed
                    } ?: continue
                    when (event.type) {
                        PointerEventType.Enter, PointerEventType.Move -> state.hover(pointer.position)
                        PointerEventType.Exit -> state.hover(null)
                    }
                }
            }
        }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val token = state.beginGesture(down.position) ?: return@awaitEachGesture
                var dragging = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // A scrollable child processed Main first. Let it own the gesture.
                        if (change.isConsumed) break
                        if (event.changes.any { it.id != down.id && it.pressed }) break
                        if (!change.pressed) {
                            state.finishGesture(token, change.position)
                            change.consume()
                            break
                        }
                        state.moveGesture(token, change.position)
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (hypot(dx.toDouble(), dy.toDouble()) > viewConfiguration.touchSlop.toDouble()) {
                            dragging = true
                        }
                        if (dragging) change.consume()
                    }
                } finally {
                    state.cancelGesture(token)
                }
            }
        }
        .drawBehind {
            val currentAlpha = alpha.value
            if (currentAlpha <= .001f) return@drawBehind
            val width = (right.value - left.value).coerceAtLeast(0f)
            val height = (bottom.value - top.value).coerceAtLeast(0f)
            if (width <= 0f || height <= 0f) return@drawBehind
            drawRoundRect(
                color = highlightColor.copy(alpha = highlightColor.alpha * currentAlpha),
                topLeft = Offset(left.value, top.value),
                size = Size(width, height),
                cornerRadius = CornerRadius(corner.toPx().coerceAtMost(minOf(width, height) * .5f)),
            )
        }
}

/**
 * Registers a menu item for parent-owned press-drag selection in Liquid.
 * Pointer taps are handled by the parent gesture; accessibility, keyboard
 * activation and focus stay on the item itself. Simple and standalone items
 * keep the existing clickable path in [AppMenuItem].
 */
@Composable
internal fun Modifier.liquidMenuItemInteraction(
    state: LiquidMenuState?,
    enabled: Boolean,
    onSelect: () -> Unit,
    /** RadioButton for single-choice menus, Button for ordinary actions. */
    itemRole: Role = Role.Button,
    /** `true`/`false` for single-choice items (TalkBack announces the current pick); null otherwise. */
    itemSelected: Boolean? = null,
): Modifier {
    val id = remember(state) { Any() }
    val currentEnabled = rememberUpdatedState(enabled)
    val currentOnSelect = rememberUpdatedState(onSelect)
    DisposableEffect(state, id) {
        onDispose { state?.unregister(id) }
    }
    SideEffect {
        state?.register(id, enabled) { currentOnSelect.value() }
    }
    if (state == null) return this

    return this
        .onGloballyPositioned { state.bind(id, it) }
        .semantics(mergeDescendants = true) {
            role = itemRole
            if (itemSelected != null) selected = itemSelected
            if (enabled) {
                onClick(label = null) {
                    if (currentEnabled.value) {
                        currentOnSelect.value()
                        true
                    } else {
                        false
                    }
                }
            } else {
                disabled()
            }
        }
        .onKeyEvent { event ->
            val activates = event.key == Key.Enter ||
                event.key == Key.NumPadEnter ||
                event.key == Key.DirectionCenter ||
                event.key == Key.Spacebar
            if (!currentEnabled.value || !activates) {
                false
            } else {
                when (event.type) {
                    KeyEventType.KeyDown -> true
                    KeyEventType.KeyUp -> {
                        currentOnSelect.value()
                        true
                    }
                    else -> false
                }
            }
        }
        .focusable(enabled = enabled)
}
