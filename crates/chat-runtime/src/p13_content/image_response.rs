//! Image generation response rules (Round 223).
//!
//! Rust owns protocol-specific image selection, provider error messages,
//! inline base64 decoding/size validation and MIME normalization. Kotlin keeps
//! HTTP, request bodies, retry classification and URL downloads/SSRF guards.

use base64::alphabet;
use base64::engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use base64::Engine;
use serde_json::{Map, Value};

const MAX_IMAGE_BYTES: usize = 20 * 1024 * 1024;
const MAX_ENCODED_UNITS: u64 = MAX_IMAGE_BYTES as u64 * 4 / 3 + 4;
const IMAGE_BASE64: GeneralPurpose = GeneralPurpose::new(
    &alphabet::STANDARD,
    GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent),
);

#[derive(Debug, PartialEq, Eq)]
pub enum ImageOutcome {
    Bytes { bytes: Vec<u8>, mime: String },
    Url(String),
    Error(String),
}

fn primitive_string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

fn field_string(object: &Map<String, Value>, key: &str) -> Option<String> {
    primitive_string(object.get(key))
}

fn is_blank(text: &str) -> bool {
    !text.chars().any(|ch| !ch.is_whitespace())
}

fn error_message(root: &Value) -> Option<String> {
    if let Some(error) = root.get("error").and_then(Value::as_object) {
        if let Some(message) = field_string(error, "message") {
            return Some(message);
        }
    }
    root.as_object()
        .and_then(|object| field_string(object, "message"))
}

fn decode_image(value: &str, mime: &str) -> Result<(Vec<u8>, String), String> {
    let encoded = value.find(',').map_or(value, |comma| &value[comma + 1..]);
    if encoded.encode_utf16().count() as u64 > MAX_ENCODED_UNITS {
        return Err("Generated image is too large".to_string());
    }
    let bytes = IMAGE_BASE64
        .decode(encoded)
        .map_err(|_| "Invalid base64 image".to_string())?;
    if bytes.is_empty() || bytes.len() > MAX_IMAGE_BYTES {
        return Err("Generated image is empty or too large".to_string());
    }
    let normalized = match mime {
        "image/png" | "image/jpeg" | "image/webp" => mime,
        _ => "image/png",
    };
    Ok((bytes, normalized.to_string()))
}

fn decode_outcome(value: &str, mime: &str) -> ImageOutcome {
    match decode_image(value, mime) {
        Ok((bytes, mime)) => ImageOutcome::Bytes { bytes, mime },
        Err(message) => ImageOutcome::Error(message),
    }
}

fn openai_payload(root: &Value) -> ImageOutcome {
    let item = root
        .get("data")
        .and_then(Value::as_array)
        .and_then(|items| items.first())
        .and_then(Value::as_object);
    let Some(item) = item else {
        return ImageOutcome::Error(
            error_message(root).unwrap_or_else(|| "Image API returned no image".to_string()),
        );
    };
    if let Some(encoded) = field_string(item, "b64_json") {
        let mime = field_string(item, "mime_type").unwrap_or_else(|| "image/png".to_string());
        return decode_outcome(&encoded, &mime);
    }
    if let Some(url) = field_string(item, "url") {
        return ImageOutcome::Url(url);
    }
    ImageOutcome::Error("Image API returned no image data".to_string())
}

fn dashscope_payload(root: &Value) -> ImageOutcome {
    let image = root
        .get("output")
        .and_then(Value::as_object)
        .and_then(|output| output.get("choices"))
        .and_then(Value::as_array)
        .and_then(|choices| choices.first())
        .and_then(Value::as_object)
        .and_then(|choice| choice.get("message"))
        .and_then(Value::as_object)
        .and_then(|message| message.get("content"))
        .and_then(Value::as_array)
        .and_then(|parts| {
            parts
                .iter()
                .filter_map(Value::as_object)
                .find_map(|part| field_string(part, "image"))
        });
    let Some(image) = image else {
        return ImageOutcome::Error(
            error_message(root).unwrap_or_else(|| "DashScope returned no image".to_string()),
        );
    };
    if image.starts_with("data:") {
        decode_outcome(&image, "image/png")
    } else {
        ImageOutcome::Url(image)
    }
}

