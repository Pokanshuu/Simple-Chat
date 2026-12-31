package com.simplechat.app.net

import com.simplechat.core.ModelCapabilityOverride as FfiModelCapabilityOverride
import com.simplechat.core.RemoteModelMetadata as FfiRemoteModelMetadata
import com.simplechat.core.clampOutputTokens as ffiClampOutputTokens
import com.simplechat.core.claudeAdaptiveModel as ffiClaudeAdaptiveModel
import com.simplechat.core.compatibleBaseline as ffiCompatibleBaseline
import com.simplechat.core.defaultContextWindow as ffiDefaultContextWindow
import com.simplechat.core.disabledReasoningEffort as ffiDisabledReasoningEffort
import com.simplechat.core.knownModels as ffiKnownModels
import com.simplechat.core.mergeModels as ffiMergeModels
import com.simplechat.core.minimumRequiredEffort as ffiMinimumRequiredEffort
import com.simplechat.core.modernClaudeBaseline as ffiModernClaudeBaseline
import com.simplechat.core.modernGptBaseline as ffiModernGptBaseline
import com.simplechat.core.pickerModels as ffiPickerModels
import com.simplechat.core.providerDefaultBaseUrl as ffiProviderDefaultBaseUrl
import com.simplechat.core.providerDefaultModel as ffiProviderDefaultModel
import com.simplechat.core.providerModelListNeedsAuth as ffiProviderModelListNeedsAuth
import com.simplechat.core.resolveModelInfo as ffiResolveModelInfo
import com.simplechat.core.resolveReasoningEffort as ffiResolveReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-7 UniFFI contract: model capabilities, built-in tables and derivation
 * rules live in Rust `chat_core::model_registry`; Kotlin `Provider.kt` /
 * `ModernModelCatalog.kt` only map these records to platform types.
 *
 * The exhaustive pre-migration-Kotlin golden lives in Rust
 * (`crates/chat-core/src/model_registry_golden.json`, 2650 cases). These tests
 * pin the generated binding names/shapes and the Kotlin adapter.
 */
class ModelRegistryFfiTest {

    @Test
    fun `provider defaults are owned by Rust`() {
        assertEquals("https://api.deepseek.com", ffiProviderDefaultBaseUrl("DEEPSEEK"))
        assertEquals("https://opencode.ai/zen/go/v1", ffiProviderDefaultBaseUrl("OPENCODE_GO"))
        assertEquals("", ffiProviderDefaultBaseUrl("CUSTOM"))
        assertEquals("deepseek-flash", ffiProviderDefaultModel("DEEPSEEK"))
        assertEquals("deepseek-v4-flash", ffiProviderDefaultModel("OPENCODE_GO"))
        assertEquals("", ffiProviderDefaultModel("CUSTOM"))
        assertTrue(ffiProviderModelListNeedsAuth("DEEPSEEK"))
        assertFalse(ffiProviderModelListNeedsAuth("OPENCODE_GO"))
        assertTrue(ffiProviderModelListNeedsAuth("CUSTOM"))
        assertEquals(128_000, ffiDefaultContextWindow())

        for (kind in ProviderKind.entries) {
            assertEquals(ffiProviderDefaultBaseUrl(kind.name), kind.defaultBaseUrl)
            assertEquals(ffiProviderDefaultModel(kind.name), kind.defaultModel)
            assertEquals(ffiProviderModelListNeedsAuth(kind.name), kind.modelListNeedsAuth)
        }
    }

