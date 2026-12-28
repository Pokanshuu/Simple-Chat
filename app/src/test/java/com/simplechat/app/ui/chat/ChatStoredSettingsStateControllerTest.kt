package com.simplechat.app.ui.chat

import com.simplechat.app.data.NativeCore
import com.simplechat.app.data.StoredSettings
import com.simplechat.app.net.ApiStyle
import com.simplechat.app.net.ProviderKind
import com.simplechat.app.net.RemoteModelMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Cross-language contract for the Rust-owned stored settings root
 * (`chat_ui::chat_stored_settings_state`, Round 175).
 */
class ChatStoredSettingsStateControllerTest {
    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; stored-settings controller tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun settings(): StoredSettings = StoredSettings().copy(
        providerId = "CUSTOM",
        baseUrl = "https://one.example/v1",
        modelId = "m1",
        apiKey = "sk-live",
        modelIds = listOf("m1", "m2"),
        modelContextWindows = mapOf("m1" to 32_000, "m2" to 64_000),
        modelMetadata = mapOf("m1" to RemoteModelMetadata(supportsVision = true, maxOutputTokens = 4096)),
        modelOverrides = mapOf("m2" to com.simplechat.app.net.ModelCapabilityOverride(thinking = true)),
        themeModeId = "DARK",
        crossChatMemory = false,
    )

    @Test
    fun publishMovesRootOwnershipAndTracksEndpointAndCatalogTransitions() {
        requireNative()
        val controller = ChatStoredSettingsStateController()
        try {
            assertFalse(controller.hasKey)
            assertEquals(ProviderKind.DEEPSEEK, controller.providerKind)
            assertEquals(ApiStyle.ANTHROPIC, controller.apiStyle)
            assertEquals("SYSTEM", controller.stored.themeModeId)

            val first = settings()
            assertNotNull(controller.publish(first))
            val applied = controller.state
            assertTrue(applied.endpointChanged)
            assertTrue(applied.catalogChanged)
            assertTrue(controller.hasKey)
            assertEquals(ProviderKind.CUSTOM, controller.providerKind)
            assertEquals(ApiStyle.OPENAI, controller.apiStyle)
            assertEquals(first, controller.stored)
            assertEquals(listOf("m1", "m2"), applied.catalogInput.modelIds)
            assertEquals(32_000, applied.catalogInput.modelContextWindows["m1"])
            assertEquals(true, applied.catalogInput.modelMetadata["m1"]?.supportsVision)
            assertEquals(true, applied.catalogInput.modelOverrides["m2"]?.thinking)
            // Fields outside Rust's chat-domain routing subset survive the round
            // trip through serde `flatten` (no hand-written Kotlin field mapper).
            assertEquals("DARK", controller.stored.themeModeId)
            assertFalse(controller.stored.crossChatMemory)

            val same = controller.publish(first)!!
            assertFalse(same.endpointChanged)
            assertFalse(same.catalogChanged)

            val catalogChanged = first.copy(
                modelIds = first.modelIds + "m3",
                modelContextWindows = first.modelContextWindows + ("m3" to 128_000),
            )
            val catalog = controller.publish(catalogChanged)!!
            assertFalse(catalog.endpointChanged)
            assertTrue(catalog.catalogChanged)
            assertEquals(listOf("m1", "m2", "m3"), catalog.catalogInput.modelIds)
            assertEquals(catalogChanged, controller.stored)

            val endpointMoved = catalogChanged.copy(baseUrl = "https://two.example/v1")
            val moved = controller.publish(endpointMoved)!!
            assertTrue(moved.endpointChanged)
            assertTrue(moved.catalogChanged)
            assertEquals("https://two.example/v1", controller.stored.baseUrl)
        } finally {
            controller.close()
        }
    }

    @Test
    fun providerFallbackAndRestoreComeFromRustSnapshot() {
        requireNative()
        val writer = ChatStoredSettingsStateController()
        val first = settings()
        try {
            val applied = writer.publish(first)
            assertNotNull(applied)
            val fallback = writer.publish(first.copy(providerId = "BOGUS", apiKey = " \t "))
            assertNotNull(fallback)
            assertEquals(ProviderKind.DEEPSEEK, writer.providerKind)
            assertFalse(writer.hasKey)
            assertEquals("BOGUS", writer.stored.providerId)

            val snapshotJson = StoredSettingsJson.encodeToString(
                ChatStoredSettingsSnapshotDto.serializer(),
                applied!!,
            )
            val restored = ChatStoredSettingsStateController(restoreJson = snapshotJson)
            try {
                assertEquals(first, restored.stored)
                assertEquals(ProviderKind.CUSTOM, restored.providerKind)
                assertTrue(restored.hasKey)
                // Restore drops diff baselines: the first publish refreshes both.
                val refreshed = restored.publish(first)!!
                assertTrue(refreshed.endpointChanged)
                assertTrue(refreshed.catalogChanged)
            } finally {
                restored.close()
            }
        } finally {
            writer.close()
        }
    }
}
