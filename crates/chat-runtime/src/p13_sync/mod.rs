//! P1-3 package D: context compaction threshold, fingerprint and sync/WebDAV
//! rules moved out of `chat-ui`.
//!
//! All four modules are pure functions of their arguments: no clock, filesystem
//! or network access. The HTTP-date parser only parses RFC 1123 dates; it never
//! reads the current time.

pub mod compaction_checkpoint;
pub mod context_compaction_thresholds;
pub mod sync_plan;
pub mod webdav_rules;
