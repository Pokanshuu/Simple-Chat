//! Cross-platform business core for Simple Chat (UniFFI 0.33).
//!
//! This crate exports coarse, synchronous business APIs only. It has no UI,
//! navigation, state management, platform SDK, network, filesystem, clock or
//! random logic. UniFFI proc-macros emit the scaffolding through
//! `setup_scaffolding!`; no UDL or hand-written C header/JNI is used.

use std::collections::HashMap;

use chat_core::model_catalog as core_catalog;

pub mod conversation_rules;
pub mod conversation_runtime;
pub mod deepseek_archive;
pub mod import_policy;
pub mod message_index;
pub mod model_registry;
pub mod net_policy;
pub mod own_backup;
pub mod preset_catalog;
pub mod settings;
pub mod p13_states;
pub mod p13_voice;
pub mod backup_meta_ffi;
pub mod chatbox_ffi;
pub mod chat_presentation;
pub mod compaction_ffi;
pub mod content_ffi;
pub mod export_formats;
pub mod cross_chat_memory_ffi;
pub mod image_ffi;
pub mod message_tree_ffi;
pub mod tools_stream_ffi;
pub mod p13_sync;
pub mod share_export;
pub mod share_render;
pub mod text_layout;
pub mod tool_contract;
pub mod turn_policy;

/// Ordered model IDs plus their advertised capabilities.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ModelCatalog {
    /// Model IDs in first-seen provider order (at most 500).
    pub ids: Vec<String>,
    /// Context window per model ID; only positive advertised values appear.
    pub context_windows: HashMap<String, i32>,
    /// Advertised metadata, ordered by model ID; unadvertised fields are absent.
    pub metadata: Vec<ModelMetadata>,
}

/// One model's advertised capabilities.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ModelMetadata {
    pub id: String,
    pub name: Option<String>,
    pub supports_vision: Option<bool>,
    pub supports_thinking: Option<bool>,
    pub effort_levels: Option<Vec<String>>,
    pub reasoning_wire: Option<String>,
    pub max_output_tokens: Option<i32>,
}

/// Coarse parse failures, discriminable by both Swift and Kotlin callers.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum CatalogError {
    #[error("Invalid model listing")]
    InvalidListing,
    #[error("Model listing has no data array or models collection")]
    MissingCollection,
}

impl From<core_catalog::CatalogError> for CatalogError {
    fn from(value: core_catalog::CatalogError) -> Self {
        match value {
            core_catalog::CatalogError::InvalidListing => Self::InvalidListing,
            core_catalog::CatalogError::MissingCollection => Self::MissingCollection,
        }
    }
}

impl From<core_catalog::ModelMetadata> for ModelMetadata {
    fn from(value: core_catalog::ModelMetadata) -> Self {
        Self {
            id: value.id,
            name: value.name,
            supports_vision: value.supports_vision,
            supports_thinking: value.supports_thinking,
            effort_levels: value.effort_levels,
            reasoning_wire: value.reasoning_wire,
            max_output_tokens: value.max_output_tokens,
        }
    }
}

impl From<core_catalog::ModelCatalog> for ModelCatalog {
    fn from(value: core_catalog::ModelCatalog) -> Self {
        Self {
            ids: value.ids,
            context_windows: value.context_windows.into_iter().collect(),
            metadata: value.metadata.into_iter().map(Into::into).collect(),
        }
    }
}

/// Parse a provider model listing (`data`, `models` array or gateway map).
///
/// The core is synchronous and pure: callers switch threads on mobile.
#[uniffi::export]
pub fn parse_model_listing(raw: String) -> Result<ModelCatalog, CatalogError> {
    core_catalog::parse_model_listing(&raw)
        .map(Into::into)
        .map_err(Into::into)
}

