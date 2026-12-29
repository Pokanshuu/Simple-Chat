//! Remote model catalog parsing (Round 225, W3 core home).
//!
//! Providers advertise models as `data: [...]`, `models: [...]` (Gemini) or a
//! gateway map (`models: {requestId: {...}}`). Rust owns the response parsing,
//! context/output capacity selection and capability metadata derivation. A
//! small ordered JSON tree preserves gateway map and native effort flag order
//! that `serde_json::Value` would sort.
//!
//! This crate owns the pure rules. `parse_model_listing` is the coarse typed
//! API for cross-platform bindings and `parse_catalog` keeps the legacy JSON
//! envelope used by the frozen Android JNI bridge.

use serde::de::{self, Deserialize, Deserializer, MapAccess, SeqAccess, Visitor};
use serde::Serialize;
use serde_json::Number;
use std::collections::{BTreeMap, HashSet};
use std::fmt;

const MAX_IDS: usize = 500;

/// Ordered model IDs plus their capability metadata.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModelCatalog {
    pub ids: Vec<String>,
    pub context_windows: BTreeMap<String, i32>,
    pub metadata: Vec<ModelMetadata>,
}

/// One model's advertised capabilities; absent fields mean "not advertised".
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModelMetadata {
    pub id: String,
    pub name: Option<String>,
    pub supports_vision: Option<bool>,
    pub supports_thinking: Option<bool>,
    pub effort_levels: Option<Vec<String>>,
    pub reasoning_wire: Option<String>,
    pub max_output_tokens: Option<i32>,
}

impl ModelMetadata {
    fn from_meta(id: &str, meta: Meta) -> Self {
        Self {
            id: id.to_string(),
            name: meta.name,
            supports_vision: meta.supports_vision,
            supports_thinking: meta.supports_thinking,
            effort_levels: meta.effort_levels,
            reasoning_wire: meta.reasoning_wire.map(str::to_string),
            max_output_tokens: meta.max_output_tokens,
        }
    }
}

/// Coarse, cross-language discriminable parse failures.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
pub enum CatalogError {
    #[error("Invalid model listing")]
    InvalidListing,
    #[error("Model listing has no data array or models collection")]
    MissingCollection,
}

impl CatalogError {
    /// Exact legacy message text, preserved for the JNI envelope.
    pub const fn message(self) -> &'static str {
        match self {
            Self::InvalidListing => "Invalid model listing",
            Self::MissingCollection => "Model listing has no data array or models collection",
        }
    }
}

enum J {
    Null,
    Bool(bool),
    Num(Number),
    Str(String),
    Arr(Vec<J>),
    Obj(Vec<(String, J)>),
}

impl<'de> Deserialize<'de> for J {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        struct JsonVisitor;

        impl<'de> Visitor<'de> for JsonVisitor {
            type Value = J;

            fn expecting(&self, formatter: &mut fmt::Formatter) -> fmt::Result {
                formatter.write_str("a JSON value")
            }

            fn visit_bool<E>(self, value: bool) -> Result<J, E> {
                Ok(J::Bool(value))
            }

            fn visit_i64<E>(self, value: i64) -> Result<J, E> {
                Ok(J::Num(Number::from(value)))
            }

            fn visit_u64<E>(self, value: u64) -> Result<J, E> {
                Ok(J::Num(Number::from(value)))
            }

            fn visit_f64<E>(self, value: f64) -> Result<J, E>
            where
                E: de::Error,
            {
                Number::from_f64(value)
                    .map(J::Num)
                    .ok_or_else(|| E::custom("non-finite number"))
            }

            fn visit_str<E>(self, value: &str) -> Result<J, E> {
                Ok(J::Str(value.to_string()))
            }

            fn visit_string<E>(self, value: String) -> Result<J, E> {
                Ok(J::Str(value))
            }

            fn visit_unit<E>(self) -> Result<J, E> {
                Ok(J::Null)
            }

