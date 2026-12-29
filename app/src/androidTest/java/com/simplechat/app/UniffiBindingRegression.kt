package com.simplechat.app

import com.simplechat.app.net.parseRemoteModelCatalog
import com.simplechat.core.CatalogException
import com.simplechat.core.parseModelListing

/**
 * Device smoke for the generated UniFFI Kotlin binding loading the single
 * `libandroid_bridge.so` (JNA) alongside the frozen JNI exports.
 */
internal object UniffiBindingRegression {
    fun run(passed: (String) -> Unit) {
        val raw = """{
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

        val catalog = parseModelListing(raw)
        check(catalog.ids == listOf("zeta", "alpha")) { "unexpected ids: ${catalog.ids}" }
        check(catalog.contextWindows["zeta"] == 65536) { "zeta context: ${catalog.contextWindows}" }
        check(catalog.contextWindows["alpha"] == 32768) { "alpha context: ${catalog.contextWindows}" }
        check(catalog.metadata.map { it.id } == listOf("alpha", "zeta")) {
            "metadata order: ${catalog.metadata.map { it.id }}"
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

        check(runCatching { parseModelListing("{}") }.exceptionOrNull() is CatalogException.MissingCollection)
        check(runCatching { parseModelListing("not json") }.exceptionOrNull() is CatalogException.InvalidListing)

        val viaAdapter = parseRemoteModelCatalog(raw)
        check(viaAdapter.ids == catalog.ids)
        check(viaAdapter.contextWindows["zeta"] == 65536)
        check(viaAdapter.metadata["zeta"]?.supportsThinking == true)
        passed(
            "UniFFI Kotlin binding -> single libandroid_bridge.so: IDs, context windows, metadata, typed errors and production adapter",
        )
    }
}
