package com.simplechat.app.ui.chat

import dev.simpleui.android.LiquidShape

import dev.simpleui.android.LiquidGrid

import com.simplechat.app.ui.theme.rememberGlassPlate
import androidx.compose.runtime.CompositionLocalProvider
import dev.simpleui.android.restingSurfaceClip
import dev.simpleui.android.controlPress
import dev.simpleui.android.controlThumb
import dev.simpleui.android.rememberLiquidControlPress
import dev.simpleui.android.styledIconAction
import com.simplechat.app.ui.theme.LocalUiStyle
import com.simplechat.app.ui.theme.UiStylePreset
import com.simplechat.app.ui.theme.LocalBackdropSource
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.simplechat.app.data.InterfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.util.lerp
import androidx.compose.ui.res.vectorResource
import com.simplechat.app.R
import com.simplechat.app.data.NativeCore
import com.simplechat.app.ui.common.simpleRowClick
import androidx.compose.foundation.shape.RoundedCornerShape
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.data.Res
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.common.PillShape
import com.simplechat.app.ui.common.ProgressRing
import com.simplechat.app.ui.theme.LocalChatColors
import dev.simpleui.android.PromptComposer
import com.simplechat.app.ui.theme.LocalInputStyle
import com.simplechat.app.ui.theme.InputStylePreset
import com.simplechat.app.ui.theme.floatingGlassBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.ui.theme.GlassForeground
import kotlin.math.ceil

/**
 * 输入区。
 *
 * 第二行布局（对齐 DeepSeek，但做了本项目自己的扩展）：
 *
 * ```
 * [ ⚙ ] [ 深度思考 ⌄ ]  ………………  [ ⊕ ] [ ↑/■ ]
 *   对话设置   思考档位+模型            附件   发送/停止
 * ```
 *
 * 两个入口都会在输入栏下方展开面板（与选图面板同一机制），输入栏随之上移。
 */
