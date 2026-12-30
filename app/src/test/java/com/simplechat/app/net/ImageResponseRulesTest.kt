package com.simplechat.app.net

import com.simplechat.core.ImageOutcome
import com.simplechat.core.imageHttpError
import com.simplechat.core.imageResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `image_response` (Round 223). */
class ImageResponseRulesTest {

    @Test
    fun `inline bytes cross UniFFI without a base64 string roundtrip`() {
        val result = imageResponse(
            "OPENAI_IMAGES",
            """{"data":[{"b64_json":"data:image/png;base64,AQID","mime_type":"image/jpeg"}]}""",
        )
        assertTrue(result is ImageOutcome.Bytes)
        result as ImageOutcome.Bytes
        assertArrayEquals(byteArrayOf(1, 2, 3), result.bytes)
        assertEquals("image/jpeg", result.mime)

        val normalized = imageResponse(
            "GEMINI",
            """{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/gif","data":"AQI"}}]}}]}""",
        )
        assertTrue(normalized is ImageOutcome.Bytes)
        normalized as ImageOutcome.Bytes
        assertArrayEquals(byteArrayOf(1, 2), normalized.bytes)
        assertEquals("image/png", normalized.mime)
    }

    @Test
    fun `url and error outcomes are typed variants`() {
        val bytes = imageResponse(
            "RESPONSES",
            """{"output":[{"type":"image_generation_call","result":"AQID"}]}""",
        )
        assertTrue(bytes is ImageOutcome.Bytes)

        val link = imageResponse(
            "DASHSCOPE",
            """{"output":{"choices":[{"message":{"content":[{"image":"http://oss.example/a.png"}]}}]}}""",
        )
        assertEquals(ImageOutcome.Url("http://oss.example/a.png"), link)

        val error = imageResponse(
            "OPENAI_IMAGES",
            """{"error":{"message":"quota exhausted"}}""",
        )
        assertEquals(ImageOutcome.Error("quota exhausted"), error)

        val invalid = imageResponse("OPENAI_IMAGES", "not json")
        assertEquals(ImageOutcome.Error("Invalid image response"), invalid)
    }

    @Test
    fun `http error helper returns null when the body has no message`() {
        assertEquals(
            "quota",
            imageHttpError("""{"error":{"message":"quota"}}"""),
        )
        assertEquals("top", imageHttpError("""{"message":"top"}"""))
        assertNull(imageHttpError("""{"error":"text"}"""))
        assertNull(imageHttpError("""{"error":{}}"""))
        assertNull(imageHttpError("<html>bad gateway</html>"))
    }
}