uniffi::setup_scaffolding!();

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_ordered_ids_windows_and_metadata() {
        let raw = r#"{
            "data": [
                {"id":"google/gemini-3.1-pro-preview","context_length":1048576,
                 "top_provider":{"context_length":65536},"display_name":"Gemini 3.1 Pro",
                 "supports_vision":true,"supports_thinking":true,
                 "effort":{"supported_levels":["HIGH","low","high"]},
                 "supported_parameters":["reasoning"],"max_output_tokens":4096},
                {"id":"deepseek-flash","context_window":"1000000","supports_thinking":false}
            ],
            "models": {"ignored": {}}
        }"#;
        let catalog = parse_model_listing(raw.to_string()).unwrap();
        assert_eq!(
            catalog.ids,
            ["google/gemini-3.1-pro-preview", "deepseek-flash"]
        );
        assert_eq!(catalog.context_windows["google/gemini-3.1-pro-preview"], 65_536);
        assert_eq!(catalog.context_windows["deepseek-flash"], 1_000_000);
        assert_eq!(catalog.metadata.len(), 2);
        assert_eq!(
            catalog.metadata.iter().map(|item| item.id.as_str()).collect::<Vec<_>>(),
            ["deepseek-flash", "google/gemini-3.1-pro-preview"]
        );
        let gemini = catalog
            .metadata
            .iter()
            .find(|item| item.id == "google/gemini-3.1-pro-preview")
            .unwrap();
        assert_eq!(gemini.name.as_deref(), Some("Gemini 3.1 Pro"));
        assert_eq!(gemini.supports_vision, Some(true));
        assert_eq!(gemini.supports_thinking, Some(true));
        assert_eq!(
            gemini.effort_levels.as_deref(),
            Some(&["high".to_string(), "low".to_string()][..])
        );
        assert_eq!(gemini.reasoning_wire.as_deref(), Some("REASONING_OBJECT"));
        assert_eq!(gemini.max_output_tokens, Some(4096));
        let deepseek = catalog.metadata.iter().find(|item| item.id == "deepseek-flash").unwrap();
        assert_eq!(deepseek.supports_thinking, Some(false));
    }

    #[test]
    fn gateway_map_keeps_request_ids_and_sorted_metadata() {
        let raw = r#"{"models":{
            "zeta":{"id":"canonical","name":"Zeta","contextWindow":65536,
                "input_modalities":["text","image"],"supported_parameters":["thinking"]},
            "alpha":{"max_input_tokens":32768,"max_output_tokens":1024,
                "capabilities":{"image_input":{"supported":false},"thinking":{"supported":true}}}
        }}"#;
        let catalog = parse_model_listing(raw.to_string()).unwrap();
        assert_eq!(catalog.ids, ["zeta", "alpha"]);
        assert_eq!(catalog.context_windows["zeta"], 65_536);
        assert_eq!(catalog.context_windows["alpha"], 32_768);
        assert_eq!(
            catalog.metadata.iter().map(|item| item.id.as_str()).collect::<Vec<_>>(),
            ["alpha", "zeta"]
        );
        let zeta = catalog.metadata.iter().find(|item| item.id == "zeta").unwrap();
        assert_eq!(zeta.name.as_deref(), Some("Zeta"));
        assert_eq!(zeta.supports_vision, Some(true));
        assert_eq!(zeta.supports_thinking, Some(true));
        assert_eq!(zeta.reasoning_wire.as_deref(), Some("DEEPSEEK"));
        let alpha = catalog.metadata.iter().find(|item| item.id == "alpha").unwrap();
        assert_eq!(alpha.supports_vision, Some(false));
        assert_eq!(alpha.supports_thinking, Some(true));
        assert_eq!(alpha.max_output_tokens, Some(1024));
    }

    #[test]
    fn empty_listing_and_errors_are_distinct() {
        let empty = parse_model_listing(r#"{"data":[]}"#.to_string()).unwrap();
        assert!(empty.ids.is_empty());
        assert!(empty.context_windows.is_empty());
        assert!(empty.metadata.is_empty());
        assert_eq!(
            parse_model_listing("not json".to_string()),
            Err(CatalogError::InvalidListing)
        );
        assert_eq!(
            parse_model_listing("{}".to_string()),
            Err(CatalogError::MissingCollection)
        );
    }
}
