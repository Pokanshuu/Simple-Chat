import SwiftUI

/// Minimal SwiftUI surface for the shared Rust core.
///
/// Add this file, `build/ios/swift/ChatCoreFFI.swift`, and
/// `build/ios/ChatCoreFFI.xcframework` to the same Xcode app target, then show
/// `ChatCoreSmokeView` from the app's root SwiftUI view.
struct ChatCoreSmokeView: View {
    @State private var output = "Tap to call the shared Rust core"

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

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("UniFFI SwiftUI smoke")
                .font(.headline)
            Text(output)
                .font(.footnote.monospaced())
                .textSelection(.enabled)
            Button("Parse model listing") {
                run()
            }
        }
        .padding()
    }

    private func run() {
        do {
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
            output = """
            SWIFT_UNIFFI_SMOKE_PASS
            ids=\(catalog.ids)
            zetaContext=\(catalog.contextWindows["zeta"] ?? 0)
            metadata=\(catalog.metadata.map(\.id))
            """
        } catch let error as CatalogError {
            output = "CatalogError: \(error)"
        } catch {
            output = "Unexpected error: \(error)"
        }
    }
}
