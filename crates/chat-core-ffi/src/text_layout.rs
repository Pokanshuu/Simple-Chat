//! P2-3 text / TTS chunking UniFFI surface.
//!
//! All rules live in `chat_runtime::text_layout`:
//!
//! | export | Kotlin | purpose |
//! | --- | --- | --- |
//! | `text_chunks(text, max_chars)` | `textChunks` | long text → stacked `Text` chunks (prefer newline, hard cut, UTF-16 safe) |
//! | `speech_text_chunks(text, max_chars)` | `speechTextChunks` | TTS utterances (hard cut, keep every scalar/surrogate pair) |
//! | `TextChunksSession` (`new(max_chars)`, `advance(text)`) | `TextChunksSession` | incremental streaming cache (sealed chunks + tail + reset) |
//! | `TextChunksAdvance` record | `TextChunksAdvance` | `{reset, newlySealed, tail}` returned by `advance` |
//! | `TextLayoutError` | `TextLayoutException` | `InvalidMaxChars` when `maxChars < 2` |
//!
//! Offsets count UTF-16 code units and never split a surrogate pair. The host
//! keeps only the display/scroll-side work: the default 2,000-unit chunk size,
//! mapping `InvalidMaxChars` to `IllegalArgumentException("maxChars must be >= 2")`
//! (old Kotlin `require(maxChars >= 2)`), the closed flag of
//! `StreamingTextChunks`, Compose rendering and `messagePage` pagination.
//!
//! The session object stores `source`, sealed chunks, `sealed_start` and
//! `reported` in Rust; `advance` returns only the newly sealed chunks and the
//! still-growing tail. A non-prefix replacement clears the cache and reports
//! `reset = true`. See `docs/TEXT-CHUNKS.md`.

use std::sync::{Arc, Mutex, MutexGuard};

use chat_runtime::text_layout as rules;

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Chunking input failure; Kotlin maps this to `IllegalArgumentException`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum TextLayoutError {
    /// `maxChars` was smaller than the shared minimum (`2`), including
    /// negative FFI values.
    #[error("maxChars must be >= 2")]
    InvalidMaxChars,
}

impl From<rules::TextLayoutError> for TextLayoutError {
    fn from(error: rules::TextLayoutError) -> Self {
        match error {
            rules::TextLayoutError::InvalidMaxChars => Self::InvalidMaxChars,
        }
    }
}

fn parse_max_chars(value: i32) -> Result<usize, TextLayoutError> {
    usize::try_from(value).map_err(|_| TextLayoutError::InvalidMaxChars)
}

/// Old `textChunks(text, maxChars)`: split long text into pieces that stack as
/// separate `Text` nodes. Prefers the last newline in the window (only the
/// first newline of a run is consumed), otherwise hard-cuts at `maxChars`
/// UTF-16 units; hard cuts never tear a surrogate pair. `maxChars < 2` →
/// `InvalidMaxChars` (checked even for empty text). Empty text → `[]`.
#[uniffi::export]
pub fn text_chunks(text: String, max_chars: i32) -> Result<Vec<String>, TextLayoutError> {
    let limit = parse_max_chars(max_chars)?;
    rules::text_chunks(&text, limit).map_err(Into::into)
}

/// TTS utterance chunks under the engine limit (rules in
/// `text_layout::speech_chunks`). Every character and surrogate pair is kept;
/// cuts are plain hard cuts (no newline preference) that back off one unit
/// when they would split a pair. `maxChars < 2` → `InvalidMaxChars`; empty
/// text → `[]`.
///
/// The export is named `speech_text_chunks` (not `speech_chunks`) so the old
/// Kotlin `speechChunks` symbol is retired everywhere; the shared-rule guard's
/// exact `speechChunks` probe then reports Rust ownership with no Kotlin
/// leftover. The rule itself is still `chat_runtime::text_layout::speech_chunks`.
#[uniffi::export]
pub fn speech_text_chunks(text: String, max_chars: i32) -> Result<Vec<String>, TextLayoutError> {
    let limit = parse_max_chars(max_chars)?;
    rules::speech_chunks(&text, limit).map_err(Into::into)
}

