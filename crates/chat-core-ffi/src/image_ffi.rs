//! Image API sniffing/limits plus image generation request/response/listing UniFFI exports.
//! Split from `p13_content.rs`; rules live in `chat_runtime::{api_image, p13_content::image_*}`.

use chat_runtime::p13_content::{image_listing, image_request, image_response as image_response_rules};

// ---------------------------------------------------------------------------
// API image rules (runtime `api_image`, already migrated)
// ---------------------------------------------------------------------------

/// The old `apiImageExceedsDimensionLimit(width, height)`: non-positive sides,
/// a side over 4096 or more than 30,000,000 pixels (64-bit product).
#[uniffi::export]
pub fn api_image_exceeds_dimension_limit(width: i32, height: i32) -> bool {
    chat_runtime::api_image::exceeds_dimension_limit(width, height)
}

/// The old `apiImageDetect(bytes)`: file-header sniffing; returns the format
/// name (`JPEG`, `PNG`, `GIF`, `WEBP`, `BMP`, `TIFF`, `HEIF`, `AVIF`,
/// `UNKNOWN`).
#[uniffi::export]
pub fn api_image_detect(bytes: Vec<u8>) -> String {
    chat_runtime::api_image::detect(&bytes).name().to_string()
}

/// The old `apiImageMediaTypeOf(bytes, declared)`: MIME from the sniffed
/// content, else the declared value when legal, else `image/jpeg`.
#[uniffi::export]
pub fn api_image_media_type_of(bytes: Vec<u8>, declared: String) -> String {
    chat_runtime::api_image::media_type_of(&bytes, &declared).to_string()
}

/// The old `apiImageLegalMediaType(mime)`: trim + lowercase; only
/// jpeg/png/gif/webp pass, otherwise `image/jpeg`.
#[uniffi::export]
pub fn api_image_legal_media_type(mime: String) -> String {
    chat_runtime::api_image::legal_media_type(&mime).to_string()
}

// ---------------------------------------------------------------------------
// Image generation request / response / model listing
// ---------------------------------------------------------------------------

/// Typed replacement for the old `Array<Any?>` image outcome.
///
/// - `Bytes`: inline image bytes and normalized MIME (`image/png`,
///   `image/jpeg` or `image/webp`); the old `["bytes", ByteArray, mime]`.
/// - `Url`: a URL to download; the old `["url", url, null]`.
/// - `Error`: a user-displayable message; the old `["error", message, null]`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ImageOutcome {
    Bytes { bytes: Vec<u8>, mime: String },
    Url { url: String },
    Error { message: String },
}

impl From<image_response_rules::ImageOutcome> for ImageOutcome {
    fn from(value: image_response_rules::ImageOutcome) -> Self {
        match value {
            image_response_rules::ImageOutcome::Bytes { bytes, mime } => {
                ImageOutcome::Bytes { bytes, mime }
            }
            image_response_rules::ImageOutcome::Url(url) => ImageOutcome::Url { url },
            image_response_rules::ImageOutcome::Error(message) => ImageOutcome::Error { message },
        }
    }
}

/// The old `imageResponse(adapter, body)`: protocol-specific image selection,
/// base64 decoding and MIME normalization. Invalid bodies / unknown adapters
/// yield `ImageOutcome::Error("Invalid image response")`; it is never absent.
#[uniffi::export]
pub fn image_response(adapter: String, body: String) -> ImageOutcome {
    image_response_rules::respond(&adapter, &body).into()
}

/// The old `imageHttpError(body)`: message from a JSON error body; `None`
/// means the caller should use its HTTP-status fallback.
#[uniffi::export]
pub fn image_http_error(body: String) -> Option<String> {
    image_response_rules::http_error_message(&body)
}

/// The old `imageRequestPlan(requestJson)`: protocol endpoint, auth, body
/// template and token replacements. Invalid JSON / unknown kind / invalid
/// Responses base URL return `None`.
#[uniffi::export]
pub fn image_request_plan(request_json: String) -> Option<String> {
    image_request::plan(&request_json)
}

