//! Image model listing endpoint/auth planning (Round 224).
//!
//! Kept separate from request body planning to keep each Rust module small.

use serde::Serialize;
use url::Url;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ListingPlan {
    endpoint: String,
    auth_header: &'static str,
    auth_prefix: &'static str,
}

/// Model listing endpoint and auth scheme for each image adapter. `base` is
/// the already validated `connectionBase`.
pub fn model_listing_plan(adapter: &str, base: &str) -> Option<String> {
    let base = base.trim_end_matches('/');
    let base = base.strip_suffix("/chat/completions").unwrap_or(base);
    let base = base.strip_suffix("/responses").unwrap_or(base);
    let endpoint = match adapter {
        "GEMINI" => {
            let root = base.split("/models/").next().unwrap_or(base);
            let root = root.strip_suffix("/models").unwrap_or(root);
            let root = root.strip_suffix("/openai").unwrap_or(root);
            let root = root.strip_suffix("/interactions").unwrap_or(root);
            if root.ends_with("/v1") || root.ends_with("/v1beta") {
                format!("{root}/models")
            } else {
                format!("{root}/v1beta/models")
            }
        }
        "DASHSCOPE" => {
            let root = base.split("/api/v1").next().unwrap_or(base);
            let root = root.split("/compatible-mode/v1").next().unwrap_or(root);
            format!("{root}/compatible-mode/v1/models")
        }
        _ => {
            let root = base.strip_suffix("/images/generations").unwrap_or(base);
            let root = root.strip_suffix("/models").unwrap_or(root);
            if root.ends_with("/v1") {
                format!("{root}/models")
            } else {
                format!("{root}/v1/models")
            }
        }
    };
    let mut url = Url::parse(&endpoint).ok()?;
    if adapter == "GEMINI" && url.host_str() == Some("generativelanguage.googleapis.com") {
        url.query_pairs_mut().append_pair("pageSize", "500");
    }
    let (auth_header, auth_prefix) = if adapter == "GEMINI" {
        ("x-goog-api-key", "")
    } else {
        ("Authorization", "Bearer ")
    };
    serde_json::to_string(&ListingPlan {
        endpoint: url.to_string(),
        auth_header,
        auth_prefix,
    })
    .ok()
}
