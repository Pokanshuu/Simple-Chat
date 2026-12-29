package com.simplechat.app.data

import com.simplechat.core.SettingsCommand
import com.simplechat.core.SettingsCore
import com.simplechat.core.SettingsException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * JNI contract for Rust-planned behavior/display settings writes
 * (`chat_ui::settings_behavior`, Round 185).
 */
class SettingsBehaviorPlanTest {
    private val settingsCore by lazy { SettingsCore(null) }

    private fun settingsPlan(command: SettingsCommand): String? =
        try { settingsCore.plan(command).rawJson } catch (_: SettingsException) { null }

    private fun requireNative() {
        assumeTrue(
            "NativeCore.enabled=false; behavior plan tests need RUST_ENABLED=true",
            NativeCore.enabled,
        )
    }

    private fun plan(prefs: JsonObject, extras: JsonObject): JsonObject {
        val request = buildJsonObject {
            put("prefs", prefs)
            extras.forEach { (key, value) -> put(key, value) }
        }
        val raw = settingsPlan(SettingsCommand.Behavior(request.toString()))
        assertNotNull("behavior plan for ${extras["op"]}", raw)
        return apiProfileJson.parseToJsonElement(raw!!).jsonObject
    }

    private fun applyBehavior(prefs: JsonObject, op: String, extras: JsonObject = buildJsonObject {}): JsonObject {
        val requestExtras = buildJsonObject {
            put("op", op)
            extras.forEach { (key, value) -> put(key, value) }
        }
        val next = LinkedHashMap<String, JsonElement>(prefs)
        plan(prefs, requestExtras).getValue("patches").jsonArray.forEach { element ->
            val patch = element.jsonObject
            val key = patch.getValue("key").jsonPrimitive.content
            val value = patch["value"]
            if (value == null || value is JsonNull) next.remove(key) else next[key] = value
        }
        return JsonObject(next)
    }

    private fun thinking(prefs: JsonObject): JsonObject =
        apiProfileJson.parseToJsonElement(
            prefs.getValue("thinking_display").jsonPrimitive.content,
        ).jsonObject

    @Test
    fun thinkingPolicyMirrorsLegacyCollapseAndRejectsUnknownEnums() {
        requireNative()
        var prefs = JsonObject(emptyMap())
        prefs = applyBehavior(
            prefs,
            "setThinkingDisplay",
            buildJsonObject {
                put("value", buildJsonObject {
                    put("expand", true)
                    put("during", "PARTIAL")
                    put("after", "EXPAND")
                })
            },
        )
        assertEquals("PARTIAL", thinking(prefs).getValue("during").jsonPrimitive.content)
        assertEquals("false", prefs.getValue("auto_collapse_thinking").jsonPrimitive.content)

        prefs = applyBehavior(prefs, "setAutoCollapseThinking", buildJsonObject { put("value", true) })
        val collapsed = thinking(prefs)
        assertEquals("false", collapsed.getValue("expand").jsonPrimitive.content)
        assertEquals("FULL", collapsed.getValue("during").jsonPrimitive.content)
        assertEquals("COLLAPSE", collapsed.getValue("after").jsonPrimitive.content)
        assertEquals("true", prefs.getValue("auto_collapse_thinking").jsonPrimitive.content)

        prefs = applyBehavior(prefs, "setAutoCollapseThinking", buildJsonObject { put("value", false) })
        val expanded = thinking(prefs)
        assertEquals("true", expanded.getValue("expand").jsonPrimitive.content)
        assertEquals("PARTIAL", expanded.getValue("during").jsonPrimitive.content)
        assertEquals("EXPAND", expanded.getValue("after").jsonPrimitive.content)
        assertEquals("false", prefs.getValue("auto_collapse_thinking").jsonPrimitive.content)

        val invalid = buildJsonObject {
            put("op", "setThinkingDisplay")
            put("prefs", prefs)
            put("value", buildJsonObject {
                put("expand", true)
                put("during", "BOGUS")
                put("after", "EXPAND")
            })
        }
        assertNull(settingsPlan(SettingsCommand.Behavior(invalid.toString())))
    }

