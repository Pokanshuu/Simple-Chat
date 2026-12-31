import Foundation
import SwiftUI

/// Minimal SwiftUI surface for the shared Rust core.
///
/// Add this file, `build/ios/swift/ChatCoreFFI.swift`, and
/// `build/ios/ChatCoreFFI.xcframework` to the same Xcode app target, then show
/// `ChatCoreSmokeView` from the app's root SwiftUI view.
///
/// The smoke is offline and file-free: it only calls pure, synchronous FFI
/// entry points (model listing, context stats, model registry, DeepSeek share
/// id, tool definitions). `scripts/check_ios_smoke_contract.py` keeps this
/// list and `docs/IOS-PORT-PLAN.md` in sync with the generated Swift binding.
struct ChatCoreSmokeView: View {
    // ios-smoke-contract: parseModelListing, contextStatsPlan, resolveModelInfo, deepseekShareId, toolDefinitionsPlan
    @State private var output = "Tap to run the shared Rust core smoke"

    private let listing = """
    {
      "models": {
        "zeta": {
          "id": "canonical-zeta",
          "name": "Zeta Model",
          "contextWindow": 200000,
          "limit": {"context": 65536, "output": 4096},
          "top_provider": {"max_completion_tokens": 2048},
          "input_modalities": ["text", "image"],
          "supported_parameters": ["thinking"]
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
    }
    """

    // Fixture copied from the Rust FFI contract test
    // `context_stats_plan_derive_and_preset_split_wire_json_and_null_semantics`.
    // Expected: window 128000, used 1164, total 1074, auto-compact threshold
    // 96000. No network, files, clock or UUIDs are involved.
    private let statsRequest = """
    {
      "windowTokens": 128000,
      "autoCompactThresholdPercent": 100,
      "systemPromptWeight": 360,
      "presetWeight": 240,
      "runtimeWeight": 60,
      "messageWeight": 480,
      "outgoingMessageCount": 2,
      "attachmentTokens": 1024,
      "toolDeclarationTokens": 40,
      "toolHistoryTokens": 7,
      "memoryWeight": 24,
      "usageReplies": 1,
      "usagePromptTokens": 900,
      "usageCacheHitTokens": 200,
      "totalContentWeight": 600,
      "localAttachmentTokens": 1024
    }
    """

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("UniFFI SwiftUI smoke")
                .font(.headline)
            Text(output)
                .font(.footnote.monospaced())
                .textSelection(.enabled)
            Button("Run core smoke") {
                run()
            }
        }
        .padding()
    }

    private func jsonObject(_ raw: String?) -> [String: Any]? {
        guard let raw = raw, let data = raw.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    private func run() {
        do {
            // 1. Model listing -> ModelCatalog / CatalogError.
            let catalog = try parseModelListing(raw: listing)
            let zeta = catalog.metadata.first { $0.id == "zeta" }
            let alpha = catalog.metadata.first { $0.id == "alpha" }
            precondition(catalog.ids == ["zeta", "alpha"])
            precondition(catalog.contextWindows["zeta"] == 65536)
            precondition(catalog.contextWindows["alpha"] == 32768)
            precondition(catalog.metadata.map(\.id) == ["alpha", "zeta"])
            precondition(zeta?.name == "Zeta Model")
            precondition(zeta?.supportsVision == true)
            precondition(zeta?.supportsThinking == true)
            precondition(zeta?.maxOutputTokens == 2048)
            precondition(alpha?.supportsVision == false)
            precondition(alpha?.supportsThinking == true)

            // 2. Context stats plan (weights/counts -> flat ContextStats JSON).
            let stats = jsonObject(contextStatsPlan(requestJson: statsRequest))
            let statsWindow = stats?["windowTokens"] as? Int ?? 0
            let statsUsed = stats?["usedTokens"] as? Int ?? 0
            let statsTotal = stats?["totalTokens"] as? Int ?? 0
            let statsThreshold = stats?["autoCompactThresholdTokens"] as? Int ?? 0
            precondition(statsWindow == 128000, "contextStatsPlan windowTokens")
            precondition(statsUsed == 1164, "contextStatsPlan usedTokens")
            precondition(statsTotal == 1074, "contextStatsPlan totalTokens")
            precondition(statsThreshold == 96000, "contextStatsPlan autoCompactThresholdTokens")

            // 3. Model registry resolve (manual > remote > built-in table).
            //    DEEPSEEK built-in table: deepseek-flash is vision + thinking,
            //    1,000,000-token window, DEEPSEEK reasoning wire.
            let model = resolveModelInfo(
                providerKind: "DEEPSEEK",
                modelId: "deepseek-flash",
                contextWindows: [:],
                metadata: [:],
                overrides: [:]
            )
            precondition(model.id == "deepseek-flash")
            precondition(model.displayName == "DeepSeek V4.1 Flash")
            precondition(model.supportsVision)
            precondition(model.supportsThinking)
            precondition(model.contextWindow == 1_000_000)
            precondition(model.reasoningWire == "DEEPSEEK")

            // 4. DeepSeek share id: exact https://chat.deepseek.com/share/<id>
            //    (optional trailing slash / query / fragment; http is rejected).
            let shareId = deepseekShareId(link: " https://chat.deepseek.com/share/Example_123/?x=1#foo ")
            precondition(shareId == "Example_123", "deepseekShareId accepted URL")
            precondition(deepseekShareId(link: "http://chat.deepseek.com/share/Example_123") == nil, "deepseekShareId rejected http")

            // 5. Tool definitions table (static contract; "{}" is the request).
            let tools = jsonObject(toolDefinitionsPlan(requestJson: "{}"))
            let toolNames = tools?["names"] as? [String: Any]
            let independentSearchName = toolNames?["independentSearch"] as? String
            let generateImageName = toolNames?["generateImage"] as? String
            let clientToolNames = tools?["clientToolNames"] as? [String] ?? []
            let webToolCount = (tools?["webToolDefinitions"] as? [Any])?.count ?? 0
            precondition(independentSearchName == "simplechat_independent_search", "toolDefinitionsPlan names.independentSearch")
            precondition(generateImageName == "generate_image", "toolDefinitionsPlan names.generateImage")
            precondition(
                clientToolNames == ["simplechat_independent_search", "simplechat_independent_fetch", "generate_image"],
                "toolDefinitionsPlan clientToolNames"
            )
            precondition(webToolCount == 2, "toolDefinitionsPlan webToolDefinitions")

            output = """
            SWIFT_UNIFFI_SMOKE_PASS
            ids=[\(catalog.ids.joined(separator: ", "))]
            zetaContext=\(catalog.contextWindows["zeta"] ?? 0)
            metadata=[\(catalog.metadata.map(\.id).joined(separator: ", "))]
            contextStats=window:\(statsWindow),used:\(statsUsed),total:\(statsTotal),threshold:\(statsThreshold)
            model=\(model.id),\(model.displayName),window:\(model.contextWindow),vision:\(model.supportsVision),thinking:\(model.supportsThinking)
            shareId=\(shareId ?? "nil")
            tools=[\(clientToolNames.joined(separator: ", "))]
            """
        } catch let error as CatalogError {
            output = "CatalogError: \(error)"
        } catch {
            output = "Unexpected error: \(error)"
        }
    }
}
