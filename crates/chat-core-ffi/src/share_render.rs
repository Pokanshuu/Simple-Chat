//! P2-1 share-image text plan / bounded chunking UniFFI surface.
//!
//! Rules live in `chat_runtime::p13_content::share_render`; this module only
//! re-exports the unchanged JSON plan wire and the typed section-markdown
//! switch. Hosts keep Canvas/CoreGraphics rendering, string resources and the
//! Markdown/table/formula block layout that feeds the renderer.

use chat_runtime::p13_content::share_render;

/// `shareRenderPlan(requestJson)`: image-text reasoning grouping or bounded
/// UTF-16 chunks. Returns `None` for malformed/invalid requests (fail closed).
#[uniffi::export]
pub fn share_render_plan(request_json: String) -> Option<String> {
    share_render::plan(&request_json)
}

/// `shareSectionUsesMarkdown(user, excerpt, reasoning)`:
/// `!reasoning && (!user || excerpt)`.
#[uniffi::export]
pub fn share_section_uses_markdown(user: bool, excerpt: bool, reasoning: bool) -> bool {
    share_render::section_uses_markdown(user, excerpt, reasoning)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn share_render_plan_and_section_switch_contract() {
        let image = share_render_plan(
            r#"{
                "op": "imageText",
                "content": "Answer",
                "assistant": true,
                "hideReasoning": false,
                "reasoning": "Legacy thought"
            }"#
            .to_string(),
        )
        .expect("imageText plan");
        let image: serde_json::Value = serde_json::from_str(&image).unwrap();
        assert_eq!(
            image,
            serde_json::json!({"items": [
                {"text": "Legacy thought", "reasoning": true},
                {"text": "Answer", "reasoning": false}
            ]})
        );

        let chunks = share_render_plan(
            r#"{"op":"boundedChunks","text":"abcdefghij","limit":6,"protected":[{"first":4,"last":7}]}"#
                .to_string(),
        )
        .expect("boundedChunks plan");
        let chunks: serde_json::Value = serde_json::from_str(&chunks).unwrap();
        assert_eq!(chunks["chunks"], serde_json::json!(["abcd", "efghij"]));

        assert!(share_render_plan("not json".to_string()).is_none());
        assert!(share_render_plan(r#"{"op":"unknown"}"#.to_string()).is_none());
        assert!(share_render_plan(r#"{"op":"boundedChunks","text":"x","limit":1}"#.to_string()).is_none());
        assert!(share_render_plan("[]".to_string()).is_none());

        assert!(share_section_uses_markdown(false, true, false));
        assert!(!share_section_uses_markdown(true, false, false));
        assert!(!share_section_uses_markdown(false, true, true));
        assert!(share_section_uses_markdown(false, false, false));
    }
}
