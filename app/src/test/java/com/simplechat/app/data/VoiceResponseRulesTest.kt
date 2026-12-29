package com.simplechat.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JNI contract for Rust `voice_rules` response/error helpers (Round 219). */
class VoiceResponseRulesTest {
    @Test
    fun `failure reasons normalize provider bodies and truncate at 200 UTF-16 units`() {
        assertEquals(
            "合成失败：请求结构不被接受（input 应为 {\"text\": ...}）",
            NativeCore.voiceFailureReason(
                "DASHSCOPE_TTS", 400, """{"message":"Due to invalid text, invalid audio was returned"}""",
            ),
        )
        assertEquals(
            "该音色不在当前 Key 的授权范围内",
            NativeCore.voiceFailureReason("DASHSCOPE_TTS", 403, """{"code":"not licensed"}"""),
        )
        assertEquals(
            "请求失败（http 502）",
            NativeCore.voiceFailureReason("DASHSCOPE_TTS", 502, "<html>bad gateway</html>"),
        )
        assertEquals(
            "请求失败（http 503）",
            NativeCore.voiceFailureReason("OPENAI_TTS", 503, "   "),
        )
        assertEquals(
            "😀".repeat(100),
            NativeCore.voiceFailureReason("OPENAI_TTS", 500, "😀".repeat(150)),
        )
    }

    @Test
    fun `dashscope audio url is extracted only from valid successful JSON`() {
        assertEquals(
            "http://oss.example/a.wav?sign=1",
            NativeCore.voiceDashScopeAudioUrl("""{"output":{"audio":{"url":"http://oss.example/a.wav?sign=1"}}}"""),
        )
        assertNull(NativeCore.voiceDashScopeAudioUrl("""{"output":{"audio":{}}}"""))
        assertNull(NativeCore.voiceDashScopeAudioUrl("not json"))
    }
}