/// The old `imageModelListingPlan(adapter, base)`: model-listing endpoint and
/// auth scheme for an image adapter. Invalid input / base URL returns `None`.
#[uniffi::export]
pub fn image_model_listing_plan(adapter: String, base: String) -> Option<String> {
    image_listing::model_listing_plan(&adapter, &base)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

        fn json_value(raw: &str) -> Value {
            serde_json::from_str(raw).expect("valid JSON")
        }
    

    #[test]
    fn api_image_and_image_protocol_rules_keep_types_and_errors() {
        let png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
        let jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0];
        assert!(!api_image_exceeds_dimension_limit(4096, 4096));
        assert!(api_image_exceeds_dimension_limit(4097, 1));
        assert!(api_image_exceeds_dimension_limit(0, 100));
        assert!(api_image_exceeds_dimension_limit(1_000_000, 1_000_000));
        assert_eq!(api_image_detect(png.clone()), "PNG");
        assert_eq!(api_image_detect(jpeg), "JPEG");
        assert_eq!(api_image_detect(b"not an image".to_vec()), "UNKNOWN");
        assert_eq!(api_image_detect(Vec::new()), "UNKNOWN");
        assert_eq!(api_image_media_type_of(png.clone(), "image/jpeg".to_string()), "image/png");
        assert_eq!(api_image_media_type_of(b"raw".to_vec(), "  IMAGE/GIF ".to_string()), "image/gif");
        assert_eq!(api_image_media_type_of(b"raw".to_vec(), "image/heic".to_string()), "image/jpeg");
        assert_eq!(api_image_legal_media_type(" IMAGE/WEBP ".to_string()), "image/webp");
        assert_eq!(api_image_legal_media_type("image/jpg".to_string()), "image/jpeg");
        assert_eq!(api_image_legal_media_type(String::new()), "image/jpeg");

        // imageResponse: bytes / url / error outcomes are typed and never null.
        assert_eq!(
            image_response(
                "OPENAI_IMAGES".to_string(),
                r#"{"data":[{"b64_json":"data:image/png;base64,AQID","mime_type":"image/jpeg"}]}"#
                    .to_string()
            ),
            ImageOutcome::Bytes { bytes: vec![1, 2, 3], mime: "image/jpeg".to_string() }
        );
        assert_eq!(
            image_response(
                "GEMINI".to_string(),
                r#"{"candidates":[{"content":{"parts":[{"inline_data":{"mime_type":"image/gif","data":"AQI"}}]}}]}"#
                    .to_string()
            ),
            ImageOutcome::Bytes { bytes: vec![1, 2], mime: "image/png".to_string() }
        );
        assert_eq!(
            image_response(
                "DASHSCOPE".to_string(),
                r#"{"output":{"choices":[{"message":{"content":[{"image":"http://oss.example/a.png"}]}}]}}"#
                    .to_string()
            ),
            ImageOutcome::Url { url: "http://oss.example/a.png".to_string() }
        );
        assert_eq!(
            image_response(
                "OPENAI_IMAGES".to_string(),
                r#"{"error":{"message":"quota exhausted"}}"#.to_string()
            ),
            ImageOutcome::Error { message: "quota exhausted".to_string() }
        );
        assert_eq!(
            image_response("OPENAI_IMAGES".to_string(), "not json".to_string()),
            ImageOutcome::Error { message: "Invalid image response".to_string() }
        );
        assert_eq!(
            image_response("UNKNOWN".to_string(), "{}".to_string()),
            ImageOutcome::Error { message: "Invalid image response".to_string() }
        );

        assert_eq!(
            image_http_error(r#"{"error":{"message":"quota"}}"#.to_string()).as_deref(),
            Some("quota")
        );
        assert_eq!(
            image_http_error(r#"{"message":"top"}"#.to_string()).as_deref(),
            Some("top")
        );
        assert_eq!(image_http_error(r#"{"error":{}}"#.to_string()), None);
        assert_eq!(image_http_error("<html>bad gateway</html>".to_string()), None);

        // imageRequestPlan: valid OpenAI plan, invalid requests are None.
        let plan = json_value(
            &image_request_plan(
                json!({"kind": "openai", "base": "https://fixture.example/v1",
                    "prompt": "a fox", "modelId": "fixture", "size": "1024x1024"})
                .to_string(),
            )
            .expect("request plan"),
        );
        assert_eq!(plan["endpoint"], "https://fixture.example/v1/images/generations");
        assert_eq!(plan["authHeader"], "Authorization");
        assert_eq!(plan["bodyKind"], "json");
        assert_eq!(plan["responseAdapter"], "OPENAI_IMAGES");
        assert_eq!(
            json_value(plan["bodyTemplate"].as_str().unwrap()),
            json!({"model": "fixture", "prompt": "a fox", "size": "1024x1024", "n": 1})
        );
        assert_eq!(image_request_plan("not json".to_string()), None);
        assert_eq!(
            image_request_plan(json!({"kind": "unknown", "base": "https://x", "prompt": "p", "modelId": "m"}).to_string()),
            None
        );

        // imageModelListingPlan: adapter endpoint/auth and invalid base URL.
        let listing = json_value(
            &image_model_listing_plan(
                "OPENAI_IMAGES".to_string(),
                "https://fixture.example/v1/images/generations".to_string(),
            )
            .expect("listing plan"),
        );
        assert_eq!(listing["endpoint"], "https://fixture.example/v1/models");
        assert_eq!(listing["authHeader"], "Authorization");
        assert_eq!(listing["authPrefix"], "Bearer ");
        let gemini = json_value(
            &image_model_listing_plan(
                "GEMINI".to_string(),
                "https://generativelanguage.googleapis.com/v1beta/openai/".to_string(),
            )
            .unwrap(),
        );
        assert_eq!(
            gemini["endpoint"],
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=500"
        );
        assert_eq!(gemini["authHeader"], "x-goog-api-key");
        assert_eq!(
            image_model_listing_plan("GEMINI".to_string(), "not a url".to_string()),
            None
        );
    }

}
