package com.simplechat.app.ui.markdown

import com.simplechat.app.data.NativeCore

/**
 * 列表项正文多余缩进归一（只影响渲染，不改消息本身）。
 *
 * 规则引擎在 Rust `chat_ui::markdown_list_indent`：列表项正文行缩进超过当前
 * 内容列时夹回内容缩进；标记行与嵌套列表保持原缩进；围栏代码块内不动；
 * 支持 `- / * / +`、有序 `1. / 1)` 与任务列表 `- [ ] `（内容列 6）。
 * 单测见 `ListIndentNormalizeTest`（经 NativeCore 调 Rust）。
 */
internal fun normalizeListIndent(markdown: String): String =
    NativeCore.markdownNormalizeListIndent(markdown)