            fn visit_none<E>(self) -> Result<J, E> {
                Ok(J::Null)
            }

            fn visit_seq<A>(self, mut sequence: A) -> Result<J, A::Error>
            where
                A: SeqAccess<'de>,
            {
                let mut items = Vec::new();
                while let Some(value) = sequence.next_element::<J>()? {
                    items.push(value);
                }
                Ok(J::Arr(items))
            }

            fn visit_map<A>(self, mut map: A) -> Result<J, A::Error>
            where
                A: MapAccess<'de>,
            {
                let mut entries = Vec::new();
                while let Some((key, value)) = map.next_entry::<String, J>()? {
                    entries.push((key, value));
                }
                Ok(J::Obj(entries))
            }
        }

        deserializer.deserialize_any(JsonVisitor)
    }
}

impl J {
    fn as_object(&self) -> Option<&[(String, J)]> {
        match self {
            J::Obj(entries) => Some(entries),
            _ => None,
        }
    }

    fn as_array(&self) -> Option<&[J]> {
        match self {
            J::Arr(items) => Some(items),
            _ => None,
        }
    }

    fn label(&self) -> Option<String> {
        let J::Str(text) = self else {
            return None;
        };
        let trimmed = text.trim();
        (!trimmed.is_empty()).then(|| trimmed.to_string())
    }

    fn flag(&self) -> Option<bool> {
        match self {
            J::Bool(value) => Some(*value),
            _ => None,
        }
    }

    fn capacity(&self) -> Option<i32> {
        let parsed = match self {
            J::Num(number) => number
                .as_i64()
                .and_then(|value| i32::try_from(value).ok())
                .or_else(|| number.as_u64().and_then(|value| i32::try_from(value).ok())),
            J::Str(text) => text.parse::<i32>().ok(),
            _ => None,
        };
        parsed.filter(|value| *value > 0)
    }
}

fn field<'a>(object: &'a [(String, J)], key: &str) -> Option<&'a J> {
    object
        .iter()
        .rev()
        .find(|(name, _)| name == key)
        .map(|(_, value)| value)
}

fn field_label(object: &[(String, J)], key: &str) -> Option<String> {
    field(object, key).and_then(J::label)
}

fn field_flag(object: &[(String, J)], key: &str) -> Option<bool> {
    field(object, key).and_then(J::flag)
}

fn capacity(values: &[Option<&J>]) -> Option<i32> {
    values
        .iter()
        .filter_map(|value| value.and_then(|item| item.capacity()))
        .min()
}

fn distinct_lower_labels(items: &[J]) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut levels = Vec::new();
    for item in items {
        if let Some(label) = item.label() {
            let normalized = label.to_lowercase();
            if seen.insert(normalized.clone()) {
                levels.push(normalized);
            }
        }
    }
    levels
}

