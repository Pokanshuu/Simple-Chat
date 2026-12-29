package com.simplechat.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.simplechat.app.ui.markdown.rememberSearchTextDecoration
import com.simplechat.app.ui.theme.LocalChatColors
import com.simplechat.app.ui.theme.ProcessTextStyle

/**
 * 思考正文的统一渲染块（两条通道共用）。
 *
 * 为什么不是一个 `Text`：超长思考（几万字）塞进单个 `Text` 会
 * ①超过约 5 屏后命中测试失效（下半部分点不动），
 * ②首帧/展开时一次布局几十行乘上百段，卡顿明显。
 * 按 [textChunks] 切开后每块 ≤ [TEXT_CHUNK_MAX_CHARS]，块与块之间零间距，
 * Compose 只重排**内容变了的那一块**。
 *
 * 搜索命中（从搜索页跳进来定位思考内容）也逐块处理 ——
 * `rememberSearchTextDecoration` 自己会在没有命中时返回空 Modifier。
 */
@Composable
internal fun ProcessChunkedText(
    text: String,
    modifier: Modifier = Modifier,
) {
    // 静态文本：按内容记忆一次，滚动进出组合不会反复切。
    val chunks = remember(text) { textChunks(text) }
    ProcessTextChunks(chunks, modifier)
}

/**
 * 流式思考正文：与 [ProcessChunkedText] 同一套分块，但用增量缓存。
 *
 * 流式期间文本只追加，前面的块边界不变，[StreamingTextChunks] 只重切尾巴
 * （单次 O(一块)），不再每帧复制整段思考 —— 这是"超长思考滚动一卡一卡"
 * 的主要来源之一。
 */
@Composable
internal fun StreamingProcessText(
    text: String,
    modifier: Modifier = Modifier,
) {
    val chunker = remember { StreamingTextChunks() }
    DisposableEffect(chunker) { onDispose { chunker.close() } }
    val chunks = remember(text) { chunker.chunksOf(text) }
    ProcessTextChunks(chunks, modifier)
}

@Composable
private fun ProcessTextChunks(chunks: List<String>, modifier: Modifier) {
    val colors = LocalChatColors.current
    // 短文本（绝大多数思考）保持最朴素的单 Text，不为一堆块付编排成本。
    if (chunks.size <= 1) {
        ProcessTextLine(chunks.firstOrNull().orEmpty(), modifier)
        return
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        chunks.forEach { chunk ->
            ProcessTextLine(chunk, Modifier)
        }
    }
}

@Composable
private fun ProcessTextLine(chunk: String, modifier: Modifier) {
    val colors = LocalChatColors.current
    val (decoration, onTextLayout) = rememberSearchTextDecoration(chunk)
    Text(
        text = chunk,
        style = ProcessTextStyle,
        color = colors.processText,
        modifier = modifier.then(decoration),
        onTextLayout = onTextLayout,
    )
}
