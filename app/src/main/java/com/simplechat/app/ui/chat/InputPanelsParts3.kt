package com.simplechat.app.ui.chat

import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.runtime.CompositionLocalProvider
import com.simplechat.app.ui.theme.LocalBackdropSource
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.LocalVisualStyle
import dev.simpleui.android.VisualStyle
import dev.simpleui.android.CornerGeometry
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.vectorResource
import androidx.compose.runtime.rememberUpdatedState
import dev.simpleui.android.simpleRowClick
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.GlassForeground
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.simplechat.app.R
import com.simplechat.app.ui.common.ContainerShape
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.InputSurfaceBorderAlpha
import com.simplechat.app.ui.common.MotionDurationMs
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.db.CompactionEntity
import com.simplechat.app.net.ModelInfo
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.Pricing
import com.simplechat.app.ui.common.AppSlider
import com.simplechat.app.ui.common.AppSwitch
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.LoadingIndicator
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.SegmentedSwitch
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.floatingPanelSurface
import kotlin.math.roundToInt



@Composable
internal fun CompactionSection(
    compaction: CompactionEntity?,
    compacting: Boolean,
    onCompact: () -> Unit,
    onCancelCompact: () -> Unit,
    onClearCompaction: () -> Unit,
    onUpdateSummary: (String) -> Unit,
    compactionStatus: String? = null,
    autoCompactRemainingTokens: Int? = null,
    autoCompactThresholdReached: Boolean = false,
    onCompactWithDetail: (CompactionDetailLevel) -> Unit = { onCompact() },
) {
    val colors = LocalChatColors.current
    var editing by remember { mutableStateOf(false) }
    var draft by remember(compaction?.id, compaction?.summary) { mutableStateOf(compaction?.summary.orEmpty()) }

    PanelSectionTitle(text = stringResource(R.string.compact_title))

    Spacer(Modifier.size(6.dp))

    Text(
        text = stringResource(R.string.compact_note),
        style = MaterialTheme.typography.labelSmall,
        color = colors.placeholder,
    )

    Spacer(Modifier.size(12.dp))

    when {
        // ── 正在压缩 ─────────────────────────────────────
        compacting -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    text = compactionStatus ?: stringResource(R.string.compact_running),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                CapsuleButton(text = stringResource(R.string.action_cancel), onClick = onCancelCompact)
            }
        }

        // ── 已有摘要 ─────────────────────────────────────
        compaction != null -> {
            Text(
                text = stringResource(R.string.compact_summarized),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
            Spacer(Modifier.size(8.dp))

            if (editing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(panelItemShape())
                        .background(colors.fieldBackground)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    )
                }
                Spacer(Modifier.size(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    CapsuleButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = {
                            draft = compaction.summary
                            editing = false
                        },
                    )
                    Spacer(Modifier.size(8.dp))
                    CapsuleButton(
                        text = stringResource(R.string.action_save),
                        selected = true,
                        // 空摘要会让覆盖范围内的原文从请求里消失，又没有摘要可发。
                        enabled = draft.isNotBlank(),
                        onClick = {
                            onUpdateSummary(draft)
                            editing = false
                        },
                    )
                }
            } else {
                ReadOnlyBox(text = compaction.summary, maxHeight = 200.dp)
                Spacer(Modifier.size(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactionChoiceButton(
                        text = stringResource(R.string.compact_redo),
                        leadingIcon = AppIcons.Refresh,
                        onSelect = onCompactWithDetail,
                    )
                    Spacer(Modifier.weight(1f))
                    AutoCompactHint(
                        remainingTokens = autoCompactRemainingTokens,
                        thresholdReached = autoCompactThresholdReached,
                    )
                }
                Spacer(Modifier.size(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CapsuleButton(
                        text = stringResource(R.string.action_edit),
                        leadingIcon = AppIcons.Edit,
                        onClick = {
                            draft = compaction.summary
                            editing = true
                        },
                    )
                    CapsuleButton(
                        text = stringResource(R.string.compact_discard),
                        leadingIcon = AppIcons.Close,
                        onClick = onClearCompaction,
                    )
                }
            }
        }

        // ── 尚未压缩 ─────────────────────────────────────
        else -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactionChoiceButton(
                    text = stringResource(R.string.compact_start),
                    leadingIcon = AppIcons.Collapse,
                    /*
                     * ⚠️ 这里**不要** `selected = true`。
                     *
                     * `selected` 的语义是"这个选项当前是开着的"，而这个分支的前提恰恰是
                     * **还没压缩** —— 顶着一个选中态等于告诉用户"已经压过了"。
                     * 之前它的底色是淡蓝、不扎眼；换成别的主题色之后一眼就是错的。
                     *
                     * 这一屏只有它一个按钮、下面还跟着说明，本来就是视觉重心，
                     * 不需要再借选中态来强调。
                     */
                    onSelect = onCompactWithDetail,
                )
                Spacer(Modifier.weight(1f))
                AutoCompactHint(
                    remainingTokens = autoCompactRemainingTokens,
                    thresholdReached = autoCompactThresholdReached,
                )
            }
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.compact_desc),
                style = MaterialTheme.typography.labelSmall,
                color = colors.placeholder,
            )
        }
    }
}


