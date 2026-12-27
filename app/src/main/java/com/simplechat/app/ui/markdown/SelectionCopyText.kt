package com.simplechat.app.ui.markdown

import com.simplechat.app.data.NativeCore

/**
 * 选中消息复制为可读纯文本。
 *
 * HTML→Markdown（`normalizeHtml`）仍由 Kotlin 前置处理；其余格式规则在 Rust
 * `chat_ui::selection_copy_text`：围栏代码保留、列表变 `· ` / `N. `（每两格缩进
 * 保留一层）、标题去 `#`、去 HTML 标签、图片取 alt、链接取文字、成对强调记号
 * 去除、列表前保留一个空行、整体 trim。单测见 `SelectionCopyTextTest`。
 */
internal fun selectionCopyText(markdown: String): String =
    NativeCore.markdownSelectionCopyText(normalizeHtml(markdown))
