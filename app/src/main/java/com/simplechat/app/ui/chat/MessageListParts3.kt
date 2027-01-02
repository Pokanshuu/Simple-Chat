package com.simplechat.app.ui.chat

import android.content.res.Configuration

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Rect
import com.simplechat.app.ui.markdown.LocalSearchViewport
import com.simplechat.app.ui.markdown.SearchViewport
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.ripple
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.simplechat.app.R
import com.simplechat.app.data.Attachment
import com.simplechat.app.data.ThinkingDisplaySettings
import com.simplechat.app.data.ThinkingDuring
import com.simplechat.app.data.resolveThinkingExpanded
import com.simplechat.app.data.TokenEstimate
import com.simplechat.app.ui.common.ReadAloudEnabled
import com.simplechat.app.ui.common.RowMenuStateController
import com.simplechat.app.ui.common.FoldAnimMs
import com.simplechat.app.ui.common.BubbleShapeOut
import com.simplechat.app.ui.common.AppIcons
import com.simplechat.app.ui.common.AppMenu
import com.simplechat.app.ui.common.AppMenuDivider
import com.simplechat.app.ui.common.AppMenuItem
import com.simplechat.app.ui.common.CapsuleButton
import com.simplechat.app.ui.common.CopyIconButton
import com.simplechat.app.ui.common.IconCircleButton
import com.simplechat.app.ui.common.SoftShape
import com.simplechat.app.ui.markdown.MarkdownText
import com.simplechat.app.ui.markdown.LocalCitationClick
import com.simplechat.app.ui.markdown.MarkdownWithMath
import com.simplechat.app.ui.markdown.SearchHighlightHost
import com.simplechat.app.ui.markdown.LocalSearchHighlight
import com.simplechat.app.ui.markdown.rememberSearchTextDecoration
import com.simplechat.app.ui.theme.ChatColors
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.userBubbleBackground
import com.simplechat.app.ui.theme.floatingPanelSurface
import com.simplechat.app.data.InterfaceControl
import com.simplechat.app.ui.theme.glassContrastForeground
import com.simplechat.app.ui.theme.LocalAssistantFontFamily
import com.simplechat.app.ui.theme.LocalUserFontFamily
import com.simplechat.app.ui.theme.LocalTypographySettings
import com.simplechat.app.ui.theme.LocalTypographyFonts
import com.simplechat.app.ui.theme.LocalTypographyTextColor
import com.simplechat.app.ui.theme.TypographyCategory
import com.simplechat.app.data.FontSlot
import com.simplechat.app.ui.common.PillShape
import androidx.compose.animation.animateContentSize
import com.simplechat.app.ui.common.MotionEasing
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.compose.foundation.lazy.items


