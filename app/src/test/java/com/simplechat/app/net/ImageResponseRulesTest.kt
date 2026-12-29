package com.simplechat.app.net

import com.simplechat.app.data.NativeCore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JNI contract for Rust `image_response` (Round 223). */
class ImageResponseRulesTest {

    @Test
    fun `inline bytes cross JNI without a base64 string roundtrip`() {
        val result = NativeCore.imageResponse(
            "OPENAI_IMAGES",
            """{"data":[{"b64_json":"data:image/png;base64,AQID","mime_type":"image/jpeg"}]}""",
        )!!
        assertEquals("bytes", result[0])
        assertArrayEquals(byteArrayOf(1, 2, 3), result[1] as ByteArray)
        assertEquals("image/jpeg", result[2])

        val normalized = NativeCore.imageResponse(
            "GEMINI",
            """{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/gif","data":"AQI"}}]}}]}""",
        )!!
        assertEquals("bytes", normalized[0])
        assertArrayEquals(byteArrayOf(1, 2), normalized[1] as ByteArray)
        assertEquals("image/png", normalized[2])
    }

    @Test
    fun `url and error outcomes cross JNI with a third null slot`() {
        val url = NativeCore.imageResponse(
            "RESPONSES",
            """{"output":[{"type":"image_generation_call","result":"AQID"}]}""",
        )!!
        assertEquals("bytes", url[0])

        val link = NativeCore.imageResponse(
            "DASHSCOPE",
            """{"output":{"choices":[{"message":{"content":[{"image":"http://oss.example/a.png"}]}}]}}""",
        )!!
        assertEquals("url", link[0])
        assertEquals("http://oss.example/a.png", link[1])
        assertNull(link[2])

        val error = NativeCore.imageResponse(
            "OPENAI_IMAGES",
            """{"error":{"message":"quota exhausted"}}""",
        )!!
        assertEquals("error", error[0])
        assertEquals("quota exhausted", error[1])
        assertNull(error[2])

        val invalid = NativeCore.imageResponse("OPENAI_IMAGES", "not json")!!
        assertEquals("error", invalid[0])
        assertEquals("Invalid image response", invalid[1])
    }

    @Test
    fun `http error helper returns null when the body has no message`() {
        assertEquals(
            "quota",
            NativeCore.imageHttpError("""{"error":{"message":"quota"}}"""),
        )
        assertEquals("top", NativeCore.imageHttpError("""{"message":"top"}"""))
        assertNull(NativeCore.imageHttpError("""{"error":"text"}"""))
        assertNull(NativeCore.imageHttpError("""{"error":{}}"""))
        assertNull(NativeCore.imageHttpError("<html>bad gateway</html>"))
    }
}
