//! Host-driven, pure state machines and business rules for Simple Chat.
//!
//! P1-1 (`SettingsCore`) lives here: settings read/write planning, provider and
//! endpoint routing, thinking-display policy, agent-session codecs and the
//! chat-domain `StoredSettings` read model. The crate is a pure state machine:
//! it has no filesystem, network, process, thread, clock or random access. The
//! caller (Kotlin/Swift through `chat-core-ffi`) passes every input, including
//! `now` timestamps, and owns DataStore, SecretBox, OkHttp and UI state.
//!
//! `chat-core-ffi` re-exports this domain through UniFFI objects/functions;
//! the retired hand-written JNI bridge must not be reintroduced.

#![recursion_limit = "512"]

pub mod agent_session;
pub mod agent_session_plan;
pub mod anthropic_content;
pub mod anthropic_request;
pub mod anthropic_sampling;
pub mod anthropic_turns;
pub mod api_endpoint_rules;
pub mod api_image;
pub mod api_key;
pub mod attachment_tokens;
pub mod chat_stored_settings_state;
pub mod conversation_title;
pub mod conversation_title_plan;
pub mod conversation_runtime;
pub mod continue_policy;
pub mod endpoint_rules;
pub mod generated_image_reference;
pub mod image_intent;
pub mod image_route;
pub mod latest_reminder;
pub mod message_editing;
pub mod prompt_assembly;
pub mod auto_read;
pub mod reply_timeline;
pub(crate) mod reply_timeline_build;
pub(crate) mod reply_timeline_text;
pub mod request_ordering;
pub mod search_route;
pub mod search_consistency;
pub mod settings_core;
pub mod settings_appearance;
pub mod settings_behavior;
pub mod settings_config;
pub mod settings_connection;
pub mod settings_decode;
pub mod settings_model_ids;
pub mod settings_profile_state;
pub mod settings_profiles;
pub mod settings_routing;
pub mod settings_theme;
pub mod text_layout;
pub mod thinking_display;
pub mod time_context;
pub mod tool_contract;
pub mod tool_definitions;
pub mod tool_context;
pub mod tool_policy;
pub mod user_content;
pub mod web_search_state;

// P1-3: remaining pure domain rules migrated from chat-ui. Each directory is
// owned by one migration package; the final bridge cleanup removes chat-ui.
pub mod p13_states;
pub mod p13_voice;
pub mod p13_content;
pub mod p13_sync;
