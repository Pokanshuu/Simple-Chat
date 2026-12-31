package com.simplechat.app.ui.chat

import com.simplechat.app.ui.markdown.ContentSegment
import com.simplechat.app.ui.markdown.normalizeListIndent
import com.simplechat.app.ui.markdown.splitMarkdownBlocks
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

/**
 * Share-image Markdown / formula / table block layout for Canvas and Compose.
 *
 * Platform-side render planning: uses the IntelliJ GFM parser and the app's
 * math-segment documents to split a section into Text / Formula / Table blocks
 * and to carve oversized fenced code. The pure shared rules (reasoning/text
 * grouping, bounded UTF-16 chunks, section markdown switch) live in Rust
 * `share_render` and are reached through `ShareRenderBridge.kt`; this file only
 * calls the thin `boundedShareChunks` wrapper.
 */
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
