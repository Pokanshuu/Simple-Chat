package com.simplechat.app.ui.chat

import com.simplechat.app.data.apiProfileJson
import com.simplechat.app.net.ReplyBlocks
import com.simplechat.app.ui.markdown.ContentSegment
import com.simplechat.app.ui.markdown.normalizeListIndent
import com.simplechat.app.ui.markdown.splitMarkdownBlocks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

internal data class ShareImageText(val text: String, val reasoning: Boolean = false)

/**
 * Use one reasoning source; the legacy field often contains the same text as
 * the timeline. The grouping rules live in pure Kotlin [shareRenderPlan]
 * (formerly Rust `chat_ui::share_render`); the request/response wire shape and
 * this wrapper's signature are unchanged.
 */
internal fun shareImageText(message: UiMessage, hideReasoning: Boolean = true): List<ShareImageText> {
    val timeline = ReplyBlocks.encode(message.timeline)
        ?.let { apiProfileJson.parseToJsonElement(it) } ?: JsonArray(emptyList())
    val request = buildJsonObject {
        put("op", "imageText")
        put("content", message.content)
        put("assistant", message.role == MessageRole.ASSISTANT)
        put("hideReasoning", hideReasoning)
        message.reasoning?.let { put("reasoning", it) }
        put("timeline", timeline)
    }
    val raw = shareRenderPlan(request.toString())
        ?: error("Share render plan rejected the imageText request")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("items").jsonArray.map { element ->
        val item = element.jsonObject
        ShareImageText(
            text = item.getValue("text").jsonPrimitive.content,
            reasoning = item["reasoning"]?.jsonPrimitive?.boolean ?: false,
        )
    }
}

internal fun shareSectionUsesMarkdown(user: Boolean, excerpt: Boolean, reasoning: Boolean): Boolean =
    !reasoning && (!user || excerpt)

internal sealed interface ShareRenderBlock {
    data class Text(val source: String, val markdown: Boolean) : ShareRenderBlock
    data class Formula(val tex: String, val source: String) : ShareRenderBlock
    data class Table(val source: String, val rowCount: Int) : ShareRenderBlock
}

/** Protect complete tables before splitting math: a formula in a cell must not tear apart its row. */
internal fun shareRenderBlocks(text: String, markdown: Boolean): List<ShareRenderBlock> {
    if (!markdown) return boundedShareChunks(text).map { ShareRenderBlock.Text(it, false) }
    val result = mutableListOf<ShareRenderBlock>()
    fun prose(source: String) {
        com.simplechat.app.ui.markdown.displayMathSegments(source).forEach { segment ->
            when (segment) {
                is ContentSegment.Formula -> result += ShareRenderBlock.Formula(segment.tex, segment.source)
                is ContentSegment.Text -> {
                    val document = com.simplechat.app.ui.markdown.normalizedMarkdownDocument(segment.text)
                    val normalized = normalizeListIndent(document.markdown)
                    splitMarkdownBlocks(normalized).forEach { block ->
                        val original = document.restore(block.text)
                        if (original.length <= 6000) result += ShareRenderBlock.Text(original, true)
                        else {
                            val lines = block.text.lines()
                            val fence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$").matchEntire(lines.first())
                            if (fence != null) {
                                val marker = fence.groupValues[1]
                                val closed = lines.last().trim().let { it.length >= marker.length && it.all { c -> c == marker[0] } }
                                val body = lines.drop(1).let { if (closed) it.dropLast(1) else it }.joinToString("\n")
                                boundedShareChunks(body).forEach { result += ShareRenderBlock.Text("${lines.first()}\n$it\n$marker", true) }
                            } else boundedShareChunks(block.text, protected = document.tokenRanges(block.text)).forEach {
                                result += ShareRenderBlock.Text(document.restore(it), true)
                            }
                        }
                    }
                }
            }
        }
    }
    val document = com.simplechat.app.ui.markdown.inlineMathDocument(text)
    val encoded = document.markdown
    val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(encoded)
    var position = 0
    root.children.filter { it.type == GFMElementTypes.TABLE }.forEach { table ->
        prose(document.restore(encoded.substring(position, table.startOffset)))
        result += ShareRenderBlock.Table(document.restore(encoded.substring(table.startOffset, table.endOffset)),
            table.children.count { it.type == GFMElementTypes.ROW })
        position = table.endOffset
    }
    prose(document.restore(encoded.substring(position)))
    return result
}

/**
 * Bound native text layout, preserving every character and UTF-16 surrogate
 * pair. The chunker lives in pure Kotlin [shareRenderPlan] (formerly Rust
 * `chat_ui::share_render`); the request/response wire shape and this wrapper's
 * signature are unchanged.
 */
internal fun boundedShareChunks(text: String, limit: Int = 6000, protected: List<IntRange> = emptyList()): List<String> {
    require(limit >= 2)
    val request = buildJsonObject {
        put("op", "boundedChunks")
        put("text", text)
        put("limit", limit)
        put("protected", JsonArray(protected.map { range ->
            buildJsonObject {
                put("first", range.first)
                put("last", range.last)
            }
        }))
    }
    val raw = shareRenderPlan(request.toString())
        ?: error("Share render plan rejected the boundedChunks request")
    return apiProfileJson.parseToJsonElement(raw).jsonObject.getValue("chunks").jsonArray
        .map { it.jsonPrimitive.content }
}
