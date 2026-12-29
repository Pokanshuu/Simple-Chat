package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned sync/location/image/voice configuration writes
 * (`chat_ui::settings_config`, Round 187).
 */
class SettingsConfigPlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; config plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun call(prefs: JsonObject, op: String, value: JsonElement? = null, files: Boolean? = null): String {
        val request = buildJsonObject {
            put("prefs", prefs)
            put("op", op)
            value?.let { put("value", it) }
            files?.let { put("files", it) }
        }
        return checkNotNull(settingsPlan(SettingsCommand.Config(request.toString()))) {
            "config plan for $op"
        }
    }

    private fun applyPatches(prefs: JsonObject, plan: JsonObject): JsonObject {
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan.getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    private fun imageExtras(config: ImageGenConfig) = apiProfileJson.encodeToJsonElement(
        ImageGenConfig.serializer(),
        config,
    )

    @Test
    fun imageAndVoiceConfigsValidateAndPreserveFields() {
        requireNative()
        val prefs = JsonObject(emptyMap())
        val validImage = ImageGenConfig(
            enabled = true,
            adapter = "GEMINI",
            modelId = "gemini-2.5-flash-image",
            size = "1536x1024",
            aspectRatio = "16:9",
            geminiImageSize = "2K",
            modelIds = listOf("m1", "m2"),
        )
        val imagePlan = apiProfileJson.parseToJsonElement(
            call(prefs, "setImageGenApi", imageExtras(validImage)),
        ).jsonObject
        val next = applyPatches(prefs, imagePlan)
        val storedImage = apiProfileJson.decodeFromString<ImageGenConfig>(
            next.getValue("image_gen_api_config").jsonPrimitive.content,
        )
        assertEquals("GEMINI", storedImage.adapter)
        assertEquals("1536x1024", storedImage.size)
        assertEquals(listOf("m1", "m2"), storedImage.modelIds)

        fun errorFor(config: ImageGenConfig): String? {
            val response = apiProfileJson.parseToJsonElement(
                call(prefs, "setImageGenApi", imageExtras(config)),
            ).jsonObject
            return response["error"]?.jsonPrimitive?.content
        }
        assertEquals("noModel", errorFor(validImage.copy(modelId = "   ")))
        assertEquals("invalid", errorFor(validImage.copy(adapter = "BOGUS")))
        assertEquals("invalid", errorFor(validImage.copy(size = "1x1")))
        assertEquals("invalid", errorFor(validImage.copy(size = "1024x1024 ")))
        assertEquals("invalid", errorFor(validImage.copy(aspectRatio = "5:4")))
        assertEquals("invalid", errorFor(validImage.copy(geminiImageSize = "8K")))
        assertNull(errorFor(validImage.copy(enabled = false, modelId = "")))

        val voice = VoiceApiConfig(
            enabled = true,
            adapter = "DASHSCOPE_TTS",
            voices = listOf("Cherry"),
            customVoices = listOf("my-voice"),
        )
        val voicePlan = apiProfileJson.parseToJsonElement(
            call(
                prefs,
                "setVoiceApi",
                apiProfileJson.encodeToJsonElement(VoiceApiConfig.serializer(), voice),
            ),
        ).jsonObject
        val withVoice = applyPatches(prefs, voicePlan)
        val storedVoice = apiProfileJson.decodeFromString<VoiceApiConfig>(
            withVoice.getValue("voice_api_config").jsonPrimitive.content,
        )
        assertEquals("DASHSCOPE_TTS", storedVoice.adapter)
        assertEquals(listOf("Cherry"), storedVoice.voices)
        assertEquals(listOf("my-voice"), storedVoice.customVoices)
        val badVoice = apiProfileJson.parseToJsonElement(
            call(
                prefs,
                "setVoiceApi",
                apiProfileJson.encodeToJsonElement(VoiceApiConfig.serializer(), voice.copy(adapter = "BOGUS")),
            ),
        ).jsonObject
        assertEquals("invalid", badVoice.getValue("error").jsonPrimitive.content)
    }

    @Test
    fun syncNormalizesAndLogoutRemovesCredentialsButKeepsDevice() {
        requireNative()
        var prefs = JsonObject(
            mapOf(
                "sync_device_id" to JsonPrimitive("dev-1"),
                "sync_password_enc" to JsonPrimitive("cipher"),
            ),
        )
        fun set(op: String, value: JsonElement) {
            prefs = applyPatches(prefs, apiProfileJson.parseToJsonElement(call(prefs, op, value)).jsonObject)
        }
        set("setSyncBaseUrl", JsonPrimitive("  https://example.com///  "))
        assertEquals("https://example.com", prefs.getValue("sync_base_url").jsonPrimitive.content)
        set("setSyncUsername", JsonPrimitive("  alice  "))
        assertEquals("alice", prefs.getValue("sync_username").jsonPrimitive.content)
        set("setSyncRootDir", JsonPrimitive(" /// "))
        assertEquals("SimpleChat", prefs.getValue("sync_root_dir").jsonPrimitive.content)
        set("setSyncRootDir", JsonPrimitive(" /chat/sync/ "))
        assertEquals("chat/sync", prefs.getValue("sync_root_dir").jsonPrimitive.content)
        set("setSyncWifiOnly", JsonPrimitive(true))
        assertEquals("true", prefs.getValue("sync_wifi_only").jsonPrimitive.content)
        set("setSyncEnabled", JsonPrimitive(true))
        assertEquals("true", prefs.getValue("sync_enabled").jsonPrimitive.content)
        val lastAt = apiProfileJson.parseToJsonElement(
            call(prefs, "setSyncLastAt", JsonPrimitive(1_234_567_890_123L)),
        ).jsonObject
        assertTrue(lastAt.getValue("patches").jsonArray.any {
            it.jsonObject.getValue("kind").jsonPrimitive.content == "long"
        })
        prefs = applyPatches(prefs, lastAt)
        assertEquals(1_234_567_890_123L, prefs.getValue("sync_last_at").jsonPrimitive.content.toLong())
        set("setSyncDeviceName", JsonPrimitive("  My Pad  "))
        assertEquals("My Pad", prefs.getValue("sync_device_name").jsonPrimitive.content)
        assertEquals("dev-1", prefs.getValue("sync_device_id").jsonPrimitive.content)

        prefs = applyPatches(prefs, apiProfileJson.parseToJsonElement(call(prefs, "clearSyncConfig")).jsonObject)
        assertFalse(prefs.containsKey("sync_base_url"))
        assertFalse(prefs.containsKey("sync_username"))
        assertFalse(prefs.containsKey("sync_password_enc"))
        assertFalse(prefs.containsKey("sync_last_at"))
        assertEquals("false", prefs.getValue("sync_enabled").jsonPrimitive.content)
        assertEquals("dev-1", prefs.getValue("sync_device_id").jsonPrimitive.content)
        assertEquals("My Pad", prefs.getValue("sync_device_name").jsonPrimitive.content)
    }

    @Test
    fun locationRegionIsNormalizedAndMalformedRequestsReject() {
        requireNative()
        val prefs = JsonObject(emptyMap())
        val next = applyPatches(
            prefs,
            apiProfileJson.parseToJsonElement(
                call(prefs, "setLocationRegion", JsonPrimitive("杭州, 浙江\t")),
            ).jsonObject,
        )
        assertEquals("杭州 浙江", next.getValue("location_region").jsonPrimitive.content)
        assertNull(settingsPlan(SettingsCommand.Config("""{"op":"nope","prefs":{}}""")))
        assertNull(settingsPlan(SettingsCommand.Config("""{"op":"setSyncBaseUrl","prefs":{}}""")))
        assertNull(settingsPlan(SettingsCommand.Config("not json")))
    }

    @Test
    fun serviceApiValidatesParametersAndSelectsSearchOrFilesKey() {
        requireNative()
        val prefs = JsonObject(emptyMap())
        val config = ServiceApiConfig(
            enabled = true,
            count = 7,
            longTextChars = 16_000,
            purpose = "user_data",
        )
        val value = apiProfileJson.encodeToJsonElement(ServiceApiConfig.serializer(), config)

        val filesPlan = apiProfileJson.parseToJsonElement(
            call(prefs, "setServiceApi", value, files = true),
        ).jsonObject
        val withFiles = applyPatches(prefs, filesPlan)
        val storedFiles = apiProfileJson.decodeFromString<ServiceApiConfig>(
            withFiles.getValue("files_api_config").jsonPrimitive.content,
        )
        assertEquals(7, storedFiles.count)
        assertEquals("user_data", storedFiles.purpose)
        assertFalse(withFiles.containsKey("search_api_config"))

        val searchPlan = apiProfileJson.parseToJsonElement(
            call(prefs, "setServiceApi", value, files = false),
        ).jsonObject
        val withSearch = applyPatches(prefs, searchPlan)
        assertTrue(withSearch.containsKey("search_api_config"))
        assertFalse(withSearch.containsKey("files_api_config"))

        for (bad in listOf(
            config.copy(count = 0),
            config.copy(count = 51),
            config.copy(longTextChars = 3_999),
            config.copy(longTextChars = 1_000_001),
            config.copy(purpose = "bogus"),
        )) {
            val response = apiProfileJson.parseToJsonElement(
                call(
                    prefs,
                    "setServiceApi",
                    apiProfileJson.encodeToJsonElement(ServiceApiConfig.serializer(), bad),
                    files = true,
                ),
            ).jsonObject
            assertEquals("invalid", response.getValue("error").jsonPrimitive.content)
        }
    }
}
