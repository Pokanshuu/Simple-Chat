package com.simplechat.app.data

import com.simplechat.app.net.normalizedGeminiModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UniFFI contract for Rust `image_route` (Round 211). */
class ImageGenConfigTest {
    @Test
    fun `preview aspect ratio handles adapters and rejects invalid dimensions`() {
        val config = ImageGenConfig(size = "1536x1024", aspectRatio = "16:9")
        assertEquals(1.5f, config.previewAspectRatio("OPENAI_IMAGES"))
        assertEquals(1.5f, config.previewAspectRatio("DASHSCOPE"))
        assertEquals(1.5f, config.previewAspectRatio("RESPONSES"))
        assertEquals(16f / 9f, config.previewAspectRatio("GEMINI"))
        assertNull(ImageGenConfig(size = "0x1024").previewAspectRatio("OPENAI_IMAGES"))
        assertNull(ImageGenConfig(size = "bad").previewAspectRatio("OPENAI_IMAGES"))
        assertNull(config.previewAspectRatio("BOGUS"))
    }

    @Test
    fun `connection base validates and canonicalizes image API URLs`() {
        assertEquals(
            "https://chat.example/v1",
            ImageGenConfig().connectionBase("https://chat.example/v1"),
        )
        assertEquals(
            "https://image.example/v1",
            ImageGenConfig(baseUrl = "https://image.example/v1", reuseChatKey = false)
                .connectionBase("https://chat.example"),
        )
        assertEquals(
            "https://chat.example/",
            ImageGenConfig(reuseChatKey = true).connectionBase("https://chat.example:443"),
        )
        assertEquals(
            "https://chat.example/v1/",
            ImageGenConfig(baseUrl = "https://chat.example/v1/").connectionBase("https://chat.example"),
        )
        fun failure(config: ImageGenConfig, chat: String = "https://chat.example"): String? =
            runCatching { config.connectionBase(chat) }.exceptionOrNull()?.message

        assertEquals(
            "Invalid image API URL",
            failure(ImageGenConfig(baseUrl = "not a url", reuseChatKey = false)),
        )
        assertEquals(
            "Image API URL must not include credentials, a query, or a fragment",
            failure(ImageGenConfig(baseUrl = "https://chat.example/v1?key=1", reuseChatKey = false)),
        )
        assertEquals(
            "Use a separate key for a different image API host",
            failure(ImageGenConfig(baseUrl = "https://other.example/v1", reuseChatKey = true)),
        )
        assertEquals(
            "Use a separate key for a different image API host",
            failure(ImageGenConfig(baseUrl = "https://chat.example/v1", reuseChatKey = true), "not a url"),
        )
    }

    @Test
    fun `gemini normalization and native adapter match model and route rules`() {
        assertEquals("gemini-3-pro-image", normalizedGeminiModel("google/gemini-3-pro-image-preview"))
        assertEquals("gemini-2.5-flash-image", normalizedGeminiModel("models/GEMINI-2.5-FLASH-IMAGE"))
        assertTrue(usesGeminiInteractions("gemini-nano-banana-2.1"))
        assertTrue(usesGeminiInteractions("google/gemini-3-pro-image-preview"))
        assertFalse(usesGeminiInteractions("gemini-2.5-flash-image"))

        val base = "https://chat.example/v1beta/openai/"
        val route = StoredSettings(baseUrl = base, modelId = "google/gemini-3-pro-image-preview")
        assertNull(route.nativeImageAdapter())
        val configured = route.copy(imageGenApi = ImageGenConfig(nativeResponsesEnabled = true))
        assertEquals("GEMINI", configured.nativeImageAdapter())
        assertNull(configured.nativeImageAdapter("gemini-3.8-flash"))
        assertEquals(
            "RESPONSES",
            StoredSettings(
                providerId = "CUSTOM",
                baseUrl = "https://api.openai.com/v1/responses",
                modelId = "gpt-6.2-astra",
                apiStyleId = "OPENAI_RESPONSES",
            ).copy(imageGenApi = ImageGenConfig(nativeResponsesEnabled = true)).nativeImageAdapter(),
        )
    }
}