#[derive(Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
struct Meta {
    #[serde(skip_serializing_if = "Option::is_none")]
    name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    supports_vision: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    supports_thinking: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    effort_levels: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    reasoning_wire: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    max_output_tokens: Option<i32>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Catalog {
    ids: Vec<String>,
    context_windows: BTreeMap<String, i32>,
    metadata: BTreeMap<String, Meta>,
}

#[derive(Serialize)]
struct Envelope {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    catalog: Option<Catalog>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<&'static str>,
}

fn error(message: &'static str) -> String {
    serde_json::to_string(&Envelope {
        ok: false,
        catalog: None,
        error: Some(message),
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"Invalid model listing\"}".to_string())
}

fn metadata_for(entry: &[(String, J)], id: &str, output_tokens: Option<i32>) -> Meta {
    let architecture = field(entry, "architecture").and_then(J::as_object);
    let capabilities = field(entry, "capabilities").and_then(J::as_object);
    let modalities = field(entry, "input_modalities")
        .and_then(J::as_array)
        .or_else(|| field(entry, "inputModalities").and_then(J::as_array))
        .or_else(|| {
            architecture
                .and_then(|value| field(value, "input_modalities"))
                .and_then(J::as_array)
        });
    let image_input = capabilities
        .and_then(|value| field(value, "image_input"))
        .and_then(J::as_object)
        .and_then(|value| field(value, "supported"))
        .and_then(J::flag);
    let native_thinking = capabilities
        .and_then(|value| field(value, "thinking"))
        .and_then(J::as_object);
    let vision = field_flag(entry, "supports_vision")
        .or_else(|| field_flag(entry, "supportsVision"))
        .or_else(|| {
            capabilities
                .and_then(|value| field(value, "vision"))
                .and_then(J::flag)
        })
        .or(image_input)
        .or_else(|| {
            modalities.map(|items| {
                items.iter().any(|item| {
                    item.label().is_some_and(|text| {
                        matches!(text.to_lowercase().as_str(), "image" | "image_url")
                    })
                })
            })
        });

    let effort = field(entry, "effort").and_then(J::as_object);
    let native_levels = capabilities
        .and_then(|value| field(value, "effort"))
        .and_then(J::as_object)
        .and_then(|effort_map| {
            let levels: Vec<String> = effort_map
                .iter()
                .filter(|(key, value)| {
                    key != "supported"
                        && value
                            .as_object()
                            .and_then(|supported| field(supported, "supported"))
                            .and_then(J::flag)
                            == Some(true)
                })
                .map(|(key, _)| key.clone())
                .collect();
            (!levels.is_empty()).then_some(levels)
        });
    let levels_source = effort
        .and_then(|value| field(value, "supported_levels"))
        .or_else(|| field(entry, "reasoning_effort_levels"));
    let levels = match levels_source.and_then(J::as_array) {
        Some(items) => Some(distinct_lower_labels(items)),
        None => native_levels,
    };
    let parameters: Vec<String> = field(entry, "supported_parameters")
        .and_then(J::as_array)
        .map(|items| items.iter().filter_map(J::label).collect())
        .unwrap_or_default();
    let thinking = field_flag(entry, "supports_thinking")
        .or_else(|| field_flag(entry, "supportsThinking"))
        .or_else(|| {
            capabilities
                .and_then(|value| field(value, "reasoning"))
                .and_then(J::flag)
        })
        .or_else(|| {
            capabilities
                .and_then(|value| field(value, "thinking"))
                .and_then(J::flag)
        })
        .or_else(|| {
            native_thinking
                .and_then(|value| field(value, "supported"))
                .and_then(J::flag)
        })
        .or_else(|| {
            levels.as_ref().map(|list| {
                list.iter()
                    .any(|level| !matches!(level.as_str(), "none" | "off" | "disabled"))
            })
        })
        .or_else(|| {
            parameters
                .iter()
                .any(|parameter| {
                    matches!(
                        parameter.as_str(),
                        "reasoning" | "reasoning_effort" | "thinking" | "enable_thinking"
                    )
                })
                .then_some(true)
        });
    let wire = if parameters.iter().any(|parameter| parameter == "thinking") {
        Some("DEEPSEEK")
    } else if parameters
        .iter()
        .any(|parameter| parameter == "enable_thinking")
    {
        Some("ENABLE_THINKING")
    } else if parameters.iter().any(|parameter| parameter == "reasoning") {
        Some("REASONING_OBJECT")
    } else if parameters
        .iter()
        .any(|parameter| parameter == "reasoning_effort")
    {
        Some("EFFORT")
    } else {
        None
    };
    let name = field_label(entry, "display_name")
        .or_else(|| field_label(entry, "displayName"))
        .or_else(|| field_label(entry, "name").filter(|name| name != id));
    Meta {
        name,
        supports_vision: vision,
        supports_thinking: thinking,
        effort_levels: levels,
        reasoning_wire: wire,
        max_output_tokens: output_tokens,
    }
}

fn parse_root(raw: &str) -> Result<Catalog, CatalogError> {
    let root = serde_json::from_str::<J>(raw).map_err(|_| CatalogError::InvalidListing)?;
    if !matches!(root, J::Obj(_)) {
        return Err(CatalogError::InvalidListing);
    }
    let data_array = field(root.as_object().expect("checked object"), "data").and_then(J::as_array);
    let data_is_array = data_array.is_some();
    let listed: Vec<(Option<&str>, &J)> = if let Some(items) = data_array {
        items.iter().map(|value| (None, value)).collect()
    } else {
        match field(root.as_object().expect("checked object"), "models") {
            Some(J::Arr(items)) => items.iter().map(|value| (None, value)).collect(),
            Some(J::Obj(entries)) => entries
                .iter()
                .map(|(key, value)| (Some(key.as_str()), value))
                .collect(),
            _ => return Err(CatalogError::MissingCollection),
        }
    };

    let mut ids: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    let mut windows: BTreeMap<String, i32> = BTreeMap::new();
    let mut metadata: BTreeMap<String, Meta> = BTreeMap::new();
    for (key, raw_entry) in listed {
        let Some(entry) = raw_entry.as_object() else {
            continue;
        };
        let key_id = key
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(str::to_string);
        let id = key_id.or_else(|| field_label(entry, "id")).or_else(|| {
            (!data_is_array)
                .then(|| field_label(entry, "name"))
                .flatten()
        });
        let Some(id) = id else {
            continue;
        };
        if !seen.contains(&id) && ids.len() >= MAX_IDS {
            continue;
        }
        if seen.insert(id.clone()) {
            ids.push(id.clone());
        }
        let limit = field(entry, "limit").and_then(J::as_object);
        let route = field(entry, "top_provider").and_then(J::as_object);
        let context = capacity(&[
            field(entry, "contextWindow"),
            field(entry, "context_window"),
            field(entry, "context_length"),
            field(entry, "max_input_tokens"),
            field(entry, "inputTokenLimit"),
            field(entry, "input_token_limit"),
            limit.and_then(|value| field(value, "context")),
            route.and_then(|value| field(value, "context_length")),
        ]);
        if let Some(context) = context {
            windows
                .entry(id.clone())
                .and_modify(|existing| *existing = (*existing).min(context))
                .or_insert(context);
        }
        let output = capacity(&[
            field(entry, "maxOutputTokens"),
            field(entry, "max_output_tokens"),
            field(entry, "maxTokens"),
            field(entry, "max_tokens"),
            field(entry, "max_completion_tokens"),
            field(entry, "outputTokenLimit"),
            limit.and_then(|value| field(value, "output")),
            route.and_then(|value| field(value, "max_completion_tokens")),
        ]);
        let meta = metadata_for(entry, &id, output);
        if meta != Meta::default() {
            metadata.entry(id).or_insert(meta);
        }
    }
    Ok(Catalog {
        ids,
        context_windows: windows,
        metadata,
    })
}

/// Coarse business API: parse a model listing into ordered IDs, context windows
/// and advertised metadata. Pure and synchronous; callers switch threads.
pub fn parse_model_listing(raw: &str) -> Result<ModelCatalog, CatalogError> {
    let catalog = parse_root(raw)?;
    let metadata = catalog
        .metadata
        .into_iter()
        .map(|(id, meta)| ModelMetadata::from_meta(&id, meta))
        .collect();
    Ok(ModelCatalog {
        ids: catalog.ids,
        context_windows: catalog.context_windows,
        metadata,
    })
}

/// Parse a model-listing response and return `{ok, catalog|error}` JSON.
pub fn parse_catalog(raw: &str) -> String {
    match parse_root(raw) {
        Ok(catalog) => serde_json::to_string(&Envelope {
            ok: true,
            catalog: Some(catalog),
            error: None,
        })
        .unwrap_or_else(|_| error(CatalogError::InvalidListing.message())),
        Err(error_value) => error(error_value.message()),
    }
}
