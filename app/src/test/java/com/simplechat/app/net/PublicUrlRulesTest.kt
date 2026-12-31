package com.simplechat.app.net

import com.simplechat.core.publicUrl
import com.simplechat.core.webCandidateUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-1：URL 规则（旧 `SearchAugmentation.publicPage` / `readablePageUrls` /
 * `explicitWebLink`）已迁入 Rust `chat_runtime::tool_policy`，这里只锁 FFI 契约。
 * 规则细节的完整 OkHttp 对拍表在 Rust `tool_policy::turn_policy_tests`（297 例）。
 */
class PublicUrlRulesTest {
    @Test
    fun `publicUrl 只接受标准公共 http 或 https 页面并规范化`() {
        assertEquals("https://example.com/", publicUrl("HTTPS://EXAMPLE.COM"))
        assertEquals(
            "https://example.com/Path?q=1",
            publicUrl("https://example.com/Path?q=1#frag"),
        )
        assertEquals("https://xn--fsqu00a.com/", publicUrl("https://例子.com"))
        assertEquals("https://example.com/a/b", publicUrl("https://example.com/a\\b"))
        assertEquals(
            "https://example.com/a%7Cb?q=a|b",
            publicUrl("https://example.com/a|b?q=a|b"),
        )
        assertEquals("https://example.com./", publicUrl("https://example.com."))
        // 末尾标点裁剪是候选/可读 URL 收集规则的一部分；publicUrl 本身不裁剪。
        assertEquals("https://example.com/a).", publicUrl("https://example.com/a)."))

        listOf(
            "ftp://example.com",
            "ws://example.com",
            "example.com",
            "javascript:alert(1)",
            "https://user@example.com",
            "https://user:pass@example.com",
            "https://localhost",
            "https://foo.localhost",
            "https://foo.local",
            "https://foo.internal",
            "https://foo.onion",
            "https://a.b.1",
            "https://1.2.3.4",
            "https://[::1]",
            "https://example.com..",
            "https://example..com",
            "https://example.com:0/",
            "https://example.com:70000/",
            "https://user@example.com/a#frag",
        ).forEach { raw -> assertNull(raw, publicUrl(raw)) }
    }

    @Test
    fun `publicUrl 长度上限按 UTF-16 2048 计`() {
        val prefix = "https://example.com/"
        val ascii2048 = prefix + "a".repeat(2048 - prefix.length)
        assertTrue(ascii2048.length == 2048)
        assertEquals(ascii2048, publicUrl(ascii2048))
        assertNull(publicUrl(ascii2048 + "a"))

        // 非 BMP 字符在 Kotlin String.length 中占 2；上限按同一口径。
        val emoji2048 = prefix + "😀".repeat((2048 - prefix.length) / 2)
        assertTrue(emoji2048.length == 2048)
        assertNotNull(publicUrl(emoji2048))
        assertNull(publicUrl(emoji2048 + "😀"))
    }

    @Test
    fun `webCandidateUrls 取前 6 个匹配、排除闭括号与引号并裁剪尾标点`() {
        val text = "https://a.example.com/x） https://b.example.com/y\" https://c.example.com/z) " +
            "https://d.example.com/1。 https://e.example.com/2, https://f.example.com/3. " +
            "https://g.example.com/4"
        assertEquals(
            listOf(
                "https://a.example.com/x",
                "https://b.example.com/y",
                "https://c.example.com/z",
                "https://d.example.com/1",
                "https://e.example.com/2",
                "https://f.example.com/3",
            ),
            webCandidateUrls(text),
        )
        // fragment 去除与 host 小写后相同 → 去重保留首次出现。
        assertEquals(
            listOf("https://a.example.com/x"),
            webCandidateUrls("https://a.example.com/x#one https://A.example.com/x#two"),
        )
        // 前 6 个匹配全部无效时，第 7 个不会被提升。
        assertEquals(
            emptyList<String>(),
            webCandidateUrls(List(6) { "https://localhost/$it" }.joinToString(" ") + " https://good.example.com/x"),
        )
    }
}
