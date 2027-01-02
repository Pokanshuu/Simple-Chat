package com.simplechat.app.ui.chat

import com.simplechat.app.ui.theme.LocalBackdropSource
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.util.lerp
import com.simplechat.app.R
import androidx.compose.foundation.shape.RoundedCornerShape
import com.simplechat.app.ui.common.surfaceShadow
import com.simplechat.app.ui.common.InputSurfaceBorderAlpha
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.theme.tokens.AppTheme
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.MotionEasing
import com.simplechat.app.ui.theme.LocalChatColors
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
    /*
     * Concise edit (修改输入) reuses the classic card geometry: same outer inset,
     * same 12dp content padding, same header/body spacing and same 32dp row.
     * Only the bottom-left action stays concise: a plain plus instead of the
     * thinking star. This removes the special-case spacing that kept making
     * concise edit look different from the (approved) classic edit layout.
     */
    val conciseEdit = gpt && editingLabel != null
    val layoutGpt = gpt && !conciseEdit
    val metrics = if (conciseEdit) ComposerStyle.SIMPLE.metrics else inputStyle.metrics
    var cardHeightPx by remember { mutableStateOf(0) }
    val occupied = text.isNotEmpty() || expanded || pendingCount > 0 || attachmentContent != null || editingLabel != null
    /*
     * Mirrors PromptComposer's "stacked" spring (same target + same spec), so the
     * concise "+" target can follow the action row as it moves from the top of the
     * card (empty) to the bottom (occupied) and stay concentric with the corner.
     */
    val attachStacked by animateFloatAsState(
        targetValue = if (occupied) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 540f),
        label = "attachStacked",
    )
    // 简洁 "+" 的圆角同圆心位移（dp）；经典风格不做位移。用实测卡片高度算实际
    // 圆角半径，避免过渡帧/字体缩放时按钮停在中间高度而偏出角圆心。
    val gptPlusShift = if (gpt && !conciseEdit) {
        if (cardHeightPx > 0) {
            gptPlusCornerShiftForHeight(
                cardHeightDp = cardHeightPx / density.density,
                inset = metrics.inset,
                vertical = metrics.vertical,
            )
        } else {
            gptPlusCornerShift(
                stacked = attachStacked,
                inset = metrics.inset,
                vertical = metrics.vertical,
                row = metrics.row,
            )
        }
    } else {
        0f to 0f
    }
    // Classic and GPT share the 28dp capsule radius. With 32dp row buttons and
    // 12dp equal inset on classic (button radius 16 + inset 12 = 28), the gear
    // and send circles are concentric with the card's bottom corners.
    val shape = RoundedCornerShape(GptComposerRadius)
    val editorMin = metrics.editorMin.dp
    val editorMax = metrics.editorMax.dp
    val toolbarHeight = metrics.row.dp
    val actions = if (gpt) GptToolbar else ToolbarAction.entries
    val inset by animateFloatAsState(if (gpt && occupied && !conciseEdit) 10f else 16f, label = "composerInset")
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
    val controls = composerView(
        hasText = text.isNotEmpty(),
        hasContent = text.isNotBlank(),
        attachments = pendingCount,
        allowed = sendAllowed,
        generating = streaming,
        recording = voiceState.active,
        voice = holdToTalkEnabled,
        expanded = expanded,
        focused = fieldFocused,
        lines = visualLines,
        thinking = thinkingEnabled,
        search = webSearchEnabled,
    )
    val showExpand = controls.offerExpand
    val holdToTalkActive = controls.offerRecord
    val stopAction = controls.primary == ComposerPrimaryAction.Stop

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
    // 语音态只是换色调，仍监听同一份面板填充（含角色下限与用户的 opacity 开关）。
    val background by animateColorAsState(
        targetValue = when {
            voiceCancelling && voiceState.holding -> MaterialTheme.colorScheme.error
            voiceState.active -> MaterialTheme.colorScheme.primary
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
    GlassForeground(InterfaceControl.INPUT, background) {
        val colors = LocalChatColors.current
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = inset.dp),
        ) {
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
                        .clip(shape)
                        .then(
                            when {
                                voiceState.active -> Modifier.background(background)
                                else -> Modifier.floatingGlassBackground(colors.card, InterfaceControl.INPUT, background, source = parent)
                            },
                        )
                        .then(
                            if (voiceState.active) Modifier
                            else Modifier.border(
                                width = 1.dp,
                                color = colors.outline.copy(
                                    alpha = colors.outline.alpha * composerReveal * InputSurfaceBorderAlpha,
                                ),
                                shape = shape,
                            ),
                        )
                        // 在 padding 之外量整张卡片高度：⊕/✕ 以实际圆角半径与卡片角同心。
                        // 只有简洁风格需要这个高度；经典风格不写状态，避免展开动画逐帧
                        // 触发无意义的整条输入栏重组（也会让展开按钮的点击更稳）。
                        .onSizeChanged {
                            if (gpt && !conciseEdit && cardHeightPx != it.height) cardHeightPx = it.height
                        },
                ) {
                    // ── 「修改输入」标题行 ─────────────────────────
                    // 标题与正文用同一条左光学基线：经典正文右移了约 4dp，
                    // 简洁正文在卡片内还有 8dp 的输入区缩进。关闭键单独收到右上角，
                    // 不再跟着正文内边距一起退到里面。
                    if (editingLabel != null) {
                        ComposerEditingHeader(
                            editingLabel = editingLabel,
                            imageMode = imageMode,
                            onCancelEdit = onCancelEdit,
                            modifier = Modifier.padding(
                                start = metrics.inset.dp + if (layoutGpt) 8.dp else 4.dp,
                                end = if (layoutGpt) 8.dp else 9.dp,
                                // 经典编辑态：标题/关闭键顶距从 12dp 收到 7dp，
                                // 抵消 26dp 关闭键内部图标/字体行盒的视觉下沉，
                                // 让墨迹顶部落在约 14dp 的光学基线上。
                                top = if (layoutGpt) metrics.vertical.dp else (metrics.vertical - 5).dp,
                            ),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = metrics.inset.dp,
                                end = metrics.inset.dp,
                                top = if (editingLabel != null) 0.dp else metrics.vertical.dp,
                                bottom = metrics.vertical.dp,
                            )
                            // 量的是内边距以内的内容高度；录音态用它顶住卡片高度（见 restingContentHeight）
                            .onSizeChanged { if (!voiceState.active) restingContentHeight = it.height },
                    ) {
                    PromptComposer(
                        style = if (conciseEdit) ComposerStyle.SIMPLE else inputStyle,
                        occupied = occupied,
                        showActions = !voiceState.active,
                        topContent = attachmentContent.takeUnless { voiceState.active },
                        editingHeader = editingLabel != null,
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
                                            // 占位居中、编辑器约束与自身行高测量统一走共享 Simple UI
                                            // 的 PromptComposerEditorDecoration（Simple 与 GPT 共用）；
                                            // App 只给文案、字体与颜色。
                                            val hint = if (text.isEmpty()) {
                                                stringResource(when {
                                                    imageMode -> R.string.image_prompt_label
                                                    holdToTalkActive -> R.string.input_hint_hold_to_talk
                                                    else -> R.string.input_hint
                                                })
                                            } else {
                                                null
                                            }
                                            PromptComposerEditorDecoration(
                                                placeholder = hint?.let { label ->
                                                    {
                                                        Text(
                                                            text = label,
                                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                                lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                                                            ),
                                                            color = colors.placeholder,
                                                        )
                                                    }
                                                },
                                            ) { inner() }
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
                                    // 编辑已发送的用户消息：经典左下保留星星；简洁沿用其
                                    // 左下加号（纯 +，32dp 行高与经典版式一致），不再换成星星。
                                    if (gpt) {
                                        AttachToolbarButton(
                                            gpt = true,
                                            attachPanelOpen = attachPanelOpen,
                                            onClick = onAttachClick,
                                            compact = true,
                                        )
                                    } else {
                                        ThinkingToggle(
                                            enabled = controls.toolsActive,
                                            expanded = thinkingPanelOpen,
                                            onClick = onOpenThinkingPanel,
                                        )
                                    }
                                }
                                val order = when {
                                    imageMode -> ImageToolbar
                                    editingUserMessage -> EditToolbar
                                    else -> actions
                                }
                                for (action in order) key(action) {
                                    when (action) {
                                        ToolbarAction.Settings -> SettingsToolbarButton(
                                            settingsPanelOpen = settingsPanelOpen,
                                            onClick = onOpenSettingsPanel,
                                        )
                                        ToolbarAction.Thinking -> ThinkingToggle(
                                            enabled = controls.toolsActive,
                                            expanded = thinkingPanelOpen,
                                            onClick = onOpenThinkingPanel,
                                        )
                                        ToolbarAction.Statistics -> ContextMeterPill(
                                            stats = contextStats,
                                            expanded = statsPanelOpen,
                                            onClick = onOpenStatsPanel,
                                        )
                                        ToolbarAction.Spacer -> Spacer(Modifier.weight(1f))
                                        // 编辑已发送用户消息时也要能挂/换附件；main cfd0aa5。
                                        ToolbarAction.Attach -> if (canShowAttachmentEntry(canAttach, editingUserMessage) || gpt) {
                                            Box(
                                                modifier = if (gpt) {
                                                    Modifier.offset {
                                                        IntOffset(
                                                            x = gptPlusShift.first.dp.roundToPx(),
                                                            y = gptPlusShift.second.dp.roundToPx(),
                                                        )
                                                    }
                                                } else Modifier,
                                            ) {
                                                AttachToolbarButton(
                                                    gpt = gpt,
                                                    attachPanelOpen = attachPanelOpen,
                                                    onClick = onAttachClick,
                                                )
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
                                    large = layoutGpt,
                                    enabled = controls.primary != ComposerPrimaryAction.Disabled,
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

/** 输入框外框圆角（经典与简洁共用 28dp 胶囊半径）。 */
private val GptComposerRadius = GptComposerRadiusDp.dp

/** AttachToolbarButton 在简洁风格下的热区边长（与 InputBarParts1 的 44dp 一致）。 */
private const val GptAttachHitSizeDp = 44
private const val GptComposerRadiusDp = 28

/**
 * 简洁输入框的 ⊕ 与外框圆角同圆心：返回 ⊕ 热区相对其原始位置的位移（dp）。
 *
 * 布局事实（InputBar / PromptComposer / AttachToolbarButton）：
 * - 卡片内容相对外框内缩 `(inset, vertical)` = (8dp, 4dp)；⊕ 的 44dp 热区是动作行第一个子项；
 * - 空态（stacked = 0）：动作行就是整块内容，热区圆心 = `(inset + 22, vertical + 22)` = (30, 26)；
 * - 叠起（stacked = 1）：动作行贴在内容底部，热区圆心 = `(inset + 22, 卡片高 - vertical - 22)`
 *   = (30, 卡片高 - 26)；
 * - 外框名义圆角 28dp，但圆角半径会被卡片高度裁半：空态卡片高 = `2 * vertical + row` = 52dp
 *   → 实际画出来的是 26dp 圆角，左端是一个半径 26dp 的半圆，圆心在 (26, 26)；
 *   叠起后卡片高 ≥ `8 + 10 + 26 + 6 + 44` = 94dp，28dp 圆角不再被裁，左下圆心在 (28, 卡片高 - 28)。
 *
 * 因此：
 * - 空态：目标 (26, 26) − 原始 (30, 26) = **(-4, 0)**；
 * - 叠起：目标 (28, 卡片高 - 28) − 原始 (30, 卡片高 - 26) = **(-2, -2)**；
 * - 中途按 `stacked` 线性插值（InputBar 里用与 PromptComposer 同参数的弹簧驱动，两处同步）。
 *
 * 注意：若只按名义 28dp 把空态 ⊕ 放到 (28, 28)，它会相对 52dp 高卡片的实际圆角圆心
 * (26, 26) 偏右/偏下各 2dp —— 所以这里以实际圆角半径为准。44dp 热区大小不变，只移动位置。
 */
internal fun gptPlusCornerShift(
    stacked: Float,
    inset: Int,
    vertical: Int,
    row: Int,
    hitSize: Int = GptAttachHitSizeDp,
    cornerRadius: Int = GptComposerRadiusDp,
): Pair<Float, Float> {
    val s = stacked.coerceIn(0f, 1f)
    val baseX = inset + hitSize / 2f
    val baseY = vertical + hitSize / 2f
    // 空态卡片只有 52dp 高，28dp 的圆角会被裁到 26dp —— 用实际半径算圆心。
    val collapsedRadius = minOf(cornerRadius.toFloat(), (vertical * 2 + row) / 2f)
    val empty = (collapsedRadius - baseX) to (collapsedRadius - baseY)
    val stackedShift = (cornerRadius - baseX) to (baseY - cornerRadius)
    return lerp(empty.first, stackedShift.first, s) to lerp(empty.second, stackedShift.second, s)
}

/**
 * Exact ⊕/✕ corner shift from the **measured** card height (dp).
 *
 * [gptPlusCornerShift] interpolates between an empty 52dp card (actual radius 26dp)
 * and a fully stacked card (28dp radius); during the spring/hight transition a card
 * can be, say, 68dp tall while `stacked` is still 0.4, which leaves the icon 1–2dp off
 * the real corner centre. The layout always pins the action row to the card bottom,
 * so the actual rounded corner radius is `r = min(cornerRadius, cardHeight / 2)` and
 * the base button centre is `(inset + hitSize/2)` from the left / `(vertical +
 * hitSize/2)` from the bottom. Moving it to the corner centre `(r, r)` therefore needs
 * exactly `dx = r - (inset + hitSize/2)` and `dy = (vertical + hitSize/2) - r`,
 * independent of the transition state. At rest this equals the old formula: 52dp
 * card → (-4, 0), ≥94dp stacked card → (-2, -2).
 */
internal fun gptPlusCornerShiftForHeight(
    cardHeightDp: Float,
    inset: Int,
    vertical: Int,
    hitSize: Int = GptAttachHitSizeDp,
    cornerRadius: Int = GptComposerRadiusDp,
): Pair<Float, Float> {
    val height = if (cardHeightDp.isFinite() && cardHeightDp > 0f) {
        cardHeightDp
    } else {
        (vertical * 2 + GptAttachHitSizeDp).toFloat()
    }
    val radius = minOf(cornerRadius.toFloat(), height / 2f)
    return (radius - (inset + hitSize / 2f)) to ((vertical + hitSize / 2f) - radius)
}