    @Test
    fun `all built-in rows are exposed and resolve without adapter drift`() {
        val deepseek = ffiKnownModels("DEEPSEEK")
        val opencode = ffiKnownModels("OPENCODE_GO")
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), deepseek.map { it.id })
        assertEquals(32, opencode.size)
        assertTrue(ffiKnownModels("CUSTOM").isEmpty())
        assertEquals(34, deepseek.size + opencode.size)

        for (kind in ProviderKind.entries) {
            val ffiRows = ffiKnownModels(kind.name)
            val appRows = ModelCatalog.knownModels(kind)
            assertEquals(ffiRows.size, appRows.size)
            for (index in ffiRows.indices) {
                val row = ffiRows[index]
                val app = appRows[index]
                assertEquals(row.id, app.id)
                assertEquals(row.displayName, app.displayName)
                assertEquals(row.supportsVision, app.supportsVision)
                assertEquals(row.supportsThinking, app.supportsThinking)
                assertEquals(row.contextWindow, app.contextWindow)
                assertEquals(row.maxOutputTokens, app.maxOutputTokens)
                assertEquals(row.effortLevels, app.effortLevels)
                assertEquals(row.reasoningWire, app.reasoningWire.name)
                assertEquals(row.completionTokenField, app.completionTokenField)
                // With empty maps, resolving a built-in id returns its row.
                val resolved = ffiResolveModelInfo(
                    kind.name,
                    row.id,
                    emptyMap(),
                    emptyMap(),
                    emptyMap(),
                )
                assertEquals(row, resolved)
            }
        }
    }

    @Test
    fun `manual override beats remote metadata beats baseline`() {
        // Baseline: deepseek-flash is vision+thinking 1M in the global table.
        val baseline = ffiResolveModelInfo(
            "CUSTOM",
            "deepseek-flash",
            emptyMap(),
            emptyMap(),
            emptyMap(),
        )
        assertTrue(baseline.supportsVision)
        assertTrue(baseline.supportsThinking)
        assertEquals(1_000_000, baseline.contextWindow)
        assertEquals("DeepSeek V4.1 Flash", baseline.displayName)
        assertEquals("DEEPSEEK", baseline.reasoningWire)

        val contextWindows = mapOf("deepseek-flash" to 65_536)
        val metadata = mapOf(
            "deepseek-flash" to FfiRemoteModelMetadata(
                name = "Gateway Flash",
                supportsVision = false,
                supportsThinking = false,
                effortLevels = listOf("high", "max"),
                reasoningWire = "REASONING_OBJECT",
                maxOutputTokens = 2_048,
            ),
        )
        val remote = ffiResolveModelInfo(
            "CUSTOM",
            "deepseek-flash",
            contextWindows,
            metadata,
            emptyMap(),
        )
        assertEquals("Gateway Flash", remote.displayName)
        assertFalse(remote.supportsVision)
        assertFalse(remote.supportsThinking)
        assertEquals(65_536, remote.contextWindow)
        assertEquals(2_048, remote.maxOutputTokens)
        assertEquals(listOf("high", "max"), remote.effortLevels)
        assertEquals("REASONING_OBJECT", remote.reasoningWire)
        assertFalse(remote.completionTokenField)

        val overrides = mapOf(
            "deepseek-flash" to FfiModelCapabilityOverride(
                vision = true,
                thinking = true,
                contextWindow = 32_768,
                reasoningWire = "EFFORT",
            ),
        )
        val manual = ffiResolveModelInfo(
            "CUSTOM",
            "deepseek-flash",
            contextWindows,
            metadata,
            overrides,
        )
        assertTrue(manual.supportsVision)
        assertTrue(manual.supportsThinking)
        assertEquals(32_768, manual.contextWindow)
        assertEquals("EFFORT", manual.reasoningWire)
        assertEquals("Gateway Flash", manual.displayName)
        // Remote max output survives a manual override (no override field).
        assertEquals(2_048, manual.maxOutputTokens)
        // Manual thinking=true + remote supportsThinking=false drops the remote
        // effort levels and falls back to the baseline (deepseek-flash: none).
        assertNull(manual.effortLevels)
        // Adapter returns the same values as the raw FFI record.
        val adapted = ModelCatalog.find(
            ProviderKind.CUSTOM,
            "deepseek-flash",
            contextWindows,
            mapOf(
                "deepseek-flash" to RemoteModelMetadata(
                    name = "Gateway Flash",
                    supportsVision = false,
                    supportsThinking = false,
                    effortLevels = listOf("high", "max"),
                    reasoningWire = ReasoningWire.REASONING_OBJECT,
                    maxOutputTokens = 2_048,
                ),
            ),
            mapOf(
                "deepseek-flash" to ModelCapabilityOverride(
                    vision = true,
                    thinking = true,
                    contextWindow = 32_768,
                    reasoningWire = ReasoningWire.EFFORT,
                ),
            ),
        )
        assertEquals(manual.id, adapted.id)
        assertEquals(manual.displayName, adapted.displayName)
        assertEquals(manual.supportsVision, adapted.supportsVision)
        assertEquals(manual.supportsThinking, adapted.supportsThinking)
        assertEquals(manual.contextWindow, adapted.contextWindow)
        assertEquals(manual.maxOutputTokens, adapted.maxOutputTokens)
        assertEquals(manual.effortLevels, adapted.effortLevels)
        assertEquals(manual.reasoningWire, adapted.reasoningWire.name)
        assertEquals(manual.completionTokenField, adapted.completionTokenField)
    }

    @Test
    fun `unknown models are conservative and provider tables take priority`() {
        val unknown = ffiResolveModelInfo(
            "CUSTOM",
            "totally-unknown-model",
            emptyMap(),
            emptyMap(),
            emptyMap(),
        )
        assertEquals("totally-unknown-model", unknown.id)
        assertEquals("totally-unknown-model", unknown.displayName)
        assertFalse(unknown.supportsVision)
        assertFalse(unknown.supportsThinking)
        assertEquals(128_000, unknown.contextWindow)
        assertNull(unknown.maxOutputTokens)
        assertNull(unknown.effortLevels)
        // resolveModelInfo falls back to EFFORT for unknown models.
        assertEquals("EFFORT", unknown.reasoningWire)
        assertFalse(unknown.completionTokenField)

        // Same id, different provider tables: OpenCode Go marks flash as
        // non-vision; DeepSeek official marks it vision-capable.
        assertFalse(
            ffiResolveModelInfo("OPENCODE_GO", "deepseek-flash", emptyMap(), emptyMap(), emptyMap())
                .supportsVision,
        )
        assertTrue(
            ffiResolveModelInfo("DEEPSEEK", "deepseek-flash", emptyMap(), emptyMap(), emptyMap())
                .supportsVision,
        )
        // `deepseek/` prefix and case folding still find the built-in row.
        val prefixed = ffiResolveModelInfo(
            "CUSTOM",
            "DeepSeek/DeepSeek-Flash",
            emptyMap(),
            emptyMap(),
            emptyMap(),
        )
        assertEquals("DeepSeek V4.1 Flash", prefixed.displayName)
        assertEquals(1_000_000, prefixed.contextWindow)
        assertTrue(prefixed.supportsVision)
    }

    @Test
    fun `picker and merge handle empty listings and remote order`() {
        // Empty remote listing: built-in catalog for providers, empty for custom.
        assertEquals(
            listOf("deepseek-flash", "deepseek-v4-pro"),
            ffiPickerModels("DEEPSEEK", emptyList(), emptyMap(), emptyMap(), emptyMap()).map { it.id },
        )
        assertEquals(32, ffiPickerModels("OPENCODE_GO", emptyList(), emptyMap(), emptyMap(), emptyMap()).size)
        assertTrue(ffiPickerModels("CUSTOM", emptyList(), emptyMap(), emptyMap(), emptyMap()).isEmpty())

        // Remote ids first in server order (trimmed, de-duplicated), then
        // built-in ids not already covered.
        assertEquals(
            listOf("gpt-5-mini", "gpt-5"),
            ffiPickerModels(
                "CUSTOM",
                listOf("gpt-5-mini", "gpt-5", "gpt-5-mini"),
                emptyMap(),
                emptyMap(),
                emptyMap(),
            ).map { it.id },
        )
        assertEquals(
            listOf("deepseek-v4-pro", "deepseek-flash"),
            ffiPickerModels(
                "DEEPSEEK",
                listOf(" deepseek-v4-pro "),
                emptyMap(),
                emptyMap(),
                emptyMap(),
            ).map { it.id },
        )
        assertEquals(
            listOf("glm-5.2", "deepseek-flash", "deepseek-v4-pro"),
            ffiPickerModels(
                "DEEPSEEK",
                listOf("glm-5.2", "deepseek-flash"),
                emptyMap(),
                emptyMap(),
                emptyMap(),
            ).map { it.id },
        )

        // Merge: empty listing falls back to provider catalog; otherwise each
        // listed id resolves and keeps the server order.
        assertEquals(2, ffiMergeModels("DEEPSEEK", emptyList()).size)
        assertTrue(ffiMergeModels("CUSTOM", emptyList()).isEmpty())
        val merged = ffiMergeModels("OPENCODE_GO", listOf("brand-new-model", "deepseek-v4-flash"))
        assertEquals(listOf("brand-new-model", "deepseek-v4-flash"), merged.map { it.id })
        assertFalse(merged[0].supportsVision)
        assertTrue(merged[1].supportsThinking)
        assertEquals(1_000_000, merged[1].contextWindow)
    }

    @Test
    fun `effort clamping and modern baselines are exposed through FFI`() {
        // Output budget clamping.
        assertEquals(4_096, ffiClampOutputTokens(5_000, 4_096))
        assertEquals(1_000, ffiClampOutputTokens(1_000, 4_096))
        assertEquals(1_000, ffiClampOutputTokens(1_000, null))
        assertNull(ffiClampOutputTokens(0, 4_096))
        assertNull(ffiClampOutputTokens(-1, 4_096))
        assertNull(ffiClampOutputTokens(null, 4_096))

        // Effort matching: preserve advertised, otherwise nearest enabled.
        assertEquals(
            "high",
            ffiResolveReasoningEffort("max", listOf("none", "low", "high")),
        )
        assertEquals("low", ffiResolveReasoningEffort("none", listOf("none", "low")))
        assertEquals("low", ffiResolveReasoningEffort("minimal", listOf("low", "medium", "high")))
        assertEquals("custom", ffiResolveReasoningEffort("custom", null))
        assertNull(ffiResolveReasoningEffort(null, listOf("low", "high")))
        assertNull(ffiResolveReasoningEffort("low", emptyList()))

        // Minimum / disabled reasoning effort.
        assertEquals(
            "low",
            ffiMinimumRequiredEffort("google/gemini-3.8-flash", true, "EFFORT", null),
        )
        assertEquals(
            "minimal",
            ffiMinimumRequiredEffort(
                "gemini-3.5-flash-lite",
                true,
                "EFFORT",
                listOf("minimal", "low", "medium", "high"),
            ),
        )
        assertNull(
            ffiMinimumRequiredEffort(
                "gemini-2.5-flash",
                true,
                "EFFORT",
                listOf("none", "low", "medium", "high"),
            ),
        )
        assertNull(
            ffiMinimumRequiredEffort("gemini-3.8-flash", true, "DEEPSEEK", null),
        )
        assertNull(
            ffiMinimumRequiredEffort("gemini-3.8-flash", false, "EFFORT", null),
        )
        // GPT baseline efforts are consulted only for the mandatory check and
        // off-level check; without explicit levels the old Kotlin returns None
        // for gpt-5.2 (baseline contains "none") and "minimal" is not reached.
        assertNull(ffiMinimumRequiredEffort("gpt-5.2", true, "EFFORT", null))
        assertEquals(
            "low",
            ffiMinimumRequiredEffort(
                "gpt-6.2-sol",
                true,
                "EFFORT",
                listOf("low", "medium", "high", "xhigh", "max"),
            ),
        )
        assertEquals(
            "none",
            ffiDisabledReasoningEffort(
                "gpt-5.2",
                true,
                "EFFORT",
                listOf("none", "low", "medium", "high", "xhigh"),
            ),
        )
        assertEquals(
            "off",
            ffiDisabledReasoningEffort("gemini-3.8-flash", true, "EFFORT", listOf("off", "high")),
        )
        assertNull(ffiDisabledReasoningEffort("deepseek-flash", true, "DEEPSEEK", null))

        // Modern GPT baseline through the FFI surface.
        val gpt = ffiModernGptBaseline("openai/gpt-6.2-astra-2026-11-17")
        assertNotNull(gpt)
        gpt!!
        assertEquals(1_050_000, gpt.contextWindow)
        assertEquals(128_000, gpt.maxOutputTokens)
        assertTrue(gpt.supportsVision)
        assertTrue(gpt.supportsThinking)
        assertEquals(listOf("low", "medium", "high", "xhigh", "max"), gpt.effortLevels)
        assertEquals("EFFORT", gpt.reasoningWire)
        assertTrue(gpt.completionTokenField)
        assertEquals(
            listOf("none", "low", "medium", "high", "xhigh", "max"),
            ffiModernGptBaseline("gpt-6.1-terra")!!.effortLevels,
        )
        // Search-only model has a 200K window and no vision/thinking baseline.
        val search = ffiModernGptBaseline("gpt-5-search-api")!!
        assertEquals(200_000, search.contextWindow)
        assertFalse(search.supportsVision)
        assertFalse(search.supportsThinking)
        assertNull(ffiModernGptBaseline("gpt-4o"))

        // Modern Claude (adaptive and legacy) baselines.
        val adaptive = ffiClaudeAdaptiveModel("anthropic/claude-opus-5.5")!!
        assertEquals(1_000_000, adaptive.contextWindow)
        assertEquals(128_000, adaptive.outputTokens)
        assertEquals(listOf("low", "medium", "high", "xhigh", "max"), adaptive.efforts)
        assertFalse(adaptive.acceptsTemperature)
        assertTrue(adaptive.explicitDisplay)
        assertFalse(adaptive.canDisableThinking)

        val sonnet = ffiClaudeAdaptiveModel("claude-sonnet-4-6")!!
        assertEquals(64_000, sonnet.outputTokens)
        assertEquals(listOf("low", "medium", "high", "max"), sonnet.efforts)
        assertTrue(sonnet.acceptsTemperature)
        assertFalse(sonnet.explicitDisplay)
        assertTrue(sonnet.canDisableThinking)
        assertNull(ffiClaudeAdaptiveModel("claude-sonnet-4-5"))

        val claude = ffiModernClaudeBaseline("claude-haiku-4-5")!!
        assertEquals(200_000, claude.contextWindow)
        assertEquals(32_000, claude.maxOutputTokens)
        assertTrue(claude.supportsVision)
        assertTrue(claude.supportsThinking)
        assertEquals("EFFORT", claude.reasoningWire)
        val opus = ffiModernClaudeBaseline("claude-opus-5.5")!!
        assertEquals(1_000_000, opus.contextWindow)
        assertEquals(128_000, opus.maxOutputTokens)
        assertEquals(listOf("low", "medium", "high", "xhigh", "max"), opus.effortLevels)

        // compatibleBaseline: Gemini/GPT/legacy and unknown.
        val gemini = ffiCompatibleBaseline("google/gemini-3.1-pro-preview")!!
        assertEquals(1_048_576, gemini.contextWindow)
        assertEquals(65_536, gemini.maxOutputTokens)
        assertEquals(listOf("low", "medium", "high"), gemini.effortLevels)
        assertTrue(gemini.supportsVision)
        assertTrue(gemini.supportsThinking)
        assertEquals("EFFORT", gemini.reasoningWire)

        val legacy = ffiCompatibleBaseline("o3-2025-04-16")!!
        assertEquals(200_000, legacy.contextWindow)
        assertTrue(legacy.supportsThinking)
        assertTrue(legacy.completionTokenField)
        assertEquals("EFFORT", legacy.reasoningWire)
        assertNull(ffiCompatibleBaseline("totally-unknown-model"))

        // Raw FFI adaptive record matches the Kotlin adapter.
        val adapted = claudeAdaptiveModel("anthropic/claude-opus-5.5")
        assertNotNull(adapted)
        adapted!!
        assertEquals(adaptive.contextWindow, adapted.contextWindow)
        assertEquals(adaptive.outputTokens, adapted.outputTokens)
        assertEquals(adaptive.efforts, adapted.efforts)
        assertEquals(adaptive.acceptsTemperature, adapted.acceptsTemperature)
        assertEquals(adaptive.explicitDisplay, adapted.explicitDisplay)
        assertEquals(adaptive.canDisableThinking, adapted.canDisableThinking)
    }
}