fn thought_is_true(value: Option<&Value>) -> bool {
    matches!(value, Some(Value::Bool(true)))
        || matches!(value, Some(Value::String(text)) if text == "true")
}

fn gemini_payload(root: &Value) -> ImageOutcome {
    let mut parts: Vec<&Map<String, Value>> = Vec::new();
    if let Some(candidates) = root.get("candidates").and_then(Value::as_array) {
        for candidate in candidates.iter().filter_map(Value::as_object) {
            if let Some(parts_array) = candidate
                .get("content")
                .and_then(Value::as_object)
                .and_then(|content| content.get("parts"))
                .and_then(Value::as_array)
            {
                parts.extend(parts_array.iter().filter_map(Value::as_object));
            }
        }
    }

    let mut fallback_text = None;
    for part in &parts {
        if fallback_text.is_none() {
            fallback_text = field_string(part, "text");
        }
        if thought_is_true(part.get("thought")) {
            continue;
        }
        let data = part
            .get("inlineData")
            .and_then(Value::as_object)
            .or_else(|| part.get("inline_data").and_then(Value::as_object));
        if let Some(data) = data {
            if let Some(encoded) = field_string(data, "data") {
                let mime = field_string(data, "mimeType")
                    .or_else(|| field_string(data, "mime_type"))
                    .unwrap_or_else(|| "image/png".to_string());
                return decode_outcome(&encoded, &mime);
            }
        }
    }
    ImageOutcome::Error(
        fallback_text
            .or_else(|| error_message(root))
            .unwrap_or_else(|| "Gemini returned no image".to_string()),
    )
}

fn gemini_interaction_payload(root: &Value) -> ImageOutcome {
    if let Some(steps) = root.get("steps").and_then(Value::as_array) {
        for step in steps.iter().filter_map(Value::as_object) {
            if field_string(step, "type").as_deref() != Some("model_output") {
                continue;
            }
            let Some(content) = step.get("content").and_then(Value::as_array) else {
                continue;
            };
            for item in content.iter().filter_map(Value::as_object) {
                if field_string(item, "type").as_deref() != Some("image") {
                    continue;
                }
                if let Some(data) = field_string(item, "data").filter(|data| !is_blank(data)) {
                    let mime =
                        field_string(item, "mime_type").unwrap_or_else(|| "image/png".to_string());
                    return decode_outcome(&data, &mime);
                }
            }
        }
    }
    ImageOutcome::Error(
        error_message(root).unwrap_or_else(|| "Gemini returned no image".to_string()),
    )
}

fn responses_payload(root: &Value) -> ImageOutcome {
    if let Some(output) = root.get("output").and_then(Value::as_array) {
        if let Some(call) = output
            .iter()
            .filter_map(Value::as_object)
            .find(|item| field_string(item, "type").as_deref() == Some("image_generation_call"))
        {
            return match field_string(call, "result") {
                Some(result) => decode_outcome(&result, "image/png"),
                None => ImageOutcome::Error("Generated image result is empty".to_string()),
            };
        }
    }
    ImageOutcome::Error(
        error_message(root).unwrap_or_else(|| "Model returned no generated image".to_string()),
    )
}

/// Protocol-specific successful image response handling.
pub fn respond(adapter: &str, body: &str) -> ImageOutcome {
    let Ok(root) = serde_json::from_str::<Value>(body) else {
        return ImageOutcome::Error("Invalid image response".to_string());
    };
    if !root.is_object() {
        return ImageOutcome::Error("Invalid image response".to_string());
    }
    match adapter {
        "OPENAI_IMAGES" => openai_payload(&root),
        "DASHSCOPE" => dashscope_payload(&root),
        "GEMINI" => gemini_payload(&root),
        "GEMINI_INTERACTION" => gemini_interaction_payload(&root),
        "RESPONSES" => responses_payload(&root),
        _ => ImageOutcome::Error("Invalid image response".to_string()),
    }
}

/// Message from a JSON error body; `None` means the caller should use its
/// HTTP-status fallback.
pub fn http_error_message(body: &str) -> Option<String> {
    let root: Value = serde_json::from_str(body).ok()?;
    root.as_object()?;
    error_message(&root)
}

#[cfg(test)]
#[path = "image_response_tests.rs"]
mod tests;
