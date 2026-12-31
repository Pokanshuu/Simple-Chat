package com.simplechat.app.data.import

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.DeepSeekSessionScanner
import java.io.Reader

/**
 * P0-3：DeepSeek 第一遍流式扫描的 **FFI 薄适配**。
 *
 * 字段白名单、标题候选上限（32 条）、提问开头截断（64 UTF-16 单元）、
 * `fragments` 内 REQUEST 的语义、消息 id 校验与 header 标量捕获全部在 Rust
 * `p13_content::deepseek_archive::scan::SessionScanner`；这里只按 64KB 字符块
 * 喂给 UniFFI 对象，并把 scan JSON 解成宿主模型。没有 Kotlin 规则 fallback。
 */
internal fun scanDeepSeekSession(reader: Reader): DeepSeekHistory.SessionScan {
    val scanner = DeepSeekSessionScanner()
    val chunks = DeepSeekChunkReader(reader)
    while (true) {
        val chunk = chunks.next() ?: break
        scanner.feed(chunk)
    }
    val raw = scanner.finish()
    val dto = apiProfileJson.decodeFromString<DeepSeekScanDto>(raw)
    return DeepSeekHistory.SessionScan(
        header = dto.header,
        messages = dto.messages.map {
            DeepSeekHistory.LightMessage(it.id, it.parentId, it.role, it.requestHead)
        },
        rawJson = raw,
    )
}