@Composable
internal fun InputBar(
    fieldState: TextFieldState,
    expanded: Boolean,
    onToggleExpanded: (() -> Unit)?,
    thinkingEnabled: Boolean,
    thinkingPanelOpen: Boolean,
    /**
     * 智能搜索是否开启。
     *
     * ✦ 是「这一轮怎么生成」的唯一入口（思考档位与联网搜索都在面板里），
     * 所以两者**任一开启**都算激活 —— 否则开了搜索、星星还是黑的，用户会以为没生效。
     */
    webSearchEnabled: Boolean = false,
    onOpenThinkingPanel: () -> Unit,
    settingsPanelOpen: Boolean,
    onOpenSettingsPanel: () -> Unit,
    streaming: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** 附件入口是否显示。关掉是为了不给"点了没反应"的控件留位置。 */
    canAttach: Boolean = true,
    /** 点 ⊕：由调用方展开附件面板（图片 / 纯文本文件）。 */
    onAttachClick: () -> Unit,
    /** 附件面板是否展开 —— 决定 ⊕ 要不要转成 ✕。 */
    attachPanelOpen: Boolean = false,
    /** 已挂上的附件数量。>0 时即使没打字也允许发送。 */
    pendingCount: Int = 0,
    /** Pending previews belong to the INPUT surface, above the stable editor slot. */
    attachmentContent: (@Composable () -> Unit)? = null,
    onTextFieldFocused: () -> Unit = {},
    /** 非空即处于编辑态（仅保存或修改并发送）：顶部显示该标题 + 取消按钮。 */
    editingLabel: String? = null,
    onCancelEdit: () -> Unit = {},
    /** 已发送用户消息的纯编辑态：右下角用对勾「保存修改」，而不是上箭头发送/触发生成。 */
    editingUserMessage: Boolean = false,
    /** 用户消息编辑器标题行的独立重发动作；右下角按钮始终只保存。 */
    onEditAndSend: (() -> Unit)? = null,
    /** 下方有面板展开时，输入栏的投影淡出（两块合看成一体）。 */
    panelExpanded: Boolean = false,
    /** 上下文占用。圆环 + 长度，点开是统计面板。 */
    contextStats: ContextStats,
    statsPanelOpen: Boolean,
    onOpenStatsPanel: () -> Unit,
    holdToTalkEnabled: Boolean = false,
    voiceState: VoiceInputState = VoiceInputState(),
    voiceLevel: () -> Float = { 0f },
    voiceSourceLabel: String = "",
    voiceCancelling: Boolean = false,
    voiceTapMode: Boolean = false,
    onVoiceHoldStart: () -> Boolean = { false },
    onVoiceHoldFinish: (Boolean) -> Unit = {},
    onVoiceSlide: (Boolean) -> Unit = {},
    onVoiceTap: () -> Unit = {},
    modifier: Modifier = Modifier,
    imageMode: Boolean = false,
    sendAllowed: Boolean = true,
    imageControls: @Composable (androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val text = fieldState.text
    val density = LocalDensity.current
    // Expanded without the IME must keep its collapse control clear of the
    // system status bar / its touch-exclusion strip; otherwise the top of the
    // card is visible but taps never reach the button.
    val statusBarGuard = WindowInsets.statusBars.getTop(density)
    val screenHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    var textLayout by remember(fieldState) { mutableStateOf<TextLayoutResult?>(null) }
    val visualLines = textLayout?.lineCount ?: 0
    val inputStyle = if (imageMode) InputStylePreset.SIMPLE else LocalInputStyle.current
    val gpt = inputStyle == InputStylePreset.CHATGPT
    val metrics = inputStyle.metrics
    val occupied = text.isNotEmpty() || expanded || pendingCount > 0 || attachmentContent != null || editingLabel != null
    val shape = RoundedCornerShape(if (gpt) LiquidShape.panel else AppTheme.tokens.shapes.container)
    val editorMin = metrics.editorMin.dp
    val editorMax = metrics.editorMax.dp
    val toolbarHeight = metrics.row.dp
    val actions = if (gpt) GptToolbar else ToolbarAction.entries
    val inset by animateFloatAsState(if (gpt && occupied) 10f else 16f, label = "composerInset")
    val expansion = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = tween(FoldAnimMs, easing = MotionEasing),
        label = "composerExpansion",
    )
    val compactMax = textLayout?.takeIf { it.lineCount >= 6 }?.let {
        with(density) { ceil(it.getLineBottom(5)).toDp().coerceIn(editorMin, editorMax) }
    } ?: editorMax
    val compactHeight = textLayout?.let {
        with(density) { it.size.height.toDp().coerceIn(editorMin, compactMax) }
    } ?: editorMin
    val focusRequester = remember { FocusRequester() }
    var fieldFocused by remember { mutableStateOf(false) }
    /*
     * 录音态输入栏要保住的高度：正常态下内容区（文本框 + 12dp + 按钮行）的实际高度。
     *
     * 语音 UI（VoiceComposer）的最小高是 70dp，和正常态的 26+12+按钮行并不总是相等 ——
     * 按住说话的那一下卡片会短一两个 dp，看起来像"陷进去"一下。这里量出来，
     * 录音态用同一个最小高度把它顶住（docs/47 §47.11）。
     */
    var restingContentHeight by remember { mutableStateOf(0) }
    val keyboard = LocalSoftwareKeyboardController.current

    /**
     * 「空框 + 有语音能力」才挂长按热区。
     *
     * 有字时长按要让位给**选词** —— 那是文本框自己的默认语义，抢掉它编辑会变得很难用。
     */
    val controls = if (NativeCore.enabled) ComposerControls(NativeCore.composerView(
        text.isNotEmpty(), text.isNotBlank(), pendingCount, sendAllowed, streaming,
        voiceState.active, holdToTalkEnabled, expanded, fieldFocused, visualLines,
        thinkingEnabled, webSearchEnabled,
    )) else null
    val showExpand = controls?.expand ?: (!voiceState.active &&
        (expanded || (text.isNotEmpty() && visualLines >= ExpandAtVisualLines)))
    val holdToTalkActive = controls?.record ?: (holdToTalkEnabled && text.isEmpty() && !expanded && !fieldFocused)
    val stopAction = controls?.stop ?: streaming

    val focusOnTap by rememberUpdatedState<() -> Unit> {
        if (!voiceState.active) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    val startVoice by rememberUpdatedState(onVoiceHoldStart)
    val finishVoice by rememberUpdatedState(onVoiceHoldFinish)
    val slideVoice by rememberUpdatedState(onVoiceSlide)
    val composerBase = floatingPanelSurface(InterfaceControl.INPUT)
    val liquid = LocalUiStyle.current == UiStylePreset.LIQUID
    // 语音态只是换色调，仍监听同一份面板填充（含角色下限与用户的 opacity 开关）。
    val voiceGlassAlpha = if (liquid) composerBase.alpha else 1f
    val background by animateColorAsState(
        targetValue = when {
            voiceCancelling && voiceState.holding -> MaterialTheme.colorScheme.error.copy(alpha = voiceGlassAlpha)
            voiceState.active -> MaterialTheme.colorScheme.primary.copy(alpha = voiceGlassAlpha)
            else -> composerBase
        },
        animationSpec = tween(if (voiceState.active) 140 else FoldAnimMs, easing = MotionEasing),
        label = "composerColor",
    )
    // Let the solid voice color start receding before the dark text and controls reappear.
    val composerReveal by animateFloatAsState(
        targetValue = if (voiceState.active) 0f else 1f,
        animationSpec = if (voiceState.active) snap() else tween(
            durationMillis = FoldAnimMs - ComposerRevealDelayMs,
            delayMillis = ComposerRevealDelayMs,
            easing = MotionEasing,
        ),
        label = "composerReveal",
    )

    // 面板展开 → 投影淡出；收起 → 淡入。否则接缝处会同时压着两条阴影。
    val shadowStrength by animateFloatAsState(
        targetValue = if (panelExpanded) 0f else 1f,
        animationSpec = tween(durationMillis = 180),
        label = "inputBarShadow",
    )

    /*
     * 进入「修改输入」时自动聚焦并**拉起输入法**（docs/47）。
     *
     * 用户点消息就是为了改字，先弹键盘、光标落在末尾，少一次点击。
     * 只调 requestFocus() 不够：它只给焦点，系统输入法不会自己出来；
     * 必须显式 show()，且等一帧让焦点真正落上去，否则 show() 会被忽略。
     *
     * 编辑**结束**（发送 / 取消 / 返回）时统一收键盘 —— 那才是"编辑消息时收起键盘"的动作，
     * 由 `ChatScreen.dismissInput()` 完成，不在这里处理。
     */
    LaunchedEffect(editingLabel) {
        if (editingLabel == null) return@LaunchedEffect
        runCatching {
            focusRequester.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
    }

    val parent = LocalBackdropSource.current
    val plate = rememberGlassPlate(background.alpha < 1f)
    GlassForeground(InterfaceControl.INPUT, background) {
        val colors = LocalChatColors.current
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = inset.dp),
        ) {
            CompositionLocalProvider(LocalBackdropSource provides (plate ?: parent)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat-composer-surface")
                        // 与菜单同一个投影族：先 shadow 再 clip，投影才不会被自家圆角裁掉。
                        // 双层（宽 + 贴边）—— 单层只有一种扩散，大面板的边缘会发虚。
                        .surfaceShadow(
                            shape = shape,
                            spec = AppTheme.tokens.shadow.panel,
                            opacity = background.alpha * shadowStrength,
                        )
                        .restingSurfaceClip(shape, background)
                        // Liquid 语音态使用主题色玻璃，沿用同一个跟手轮廓。
                        .then(
                            when {
                                voiceState.active && !liquid -> Modifier.background(background)
                                else -> Modifier.floatingGlassBackground(colors.card, InterfaceControl.INPUT, background, source = parent, plate = plate)
                            },
                        )
                        // Liquid 的输入框轮廓由 liquidSurface 自己绘制；Simple 才保留原来的静态淡描边。
                        .then(
                            if (liquid || voiceState.active) Modifier
                            else Modifier.border(
                                width = 1.dp,
                                color = colors.outline.copy(
                                    alpha = colors.outline.alpha * composerReveal * InputBorderAlpha,
                                ),
                                shape = shape,
                            ),
                        )
                        .padding(horizontal = metrics.inset.dp, vertical = metrics.vertical.dp)
                        // 量的是内边距以内的内容高度；录音态用它顶住卡片高度（见 restingContentHeight）
                        .onSizeChanged { if (!voiceState.active) restingContentHeight = it.height },
                ) {
                    // ── 「修改输入」标题行 ─────────────────────────
                    if (editingLabel != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(editingLabel, modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium, color = colors.placeholder)
                            IconCircleButton(
                                icon = AppIcons.Close,
                                contentDescription = stringResource(if (imageMode) R.string.image_exit_mode else R.string.input_cancel_edit),
                                onClick = onCancelEdit,
                                size = 26.dp,
                                iconSize = 14.dp,
                                tint = colors.processText,
                            )
                        }
                    }

                    PromptComposer(
                        style = inputStyle,
                        occupied = occupied,
                        showActions = !voiceState.active,
                        topContent = attachmentContent.takeUnless { voiceState.active },
                        editor = {
                            Box(Modifier.fillMaxWidth()) {
                                if (voiceState.active) {
                                    /*
                                     * 用正常态量到的高度当最小高：语音 UI 的中心内容对齐，
                                     * 卡片高度和平时一致，按住说话不会"缩一下"（docs/47 §47.11）。
                                     */
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (restingContentHeight > 0) {
                                                    Modifier.heightIn(min = with(density) { restingContentHeight.toDp() })
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        VoiceComposer(voiceState, voiceLevel, voiceCancelling, voiceTapMode, onVoiceTap)
                                    }
                                } else {
                                    val startLabel = stringResource(R.string.voice_tap_to_start)
                                    BasicTextField(
                                        state = fieldState,
                                        onTextLayout = { textLayout = it() },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .layout { measurable, constraints ->
                                                // Measure the viewport without recomposing the editor or toolbar each frame.
                                                val available = if (constraints.hasBoundedHeight) constraints.maxHeight else screenHeight.roundToPx()
                                                val collapsedMax = compactMax.roundToPx().coerceAtMost(available)
                                                val collapsedMin = editorMin.roundToPx().coerceAtMost(collapsedMax)
                                                val expandedHeight = maxOf(
                                                    compactHeight.roundToPx(),
                                                    available - 20.dp.roundToPx() - statusBarGuard - 24.dp.roundToPx(),
                                                )
                                                    .coerceAtMost(available)
                                                val fraction = expansion.value
                                                val placeable = measurable.measure(constraints.copy(
                                                    minHeight = lerp(collapsedMin, expandedHeight, fraction),
                                                    maxHeight = lerp(collapsedMax, expandedHeight, fraction),
                                                ))
                                                layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
                                            }
                                            .graphicsLayer { alpha = composerReveal }
                                            .focusRequester(focusRequester)
                                            .onFocusChanged {
                                                fieldFocused = it.isFocused
                                                if (it.isFocused) onTextFieldFocused()
                                            }
                                            .then(if (holdToTalkActive) Modifier.semantics {
                                                customActions = listOf(CustomAccessibilityAction("$startLabel · $voiceSourceLabel") {
                                                    onVoiceTap()
                                                    true
                                                })
                                            } else Modifier),
                                        textStyle = LocalTextStyle.current.merge(
                                            MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        decorator = { inner ->
                                            // GPT 空态与左右操作按钮共用一条中心线。bodyLarge 的
                                            // 28sp 行高盒里，字形贴在行盒上沿、额外行距留在下方，
                                            // 直接顶对齐进 26dp 编辑器会让占位肉眼偏上约 3–4dp。
                                            // 因此只有「GPT 且尚未被内容占用」时，把占位改回自然
                                            // 行高、放进一个不向下传递 minHeight 的盒子里垂直居中；
                                            // 外层 Box 仍然撑住编辑器，inner() 的位置/宽度不变。
                                            // 一旦开始输入、展开、带附件或进入编辑态，立即回到原来的
                                            // 顶对齐分支，多行与 Simple 布局均不受影响。
                                            val centeredGptEmpty = gpt && !occupied
                                            Box(
                                                Modifier.fillMaxWidth(),
                                                propagateMinConstraints = true,
                                                contentAlignment = if (centeredGptEmpty) Alignment.CenterStart else Alignment.TopStart,
                                            ) {
                                                if (text.isEmpty()) {
                                                    val hint = stringResource(when {
                                                        imageMode -> R.string.image_prompt_label
                                                        holdToTalkActive -> R.string.input_hint_hold_to_talk
                                                        else -> R.string.input_hint
                                                    })
                                                    if (centeredGptEmpty) {
                                                        // 该 Box 继承编辑器的 minHeight，但不向 Text 传递；
                                                        // 自然行高的占位在盒内居中后，字形光学中心与按钮中心重合。
                                                        Box(
                                                            Modifier.fillMaxWidth(),
                                                            contentAlignment = Alignment.CenterStart,
                                                        ) {
                                                            Text(
                                                                text = hint,
                                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                                    lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                                                                ),
                                                                color = colors.placeholder,
                                                            )
                                                        }
                                                    } else {
                                                        Text(
                                                            text = hint,
                                                            style = MaterialTheme.typography.bodyLarge,
                                                            color = colors.placeholder,
                                                        )
                                                    }
                                                }
                                                inner()
                                            }
                                        },
                                    )
                                }

                                // Overlay above the text. This control never changes the wrapping width or
                                // takes keyboard focus away from the text field.
                                if (showExpand && onToggleExpanded != null) {
                                    IconCircleButton(
                                        icon = if (expanded) AppIcons.CollapseComposer else AppIcons.ExpandComposer,
                                        contentDescription = stringResource(if (expanded) R.string.composer_collapse else R.string.composer_expand),
                                        onClick = onToggleExpanded,
                                        modifier = Modifier.align(Alignment.TopEnd)
                                            .focusProperties { canFocus = false }
                                            .graphicsLayer { alpha = composerReveal },
                                        size = 28.dp,
                                        iconSize = 16.dp,
                                        background = colors.card.copy(alpha = 0.8f),
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                    )
                                }

                                // Keep this touch target above both states so an empty-field hold never
                                // reaches the text field's selection or paste gesture detector.
                                if (holdToTalkActive && !voiceTapMode) {
                                    Box(
                                        Modifier.matchParentSize().holdToSpeak(
                                            onTap = { focusOnTap() },
                                            start = { startVoice() },
                                            finish = { finishVoice(it) },
                                            onSlide = { slideVoice(it) },
                                        ),
                                    )
                                }
                            }
                        },
                        actions = {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = toolbarHeight).graphicsLayer {
                                    alpha = composerReveal
                                    translationY = 4.dp.toPx() * (1f - composerReveal)
                                },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (imageMode) {
                                    Row(
                                        Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) { imageControls?.invoke(this) }
                                } else if (editingUserMessage) {
                                    // 编辑已发送的用户消息：左下保留星星菜单，隐藏设置 / 上下文 / 附件；
                                    // 右侧是「仅保存」胶囊 + 无文字发送箭头（重发），与 main 的编辑布局一致。
                                    ThinkingToggle(
                                        enabled = controls?.tools ?: (thinkingEnabled || webSearchEnabled),
                                        expanded = thinkingPanelOpen,
                                        onClick = onOpenThinkingPanel,
                                    )
                                }
                                val order = when {
                                    imageMode -> ImageToolbar
                                    editingUserMessage -> EditToolbar
                                    else -> actions
                                }
                                for (action in order) key(action) {
                                    when (action) {
                                        ToolbarAction.Settings -> IconCircleButton(
                                            icon = ImageVector.vectorResource(R.drawable.ic_lucide_settings),
                                            contentDescription = stringResource(R.string.input_settings),
                                            onClick = onOpenSettingsPanel,
                                            size = RowButtonSize,
                                            iconSize = LiquidGrid.inlineIcon,
                                            background = if (settingsPanelOpen) colors.capsuleSelected else null,
                                            tint = if (settingsPanelOpen) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                // 未激活也画**黑**（原来是灰的）—— 与 ⊕ / 发送键统一，对齐官方
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            /*
                                             * 描边**常驻**，激活时换成品牌色。
                                             *
                                             * 官方那套激活样式是「淡底 + 同色描边 + 同色内容」；
                                             * 原来激活态把描边去掉只铺底，在并排的几个按钮里会显得"矮一层"。
                                             */
                                            outlined = true,
                                            outlineColor = if (settingsPanelOpen) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                null
                                            },
                                        )
                                        ToolbarAction.Thinking -> ThinkingToggle(
                                            enabled = controls?.tools ?: (thinkingEnabled || webSearchEnabled),
                                            expanded = thinkingPanelOpen,
                                            onClick = onOpenThinkingPanel,
                                        )
                                        ToolbarAction.Statistics -> ContextMeterPill(
                                            stats = contextStats,
                                            expanded = statsPanelOpen,
                                            onClick = onOpenStatsPanel,
                                        )
                                        ToolbarAction.Spacer -> Spacer(Modifier.weight(1f))
                                        ToolbarAction.Attach -> if (!editingUserMessage && (canAttach || gpt)) {
                                            val spin by animateFloatAsState(
                                                targetValue = if (attachPanelOpen) 45f else 0f,
                                                animationSpec = tween(200, easing = MotionEasing),
                                                label = "attachSpin",
                                            )
                                            val icon = ImageVector.vectorResource(if (gpt) R.drawable.ic_lucide_plus else R.drawable.ic_lucide_circle_plus)
                                            val label = stringResource(when {
                                                attachPanelOpen -> R.string.input_attach_collapse
                                                gpt -> R.string.input_tools
                                                else -> R.string.input_attach_add
                                            })
                                            Box(
                                                Modifier.size(if (gpt) 44.dp else RowButtonSize).styledIconAction(
                                                    Color.Transparent,
                                                    LocalBackdropSource.current?.scene,
                                                    glassOnPress = true,
                                                    onClick = onAttachClick,
                                                ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(icon, label, Modifier.size(24.dp).rotate(spin),
                                                    tint = MaterialTheme.colorScheme.onSurface)
                                            }
                                        }
                                    }
                                }

                                if (editingUserMessage) {
                                    CapsuleButton(
                                        text = stringResource(R.string.msg_edit_save_only),
                                        leadingIcon = AppIcons.Check,
                                        onClick = onSend,
                                    )
                                }

                                SendButton(
                                    streaming = stopAction,
                                    large = gpt,
                                    enabled = controls?.enabled ?: (streaming || (sendAllowed && (text.isNotBlank() || pendingCount > 0))),
                                    imageMode = imageMode,
                                    editAndSend = editingUserMessage,
                                    onClick = {
                                        when {
                                            stopAction -> onStop()
                                            editingUserMessage -> onEditAndSend?.invoke()
                                            else -> onSend()
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

// The primary action stays at the end in both layouts.
private enum class ToolbarAction { Settings, Thinking, Statistics, Spacer, Attach }
private val GptToolbar = listOf(ToolbarAction.Attach, ToolbarAction.Spacer)
private val ImageToolbar = listOf(ToolbarAction.Attach)
/** 编辑用户消息：左星标 + 弹性空隙 + 仅保存 + 重发箭头，不再显示设置 / 上下文 / 附件。 */
private val EditToolbar = listOf(ToolbarAction.Spacer)

private const val ComposerRevealDelayMs = 40

/** 输入框描边比全局 outline 再淡 40%：加了柔和大投影后，1px 实线会显得抢。 */
private const val InputBorderAlpha = 0.60f
private const val ExpandAtVisualLines = 4

/** 输入栏第二行的统一控件高度。 */
private val RowButtonSize = LiquidGrid.inlineSurface

/**
 * 思考档位入口。
 *
 * 只留**图标 + 箭头**，不带文字 —— 输入栏第二行本来就窄，
 * 图标（Bubble/Brain）已足够表意，箭头单独承担"可展开"的提示。
 *
 * [enabled] 表示思考已开启；[expanded] 表示面板正在展开 ——
 * 两者独立，因为「面板打开」和「思考已开启」是两件事。
 */
@Composable
private fun ThinkingToggle(
    enabled: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    // 未开启也画**黑**（原来是灰的），与 ⊕ / 发送键统一
    val content = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .controlPress(glassPress)
            .then(
                if (glassPress != null) {
                    // Liquid：静息只画选中 tint；按下才由这一颗 thumb 瞬时变成玻璃，不贴静态描边。
                    Modifier.controlThumb(if (enabled) colors.capsuleSelected else Color.Transparent, scene, glassPress)
                } else {
                    /*
                     * Simple 保持不变：开启态保留品牌色描边，用「淡底 + 同色描边 + 同色内容」。
                     */
                    Modifier.clip(PillShape)
                        .background(if (enabled) colors.capsuleSelected else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (enabled) MaterialTheme.colorScheme.primary else colors.outline,
                            shape = PillShape,
                        )
                },
            )
            .simpleRowClick(content, onClick)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_sparkles),
            contentDescription = stringResource(R.string.input_thinking),
            tint = content,
            modifier = Modifier.size(17.dp),
        )
        Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_lucide_chevron_down),
            contentDescription = null,
            tint = content,
            // 展开时箭头翻转，给出明确的方向反馈
            modifier = Modifier
                .size(14.dp)
                .rotate(if (expanded) 180f else 0f),
        )
    }
}

/**
 * 智能搜索入口。
 *
 * 与 [ThinkingToggle] 同一套视觉（同高、同圆角、同激活样式），
 * 但**没有箭头**：它是个开关，不是面板入口 —— 点了就开/关，没有下一层。
 *
 * Simple 的开启态用「淡底 + 品牌色描边 + 品牌色图标」，与旁边的思考档位一致；
 * 关闭态用描边 + 黑色图标，与 ⊕ / 发送键一致。Liquid 静息只保留选中 tint，
 * 按下时才由 controlThumb 转成玻璃，不叠固定描边。
 */
@Composable
private fun WebSearchToggle(enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    val content = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    val label = stringResource(R.string.web_search)

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .controlPress(glassPress)
            .then(
                if (glassPress != null) {
                    Modifier.controlThumb(if (enabled) colors.capsuleSelected else Color.Transparent, scene, glassPress)
                } else {
                    Modifier.clip(PillShape)
                        .background(if (enabled) colors.capsuleSelected else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (enabled) MaterialTheme.colorScheme.primary else colors.outline,
                            shape = PillShape,
                        )
                },
            )
            .simpleRowClick(content, onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
                stateDescription = if (enabled) {
                    Res.get(R.string.web_search_on)
                } else {
                    Res.get(R.string.web_search_off)
                }
            }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = AppIcons.Globe,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(17.dp),
        )
    }
}

