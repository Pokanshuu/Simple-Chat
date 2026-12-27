package com.simplechat.app.ui.markdown

import com.simplechat.app.data.NativeCore

/**
 * 软换行归一（中文创作里裸单换行常是分段）。
 *
 * 规则引擎全部在 Rust `chat_ui::markdown_soft_breaks`：
 * - 裸单换行 → 补空行；已有空行/硬换行（行尾两空格或反斜杠）/缩进续行不动；
 * - 行尾为句中标点（，、；：等）时视为续行，除非下一行开了块（围栏/表格/列表/标题/引用）；
 * - 围栏代码块内部、表格行、相邻引用行不动。
 *
 * Kotlin 只保留薄入口；流式逐行判断与整篇归一共用同一套 Rust 规则，
 * 避免流式与定稿分段不一致。单测见 `SoftBreaksTest`（经 NativeCore 调 Rust）。
 */
internal fun normalizeSoftBreaks(markdown: String): String =
    NativeCore.markdownNormalizeSoftBreaks(markdown)

/** [line] 与 [next] 之间是否要补空行（与整篇归一规则一致）。 */
internal fun needsSoftBreak(line: String, next: String): Boolean =
    NativeCore.markdownNeedsSoftBreak(line, next)

/** 围栏记号：``` 或 ~~~；与 HtmlNormalize/块切分共用。 */
internal fun fenceMarkerOf(trimmed: String): String? =
    NativeCore.markdownFenceMarkerOf(trimmed)
