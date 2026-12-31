//! DeepSeek official export package and public share snapshot rules (P0-3).
//!
//! The host owns ZIP / file / HTTP IO and chunking; this module owns the
//! streaming JSON event parser, the two-pass session scanner/message reader,
//! tree planning, archive/index inspection, share-link recognition and the
//! share preview rules. Nothing here touches the filesystem, the clock or the
//! network: the host passes timestamps and reads bytes.
//!
//! Module layout (kept small on purpose; no single monolithic file):
//! - `json`: incremental chunk-fed JSON event parser (zero-copy string runs,
//!   skipped fields never allocate, escapes/surrogates may cross chunks).
//! - `plan`: tree repair, BFS order, variants/active branch, title/time/pinned
//!   plan, and `branch_of`.
//! - `scan`: export pass 1 skeleton scanner and share preview scanner.
//! - `message`: export/share second pass; fragments → timeline/citations →
//!   `BackupMessage`-shaped drafts.
//! - `share`: share link id extraction and preview title/excerpt rules.
//! - `archive`: manifest/index/session-entry routing for the ZIP archive.

pub mod archive;
pub mod json;
pub mod message;
pub mod plan;
pub mod scan;
pub mod share;

pub(crate) const ID_PREFIX: &str = "deepseek-";
pub(crate) const FALLBACK_TITLE_CHARS: usize = 24;
pub(crate) const TITLE_CANDIDATE_BUDGET: usize = 32;
pub(crate) const TITLE_CANDIDATE_CHARS: usize = 64;
pub(crate) const SHARE_TITLE_CHARS: usize = 256;
pub(crate) const SHARE_EXCERPT_CHARS: usize = 160;

pub use archive::archive_plan_json;
pub use plan::{branch_of_json, plan_session_json};
pub use share::share_id_from_link;

#[cfg(test)]
#[path = "tests/rules_tests.rs"]
mod rules_tests;

/// Append at most `max_utf16` UTF-16 code units from `chunk` to `out`.
///
/// Kotlin's `String.take(n)` counts UTF-16 code units. We stop before a
/// surrogate pair that would be split; Kotlin would keep a lone high surrogate
/// there, which cannot be represented in a Rust `String` (and is invalid in
/// JSON output anyway). For all BMP text (Chinese, ASCII, punctuation) this is
/// exactly Kotlin's behaviour.
pub(crate) fn push_limited_utf16(out: &mut String, chunk: &str, max_utf16: usize) {
    if max_utf16 == 0 {
        return;
    }
    let current: usize = out.chars().map(char::len_utf16).sum();
    if current >= max_utf16 {
        return;
    }
    let mut used = current;
    for ch in chunk.chars() {
        let units = ch.len_utf16();
        if used + units > max_utf16 {
            break;
        }
        out.push(ch);
        used += units;
    }
}

/// True when `out` already reached the UTF-16 budget.
pub(crate) fn utf16_full(out: &str, max_utf16: usize) -> bool {
    out.chars().map(char::len_utf16).sum::<usize>() >= max_utf16
}
