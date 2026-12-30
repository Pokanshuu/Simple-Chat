//! P1-3 package A: nine serializable UI/domain state registries moved out of
//! `chat-ui` so `chat-core-ffi` can expose them without JNI.
//!
//! Each module keeps the old `chat_ui::chat_*_state` wire contract (`restore`,
//! `to_json`, `apply_json`, camelCase events, unknown-field tolerance) and its
//! original Rust tests. `chat-core-ffi::p13_states` widens them into handle-free
//! UniFFI restore/dispatch functions; hosts keep the last snapshot string and
//! pass `now_ms` explicitly where the old bridge read the clock
//! (`chat_agent_session_state`).

pub mod chat_agent_session_state;
pub mod chat_compaction_state;
pub mod chat_context_stats_state;
pub mod chat_conversation_settings_state;
pub mod chat_favorites_state;
pub mod chat_flags_state;
pub mod chat_models_state;
pub mod chat_presets_state;
pub mod chat_transient_state;

/// One state registry as seen through its old `chat_ui` JSON wire.
///
/// `restore_wire` mirrors `State::restore` and `to_wire_json` mirrors
/// `State::to_json`; `ChatFavoritesState::to_json` is the derived snapshot
/// (with `messageIds` / `idByMessage`), so the generic UniFFI helpers must go
/// through this trait instead of serializing the bare struct.
pub trait WireState: Sized + Default + serde::de::DeserializeOwned {
    fn restore_wire(json: &str) -> Result<Self, serde_json::Error>;
    fn to_wire_json(&self) -> Result<String, serde_json::Error>;
}

macro_rules! impl_wire_state {
    ($($state:ty),+ $(,)?) => {
        $(
            impl WireState for $state {
                fn restore_wire(json: &str) -> Result<Self, serde_json::Error> {
                    <$state>::restore(json)
                }

                fn to_wire_json(&self) -> Result<String, serde_json::Error> {
                    <$state>::to_json(self)
                }
            }
        )+
    };
}

impl_wire_state!(
    chat_agent_session_state::ChatAgentSessionState,
    chat_compaction_state::ChatCompactionState,
    chat_context_stats_state::ChatContextStatsState,
    chat_conversation_settings_state::ChatConversationSettingsState,
    chat_favorites_state::ChatFavoritesState,
    chat_flags_state::ChatFlagsState,
    chat_models_state::ChatModelsState,
    chat_presets_state::ChatPresetsState,
    chat_transient_state::ChatTransientState,
);

/// Restores one state snapshot for the UniFFI surface.
///
/// `None` (host passed no restore string), blank JSON and malformed/wrong-shape
/// JSON all fall back to `S::default()`, matching the old JNI `*New`
/// (`restore(...).unwrap_or_default()`). The returned string is the canonical
/// `to_json()` snapshot. Serialization of these fixed states cannot fail; the
/// defensive fallback keeps the default wire shape instead of an empty string.
pub fn restore_snapshot<S: WireState>(restore_json: Option<&str>) -> String {
    let state = match restore_json {
        Some(json) => S::restore_wire(json).unwrap_or_default(),
        None => S::default(),
    };
    state
        .to_wire_json()
        .unwrap_or_else(|_| S::default().to_wire_json().unwrap_or_default())
}

/// Applies one event to the host's last snapshot for the UniFFI surface.
///
/// The snapshot JSON must be a JSON object (what `to_json()` emits): malformed
/// JSON, arrays, scalars and wrong field types are rejected instead of being
/// coerced into a default state by `#[serde(default)]`. Then `apply`
/// event-decodes and transitions the state. A corrupt snapshot or invalid event
/// returns `None`, which is the old JNI `*Dispatch` returning `null` without
/// mutating its handle; the host keeps its previous snapshot.
pub fn dispatch_snapshot<S, F>(snapshot_json: &str, apply: F) -> Option<String>
where
    S: WireState,
    F: FnOnce(&S) -> Result<S, serde_json::Error>,
{
    let value: serde_json::Value = serde_json::from_str(snapshot_json).ok()?;
    if !value.is_object() {
        return None;
    }
    let state: S = serde_json::from_value(value).ok()?;
    let next = apply(&state).ok()?;
    next.to_wire_json().ok()
}