    @Test
    fun numericThresholdsClampAndFlagsUseTheirDataStoreKeys() {
        requireNative()
        var prefs = JsonObject(emptyMap())
        prefs = applyBehavior(prefs, "setAutoCompactThresholdPercent", buildJsonObject { put("value", 10) })
        assertEquals("25", prefs.getValue("auto_compact_threshold_percent").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setAutoCompactThresholdPercent", buildJsonObject { put("value", 250) })
        assertEquals("100", prefs.getValue("auto_compact_threshold_percent").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setAutoCompactThresholdPercent", buildJsonObject { put("value", 42) })
        assertEquals("42", prefs.getValue("auto_compact_threshold_percent").jsonPrimitive.content)

        prefs = applyBehavior(prefs, "setCrossChatMemoryLimit", buildJsonObject { put("value", 0) })
        assertEquals("1", prefs.getValue("cross_chat_memory_limit").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setCrossChatMemoryLimit", buildJsonObject { put("value", 99) })
        assertEquals("10", prefs.getValue("cross_chat_memory_limit").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setCrossChatMemoryLimit", buildJsonObject { put("value", 5) })
        assertEquals("5", prefs.getValue("cross_chat_memory_limit").jsonPrimitive.content)

        val flags = listOf(
            "setTimeAwareness" to "time_awareness",
            "setBanEnglishThinking" to "ban_english_thinking",
            "setHoldToTalk" to "hold_to_talk",
            "setCrossChatMemory" to "cross_chat_memory",
            "setShowImageSkipNotice" to "show_image_skip_notice",
            "setSearchInactiveBranches" to "search_inactive_branches",
            "setSearchReasoning" to "search_reasoning",
            "setReadAloudEnabled" to "read_aloud_enabled",
            "setAutoReadAloud" to "auto_read_aloud",
            "setLoadingWordsUseThemeColor" to "loading_words_use_theme_color",
        )
        flags.forEach { (op, key) ->
            prefs = applyBehavior(prefs, op, buildJsonObject { put("value", true) })
            assertEquals(op, "true", prefs.getValue(key).jsonPrimitive.content)
        }
        prefs = applyBehavior(prefs, "setDefaultMode", buildJsonObject { put("value", "CREATIVE") })
        assertEquals("CREATIVE", prefs.getValue("default_mode").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setLanguage", buildJsonObject { put("value", "en") })
        assertEquals("en", prefs.getValue("language_id").jsonPrimitive.content)
    }

    @Test
    fun ttsBlankClearsKeysAndPresetsDeduplicate() {
        requireNative()
        var prefs = JsonObject(emptyMap())
        prefs = applyBehavior(prefs, "setTtsVoice", buildJsonObject { put("name", " Cherry "); put("label", "Cherry") })
        assertEquals(" Cherry ", prefs.getValue("tts_voice_name").jsonPrimitive.content)
        assertEquals("Cherry", prefs.getValue("tts_voice_label").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "setTtsVoice", buildJsonObject { put("name", "   "); put("label", "ignored") })
        assertFalse(prefs.containsKey("tts_voice_name"))
        assertFalse(prefs.containsKey("tts_voice_label"))

        prefs = JsonObject(
            mapOf(
                "removed_preset_ids" to kotlinx.serialization.json.JsonPrimitive("p1,p2,,p3"),
                "show_retry_skip_notice" to kotlinx.serialization.json.JsonPrimitive(true),
            ),
        )
        prefs = applyBehavior(prefs, "markPresetRemoved", buildJsonObject { put("presetId", "p2") })
        assertEquals("p1,p2,p3", prefs.getValue("removed_preset_ids").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "markPresetRemoved", buildJsonObject { put("presetId", "p4") })
        assertEquals("p1,p2,p3,p4", prefs.getValue("removed_preset_ids").jsonPrimitive.content)
        prefs = applyBehavior(prefs, "muteRetrySkipNotice")
        assertEquals("false", prefs.getValue("show_retry_skip_notice").jsonPrimitive.content)

        assertNull(settingsPlan(SettingsCommand.Behavior("""{"op":"nope","prefs":{}}""")))
        assertNull(settingsPlan(SettingsCommand.Behavior("not json")))
    }

    @Test
    fun loadingWordsAddRenameRemoveNormalizeAndClearKey() {
        requireNative()
        fun words(prefs: JsonObject): List<String> =
            apiProfileJson.parseToJsonElement(
                prefs.getValue("loading_words").jsonPrimitive.content,
            ).jsonArray.map { it.jsonPrimitive.content }

        var prefs = applyBehavior(
            JsonObject(mapOf("loading_words" to kotlinx.serialization.json.JsonPrimitive("[\"a\",\"\",\"b\",\"a\"]"))),
            "addLoadingWord",
            buildJsonObject { put("word", "c") },
        )
        assertEquals(listOf("a", "b", "c"), words(prefs))
        prefs = applyBehavior(prefs, "addLoadingWord", buildJsonObject { put("word", "b") })
        assertEquals(listOf("a", "b", "c"), words(prefs))
        prefs = applyBehavior(prefs, "renameLoadingWord", buildJsonObject {
            put("oldWord", "a")
            put("newWord", "alpha")
        })
        assertEquals(listOf("alpha", "b", "c"), words(prefs))
        prefs = applyBehavior(prefs, "renameLoadingWord", buildJsonObject {
            put("oldWord", "alpha")
            put("newWord", "b")
        })
        assertEquals(listOf("alpha", "b", "c"), words(prefs))
        prefs = applyBehavior(prefs, "removeLoadingWord", buildJsonObject { put("word", "b") })
        assertEquals(listOf("alpha", "c"), words(prefs))
        prefs = applyBehavior(prefs, "removeLoadingWord", buildJsonObject { put("word", "alpha") })
        prefs = applyBehavior(prefs, "removeLoadingWord", buildJsonObject { put("word", "c") })
        assertFalse(prefs.containsKey("loading_words"))
    }
}