@Composable
internal fun CompactionChoiceButton(
    text: String,
    leadingIcon: ImageVector,
    onSelect: (CompactionDetailLevel) -> Unit,
) {
    // 压缩档位菜单开关归 Rust `chat_ui::input_panel_ui_state` 所有；布局/动画留 Compose。
    val panelUi = remember { InputPanelUiStateController() }
    DisposableEffect(panelUi) { onDispose { panelUi.close() } }
    val menuOpen = panelUi.compactionMenuOpen
    Box {
        CapsuleButton(
            text = text,
            leadingIcon = leadingIcon,
            trailingIcon = AppIcons.ChevronDown,
            onClick = { panelUi.setCompactionMenuOpen(true) },
        )
        AppMenu(
            expanded = menuOpen,
            onDismissRequest = { panelUi.setCompactionMenuOpen(false) },
            alignEnd = false,
        ) {
            CompactionDetailLevel.entries.forEach { detail ->
                AppMenuItem(
                    label = stringResource(detail.labelRes),
                ) {
                    panelUi.setCompactionMenuOpen(false)
                    onSelect(detail)
                }
            }
        }
    }
}


@Composable
internal fun AutoCompactHint(
    remainingTokens: Int?,
    thresholdReached: Boolean,
) {
    val text = when {
        remainingTokens == null -> null
        thresholdReached || remainingTokens <= 0 -> stringResource(R.string.auto_compact_threshold_reached)
        else -> stringResource(R.string.auto_compact_remaining, TokenEstimate.format(remainingTokens))
    } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = LocalChatColors.current.placeholder,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}


@Composable
internal fun ReadOnlyBox(text: String, maxHeight: androidx.compose.ui.unit.Dp) {
    val colors = LocalChatColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(panelItemShape())
            .background(colors.fieldBackground)
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.processText,
        )
    }
}


// ══════════════════════════════════════════════════════════
//  面板四：对话设置
// ══════════════════════════════════════════════════════════

/**
 * 对话设置面板：对话模式 / 系统提示词 / 采样参数。
 *
 * 参数区严格按服务端真实行为置灰（设计文档 §5.4）：
 * `temperature` 思考模式下**静默失效**，`top_p` 反而只在思考模式下生效。
 * 这两条不说明白，用户会以为参数生效了其实没有。
 */

/**
 * 对话名称输入框。
 *
 * ### 为什么要自己存一份草稿
 *
 * 不能直接把库里的标题当输入值：那个值是**异步观察**回来的
 * （抽屉改名、AI 起名都会让 Flow 重发），而流式期间会话行还会被 checkpoint
 * 反复更新 —— 直接绑库，打字打到一半就可能被旧值盖回去。
 *
 * 所以草稿留在本地、落库走防抖；顶栏与抽屉由库那边统一同步。
 *
 * [conversationId] 只当 `remember` 的 key：换会话要换一份草稿。「新对话」时是 `null`，
 * 那一份草稿跟它的待用标题一样，都挂在还没建的那个会话名下。
 */

@Composable
internal fun NameField(
    conversationId: String?,
    title: String,
    onTitleChange: (String) -> Unit,
) {
    val colors = LocalChatColors.current
    var draft by remember(conversationId) { mutableStateOf(title) }
    var focused by remember(conversationId) { mutableStateOf(false) }

    /*
     * 外部改名（抽屉 / AI 起名）时跟上，但**正在输入时不打断**。
     *
     * 刻意只把 `title` 当 key、不把 `focused` 一起放进去：失焦那一瞬间库里
     * 往往还是旧值（防抖刚落库），那时重跑会把用户刚打的字盖回去。
     */
    LaunchedEffect(title) {
        if (!focused) draft = title
    }

    // 停手 400ms 落库 —— 与「会话补充提示词」同一档。理由也一样：
    // 逐字写库会让抽屉里的排序和标题一路乱跳
    LaunchedEffect(draft) {
        if (draft == title) return@LaunchedEffect
        delay(400)
        onTitleChange(draft)
    }

    PanelSectionTitle(text = stringResource(R.string.input_conversation_name))
    Spacer(Modifier.size(8.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(panelItemShape())
            .background(colors.fieldBackground)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { inner ->
                Box {
                    if (draft.isEmpty()) {
                        Text(
                            text = stringResource(R.string.input_conversation_name_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.placeholder,
                        )
                    }
                    inner()
                }
            },
        )
    }
}
