package com.simplechat.app.ui.markdown

/**
 * 选中消息复制为可读纯文本。
 *
 * HTML→Markdown（[normalizeHtml]）仍由 Kotlin 前置处理；之后的可读纯文本整理
 * 也是纯 Kotlin（原 Rust `chat_ui::selection_copy_text`，P3-8 回迁），规则逐条
 * 对齐：
 * - 围栏代码（``` / ~~~）行 trim、围栏内内容原样保留（含空行/行尾空格/`**keep**`）；
 * - 无序列表（`-` `+` `*` `•`）变 `· `，每两格缩进保留一层；
 * - 有序列表 `N.` / `N)` 变 `N. ` 并保留原数字；标题去掉最多 3 个前导空格 +
 *   1..6 个 `#` + 空白；
 * - 去 HTML 残留标签；图片取 alt（`![alt](url)` → `alt`）；链接取文字
 *   （`[text](url)` → `text`，空文字链接不动）；成对去掉反引号/删除线/粗斜体
 *   （最多 3 个反引号、最多 2 个 `*`/`_`、`~~`）；
 * - 空行折叠为一个分隔；列表紧跟在非列表文本后时前面补一个空行；整体 trim。
 *
 * 单测见 `SelectionCopyTextTest`（含原 Rust 3 个用例的逐条平移与严格边界）。
 */
internal fun selectionCopyText(markdown: String): String =
    markdownSelectionCopyText(normalizeHtml(markdown))

/**
 * 对**已经过 [normalizeHtml]** 的 Markdown 做可读纯文本整理（原 Rust
 * `selection_copy_text::selection_copy_text`）。纯函数，不碰 Android 资源。
 */
internal fun markdownSelectionCopyText(normalizedMarkdown: String): String {
    val output = mutableListOf<String>()
    var fenced = false
    var previousWasList = false
    for (rawLine in normalizedMarkdown.split('\n')) {
        val line = rawLine.removeSuffix("\r")
        val trimmedStart = line.trimStart()
        if (trimmedStart.startsWith("```") || trimmedStart.startsWith("~~~")) {
            fenced = !fenced
            output += line.trim()
            previousWasList = false
            continue
        }
        if (fenced) {
            output += line
            continue
        }
        val bullet = parseBullet(line)
        val ordered = parseOrdered(line)
        val text = when {
            bullet != null -> "  ".repeat(bullet.first / 2) + "· " + bullet.second
            ordered != null -> "  ".repeat(ordered.first / 2) + ordered.second + ". " + ordered.third
            else -> stripHeading(line)
        }
        val cleaned = cleanInline(text)
        if (cleaned.trim().isEmpty()) {
            if (output.lastOrNull()?.isNotEmpty() == true) output += ""
            previousWasList = false
        } else {
            val isList = bullet != null || ordered != null
            if (!previousWasList && isList && output.lastOrNull()?.isNotEmpty() == true) output += ""
            output += cleaned
            previousWasList = isList
        }
    }
    return output.joinToString("\n").trim()
}

/** `indent` (leading whitespace count) + bullet content, or `null` when not a bullet line. */
private fun parseBullet(line: String): Pair<Int, String>? {
    val indent = line.takeWhile { it.isWhitespace() }.length
    val rest = line.drop(indent)
    val first = rest.firstOrNull() ?: return null
    if (first != '-' && first != '+' && first != '*' && first != '•') return null
    val after = rest.drop(1)
    val whitespace = after.takeWhile { it.isWhitespace() }.length
    if (whitespace == 0) return null
    return indent to after.drop(whitespace)
}

/** `indent` + original digit run + content for `N. `/`N) ` items, or `null`. */
private fun parseOrdered(line: String): Triple<Int, String, String>? {
    val indent = line.takeWhile { it.isWhitespace() }.length
    val rest = line.drop(indent)
    val digits = rest.takeWhile { it in '0'..'9' }.length
    if (digits == 0) return null
    val afterDigits = rest.drop(digits)
    val delimiter = afterDigits.firstOrNull() ?: return null
    if (delimiter != '.' && delimiter != ')') return null
    val afterDelimiter = afterDigits.drop(1)
    val whitespace = afterDelimiter.takeWhile { it.isWhitespace() }.length
    if (whitespace == 0) return null
    return Triple(indent, rest.substring(0, digits), afterDelimiter.drop(whitespace))
}

