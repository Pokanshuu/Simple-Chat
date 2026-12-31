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
/// id, tool definitions, shared tool policy ops for G11 image admission and
/// G14/G17 turn budget, the G8/G12 tool-contract plan, and G10 memory replay
/// through `promptPlan`).
/// `scripts/check_ios_smoke_contract.py` keeps this list and
/// `docs/IOS-PORT-PLAN.md` in sync with the generated Swift binding.
struct ChatCoreSmokeView: View {
    // ios-smoke-contract: parseModelListing, contextStatsPlan, resolveModelInfo, deepseekShareId, toolDefinitionsPlan, toolPolicyPlan, toolContractPlan, promptPlan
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

            // 6. G11 shared image admission: the frozen image_generation contract
            //    gates explicit mode, automatic tool and native Gemini direct turns.
            let admissionRequest = """
            {"op":"imageAdmission","providerId":"CUSTOM","baseUrl":"https://gateway.example/v1","modelId":"gemini-2.5-flash-image","apiStyle":"ANTHROPIC","imageGenApi":{"enabled":false,"modelId":"","nativeResponsesEnabled":true},"imageGenerationAllowed":true,"question":"帮我生成一张图片"}
            """
            let admission = jsonObject(toolPolicyPlan(requestJson: admissionRequest))
            precondition(admission?["allowExplicit"] as? Bool == true, "toolPolicyPlan imageAdmission allowExplicit")
            precondition(admission?["allowNativeDirect"] as? Bool == true, "toolPolicyPlan imageAdmission allowNativeDirect")
            precondition(admission?["reason"] as? String == "ok", "toolPolicyPlan imageAdmission reason")
            let deniedRequest = """
            {"op":"imageAdmission","providerId":"CUSTOM","baseUrl":"https://gateway.example/v1","modelId":"gemini-2.5-flash-image","apiStyle":"ANTHROPIC","imageGenApi":{"enabled":false,"modelId":"","nativeResponsesEnabled":true},"imageGenerationAllowed":false,"question":"帮我生成一张图片"}
            """
            let denied = jsonObject(toolPolicyPlan(requestJson: deniedRequest))
            precondition(denied?["allowExplicit"] as? Bool == false, "toolPolicyPlan imageAdmission denied allowExplicit")
            precondition(denied?["allowNativeDirect"] as? Bool == false, "toolPolicyPlan imageAdmission denied allowNativeDirect")
            precondition(denied?["reason"] as? String == "contract_denied", "toolPolicyPlan imageAdmission denied reason")

            // 7. G14/G17 turn budget: 100k window, 85k used + 3k live leaves
            //    12k tokens (10k reserve): tools allowed, 6k chars per result,
            //    at most 3 tool calls this round.
            let budgetRequest = """
            {"op":"toolTurnBudget","windowTokens":100000,"usedTokens":85000,"liveToolHistoryTokens":3000}
            """
            let budget = jsonObject(toolPolicyPlan(requestJson: budgetRequest))
            precondition(budget?["allowTools"] as? Bool == true, "toolPolicyPlan toolTurnBudget allowTools")
            precondition(budget?["remainingTokens"] as? Int == 12000, "toolPolicyPlan toolTurnBudget remainingTokens")
            precondition(budget?["resultCharBudget"] as? Int == 6000, "toolPolicyPlan toolTurnBudget resultCharBudget")
            precondition(budget?["maxToolCallsThisRound"] as? Int == 3, "toolPolicyPlan toolTurnBudget maxToolCallsThisRound")

            // 8. G8/G12 tool-contract plan: memory allowed + prefetched result
            //    reused only while the gate still passes.
            let contractRequest = """
            {"snapshotAllowsMemory":true,"invalid":false,"globalEnabled":true,"conversationEnabled":true,"limit":5,"hasPrefetched":true}
            """
            let contract = jsonObject(toolContractPlan(requestJson: contractRequest))
            precondition(contract?["memoryAllowed"] as? Bool == true, "toolContractPlan memoryAllowed")
            precondition((contract?["memoryUi"] as? [String: Any])?["checked"] as? Bool == true, "toolContractPlan memoryUi.checked")
            precondition(contract?["injectionPlan"] as? String == "USE_PREFETCHED", "toolContractPlan injectionPlan")

            // 9. G10 memory replay through promptPlan: the historical user u1
            //    replays M1 (stable prefix), the latest u2 takes the current M2.
            let promptRequest = """
            {"protocol":"OPENAI","memoryText":"M2","memoryHistory":[{"messageId":"u1","text":"M1"}],"messages":[{"id":"u1","role":"user","content":"first","sendable":true,"hasAttachments":false},{"id":"a1","role":"assistant","content":"answer","sendable":true,"hasAttachments":false},{"id":"u2","role":"user","content":"second","sendable":true,"hasAttachments":false}]}
            """
            let prompt = jsonObject(promptPlan(requestJson: promptRequest))
            let promptMessages = prompt?["messages"] as? [[String: Any]] ?? []
            precondition(promptMessages.count == 3, "promptPlan messages count")
            precondition(promptMessages[0]["text"] as? String == "M1\n\nfirst", "promptPlan history memory replay")
            precondition(promptMessages[2]["text"] as? String == "M2\n\nsecond", "promptPlan latest memory")
            precondition(prompt?["memoryMessageId"] as? String == "u2", "promptPlan memoryMessageId")
            precondition(prompt?["memoryPrefix"] as? String == "M2\n\n", "promptPlan memoryPrefix")

            output = """
            SWIFT_UNIFFI_SMOKE_PASS
            ids=[\(catalog.ids.joined(separator: ", "))]
            zetaContext=\(catalog.contextWindows["zeta"] ?? 0)
            metadata=[\(catalog.metadata.map(\.id).joined(separator: ", "))]
            contextStats=window:\(statsWindow),used:\(statsUsed),total:\(statsTotal),threshold:\(statsThreshold)
            model=\(model.id),\(model.displayName),window:\(model.contextWindow),vision:\(model.supportsVision),thinking:\(model.supportsThinking)
            shareId=\(shareId ?? "nil")
            tools=[\(clientToolNames.joined(separator: ", "))]
            g11=explicit:\(admission?["allowExplicit"] as? Bool ?? false),native:\(admission?["allowNativeDirect"] as? Bool ?? false),denied:\(denied?["allowExplicit"] as? Bool ?? true)
            g14=allow:\(budget?["allowTools"] as? Bool ?? false),remaining:\(budget?["remainingTokens"] as? Int ?? 0),resultChars:\(budget?["resultCharBudget"] as? Int ?? 0),maxCalls:\(budget?["maxToolCallsThisRound"] as? Int ?? 0)
            g12=memoryAllowed:\(contract?["memoryAllowed"] as? Bool ?? false),checked:\((contract?["memoryUi"] as? [String: Any])?["checked"] as? Bool ?? false),plan:\(contract?["injectionPlan"] as? String ?? "nil")
            g10=messages:\(promptMessages.count),u1Replay:\(promptMessages.count > 0 && (promptMessages[0]["text"] as? String) == "M1\n\nfirst"),u2Current:\(promptMessages.count > 2 && (promptMessages[2]["text"] as? String) == "M2\n\nsecond")
            """
        } catch let error as CatalogError {
            output = "CatalogError: \(error)"
        } catch {
            output = "Unexpected error: \(error)"
        }
    }
}
