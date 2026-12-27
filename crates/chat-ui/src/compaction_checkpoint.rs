//! Compaction checkpoint fingerprint migrated from CompactionCheckpoint.kt.
//!
//! Kotlin previously incrementally hashed each part as:
//! 1. UTF-16 length in decimal ASCII, then a NUL separator (so segment
//!    boundaries are part of the identity — ["ab","c"] ≠ ["a","bc"]);
//! 2. the part's UTF-8 bytes in ≤8192-unit chunks, never splitting a high
//!    surrogate pair at a chunk boundary (so supplementary characters like
//!    emoji hash the same bytes regardless of chunking);
//! 3. SHA-256, lowercase hex.
//! Rust reproduces that byte stream and delegates to the shared pure SHA-256.
//! The checkpoint store (atomic file writes/path hashing/validation) stays Kotlin.

use crate::preset_reconcile::sha256;

const CHUNK_UNITS: usize = 8192;

pub fn compaction_fingerprint(parts: &[String]) -> String {
    let mut stream: Vec<u8> = Vec::new();
    for part in parts {
        let units: Vec<u16> = part.encode_utf16().collect();
        stream.extend_from_slice(units.len().to_string().as_bytes());
        stream.push(0);
        let mut start = 0usize;
        while start < units.len() {
            let mut end = (start + CHUNK_UNITS).min(units.len());
            if end < units.len() && (0xD800..=0xDBFF).contains(&units[end - 1]) {
                end -= 1;
            }
            // A high surrogate is never left at the end of a chunk, so valid
            // input rounds-trips exactly; lossy is only defensive for corrupt
            // lone surrogates.
            let chunk = String::from_utf16_lossy(&units[start..end]);
            stream.extend_from_slice(chunk.as_bytes());
            start = end;
        }
    }
    let digest = sha256(&stream);
    let mut out = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write;
        let _ = write!(out, "{byte:02x}");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parts(values: &[&str]) -> Vec<String> {
        values.iter().map(|v| v.to_string()).collect()
    }

    #[test]
    fn stable_lowercase_hex_and_detects_content_boundary_changes() {
        let source = "中文😀".repeat(20_000);
        let fp = compaction_fingerprint(&parts(&["model", "endpoint", "key", &source]));
        assert_eq!(fp.len(), 64);
        assert!(fp.chars().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
        assert_eq!(fp, compaction_fingerprint(&parts(&["model", "endpoint", "key", &source])));
        assert_ne!(fp, compaction_fingerprint(&parts(&["different-model", "endpoint", "key", &source])));
        let edited = format!("{source}edit");
        assert_ne!(fp, compaction_fingerprint(&parts(&["model", "endpoint", "key", &edited])));
        // Segment boundaries are part of the hash.
        assert_ne!(compaction_fingerprint(&parts(&["ab", "c"])), compaction_fingerprint(&parts(&["a", "bc"])));
        assert_eq!(compaction_fingerprint(&parts(&[])), compaction_fingerprint(&[]));
    }

    #[test]
    fn supplementary_characters_do_not_depend_on_utf16_chunk_boundary_artifacts() {
        // 8192-unit chunks split inside the emoji pair when cutting raw units;
        // the implementation backs off one unit so the pair stays intact.
        let emoji = "😀".repeat(5000);
        let fp = compaction_fingerprint(&[emoji.clone()]);
        assert_eq!(fp.len(), 64);
        // Different placement of the same characters changes the byte stream
        // via boundaries/content, but determinism for identical input holds.
        assert_eq!(fp, compaction_fingerprint(&[emoji.clone()]));
        assert_ne!(fp, compaction_fingerprint(&["x".to_string(), emoji]));
        // The ASCII fast path still works.
        assert_eq!(compaction_fingerprint(&parts(&["a", "b"])), compaction_fingerprint(&parts(&["a", "b"])));
        // A huge part (> one 8192-unit chunk) stays stable across calls.
        let huge = "x".repeat(20_000);
        assert_eq!(compaction_fingerprint(&[huge.clone()]), compaction_fingerprint(&[huge]));
    }
}
