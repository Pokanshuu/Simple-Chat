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
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned connection/model/API-key/web-search settings
 * writes (`chat_ui::settings_connection`, Round 181).
 */
class SettingsConnectionPlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; connection plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun apply(prefs: JsonObject, op: String, vararg extras: Pair<String, JsonElement>): JsonObject {
        val request = buildJsonObject {
            put("op", op)
            put("prefs", prefs)
            put("legacyProfileName", "DeepSeek")
            extras.forEach { (key, value) -> put(key, value) }
        }
        val raw = settingsPlan(SettingsCommand.Connection(request.toString()))
        assertNotNull("plan for $op", raw)
        val plan = apiProfileJson.parseToJsonElement(raw!!).jsonObject
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan.getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    private fun base(): JsonObject = JsonObject(
        mapOf(
            "provider_id" to JsonPrimitive("DEEPSEEK"),
            "base_url" to JsonPrimitive("https://api.deepseek.com"),
            "model_id" to JsonPrimitive("deepseek-flash"),
            "model_ids" to JsonPrimitive("a\nb"),
            "model_context_windows" to JsonPrimitive("""{"a":1}"""),
            "model_metadata" to JsonPrimitive("""{"a":{}}"""),
            "model_overrides" to JsonPrimitive("""{"a":{}}"""),
            "api_key_enc" to JsonPrimitive("old-enc"),
        ),
    )

    @Test
    fun endpointRulesInvalidateCatalogAndRefreshActiveProfile() {
        requireNative()
        var prefs = base()
        prefs = apply(prefs, "setBaseUrl", "baseUrl" to JsonPrimitive("  https://api.deepseek.com  "))
        assertTrue(prefs.containsKey("model_ids"))
        assertTrue(prefs.containsKey("model_overrides"))

        prefs = apply(prefs, "setBaseUrl", "baseUrl" to JsonPrimitive("https://gw.example/v1"))
        assertFalse(prefs.containsKey("model_ids"))
        assertFalse(prefs.containsKey("model_context_windows"))
        assertFalse(prefs.containsKey("model_metadata"))
        assertFalse(prefs.containsKey("model_overrides"))
        assertEquals("https://gw.example/v1", prefs.getValue("base_url").jsonPrimitive.content)
        val profile = apiProfileJson.decodeFromString<List<ApiProfile>>(
            prefs.getValue("api_profiles_v1").jsonPrimitive.content,
        ).single()
        assertEquals("https://gw.example/v1", profile.baseUrl)

        prefs = apply(prefs, "setProvider", "providerId" to JsonPrimitive("CUSTOM"), "baseUrl" to JsonPrimitive("https://gw.example/v2"), "modelId" to JsonPrimitive("m2"))
        assertEquals("CUSTOM", prefs.getValue("provider_id").jsonPrimitive.content)
        assertEquals("m2", prefs.getValue("model_id").jsonPrimitive.content)
    }

    @Test
    fun apiKeyWebSearchAndExpectedProfileGuardUseRustRules() {
        requireNative()
        var prefs = base()
        prefs = apply(
            prefs,
            "setApiKey",
            "apiKey" to JsonPrimitive(" sk-\nnew "),
            "encryptedApiKey" to JsonPrimitive("new-enc"),
        )
        assertEquals("new-enc", prefs.getValue("api_key_enc").jsonPrimitive.content)
        assertFalse(prefs.containsKey("api_key"))
        assertFalse(prefs.containsKey("model_ids"))
        var profile = apiProfileJson.decodeFromString<List<ApiProfile>>(
            prefs.getValue("api_profiles_v1").jsonPrimitive.content,
        ).single()
        assertEquals("new-enc", profile.apiKeyEncrypted)

        prefs = apply(prefs, "ensure")
        val before = prefs
        prefs = apply(
            prefs,
            "setModel",
            "modelId" to JsonPrimitive("other"),
            "expectedProfileId" to JsonPrimitive("stale"),
        )
        assertEquals(before.getValue("model_id"), prefs.getValue("model_id"))
        prefs = apply(
            prefs,
            "setWebSearch",
            "enabled" to JsonPrimitive(true),
            "expectedProfileId" to JsonPrimitive("legacy"),
            "writeId" to JsonPrimitive("w1"),
        )
        assertEquals("true", prefs.getValue("web_search").jsonPrimitive.content)
        assertEquals("w1", prefs.getValue("web_search_write_id").jsonPrimitive.content)
        profile = apiProfileJson.decodeFromString<List<ApiProfile>>(
            prefs.getValue("api_profiles_v1").jsonPrimitive.content,
        ).single()
        assertTrue(profile.webSearch)

        prefs = apply(prefs, "setApiKey", "apiKey" to JsonPrimitive("   "))
        assertFalse(prefs.containsKey("api_key_enc"))
    }
}