/// Result of one `TextChunksSession.advance` (old `ChunksSession.Advance`).
///
/// * `reset` — the new text did not start with the previous source; the cache
///   was cleared and rebuilt from scratch;
/// * `newlySealed` — chunks sealed since the previous call (never re-reported);
/// * `tail` — the still-growing tail, at most `maxChars` UTF-16 units, may be
///   empty.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TextChunksAdvance {
    pub reset: bool,
    pub newly_sealed: Vec<String>,
    pub tail: String,
}

/// Incremental streaming chunk cache (old `ChunksSession`).
///
/// The host holds this object for the lifetime of one streaming text view and
/// feeds the full text on every update; the sealed-chunk list, tail cursor,
/// reported cursor and replacement detection all live inside.
#[derive(uniffi::Object)]
pub struct TextChunksSession {
    inner: Mutex<rules::ChunksSession>,
}

#[uniffi::export]
impl TextChunksSession {
    /// `new(maxChars)`; `maxChars < 2` → `InvalidMaxChars` (old Kotlin threw
    /// `IllegalArgumentException` from the constructor).
    #[uniffi::constructor]
    pub fn new(max_chars: i32) -> Result<Arc<Self>, TextLayoutError> {
        let limit = parse_max_chars(max_chars)?;
        let session = rules::ChunksSession::new(limit).map_err(TextLayoutError::from)?;
        Ok(Arc::new(Self {
            inner: Mutex::new(session),
        }))
    }

