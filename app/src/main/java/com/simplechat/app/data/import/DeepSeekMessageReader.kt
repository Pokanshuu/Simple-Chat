package com.simplechat.app.data.import

import com.simplechat.app.data.apiProfileJson
import com.simplechat.core.DeepSeekMessageReader
import java.io.Reader
import kotlinx.serialization.decodeFromString

/**
 * P0-3：DeepSeek 第二遍 / 分享导入的 **FFI 薄适配**。
 *
 * 消息 JSON 的片段拼接、思考耗时、时间线初始化、工具块、引用清理、状态/时间
 * 映射与 BackupMessage 草稿全部由 Rust `deepseek_archive::message::MessageReader`
 * 逐事件完成；这里只按 64KB 字符块 `feed`，把每批完成的草稿解码并交给调用方
 * （导出时由调用方读图片附件，分享时附件为空）。没有 Kotlin 字段映射规则。
 *
 * `mode`: `"EXPORT"`（根 `messages` 数组）或 `"SHARE"`（分享信封
 * `data.biz_data.messages`）；`planJson` 为 Rust plan JSON；`sessionId` 为原始 id
 * （导出会话 id，或 `"share-<link id>"`）。
 */
internal suspend fun readDeepSeekMessages(
    reader: Reader,
    mode: String,
    planJson: String,
    sessionId: String,
    onDraft: suspend (DeepSeekDraftDto) -> Unit,
) {
    val native = DeepSeekMessageReader(mode, planJson, sessionId)
    val chunks = DeepSeekChunkReader(reader)
    while (true) {
        val chunk = chunks.next() ?: break
        val batch = apiProfileJson.decodeFromString<List<DeepSeekDraftDto>>(native.feed(chunk))
        for (draft in batch) onDraft(draft)
    }
    native.finish()
}
