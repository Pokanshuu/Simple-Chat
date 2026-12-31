package com.simplechat.app.data.import

import java.io.Reader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * P0-3：DeepSeek 导入留下的宿主 IO 辅助。字段/时间解析/ID 前缀/JSON 规则已迁入
 * Rust `p13_content::deepseek_archive`；这里只做 ZIP 有界读取与字符块切分。
 */

/**
 * 有界读取：超过 [limit] 直接放弃（返回 null），不会先把整块分配出来。
 *
 * 这是修 OOM 的关键 —— `readBytes()` 是按条目大小一次性分配的，
 * 而归档里完全可能存在几十兆的图片，堆里根本放不下。
 */
internal fun ZipFile.readBounded(entry: ZipEntry, limit: Int): ByteArray? {
    // 中央目录里有长度：能提前否掉就不读
    if (entry.size > limit) return null
    val expected = entry.size.coerceAtLeast(0L).toInt()
    val out = java.io.ByteArrayOutputStream(minOf(expected, limit))
    getInputStream(entry).use { input ->
        val buffer = ByteArray(DeepSeekBufferChunk)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
    }
    return out.toByteArray()
}

/** 读取用的块大小。64KB：够快，又不会自己变成一次大分配。 */
internal const val DeepSeekBufferChunk = 64 * 1024

/**
 * Bounded UTF-16 chunk reader (≤64KB) for the Rust streaming FFI objects.
 *
 * A trailing high surrogate is carried into the next chunk so a surrogate pair
 * is never split across the FFI UTF-8 boundary (e.g. an emoji exactly at 64KB).
 */
internal class DeepSeekChunkReader(private val reader: Reader) {
    private val buffer = CharArray(DeepSeekBufferChunk)
    private var carry: Char? = null
    private var eof = false

    fun next(): String? {
        if (eof) return null
        while (true) {
            var offset = 0
            val pending = carry
            if (pending != null) {
                buffer[0] = pending
                offset = 1
            }
            val read = reader.read(buffer, offset, buffer.size - offset)
            if (read < 0) {
                eof = true
                return if (pending != null) String(buffer, 0, 1) else null
            }
            var count = offset + read
            carry = null
            if (count > 0 && buffer[count - 1].isHighSurrogate()) {
                carry = buffer[count - 1]
                count -= 1
            }
            if (count > 0) return String(buffer, 0, count)
            // read() returned 0 with only a carried high surrogate; retry.
        }
    }
}

/** 单张图片上限：再大的塞进数据库只会拖垮列表滚动（宿主流式落盘时仍用）。 */
internal const val DeepSeekMaxSingleImageBytes = 64 * 1024 * 1024