/** Drops up to three leading spaces + 1..6 `#` + whitespace; anything else stays verbatim. */
private fun stripHeading(line: String): String {
    val indent = line.takeWhile { it.isWhitespace() }.length
    if (indent > 3) return line
    val rest = line.drop(indent)
    val hashes = rest.takeWhile { it == '#' }.length
    if (hashes == 0 || hashes > 6) return line
    val afterHashes = rest.drop(hashes)
    val whitespace = afterHashes.takeWhile { it.isWhitespace() }.length
    if (whitespace == 0) return line
    return afterHashes.drop(whitespace)
}

/** Removes `<...>` remnants; a stray `<` with no later `>` is kept. */
private fun stripHtmlTags(input: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        if (input[i] == '<') {
            val close = input.indexOf('>', i + 1)
            if (close >= 0) {
                i = close + 1
                continue
            }
        }
        out.append(input[i])
        i++
    }
    return out.toString()
}

/** `![alt](url)` → `alt`; incomplete image syntax stays verbatim. */
private fun replaceImages(input: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        if (input[i] == '!' && i + 1 < input.length && input[i + 1] == '[') {
            val altStart = i + 2
            val altEnd = if (altStart <= input.length) input.indexOf(']', altStart) else -1
            if (altEnd >= 0 && altEnd + 1 < input.length && input[altEnd + 1] == '(') {
                val urlStart = altEnd + 2
                val close = if (urlStart <= input.length) input.indexOf(')', urlStart) else -1
                if (close >= 0) {
                    out.append(input, altStart, altEnd)
                    i = close + 1
                    continue
                }
            }
        }
        out.append(input[i])
        i++
    }
    return out.toString()
}

/** `[text](url)` → `text` (non-empty text only); incomplete link syntax stays verbatim. */
private fun replaceLinks(input: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        if (input[i] == '[') {
            val textStart = i + 1
            val textEnd = if (textStart <= input.length) input.indexOf(']', textStart) else -1
            if (textEnd > textStart && textEnd + 1 < input.length && input[textEnd + 1] == '(') {
                val urlStart = textEnd + 2
                val close = if (urlStart <= input.length) input.indexOf(')', urlStart) else -1
                if (close >= 0) {
                    out.append(input, textStart, textEnd)
                    i = close + 1
                    continue
                }
            }
        }
        out.append(input[i])
        i++
    }
    return out.toString()
}

/**
 * Removes paired emphasis markers: up to 3 backticks, up to 2 `*` or `_`,
 * and `~~`. The opening run is the shortest marker for its character class;
 * a marker without a matching closer is kept verbatim (so `2 * 3` stays).
 */
private fun replaceEmphasis(input: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < input.length) {
        val c = input[i]
        val opener: String? = when (c) {
            '`' -> "`".repeat(minOf(runLength(input, i, '`'), 3))
            '*' -> "*".repeat(minOf(runLength(input, i, '*'), 2))
            '_' -> "_".repeat(minOf(runLength(input, i, '_'), 2))
            '~' -> if (i + 1 < input.length && input[i + 1] == '~') "~~" else null
            else -> null
        }
        if (opener != null) {
            val contentStart = i + opener.length
            val close = input.indexOf(opener, contentStart)
            if (close >= 0) {
                out.append(input, contentStart, close)
                i = close + opener.length
                continue
            }
        }
        out.append(c)
        i++
    }
    return out.toString()
}

private fun runLength(input: String, from: Int, c: Char): Int {
    var end = from
    while (end < input.length && input[end] == c) end++
    return end - from
}

/** HTML remnants → images → links → paired emphasis, in the original order. */
private fun cleanInline(line: String): String {
    val withoutTags = stripHtmlTags(line)
    val withoutImages = replaceImages(withoutTags)
    val withoutLinks = replaceLinks(withoutImages)
    return replaceEmphasis(withoutLinks)
}
