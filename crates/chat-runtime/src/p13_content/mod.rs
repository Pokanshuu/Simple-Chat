//! Pure message/archive/compaction/image/favorite content rules hosted in
//! `chat-runtime` for the UniFFI surface.
//!
//! They keep the original JSON wire contracts, error/null results, UTF-16 unit
//! accounting, byte sniffing and Rust unit tests. The host (Kotlin/Swift) owns
//! persistence, HTTP, ZIP/image bytes and coroutine orchestration;
//! `chat-core-ffi::p13_content` exposes them through UniFFI.
//!
//! - `token_weight`, `decode_payload`, `render_ranges`: thin pure rules once
//!   hosted in the retired `chat-ui`/`chat-net`/`chat-markdown` crates.
//! - `message_tree_query`, `message_trash`, `conversation_fork`: message-tree
//!   topology / trash / fork planning over `chat-core::message_tree`.
//! - `compaction_plan`, `compaction_batch`, `cross_chat_memory`: context
//!   compaction and cross-chat-memory state machines.
//! - `backup_import`, `chatbox_backup`, `preset_reconcile`, `favorite_content`,
//!   `repository_text_rules`: backup / Chatbox import / presets / favorites /
//!   repository text normalization.
//! - `image_listing`, `image_request`, `image_response`: image protocol
//!   planning and response decoding. `api_image` already lives in the runtime
//!   root (`crate::api_image`) and is reused as-is.

pub mod backup_import;
pub mod chatbox_backup;
pub mod compaction_batch;
pub mod compaction_plan;
pub mod conversation_fork;
pub mod cross_chat_memory;
pub(crate) mod cross_chat_memory_text;
pub mod decode_payload;
pub mod favorite_content;
pub mod image_listing;
pub mod image_request;
pub mod image_response;
pub mod message_tree_query;
pub mod message_trash;
pub mod preset_reconcile;
pub mod render_ranges;
pub mod repository_text_rules;
pub mod token_weight;
pub mod tree_indices;
