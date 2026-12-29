package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.apiProfileJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JNI contract for Rust `speech_voices` (Round 222). */
class SpeechVoicesRulesTest {

    private fun describe(request: String): List<SpeechVoice> =
        apiProfileJson.decodeFromString(NativeCore.voiceDescribe(request))

    @Test
    fun `filters language sorts offline first and disambiguates duplicate labels`() {
        val voices = describe(
            """
            {"wantedLanguage":"zh","onlineLabel":"需联网","voices":[
              {"name":"z-net","language":"zh","place":"中文（中国）","network":true},
              {"name":"b-local","language":"zh","place":"中文（中国）","network":false},
              {"name":"a-local","language":"zh","place":"中文（中国）","network":false},
              {"name":"en","language":"en","place":"English","network":false}
            ]}
            """.trimIndent(),
        )
        assertEquals(listOf("a-local", "b-local", "z-net"), voices.map { it.name })
        assertEquals(
            listOf("中文（中国）（a-local）", "中文（中国）（b-local）", "中文（中国） · 需联网"),
            voices.map { it.label },
        )
        assertEquals(listOf(false, false, true), voices.map { it.needsNetwork })
    }

    @Test
    fun `falls back to every voice when the engine lacks the interface language`() {
        val voices = describe(
            """
            {"wantedLanguage":"ja","onlineLabel":"网络","voices":[
              {"name":"zh-A","language":"zh","place":"中文","network":true},
              {"name":"en-A","language":"en","place":"English","network":false}
            ]}
            """.trimIndent(),
        )
        assertEquals(listOf("en-A", "zh-A"), voices.map { it.name })
        assertEquals(listOf("English", "中文 · 网络"), voices.map { it.label })
        assertEquals(listOf(false, true), voices.map { it.needsNetwork })
    }

    @Test
    fun `duplicate network labels suffix both names and ordering uses UTF-16`() {
        val voices = describe(
            """
            {"wantedLanguage":"en","onlineLabel":"网络","voices":[
              {"name":"net-b","language":"en","place":"English","network":true},
              {"name":"net-a","language":"en","place":"English","network":true},
              {"name":"emoji","language":"en","place":"😀","network":false},
              {"name":"bmp","language":"en","place":"\uE000","network":false}
            ]}
            """.trimIndent(),
        )
        // UTF-16 puts 😀 (D83D) before U+E000; network labels sort after offline.
        assertEquals(listOf("emoji", "bmp", "net-a", "net-b"), voices.map { it.name })
        assertEquals(
            listOf("😀", "\uE000", "English · 网络（net-a）", "English · 网络（net-b）"),
            voices.map { it.label },
        )
    }

    @Test
    fun `malformed or empty requests decode to an empty list`() {
        assertTrue(describe("not json").isEmpty())
        assertTrue(describe("{}").isEmpty())
        assertEquals("[]", NativeCore.voiceDescribe("[]"))
    }
}
