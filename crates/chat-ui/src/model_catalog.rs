//! Legacy JNI adapter: the pure parser and typed business API live in
//! `chat-core::model_catalog` (W3). The frozen JNI contract stays unchanged:
//! return the `{ok, catalog|error}` envelope string.
pub use chat_core::model_catalog::parse_catalog;

#[cfg(test)]
#[path = "model_catalog_tests.rs"]
mod tests;