    /// Advances the cache to `text`.
    ///
    /// Appending text keeps sealed chunks untouched and reports only the newly
    /// sealed ones plus the tail; a non-prefix replacement reports
    /// `reset = true` and starts from an empty cache. Empty text never resets
    /// (`"".startsWith("")`). The returned chunks plus any previous sealed
    /// chunks always equal one-shot `textChunks(text, maxChars)`.
    pub fn advance(&self, text: String) -> TextChunksAdvance {
        let mut session = lock(&self.inner);
        let advance = session.advance(&text);
        TextChunksAdvance {
            reset: advance.reset,
            newly_sealed: advance.newly_sealed,
            tail: advance.tail,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn utf16_len(text: &str) -> usize {
        text.encode_utf16().count()
    }

    fn prefix_utf16(text: &str, units: usize) -> String {
        let all: Vec<u16> = text.encode_utf16().collect();
        String::from_utf16_lossy(&all[..units.min(all.len())])
    }

    fn sample_text(lines: usize) -> String {
        let mut text = String::new();
        for index in 0..lines {
            text.push_str(&format!("第 {index} 行：这是一段用来验证分块的思考内容。\n"));
        }
        text
    }

    #[test]
    fn text_and_speech_chunks_wire_contract() {
        // Old hard-split vector: 100 x's with a 30-unit limit.
        let pieces = text_chunks("x".repeat(100), 30).unwrap();
        assert_eq!(
            pieces.iter().map(|piece| utf16_len(piece)).collect::<Vec<_>>(),
            vec![30, 30, 30, 10]
        );

        // Surrogate pair at the cut: never split; 9 a's fill the first chunk.
        let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
        let pieces = text_chunks(text.clone(), 10).unwrap();
        assert_eq!(
            pieces,
            vec![
                "a".repeat(9),
                format!("😀{}", "b".repeat(8)),
                "bb".to_string()
            ]
        );
        assert_eq!(pieces.concat(), text);
        assert!(pieces.iter().all(|piece| utf16_len(piece) <= 10));
        assert_eq!(text_chunks(text.clone(), 2_000).unwrap(), vec![text]);

        // Minimal limit = 2; newline preference vs TTS plain hard cut.
        assert_eq!(text_chunks("😀a".to_string(), 2).unwrap(), vec!["😀", "a"]);
        assert_eq!(text_chunks("ab\ncd".to_string(), 3).unwrap(), vec!["ab", "cd"]);
        assert_eq!(
            speech_text_chunks("😀a".to_string(), 2).unwrap(),
            vec!["😀", "a"]
        );
        assert_eq!(
            speech_text_chunks("ab\ncd".to_string(), 3).unwrap(),
            vec!["ab\n", "cd"]
        );
        assert_eq!(text_chunks("".to_string(), 10).unwrap(), Vec::<String>::new());
        assert_eq!(
            speech_text_chunks("".to_string(), 10).unwrap(),
            Vec::<String>::new()
        );
        assert_eq!(
            text_chunks("a".repeat(2_001), 2_000).unwrap(),
            vec!["a".repeat(2_000), "a".to_string()]
        );

        // Legacy boundary quirk vectors stay identical through the wire.
        assert_eq!(
            text_chunks("\nabc".to_string(), 3).unwrap(),
            vec!["\nab", "c"]
        );
        assert_eq!(
            text_chunks("abcd\nxyz".to_string(), 4).unwrap(),
            vec!["abcd", "\nxyz"]
        );
        assert_eq!(
            text_chunks("abc\nxyz".to_string(), 4).unwrap(),
            vec!["abc", "xyz"]
        );
        assert_eq!(
            text_chunks("a\n\n\nb".to_string(), 3).unwrap(),
            vec!["a", "\n\nb"]
        );
        assert_eq!(
            text_chunks("a\n\n\nb".to_string(), 2).unwrap(),
            vec!["a", "\nb"]
        );

        // Old AutoReadAloudTest TTS vector: every character/emoji kept, each
        // utterance within the engine limit.
        let speech_text = format!("{}😀\n中文{}", "a".repeat(3999), "😀\n中文".repeat(1999));
        let utterances = speech_text_chunks(speech_text.clone(), 4_000).unwrap();
        assert_eq!(utterances.concat(), speech_text);
        assert!(utterances.iter().all(|piece| {
            let len = utf16_len(piece);
            len > 0 && len <= 4_000
        }));
        assert_eq!(
            utterances
                .iter()
                .map(|piece| utf16_len(piece))
                .sum::<usize>(),
            utf16_len(&speech_text)
        );

        // Invalid limits: zero, one, negative i32 values → typed error, also
        // for empty text (validation precedes the empty loop).
        for limit in [0, 1, -1, i32::MIN] {
            assert_eq!(
                text_chunks("abc".to_string(), limit),
                Err(TextLayoutError::InvalidMaxChars),
                "limit {limit}"
            );
            assert_eq!(
                speech_text_chunks("abc".to_string(), limit),
                Err(TextLayoutError::InvalidMaxChars),
                "limit {limit}"
            );
            assert_eq!(
                text_chunks("".to_string(), limit),
                Err(TextLayoutError::InvalidMaxChars),
                "limit {limit}"
            );
            assert_eq!(
                speech_text_chunks("".to_string(), limit),
                Err(TextLayoutError::InvalidMaxChars),
                "limit {limit}"
            );
        }
    }

    #[test]
    fn text_chunks_session_object_contract() {
        let max = 120i32;
        let text = sample_text(80);
        let total = utf16_len(&text);
        let session = TextChunksSession::new(max).unwrap();
        let mut sealed: Vec<String> = Vec::new();
        let mut end = 0usize;
        loop {
            let prefix = prefix_utf16(&text, end);
            let advance = session.advance(prefix.clone());
            assert!(!advance.reset, "unexpected reset at UTF-16 unit {end}");
            sealed.extend(advance.newly_sealed.iter().cloned());
            let mut incremental = sealed.clone();
            if !advance.tail.is_empty() {
                incremental.push(advance.tail.clone());
            }
            assert_eq!(
                text_chunks(prefix, max).unwrap(),
                incremental,
                "prefix at UTF-16 unit {end}"
            );
            assert!(utf16_len(&advance.tail) <= max as usize);
            if end == total {
                break;
            }
            end = (end + 13).min(total);
        }

        // First advance from empty source: no reset, no sealed chunks, text is
        // the tail. Empty text likewise.
        let fresh = TextChunksSession::new(max).unwrap();
        let first = fresh.advance("x".to_string());
        assert_eq!(
            first,
            TextChunksAdvance {
                reset: false,
                newly_sealed: vec![],
                tail: "x".to_string(),
            }
        );
        // A fresh session fed empty text is not a reset ("" startsWith "").
        let empty = TextChunksSession::new(max).unwrap().advance("".to_string());
        assert_eq!(
            empty,
            TextChunksAdvance {
                reset: false,
                newly_sealed: vec![],
                tail: String::new(),
            }
        );
        // Replacing "x" with empty text is a non-prefix replacement → reset.
        let cleared = fresh.advance("".to_string());
        assert_eq!(
            cleared,
            TextChunksAdvance {
                reset: true,
                newly_sealed: vec![],
                tail: String::new(),
            }
        );

        // Invalid limits are rejected at construction.
        for limit in [1, 0, -1, i32::MIN] {
            let error = TextChunksSession::new(limit)
                .err()
                .expect("invalid maxChars must fail");
            assert_eq!(error, TextLayoutError::InvalidMaxChars, "limit {limit}");
        }
    }

    #[test]
    fn text_chunks_session_keeps_sealed_prefix_and_resets_on_replacement() {
        let max = 120i32;
        let text = sample_text(80);
        let cut = 1_000.min(utf16_len(&text));
        let session = TextChunksSession::new(max).unwrap();
        let first = session.advance(prefix_utf16(&text, cut));
        assert!(
            first.newly_sealed.len() >= 2,
            "expected at least 2 sealed chunks, got {}",
            first.newly_sealed.len()
        );

        let longer = format!("{text}追加一行");
        let second = session.advance(longer.clone());
        assert!(!second.reset);
        let mut after = first.newly_sealed.clone();
        after.extend(second.newly_sealed.iter().cloned());
        if !second.tail.is_empty() {
            after.push(second.tail.clone());
        }
        assert_eq!(text_chunks(longer.clone(), max).unwrap(), after);

        // Same text again: no new sealed chunks, same tail.
        let again = session.advance(longer.clone());
        assert!(!again.reset);
        assert!(again.newly_sealed.is_empty());
        assert_eq!(again.tail, second.tail);

        // Shorter text (no longer starts with the longer source) resets.
        let shorter = prefix_utf16(&text, cut);
        let shortened = session.advance(shorter.clone());
        assert!(shortened.reset);
        let mut rebuilt = shortened.newly_sealed.clone();
        if !shortened.tail.is_empty() {
            rebuilt.push(shortened.tail.clone());
        }
        assert_eq!(text_chunks(shorter, max).unwrap(), rebuilt);

        // Completely different text resets and rebuilds from scratch.
        let replaced = "换了一段完全不同的思考内容。".repeat(40);
        let third = session.advance(replaced.clone());
        assert!(third.reset);
        let mut rebuilt = third.newly_sealed.clone();
        if !third.tail.is_empty() {
            rebuilt.push(third.tail.clone());
        }
        assert_eq!(text_chunks(replaced.clone(), max).unwrap(), rebuilt);

        // Growing again after a reset continues incrementally.
        let grown = format!("{replaced}追加");
        let fourth = session.advance(grown.clone());
        assert!(!fourth.reset);
        let mut after_grow = third.newly_sealed.clone();
        after_grow.extend(fourth.newly_sealed.iter().cloned());
        if !fourth.tail.is_empty() {
            after_grow.push(fourth.tail.clone());
        }
        assert_eq!(text_chunks(grown, max).unwrap(), after_grow);
    }
}
