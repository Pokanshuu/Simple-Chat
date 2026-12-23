package com.simplechat.app.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.vectorResource
import com.simplechat.app.R
import com.simplechat.app.ui.common.Space
import com.simplechat.app.ui.theme.*
import com.simplechat.app.data.InterfaceControl
import dev.simpleui.android.styledIconAction
import dev.simpleui.android.FusedIconPair
import dev.simpleui.android.FusedAction
import dev.simpleui.android.LiquidGrid
import com.simplechat.app.ui.common.PageHeaderAction
import androidx.compose.ui.platform.testTag

private val TopBarActionSize = 48.dp

/** 顶栏：`☰` 标题 ｜ 自动朗读 · 新建对话。设置入口在抽屉底部。 */
@Composable
fun ChatTopBar(
    title: String,
    onMenu: () -> Unit,
    onNewChat: () -> Unit,
    onDoubleTap: () -> Unit = {},
    modifier: Modifier = Modifier,
    applyStatusBarInset: Boolean = true,
    autoReadAloud: Boolean = false,
    readAloudAvailable: Boolean = true,
    onToggleAutoReadAloud: () -> Unit = {},
) {
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    val iconSize = if (liquid) LiquidGrid.headerIcon else 24.dp
    Row(
        modifier = modifier
            .pointerInput(Unit) {
                var lastTapUp = 0L
                var lastTapPosition: androidx.compose.ui.geometry.Offset? = null
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (change.changedToUpIgnoreConsumed()) {
                            if (!moved) {
                                val now = change.uptimeMillis
                                val previousPosition = lastTapPosition
                                val isSecondTap = lastTapUp > 0L &&
                                    now - lastTapUp <= viewConfiguration.doubleTapTimeoutMillis &&
                                    previousPosition != null &&
                                    (change.position - previousPosition).getDistance() <= viewConfiguration.touchSlop
                                if (isSecondTap) {
                                    lastTapUp = 0L
                                    lastTapPosition = null
                                    currentOnDoubleTap()
                                } else {
                                    lastTapUp = now
                                    lastTapPosition = change.position
                                }
                            }
                            break
                        }
                    }
                }
            }
            .fillMaxWidth()
            .then(if (applyStatusBarInset) Modifier.statusBarsPadding() else Modifier)
            .heightIn(min = if (liquid) LiquidGrid.headerHeight else TopBarActionSize)
            .testTag("chat-header-row")
            .padding(horizontal = if (liquid) LiquidGrid.headerTargetInset else Space.Gap),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(if (liquid) LiquidGrid.titleGap else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopBarAction(ImageVector.vectorResource(R.drawable.ic_lucide_menu), stringResource(R.string.topbar_history), onMenu)
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .weight(1f)
                .padding(start = if (liquid) 0.dp else Space.Gap),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (readAloudAvailable) {
            val label = stringResource(if (autoReadAloud) R.string.auto_read_aloud_on else R.string.auto_read_aloud_off)
            val newChatLabel = stringResource(R.string.topbar_new_chat)
            val soundIcon = if (autoReadAloud) R.drawable.ic_lucide_volume_2 else R.drawable.ic_lucide_volume_x
            val soundTint = if (autoReadAloud) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
            val defaultTint = MaterialTheme.colorScheme.onBackground
            FusedIconPair(
                color = if (liquid) LocalChatColors.current.card.copy(alpha = LiquidGrid.headerTintAlpha) else floatingPanelSurface(InterfaceControl.INPUT_PANEL),
                scene = LocalBackdropSource.current?.scene,
                surfaceSize = if (liquid) LiquidGrid.headerSurface else TopBarActionSize,
                first = FusedAction(onToggleAutoReadAloud, label) {
                    Icon(ImageVector.vectorResource(soundIcon), label, Modifier.size(iconSize), tint = soundTint)
                },
                second = FusedAction(onNewChat) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_lucide_message_square_plus), newChatLabel,
                        Modifier.size(iconSize), tint = defaultTint)
                },
            )
        } else {
            TopBarAction(ImageVector.vectorResource(R.drawable.ic_lucide_message_square_plus), stringResource(R.string.topbar_new_chat), onNewChat)
        }
    }
}

/** 顶栏图标按钮，48dp 触控目标。 */
@Composable
private fun TopBarAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    state: String? = null,
) {
    if (LocalUiStyle.current == UiStylePreset.LIQUID) {
        PageHeaderAction(icon, contentDescription, onClick)
        return
    }
    Box(
        modifier = Modifier
            .size(TopBarActionSize)
            .styledIconAction(
                color = floatingPanelSurface(InterfaceControl.INPUT_PANEL),
                scene = LocalBackdropSource.current?.scene,
                onClick = onClick,
            )
            .semantics { if (state != null) stateDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}
