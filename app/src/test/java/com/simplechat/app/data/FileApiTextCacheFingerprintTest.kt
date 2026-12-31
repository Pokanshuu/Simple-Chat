package com.simplechat.app.data

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

class FileApiTextCacheFingerprintTest {

    @Test
    fun `chunked fingerprint matches full UTF-8 digest across chunk boundaries and surrogate pairs`() {
        // High surrogate at index 8191, low surrogate at 8192: exactly the 8 KiB chunk boundary.
        val text = "a".repeat(8191) + "😀" + "中文".repeat(9_000) + "end"
        val expected = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, FileApiTextCache.fingerprint(text))
    }

    @Test
    fun `streaming fingerprint keeps the historical encoding for lone surrogates`() {
        val text = "x".repeat(8_191) + "\uD800" + "y".repeat(20)
        val expected = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, FileApiTextCache.fingerprint(text))
    }
}
