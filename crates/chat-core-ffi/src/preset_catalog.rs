//! P2-8 built-in preset catalog / retired ids / default fingerprints.
//!
//! The data and selection rules live in `chat_runtime::p13_content::preset_reconcile`.
//! Hosts localize each built-in from the Rust-owned resource-key pair
//! (`name_key` / `content_key`) and pass localized built-ins into
//! `presetReconcilePlan`; retired ids and legacy fingerprints are used by the
//! plan automatically when the request omits those override fields.

use chat_runtime::p13_content::preset_reconcile::{
    PRESET_CATALOG, RETIRED_PRESET_DEFAULT_FINGERPRINTS, RETIRED_PRESET_IDS,
};

/// One built-in preset: stable id + localization resource keys.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PresetCatalogEntry {
    pub id: String,
    /// String-resource key for the preset name (e.g. `preset_novel_name`).
    pub name_key: String,
    /// String-resource key for the preset body (e.g. `preset_novel_body`).
    pub content_key: String,
}

/// Legacy default fingerprints for one retired preset id.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PresetRetiredFingerprints {
    pub id: String,
    pub fingerprints: Vec<String>,
}

/// Everything a host needs to reconcile built-in presets, as one snapshot.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PresetCatalogDefaults {
    /// Four built-in presets in catalog order.
    pub built_ins: Vec<PresetCatalogEntry>,
    /// Six retired preset ids cleaned up when unmodified or still default.
    pub retired_ids: Vec<String>,
    /// Exact default `name + "\n" + content` SHA-256 fingerprints per retired id.
    pub retired_default_fingerprints: Vec<PresetRetiredFingerprints>,
}

#[uniffi::export]
pub fn preset_catalog_defaults() -> PresetCatalogDefaults {
    PresetCatalogDefaults {
        built_ins: PRESET_CATALOG
            .iter()
            .map(|entry| PresetCatalogEntry {
                id: entry.id.to_string(),
                name_key: entry.name_key.to_string(),
                content_key: entry.content_key.to_string(),
            })
            .collect(),
        retired_ids: RETIRED_PRESET_IDS.iter().map(|id| (*id).to_string()).collect(),
        retired_default_fingerprints: RETIRED_PRESET_DEFAULT_FINGERPRINTS
            .iter()
            .map(|(id, fingerprints)| PresetRetiredFingerprints {
                id: (*id).to_string(),
                fingerprints: fingerprints.iter().map(|value| (*value).to_string()).collect(),
            })
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catalog_defaults_contract_matches_the_old_kotlin_tables() {
        let defaults = preset_catalog_defaults();
        assert_eq!(
            defaults
                .built_ins
                .iter()
                .map(|entry| (
                    entry.id.as_str(),
                    entry.name_key.as_str(),
                    entry.content_key.as_str()
                ))
                .collect::<Vec<_>>(),
            vec![
                ("novel", "preset_novel_name", "preset_novel_body"),
                ("essay", "preset_prose_name", "preset_prose_body"),
                ("poem", "preset_poem_name", "preset_poem_body"),
                (
                    "deepseek-client-prompt",
                    "preset_deepseek_client_name",
                    "preset_deepseek_client_body"
                ),
            ]
        );
        assert_eq!(
            defaults.retired_ids,
            vec![
                "third-person",
                "slow-pace",
                "role-a",
                "cot-first-person",
                "cot-user-intent",
                "cot-structured",
            ]
        );
        assert_eq!(defaults.retired_default_fingerprints.len(), 3);
        assert_eq!(
            defaults
                .retired_default_fingerprints
                .iter()
                .map(|entry| (entry.id.as_str(), entry.fingerprints.len()))
                .collect::<Vec<_>>(),
            vec![
                ("cot-first-person", 2),
                ("cot-user-intent", 2),
                ("cot-structured", 2),
            ]
        );
        assert!(defaults
            .retired_default_fingerprints
            .iter()
            .flat_map(|entry| entry.fingerprints.iter())
            .all(|fingerprint| fingerprint.len() == 64));
    }
}
