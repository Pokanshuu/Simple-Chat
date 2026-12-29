//! Image generation request planning (Round 224).
//!
//! Rust owns protocol endpoints, auth header selection, JSON/multipart request
//! structure and model-listing URLs. Reference image bytes never cross JNI:
//! JSON bodies contain typed placeholders that Kotlin fills from its local
//! attachments. Network I/O, key access and URL download guards stay Kotlin.

use chat_runtime::api_endpoint_rules::responses_url;
use chat_runtime::api_image::legal_media_type;
use chat_runtime::image_route::uses_gemini_interactions;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use url::form_urlencoded;
use url::Url;

const DEFAULT_OPENAI_IMAGE_MODEL: &str = "gpt-image-2.6-sunburst";
const DASHSCOPE_PATH: &str = "/api/v1/services/aigc/multimodal-generation/generation";
const GEMINI_API_REVISION: &str = "2026-05-20";

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct ReferenceMeta {
    mime: String,
    is_image: bool,
    remote_image: bool,
    has_data: bool,
}

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct PlanRequest {
    kind: String,
    base: String,
    prompt: String,
    model_id: String,
    size: Option<String>,
    aspect_ratio: String,
    gemini_image_size: String,
    references: Vec<ReferenceMeta>,
}

#[derive(Serialize)]
struct Field {
    name: String,
    value: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Replacement {
    token: String,
    ref_index: usize,
    kind: &'static str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MultipartFile {
    field: String,
    ref_index: usize,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RequestPlan {
    endpoint: String,
    auth_header: &'static str,
    auth_prefix: &'static str,
    headers: Vec<Field>,
    body_kind: &'static str,
    body_template: String,
    replacements: Vec<Replacement>,
    multipart_fields: Vec<Field>,
    multipart_files: Vec<MultipartFile>,
    response_adapter: &'static str,
}

#[derive(Serialize)]
struct InlineData {
    #[serde(rename = "mimeType")]
    mime_type: String,
    data: String,
}

#[derive(Serialize)]
#[serde(untagged)]
enum GeminiPart {
    Text {
        text: String,
    },
    Inline {
        #[serde(rename = "inlineData")]
        inline_data: InlineData,
    },
}

#[derive(Serialize)]
struct GeminiContent {
    role: &'static str,
    parts: Vec<GeminiPart>,
}

#[derive(Serialize)]
struct GeminiImageConfig {
    #[serde(rename = "aspectRatio")]
    aspect_ratio: String,
    #[serde(rename = "imageSize", skip_serializing_if = "Option::is_none")]
    image_size: Option<String>,
}

#[derive(Serialize)]
struct GeminiGenerationConfig {
    #[serde(rename = "responseModalities")]
    response_modalities: [&'static str; 2],
    #[serde(rename = "imageConfig")]
    image_config: GeminiImageConfig,
}

#[derive(Serialize)]
struct GeminiNativeBody {
    contents: Vec<GeminiContent>,
    #[serde(rename = "generationConfig")]
    generation_config: GeminiGenerationConfig,
}

#[derive(Serialize)]
struct GeminiInteractionFormat {
    #[serde(rename = "type")]
    kind: &'static str,
    aspect_ratio: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    image_size: Option<String>,
}

#[derive(Serialize)]
struct GeminiInteractionBody {
    model: String,
    input: Value,
    store: bool,
    response_format: GeminiInteractionFormat,
}

fn data_token(index: usize) -> String {
    format!("@@IMG_DATA_{index}@@")
}

fn url_token(index: usize) -> String {
    format!("@@IMG_URL_{index}@@")
}

fn trim_chat_suffixes(base: &str) -> &str {
    let base = base.trim_end_matches('/');
    let base = base.strip_suffix("/chat/completions").unwrap_or(base);
    base.strip_suffix("/responses").unwrap_or(base)
}

fn openai_plan(request: PlanRequest) -> RequestPlan {
    let base = trim_chat_suffixes(&request.base);
    let mut endpoint = if base.ends_with("/images/generations") {
        base.to_string()
    } else if base.ends_with("/v1") {
        format!("{base}/images/generations")
    } else {
        format!("{base}/v1/images/generations")
    };
    let size = request.size.unwrap_or_default();
    if request.references.is_empty() {
        let body = json!({
            "model": request.model_id,
            "prompt": request.prompt,
            "size": size,
            "n": 1,
        })
        .to_string();
        return RequestPlan {
            endpoint,
            auth_header: "Authorization",
            auth_prefix: "Bearer ",
            headers: Vec::new(),
            body_kind: "json",
            body_template: body,
            replacements: Vec::new(),
            multipart_fields: Vec::new(),
            multipart_files: Vec::new(),
            response_adapter: "OPENAI_IMAGES",
        };
    }

    endpoint = format!(
        "{}/edits",
        endpoint.strip_suffix("/generations").unwrap_or(&endpoint)
    );
    let multipart_fields = vec![
        Field {
            name: "model".to_string(),
            value: request.model_id,
        },
        Field {
            name: "prompt".to_string(),
            value: request.prompt,
        },
        Field {
            name: "size".to_string(),
            value: size,
        },
    ];
    let multipart_files = request
        .references
        .iter()
        .enumerate()
        .map(|(ref_index, _)| MultipartFile {
            field: "image[]".to_string(),
            ref_index,
        })
        .collect();
    RequestPlan {
        endpoint,
        auth_header: "Authorization",
        auth_prefix: "Bearer ",
        headers: Vec::new(),
        body_kind: "multipart",
        body_template: String::new(),
        replacements: Vec::new(),
        multipart_fields,
        multipart_files,
        response_adapter: "OPENAI_IMAGES",
    }
}

fn dashscope_plan(request: PlanRequest) -> RequestPlan {
    let base = request.base.trim_end_matches('/');
    let endpoint = if base.ends_with(DASHSCOPE_PATH) {
        base.to_string()
    } else {
        format!(
            "{}{}",
            base.strip_suffix("/api/v1").unwrap_or(base),
            DASHSCOPE_PATH
        )
    };
    let mut replacements = Vec::new();
    let mut content = Vec::new();
    for (ref_index, _) in request.references.iter().enumerate() {
        let token = url_token(ref_index);
        content.push(json!({ "image": token }));
        replacements.push(Replacement {
            token,
            ref_index,
            kind: "dataUrl",
        });
    }
    content.push(json!({ "text": request.prompt }));
    let size = request.size.unwrap_or_default().replace('x', "*");
    let body = json!({
        "model": request.model_id,
        "input": { "messages": [{ "role": "user", "content": content }] },
        "parameters": { "size": size },
    })
    .to_string();
    RequestPlan {
        endpoint,
        auth_header: "Authorization",
        auth_prefix: "Bearer ",
        headers: Vec::new(),
        body_kind: "json",
        body_template: body,
        replacements,
        multipart_fields: Vec::new(),
        multipart_files: Vec::new(),
        response_adapter: "DASHSCOPE",
    }
}

fn included_gemini_references(request: &PlanRequest) -> Vec<usize> {
    request
        .references
        .iter()
        .enumerate()
        .filter(|(_, reference)| {
            reference.is_image && !reference.remote_image && reference.has_data
        })
        .map(|(index, _)| index)
        .collect()
}

fn gemini_plan(request: PlanRequest) -> RequestPlan {
    let base_trimmed = request.base.trim_end_matches('/');
    let base_trimmed = base_trimmed
        .strip_suffix("/chat/completions")
        .unwrap_or(base_trimmed);
    let base = base_trimmed.strip_suffix("/openai").unwrap_or(base_trimmed);
    let model = request.model_id.trim();
    let model = model.strip_prefix("google/").unwrap_or(model);
    let model = model.strip_prefix("models/").unwrap_or(model);
    let parsed = Url::parse(base).ok();
    let google_host =
        parsed.as_ref().and_then(Url::host_str) == Some("generativelanguage.googleapis.com");
    let interactions = base.ends_with("/interactions")
        || (uses_gemini_interactions(model) && google_host && !base.ends_with(":generateContent"));
    let included = included_gemini_references(&request);
    let size = request.gemini_image_size.as_str();

    if interactions {
        let interactions_base = if google_host {
            let without_beta = base.strip_suffix("/v1beta").unwrap_or(base);
            without_beta.strip_suffix("/v1").unwrap_or(without_beta)
        } else {
            base
        };
        let endpoint = if interactions_base.ends_with("/interactions") {
            interactions_base.to_string()
        } else if interactions_base.ends_with("/v1beta") || interactions_base.ends_with("/v1") {
            format!("{interactions_base}/interactions")
        } else {
            format!("{interactions_base}/v1beta/interactions")
        };
        let mut replacements = Vec::new();
        let input = if included.is_empty() {
            json!(request.prompt)
        } else {
            let mut items = vec![json!({ "type": "text", "text": request.prompt })];
            for ref_index in included {
                let token = data_token(ref_index);
                items.push(json!({
                    "type": "image",
                    "mime_type": legal_media_type(&request.references[ref_index].mime),
                    "data": token,
                }));
                replacements.push(Replacement {
                    token,
                    ref_index,
                    kind: "data",
                });
            }
            Value::Array(items)
        };
        let response_format = GeminiInteractionFormat {
            kind: "image",
            aspect_ratio: request.aspect_ratio,
            image_size: (size != "1K").then(|| size.to_string()),
        };
        let body = serde_json::to_string(&GeminiInteractionBody {
            model: model.to_string(),
            input,
            store: false,
            response_format,
        })
        .unwrap_or_else(|_| "{}".to_string());
        return RequestPlan {
            endpoint,
            auth_header: "x-goog-api-key",
            auth_prefix: "",
            headers: vec![Field {
                name: "Api-Revision".to_string(),
                value: GEMINI_API_REVISION.to_string(),
            }],
            body_kind: "json",
            body_template: body,
            replacements,
            multipart_fields: Vec::new(),
            multipart_files: Vec::new(),
            response_adapter: "GEMINI_INTERACTION",
        };
    }

    let endpoint = if base.contains(":generateContent") {
        base.to_string()
    } else {
        let encoded_model: String = form_urlencoded::byte_serialize(model.as_bytes()).collect();
        if base.ends_with("/v1beta") || base.ends_with("/v1") {
            format!("{base}/models/{encoded_model}:generateContent")
        } else {
            format!("{base}/v1beta/models/{encoded_model}:generateContent")
        }
    };
    let mut parts = vec![GeminiPart::Text {
        text: request.prompt,
    }];
    let mut replacements = Vec::new();
    for ref_index in included {
        let token = data_token(ref_index);
        parts.push(GeminiPart::Inline {
            inline_data: InlineData {
                mime_type: legal_media_type(&request.references[ref_index].mime).to_string(),
                data: token.clone(),
            },
        });
        replacements.push(Replacement {
            token,
            ref_index,
            kind: "data",
        });
    }
    let body = serde_json::to_string(&GeminiNativeBody {
        contents: vec![GeminiContent {
            role: "user",
            parts,
        }],
        generation_config: GeminiGenerationConfig {
            response_modalities: ["TEXT", "IMAGE"],
            image_config: GeminiImageConfig {
                aspect_ratio: request.aspect_ratio,
                image_size: (size != "1K").then(|| size.to_string()),
            },
        },
    })
    .unwrap_or_else(|_| "{}".to_string());
    RequestPlan {
        endpoint,
        auth_header: "x-goog-api-key",
        auth_prefix: "",
        headers: Vec::new(),
        body_kind: "json",
        body_template: body,
        replacements,
        multipart_fields: Vec::new(),
        multipart_files: Vec::new(),
        response_adapter: "GEMINI",
    }
}

fn responses_plan(request: PlanRequest) -> Option<RequestPlan> {
    let endpoint = responses_url(&request.base)?;
    let endpoint_url = Url::parse(&endpoint).ok()?;
    let official = endpoint_url.scheme() == "https"
        && endpoint_url.host_str() == Some("api.openai.com")
        && endpoint_url.port_or_known_default() == Some(443);
    let mut replacements = Vec::new();
    let input = if request.references.is_empty() {
        json!(request.prompt)
    } else {
        let mut content = vec![json!({ "type": "input_text", "text": request.prompt })];
        for (ref_index, _) in request.references.iter().enumerate() {
            let token = url_token(ref_index);
            content.push(json!({ "type": "input_image", "image_url": token }));
            replacements.push(Replacement {
                token,
                ref_index,
                kind: "dataUrl",
            });
        }
        json!([{ "role": "user", "content": content }])
    };
    let mut tool = json!({ "type": "image_generation" });
    if let Some(size) = request.size.as_ref() {
        tool["size"] = json!(size);
    }
    if official {
        tool["model"] = json!(DEFAULT_OPENAI_IMAGE_MODEL);
    }
    let body = json!({
        "model": request.model_id,
        "input": input,
        "store": false,
        "tools": [tool],
        "tool_choice": { "type": "image_generation" },
    })
    .to_string();
    Some(RequestPlan {
        endpoint,
        auth_header: "Authorization",
        auth_prefix: "Bearer ",
        headers: Vec::new(),
        body_kind: "json",
        body_template: body,
        replacements,
        multipart_fields: Vec::new(),
        multipart_files: Vec::new(),
        response_adapter: "RESPONSES",
    })
}

/// Build a protocol request plan. Returns `None` for an unknown kind or an
/// invalid Responses base URL.
pub fn plan(request_json: &str) -> Option<String> {
    let request = serde_json::from_str::<PlanRequest>(request_json).ok()?;
    let plan = match request.kind.as_str() {
        "openai" => openai_plan(request),
        "dashscope" => dashscope_plan(request),
        "gemini" => gemini_plan(request),
        "responses" => responses_plan(request)?,
        _ => return None,
    };
    serde_json::to_string(&plan).ok()
}

#[cfg(test)]
#[path = "image_request_tests.rs"]
mod tests;