/**
 * 上下文占用入口：圆环 + 长度（如 `12k`）。
 *
 * 颜色按占用分三档，让"该压缩了"在**不点开面板**的情况下也看得见：
 * 常规 / 接近阈值（≥70%）/ 逼近上限（≥90%）。
 *
 * 压缩生效时环上会出现一个品牌色的小标，提示"发出去的和本地看到的不一样"。
 */
@Composable
private fun ContextMeterPill(
    stats: ContextStats,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val glassPress = rememberLiquidControlPress()
    val scene = LocalBackdropSource.current?.scene
    val accent = when {
        stats.ratio >= stats.dangerRatio -> colors.danger
        stats.ratio >= stats.warningRatio -> colors.warning
        else -> MaterialTheme.colorScheme.primary
    }
    val content = when {
        expanded -> MaterialTheme.colorScheme.primary
        // 接近阈值 / 逼近上限：数字跟着变色。这个信号只留在环上太容易被忽略
        stats.ratio >= stats.warningRatio -> accent
        // 常规态也画**黑**（原来是灰的），与旁边几个按钮统一
        else -> MaterialTheme.colorScheme.onSurface
    }
    val contextUsageLabel = stringResource(R.string.stats_context_usage)

    Row(
        modifier = Modifier
            .height(RowButtonSize)
            .controlPress(glassPress)
            .then(
                if (glassPress != null) {
                    Modifier.controlThumb(if (expanded) colors.capsuleSelected else Color.Transparent, scene, glassPress)
                } else {
                    // Simple：展开时描边换成品牌色（与 ⚙ / ✧ 同一套激活样式）。
                    Modifier.clip(PillShape)
                        .background(if (expanded) colors.capsuleSelected else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (expanded) MaterialTheme.colorScheme.primary else colors.outline,
                            shape = PillShape,
                        )
                },
            )
            .simpleRowClick(content, onClick)
            .semantics {
                contentDescription = contextUsageLabel
                role = Role.Button
            }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ProgressRing(
            progress = stats.ratio,
            color = accent,
            trackColor = colors.outline,
            size = 15.dp,
            strokeWidth = 2.dp,
        )
        Text(
            text = TokenEstimate.format(stats.usedTokens),
            style = MaterialTheme.typography.labelMedium,
            color = content,
        )
        if (stats.hasCompaction) {
            // 一个极小的小圆点：说明"上下文已被压缩过"
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

/**
 * 发送按钮。三态：
 * - 空闲且无内容：浅灰，不可点
 * - 有内容：品牌蓝实心，向上箭头
 * - 流式中：品牌蓝实心，停止方块
 */
@Composable
private fun SendButton(
    streaming: Boolean,
    large: Boolean,
    imageMode: Boolean,
    editAndSend: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalChatColors.current
    val background = if (enabled) MaterialTheme.colorScheme.primary else colors.fieldBackground
    val content = if (enabled) Color.White else colors.placeholder

    Box(
        modifier = Modifier
            .size(if (large) LiquidGrid.compactSurface else RowButtonSize)
            .styledIconAction(background, LocalBackdropSource.current?.scene,
                enabled = enabled, glassOnPress = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (streaming) AppIcons.Stop else ImageVector.vectorResource(R.drawable.ic_lucide_arrow_up),
            contentDescription = stringResource(when {
                streaming -> R.string.input_stop
                imageMode -> R.string.image_generate_action
                editAndSend -> R.string.msg_edit_and_send
                else -> R.string.input_send
            }),
            tint = content,
            modifier = Modifier.size(if (streaming) 16.dp else 19.dp),
        )
    }
}

/** 无背景的圆形图标按钮，48dp 触控目标。等价于 [IconCircleButton] 的大尺寸预设。 */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    modifier: Modifier = Modifier,
) {
    IconCircleButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        size = 48.dp,
        iconSize = 24.dp,
        tint = tint,
    )
}

/** Matches android-bridge.composerView; no JNI allocation on each keystroke. */
@JvmInline
private value class ComposerControls(val bits: Int) {
    val enabled get() = bits and 3 != 0
    val stop get() = bits and 2 != 0
    val expand get() = bits and 4 != 0
    val record get() = bits and 8 != 0
    val tools get() = bits and 16 != 0
}