@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AssistantBlock(
    message: UiMessage,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    /** 「选择文本」态：正文外包一层 `SelectionContainer`（见 `MessageRow`）。 */
    selecting: Boolean = false,
    selectionState: SelectionState = remember { SelectionState() },
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onDoubleClick: (() -> Unit)? = null,
    onOpenImage: (Attachment) -> Unit = {},
    onRetry: () -> Unit = {},
    onStopImage: () -> Unit = {},
    onChooseModel: (() -> Unit)? = null,
    onRetryWithoutAttachmentsAndTools: (() -> Unit)? = null,
    menu: @Composable () -> Unit = {},
    pressListener: Modifier = Modifier,
    /** Parent-provided interaction source so it can also drive the row-wide hover. */
    interactionSource: MutableInteractionSource? = null,
    /**
     * false = parent draws one row-wide hover; suppress this block's own
     * ripple / pressed background so long-press never shows two hover layers.
     */
    pressFeedback: Boolean = true,
    /**
     * 用户展开 / 收起思考面板时调用 —— 原样转达给 `ChatScreen`（见 `MessageList` 的同名参数）。
     */
    onFoldToggle: () -> Unit = {},
    /** 思考过程展示策略；见 `MessageList` 的同名参数。 */
    thinkingDisplay: ThinkingDisplaySettings = ThinkingDisplaySettings(),
    /** 逐条手动展开状态；见 `MessageList` 的同名参数。 */
    thinkingOverrides: Map<String, Boolean> = emptyMap(),
    /** 写回某条消息的手动展开状态；见 `MessageList` 的同名参数。 */
    onSetThinkingExpanded: (String, Boolean) -> Unit = { _, _ -> },
    onThinkingPanelBounds: ((Rect) -> Unit)? = null,
    loadingLabel: String? = null,
    loadingWordsUseThemeColor: Boolean = true,
    reasoningSearchRequest: Long? = null,
) {
    /*
     * 展开状态 = 手动覆盖优先，否则跟随全局策略（docs/42 §52.5.3）。
     *
     * 状态放在 ViewModel 的覆盖表里而不是 `remember`：LazyColumn 的条目离开组合即销毁，
     * `remember` 会让"滑走再滑回"丢掉用户刚点的展开态。
     *
     * 生成中 / 收口后的默认值由策略算：`reasoningStreaming` 一翻转，派生值自动重算，
     * `ProcessPanel` / `TimelinePanel` 的 `animateContentSize` 就会在那 220ms 里收起或展开 ——
     * 与"正文出现 = 思考结束"的产品语义同一帧发生，不需要额外的定时器。
     */
    val reasoningExpanded = resolveThinkingExpanded(
        override = thinkingOverrides[message.id],
        reasoningStreaming = message.reasoningStreaming,
        policy = thinkingDisplay,
    )
    LaunchedEffect(reasoningSearchRequest) {
        if (reasoningSearchRequest != null) onSetThinkingExpanded(message.id, true)
    }
    val hasReasoning = message.hasReasoning
    // 只在等待中的消息首次收到思考文本时渐入，已载入的历史消息直接显示。
    val reasoningVisibility = remember(message.id) { MutableTransitionState(hasReasoning) }
    reasoningVisibility.targetState = hasReasoning

    /*
     * 扩展通道的回复带**内容块时间线**，渲染成「思考 / 搜索 / 浏览 / 正文」的交错结构；
     * OpenAI 通道与老数据的 `timeline` 为空，继续走原来的「思考栏 + 正文」。
     *
     * 两条路并存而不是二选一替换：老会话还得能看，而 OpenAI 通道本来就产不出
     * 搜索块 —— 强行统一只会让老消息丢内容。
     */
    // 思考面板的窗口坐标；由 MessageList 只对第一条可见消息上报（顶部吸附遮罩用）
    val thinkingBoundsModifier = if (onThinkingPanelBounds != null) {
        Modifier.onGloballyPositioned { coords ->
            /*
             * 不能用 boundsInWindow()：它会被父级裁剪 —— 思考面板比视口高时，
             * 拿到的 top 会一直卡在视口顶（永远"没滚出去"），bottom 卡在视口底
             * （永远"还有内容"）。用未裁剪的 positionInWindow + size 才是面板真实范围。
             */
            val top = coords.positionInWindow().y
            onThinkingPanelBounds(
                androidx.compose.ui.geometry.Rect(
                    left = 0f,
                    top = top,
                    right = 1f,
                    bottom = top + coords.size.height,
                ),
            )
        }
    } else {
        Modifier
    }
    val timeline = remember(message.timeline, message.streaming) {
        if (message.timeline.isEmpty()) {
            null
        } else {
            buildTimelineView(message.timeline, message.streaming)
        }
    }
    /** 当前打开的来源列表；null 表示不显示弹窗。 */
    var sourceSheet by remember { mutableStateOf<List<SourceRef>?>(null) }

    /*
     * 正文：扩展通道走时间线推出来的那份（含引用角标），其余直接就是 `content`。
     * 角标占位换真链接这一步很便宜（纯字符串替换），但**不能省** ——
     * 没换的话点角标会去打不开的 `#cite-N`。
     */
    val answer = if (timeline == null || message.imageGeneration || !timeline.hasAnswer) {
        message.content
    } else {
        remember(timeline) { resolveCitationLinks(timeline.answer, timeline.sources) }
    }

    /*
     * ⚠️ 同样**不能用 `clip`** —— 见 `UserBubble` 上方与设计文档 §31。
     * AI 回复也可能很长，一层带裁剪的图形层同样会让下半部分点不动。
     * 按压反馈改用「按下时给同形状的背景上色」，不产生图形层。
     */
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    /*
     * 普通长度 AI 回复恢复 Material 水波纹；超长正文才退回无 clip 的按下底色，
     * 避免裁剪图形层让长回复下半部失去命中（与 UserBubble 同一判据）。
     */
    val rippleEnabled = pressFeedback && interactive && message.content.length <= RIPPLE_SAFE_CHARS
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                if (pressFeedback && pressed && !rippleEnabled) LocalChatColors.current.fieldBackground else Color.Transparent,
                SoftShape,
            )
            .then(if (rippleEnabled) Modifier.clip(SoftShape) else Modifier)
            .then(pressListener)
            .combinedClickable(
                interactionSource = interaction,
                indication = if (rippleEnabled) ripple() else null,
                enabled = interactive,
                onClick = onClick,
                onLongClick = onLongClick,
                onDoubleClick = onDoubleClick,
            )
            .padding(2.dp),
    ) {
        if (!message.imageGeneration && message.attachments.isNotEmpty()) {
            MessageAttachments(message.attachments, onOpenImage)
            Spacer(Modifier.size(MessageGap))
        }

        val reasoningHighlight = LocalSearchHighlight.current.takeIf { reasoningSearchRequest != null }
        CompositionLocalProvider(LocalSearchHighlight provides reasoningHighlight) {
            if (timeline != null) {
                if (timeline.hasSteps) {
                    TimelinePanel(
                        modifier = thinkingBoundsModifier,
                        view = timeline,
                        hasGeneratedImage = message.imageGeneration && message.status == MessageStatus.DONE &&
                            message.attachments.any { it.isImage },
                        streaming = message.streaming,
                        expanded = reasoningExpanded,
                        onToggleExpand = {
                            onSetThinkingExpanded(message.id, !reasoningExpanded)
                            onFoldToggle()
                        },
                        toggleEnabled = interactive,
                        duringFull = thinkingDisplay.effectiveDuring() == ThinkingDuring.FULL,
                        onOpenSources = { sourceSheet = it },
                    )
                    Spacer(Modifier.size(MessageGap))
                }
            } else {
                AnimatedVisibility(
                    visibleState = reasoningVisibility,
                    enter = fadeIn(tween(FoldAnimMs, easing = MotionEasing)),
                    exit = ExitTransition.None,
                ) {
                    Column {
                        ProcessPanel(
                        modifier = thinkingBoundsModifier,
                            reasoning = message.reasoning.orEmpty(),
                            reasoningStreaming = message.reasoningStreaming,
                            reasoningSeconds = message.reasoningSeconds,
                            expanded = reasoningExpanded,
                            toggleEnabled = interactive,
                            // 点开后先停跟底，避免展开的内容把标题推到屏幕外。
                            onToggleExpand = {
                                onSetThinkingExpanded(message.id, !reasoningExpanded)
                                onFoldToggle()
                            },
                        )
                        Spacer(Modifier.size(MessageGap))
                    }
                }
            }
        }

        if (message.imageGeneration) {
            GeneratedImageContent(
                attachment = message.attachments.firstOrNull { it.isImage },
                requestedRatio = message.imageRequest?.previewAspectRatio(),
                stopped = message.status == MessageStatus.STOPPED,
                failed = message.status == MessageStatus.ERROR,
                onStop = onStopImage,
                onRetry = onRetry,
                onOpen = onOpenImage,
            )
            Spacer(Modifier.size(MessageGap))
        }

        /*
         * 正文走 Markdown，**流式期间也是实时 Markdown**（不是纯文本降级）——
         * 两阶段渲染会让定稿那一刻整段重排，版式跳得很难看。
         *
         * 流式的开销靠两道闸压住：上游按固定节奏采样（见 `MarkdownText`），
         * 下游逐块渲染、只有尾块重解析（见 `MarkdownTextBlocks`）。
         */
        /*
         * 点正文角标：按 URL 对回来源表，打开只含这一条的来源弹窗，
         * 不再直接跳浏览器 —— 先让用户看清是哪个网页、讲了什么，再决定要不要去。
         */
        val sources = timeline?.sources.orEmpty()
        val onCitationClick: ((String) -> Unit)? = remember(sources) {
            if (sources.isEmpty()) {
                null
            } else {
                { url -> sources.firstOrNull { it.url == url || escapeHref(it.url) == url }?.let { sourceSheet = listOf(it) } }
            }
        }
        val answerHighlight = LocalSearchHighlight.current.takeIf { reasoningSearchRequest == null }
        // Tool calls can leave a short preamble/process text before the final answer.
        // Fade the answer in only when it first becomes available; historical replies start visible.
        val answerVisibility = remember(message.id) { MutableTransitionState(answer.isNotBlank()) }
        answerVisibility.targetState = answer.isNotBlank()
        /*
         * 加载词与正文共用同一块布局槽位，而不是在内容上方另占一行：
         * 首字到达后加载词原地淡出、正文原地淡入；否则加载词退出动画结束时
         * 那一行高度突然消失，会把已经显示的正文整体往上顶。
         */
        Box(Modifier.fillMaxWidth()) {
            androidx.compose.animation.AnimatedVisibility(
                visibleState = answerVisibility,
                enter = fadeIn(tween(220, delayMillis = 90, easing = MotionEasing)),
                exit = fadeOut(tween(120, easing = MotionEasing)),
            ) {
                SelectableText(selecting, selectionState) {
                    CompositionLocalProvider(LocalCitationClick provides onCitationClick, LocalSearchHighlight provides answerHighlight) {
                        if (answer.length > LARGE_MESSAGE_CHARS) {
                            LargeMessageBody(answer, LocalAssistantFontFamily.current)
                        } else {
                            MarkdownWithMath(content = answer, streaming = message.streaming)
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = message.streaming && answer.isBlank() && !message.imageGeneration,
                enter = fadeIn(tween(120, easing = MotionEasing)),
                exit = fadeOut(tween(90, easing = MotionEasing)),
            ) {
                WaitingIndicator(loadingLabel, useThemeColor = loadingWordsUseThemeColor)
            }
        }

        // On a live reply, grow the footer into place instead of adding its whole
        // height in one frame while the list is following the bottom.
        val sourcesVisibility = remember(message.id) { MutableTransitionState(sources.isNotEmpty()) }
        sourcesVisibility.targetState = sources.isNotEmpty()
        AnimatedVisibility(
            visibleState = sourcesVisibility,
            enter = expandVertically(tween(180, easing = MotionEasing), expandFrom = Alignment.Top) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(140, easing = MotionEasing), shrinkTowards = Alignment.Top) + fadeOut(tween(100)),
        ) {
            val visibleSources = remember { mutableStateOf(sources) }
            SideEffect { if (sources.isNotEmpty()) visibleSources.value = sources }
            SourcesStrip(
                sources = sources.ifEmpty { visibleSources.value },
                onOpenSources = { sourceSheet = it },
                modifier = Modifier.padding(top = 10.dp),
            )
        }

        sourceSheet?.let { sources ->
            SourceSheet(sources = sources, onDismiss = { sourceSheet = null })
        }

        if (!message.imageGeneration && message.imageRequest != null && message.status == MessageStatus.DONE) {
            Spacer(Modifier.size(8.dp))
            CapsuleButton(text = stringResource(R.string.image_generate_direct), onClick = onRetry, leadingIcon = AppIcons.ImageEdit)
        }

        message.errorMessage?.let { error ->
            val contentRisk = com.simplechat.app.net.providerHintRes(error) == R.string.error_provider_content_risk
            val context = LocalContext.current
            val fileServiceMismatch = !message.imageGeneration && remember(context, error) {
                // 错误正文已本地化并持久化，切换语言后仍要能识别旧错误。
                listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH).any { locale ->
                    val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
                    error == context.createConfigurationContext(config).getString(R.string.service_file_endpoint_mismatch)
                }
            }
            Spacer(Modifier.size(8.dp))
            Text(text = error, style = MaterialTheme.typography.labelMedium, color = LocalChatColors.current.danger)
            Spacer(Modifier.size(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (contentRisk && onRetryWithoutAttachmentsAndTools != null) {
                    CapsuleButton(
                        text = stringResource(R.string.error_retry_without_attachments_tools),
                        onClick = onRetryWithoutAttachmentsAndTools,
                    )
                } else if (!contentRisk && onChooseModel != null) {
                    CapsuleButton(text = stringResource(R.string.error_choose_model), onClick = onChooseModel)
                }
                if (!contentRisk && !message.imageGeneration) CapsuleButton(
                    text = stringResource(R.string.action_retry),
                    onClick = onRetry,
                    leadingIcon = AppIcons.Refresh,
                )
                if (fileServiceMismatch && onRetryWithoutAttachmentsAndTools != null) {
                    CapsuleButton(
                        text = stringResource(R.string.error_retry_without_attachments_tools),
                        onClick = onRetryWithoutAttachmentsAndTools,
                    )
                }
            }
        }

        menu()
    }
}
