package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import com.simplechat.app.net.ProviderKind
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for the Rust-planned API-profile registry transactions
 * (`chat_ui::settings_profiles`, Round 180). The Kotlin DataStore adapter
 * applies these patches; API29 services covers that end-to-end path.
 */
class SettingsProfilePlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; profile plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun plan(prefs: JsonObject, op: String, vararg extras: Pair<String, JsonElement>): JsonObject? {
        val request = buildJsonObject {
            put("op", op)
            put("prefs", prefs)
            put("legacyProfileName", "DeepSeek")
            put("nowMillis", 1000L)
            extras.forEach { (key, value) -> put(key, value) }
        }
        val raw = settingsPlan(SettingsCommand.Profiles(request.toString())) ?: return null
        return (apiProfileJson.parseToJsonElement(raw) as JsonObject)
    }

    private fun apply(prefs: JsonObject, plan: JsonObject): JsonObject {
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan.getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    private fun profile(prefs: JsonObject, id: String): ApiProfile? {
        val request = buildJsonObject {
            put("prefs", prefs)
            put("legacyProfileName", "DeepSeek")
            put("id", id)
        }
        val raw = settingsPlan(SettingsCommand.ProfileGet(request.toString())) ?: return null
        return apiProfileJson.decodeFromString(ApiProfile.serializer(), raw)
    }

    @Test
    fun ensureThenCreateCopyAndSelectFlowThroughPatches() {
        requireNative()
        var prefs = JsonObject(
            mapOf(
                "provider_id" to JsonPrimitive("DEEPSEEK"),
                "base_url" to JsonPrimitive("https://api.deepseek.com"),
                "model_id" to JsonPrimitive("deepseek-flash"),
                "api_key" to JsonPrimitive("plain-key"),
            ),
        )
        val ensure = plan(prefs, "ensure", "encryptedLegacyKey" to JsonPrimitive("enc-key"))!!
        prefs = apply(prefs, ensure)
        assertFalse(prefs.containsKey("api_key"))
        assertEquals("enc-key", prefs.getValue("api_key_enc").jsonPrimitive.content)
        assertEquals("legacy", prefs.getValue("active_api_profile").jsonPrimitive.content)

        val created = plan(
            prefs,
            "create",
            "name" to JsonPrimitive("Copy"),
            "copyCurrent" to JsonPrimitive(true),
            "newProfileId" to JsonPrimitive("p2"),
        )!!
        prefs = apply(prefs, created)
        assertEquals("p2", prefs.getValue("active_api_profile").jsonPrimitive.content)
        val copy = profile(prefs, "p2")!!
        assertEquals("Copy", copy.name)
        assertEquals("DEEPSEEK", copy.providerId)
        assertEquals("enc-key", copy.apiKeyEncrypted)

        val selected = plan(prefs, "select", "id" to JsonPrimitive("legacy"))!!
        prefs = apply(prefs, selected)
        assertEquals("legacy", prefs.getValue("active_api_profile").jsonPrimitive.content)
        assertNotNull(profile(prefs, "legacy"))

        val renamed = plan(
            prefs,
            "rename",
            "id" to JsonPrimitive("p2"),
            "name" to JsonPrimitive("Renamed"),
        )!!
        prefs = apply(prefs, renamed)
        assertEquals("Renamed", profile(prefs, "p2")!!.name)

        val deleted = plan(prefs, "delete", "id" to JsonPrimitive("p2"))!!
        prefs = apply(prefs, deleted)
        assertNull(profile(prefs, "p2"))
        assertNull(plan(prefs, "delete", "id" to JsonPrimitive("legacy")))
        assertNotNull(profile(prefs, "legacy"))
    }

    @Test
    fun providerSwitchUsesNewProfileIdAndBlankNamesAreRejected() {
        requireNative()
        var prefs = JsonObject(
            mapOf(
                "provider_id" to JsonPrimitive("DEEPSEEK"),
                "base_url" to JsonPrimitive("https://api.deepseek.com"),
                "model_id" to JsonPrimitive("deepseek-flash"),
            ),
        )
        prefs = apply(prefs, plan(prefs, "ensure")!!)
        val switched = plan(
            prefs,
            "selectProvider",
            "providerId" to JsonPrimitive(ProviderKind.OPENCODE_GO.name),
            "providerName" to JsonPrimitive("OpenCode"),
            "providerBaseUrl" to JsonPrimitive(ProviderKind.OPENCODE_GO.defaultBaseUrl),
            "providerDefaultModel" to JsonPrimitive(ProviderKind.OPENCODE_GO.defaultModel),
            "newProfileId" to JsonPrimitive("p3"),
        )!!
        prefs = apply(prefs, switched)
        assertEquals("OPENCODE_GO", prefs.getValue("provider_id").jsonPrimitive.content)
        assertEquals("p3", prefs.getValue("active_api_profile").jsonPrimitive.content)
        assertEquals("p3", profile(prefs, "p3")!!.id)
        assertNull(plan(prefs, "create", "name" to JsonPrimitive("  "), "newProfileId" to JsonPrimitive("x")))
    }

    @Test
    fun legacySeedMigrationKeepsOnboardingOnlyWhenSettingsExist() {
        requireNative()
        val empty = JsonObject(emptyMap())
        val seed = apply(empty, plan(empty, "migrateLegacySeed")!!)
        assertEquals("false", seed.getValue("onboarding_complete").jsonPrimitive.content)
        assertEquals("legacy", seed.getValue("active_api_profile").jsonPrimitive.content)

        val existing = JsonObject(
            mapOf(
                "theme_mode" to JsonPrimitive("DARK"),
                "onboarding_complete" to JsonPrimitive(true),
            ),
        )
        val kept = apply(existing, plan(existing, "migrateLegacySeed")!!)
        assertEquals("true", kept.getValue("onboarding_complete").jsonPrimitive.content)
        assertNotNull(kept.getValue("api_profiles_v1").jsonPrimitive.content)

        val declined = JsonObject(
            mapOf(
                "theme_mode" to JsonPrimitive("DARK"),
                "onboarding_complete" to JsonPrimitive(false),
            ),
        )
        val keptDeclined = apply(declined, plan(declined, "migrateLegacySeed")!!)
        assertEquals("false", keptDeclined.getValue("onboarding_complete").jsonPrimitive.content)
    }
}
