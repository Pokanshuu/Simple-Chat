package com.simplechat.uniffi.smoke

import com.simplechat.core.CatalogException
import com.simplechat.core.parseModelListing

/**
 * Standalone smoke for the UniFFI-generated Kotlin binding.
 *
 * Run through scripts/gen-bindings.sh (or the equivalent PowerShell flow) with
 * the host `chat_core_ffi` library (target/debug) that exports the
 * chat-core-ffi symbols; the generated binding loads it through JNA.
 */
private const val SAMPLE = """{
  "models": {
    "zeta": {
      "id": "canonical-zeta",
      "name": "Zeta Model",
      "contextWindow": 200000,
      "limit": {"context": 65536, "output": 4096},
      "top_provider": {"max_completion_tokens": 2048},
      "input_modalities": ["text", "image"],
      "supported_parameters": ["thinking"],
      "capabilities": {
        "effort": {
          "supported": true,
          "high": {"supported": true},
          "low": {"supported": true},
          "xhigh": {"supported": false}
        }
      }
    },
    "alpha": {
      "max_input_tokens": 32768,
      "max_output_tokens": 1024,
      "capabilities": {
        "image_input": {"supported": false},
        "thinking": {"supported": true}
      }
    }
  }
}"""

fun main() {
    val catalog = parseModelListing(SAMPLE)
    check(catalog.ids == listOf("zeta", "alpha")) { "unexpected ids: ${catalog.ids}" }
    check(catalog.contextWindows["zeta"] == 65536) { "wrong zeta context: ${catalog.contextWindows}" }
    check(catalog.contextWindows["alpha"] == 32768) { "wrong alpha context: ${catalog.contextWindows}" }
    check(catalog.metadata.map { it.id } == listOf("alpha", "zeta")) {
        "metadata should be sorted by id: ${catalog.metadata.map { it.id }}"
    }

    val zeta = catalog.metadata.first { it.id == "zeta" }
    check(zeta.name == "Zeta Model")
    check(zeta.supportsVision == true)
    check(zeta.supportsThinking == true)
    check(zeta.effortLevels == listOf("high", "low"))
    check(zeta.reasoningWire == "DEEPSEEK")
    check(zeta.maxOutputTokens == 2048)

    val alpha = catalog.metadata.first { it.id == "alpha" }
    check(alpha.supportsVision == false)
    check(alpha.supportsThinking == true)
    check(alpha.maxOutputTokens == 1024)

    try {
        parseModelListing("{}")
        error("missing collection should throw")
    } catch (_: CatalogException.MissingCollection) {
    }
    try {
        parseModelListing("not json")
        error("invalid listing should throw")
    } catch (_: CatalogException.InvalidListing) {
    }

    println("KOTLIN_UNIFFI_SMOKE_PASS ids=${catalog.ids} metadata=${catalog.metadata.map { it.id }}")
}
