//! P2-3 text / TTS chunking rules, shared by Android and iOS.
//!
//! These rules used to live in Kotlin (`ui/chat/TextLayoutCore.kt`,
//! `TextChunks.kt`, `SpeechChunks.kt`) after an earlier move back from
//! `chat_ui::text_layout`. They are pure display-independent rules (UTF-16
//! boundaries, preferred newline cuts, incremental sealed-chunk cache, TTS
//! utterance splitting), so they live here again:
//!
//! * [`next_chunk`] — one chunk from `start`: prefer the last newline in the
//!   `max_chars`-unit window, otherwise hard-cut. A trailing newline run
//!   belongs to the boundary: only the first newline is consumed (by
//!   advancing `next` past the run start), so blank lines stay at the next
//!   chunk's head. A hard cut never tears a surrogate pair.
//! * [`text_chunks`] — split long text into pieces that stack as separate
//!   `Text` nodes; non-final pieces never end with a newline.
//! * [`speech_chunks`] — TTS utterances: plain hard cuts under the limit that
//!   keep every character / surrogate pair (no newline preference).
//! * [`ChunksSession`] — incremental streaming cache: sealed chunks never
//!   change while text is appended; only the tail is re-cut. A non-prefix
//!   replacement clears the cache and reports `reset = true`.
//!
//! All offsets count **UTF-16 code units** (Kotlin `Char` indexes), matching the
//! old Kotlin implementation and the earlier Rust unit-based one. `max_chars`
//! must be at least [`MIN_CHUNK_CHARS`] (`2`); invalid limits return
//! [`TextLayoutError::InvalidMaxChars`] (the Kotlin adapters map this to
//! `IllegalArgumentException("maxChars must be >= 2")`).
//!
//! Long-message pagination (`messagePage`, 8,000-unit page windows with
//! search-hit preservation) stays on the host as UI display/scroll derivation
//! (`ui/chat/MessagePage.kt` / `TextLayoutCore.kt`); it is not part of this
//! module.
//!
//! **Legacy boundary semantics are preserved verbatim** (they are pinned by the
//! old Kotlin tests and the new Rust table tests):
//!
//! * a newline at exactly `start` is *not* a preferred split point (the
//!   `newline > start` check); the window may hard-cut right after it;
//! * a newline at index `limit` (one unit past the window) is outside the
//!   search window, so the hard cut lands right before it and the newline
//!   stays as the next chunk's head;
//! * a newline run that fills the window can produce an empty chunk (skipped
//!   by `text_chunks`, while the session consumes one newline per step).
//!
//! These quirks are documented in `docs/TEXT-CHUNKS.md` §3; do not "fix" them
//! here without an explicit cross-platform decision, because chunk boundaries
//! are observable (Text node splits and TTS utterances).

/// Minimum allowed chunk limit (Kotlin `require(maxChars >= 2)`).
pub const MIN_CHUNK_CHARS: usize = 2;

/// Failure modes shared with the host.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TextLayoutError {
    /// `maxChars` was smaller than [`MIN_CHUNK_CHARS`].
    InvalidMaxChars,
}

impl TextLayoutError {
    /// Message used by the Kotlin `IllegalArgumentException` mapping.
    pub const fn message(self) -> &'static str {
        match self {
            Self::InvalidMaxChars => "maxChars must be >= 2",
        }
    }
}

fn validate_max_chars(max_chars: usize) -> Result<(), TextLayoutError> {
    if max_chars >= MIN_CHUNK_CHARS {
        Ok(())
    } else {
        Err(TextLayoutError::InvalidMaxChars)
    }
}

fn is_high(unit: u16) -> bool {
    (0xD800..=0xDBFF).contains(&unit)
}

fn is_low(unit: u16) -> bool {
    (0xDC00..=0xDFFF).contains(&unit)
}

const NEWLINE: u16 = b'\n' as u16;

/// Converts a UTF-16 slice known to contain complete scalar values.
///
/// All boundaries produced below are at newline/unit positions that never split
/// a surrogate pair, so valid input converts losslessly. `from_utf16_lossy`
/// keeps the function total for a defensive call.
fn slice_units(units: &[u16], start: usize, end: usize) -> String {
    String::from_utf16_lossy(&units[start..end])
}

/// One chunk starting at UTF-16 unit `start` (old `TextLayoutCore.nextChunk`).
///
/// Returns `(chunk, next_start)`. `chunk` can be empty when a newline run
/// starts at `start` and extends past it (the old loop skips empty chunks while
/// still advancing); `next_start` is `text`'s UTF-16 length when `start` is at
/// or past the end.
///
/// `max_chars` is assumed to be validated by the public entry points; when it
/// is zero this still returns `("", start)` like the old Kotlin helper.
pub fn next_chunk(text: &str, start: usize, max_chars: usize) -> (String, usize) {
    let units: Vec<u16> = text.encode_utf16().collect();
    next_chunk_units(&units, start, max_chars)
}

fn next_chunk_units(units: &[u16], start: usize, max_chars: usize) -> (String, usize) {
    let len = units.len();
    if start >= len {
        return (String::new(), len);
    }
    let limit = start.saturating_add(max_chars).min(len);
    if limit >= len {
        return (slice_units(units, start, len), len);
    }
    // Kotlin `if (limit <= start)` cannot happen after validation, but keep
    // the helper total for `max_chars == 0` (matches the old `nextChunk`).
    if limit <= start {
        return (String::new(), start);
    }
    // Last newline inside [start, limit). A newline at `limit` is outside.
    let mut newline = None;
    let mut index = limit - 1;
    loop {
        if units[index] == NEWLINE {
            newline = Some(index);
            break;
        }
        if index == start {
            break;
        }
        index -= 1;
    }
    if let Some(newline) = newline {
        if newline > start {
            // Walk back to the start of the newline run; only the first
            // newline is consumed (next = run_start + 1).
            let mut run_start = newline;
            while run_start > start && units[run_start - 1] == NEWLINE {
                run_start -= 1;
            }
            return (slice_units(units, start, run_start), run_start + 1);
        }
    }
    // Hard cut at the window limit; never split a surrogate pair.
    let mut end = limit;
    if end > start + 1 && is_low(units[end]) && is_high(units[end - 1]) {
        end -= 1;
    }
    (slice_units(units, start, end), end)
}

/// Splits long text into pieces that stack as separate `Text` nodes.
///
/// `max_chars` counts UTF-16 units and must be `>= 2`. Empty input yields no
/// chunks; empty chunks from a newline run are skipped (the cursor still
/// advances) exactly like the old Kotlin loop.
pub fn text_chunks(text: &str, max_chars: usize) -> Result<Vec<String>, TextLayoutError> {
    validate_max_chars(max_chars)?;
    let units: Vec<u16> = text.encode_utf16().collect();
    let len = units.len();
    let mut chunks = Vec::new();
    let mut start = 0usize;
    while start < len {
        let (chunk, next) = next_chunk_units(&units, start, max_chars);
        if !chunk.is_empty() {
            chunks.push(chunk);
        }
        if next >= len || next <= start {
            break;
        }
        start = next;
    }
    Ok(chunks)
}

/// TTS utterance chunks: every character (and surrogate pair) is kept, with
/// hard cuts under `max_chars` UTF-16 units (no newline preference).
///
/// Mirrors the old `TextLayoutCore.speechChunks` loop: back off one unit when
/// the cut lands between a high and a low surrogate; invalid limits return
/// [`TextLayoutError::InvalidMaxChars`].
pub fn speech_chunks(text: &str, max_chars: usize) -> Result<Vec<String>, TextLayoutError> {
    validate_max_chars(max_chars)?;
    let units: Vec<u16> = text.encode_utf16().collect();
    let len = units.len();
    let mut chunks = Vec::new();
    let mut start = 0usize;
    while start < len {
        let mut end = start.saturating_add(max_chars).min(len);
        if end < len && is_low(units[end]) && is_high(units[end - 1]) {
            end -= 1;
        }
        chunks.push(slice_units(&units, start, end));
        start = end;
    }
    Ok(chunks)
}

/// One `ChunksSession::advance` result (old Kotlin `ChunksSession.Advance`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Advance {
    /// A non-prefix replacement cleared the cache and rebuilt from scratch.
    pub reset: bool,
    /// Chunks newly sealed since the previous call.
    pub newly_sealed: Vec<String>,
    /// The still-growing tail: at most `max_chars` units, may be empty.
    pub tail: String,
}

/// Incremental chunk cache for streaming text.
///
/// Sealed chunks never change while text only grows; only the tail is re-cut.
/// A text that does not start with the previous source is a replacement: the
/// cache clears, `reset` is `true`, and all chunks are recomputed. The state
/// (`source`, sealed chunks, `sealed_start`, `reported`) lives here; the host
/// only mirrors the returned chunks for display.
#[derive(Debug, Clone)]
pub struct ChunksSession {
    max_chars: usize,
    source: String,
    sealed_chunks: Vec<String>,
    /// UTF-16 unit offset of the unsealed tail in `source`.
    sealed_start: usize,
    /// Number of sealed chunks already reported to the host.
    reported: usize,
}

impl ChunksSession {
    /// Creates a session; `max_chars < 2` is rejected.
    pub fn new(max_chars: usize) -> Result<Self, TextLayoutError> {
        validate_max_chars(max_chars)?;
        Ok(Self {
            max_chars,
            source: String::new(),
            sealed_chunks: Vec::new(),
            sealed_start: 0,
            reported: 0,
        })
    }

    /// Advances the cache to `text` (old `ChunksSession.advance`).
    ///
    /// Seals chunks only while `sealed_start + max_chars < text.length`, i.e.
    /// while a full window is guaranteed to fit before the end; the rest stays
    /// as `tail` (at most `max_chars` units).
    pub fn advance(&mut self, text: &str) -> Advance {
        let reset = !text.starts_with(&self.source);
        if reset {
            self.sealed_chunks.clear();
            self.sealed_start = 0;
            self.reported = 0;
        }
        self.source = text.to_string();
        let units: Vec<u16> = text.encode_utf16().collect();
        let len = units.len();
        while self.sealed_start.saturating_add(self.max_chars) < len {
            let (chunk, next) = next_chunk_units(&units, self.sealed_start, self.max_chars);
            if !chunk.is_empty() {
                self.sealed_chunks.push(chunk);
            }
            if next <= self.sealed_start {
                break;
            }
            self.sealed_start = next;
        }
        let newly_sealed = if self.reported < self.sealed_chunks.len() {
            self.sealed_chunks[self.reported..].to_vec()
        } else {
            Vec::new()
        };
        self.reported = self.sealed_chunks.len();
        let tail = if self.sealed_start >= len {
            String::new()
        } else {
            slice_units(&units, self.sealed_start, len)
        };
        Advance {
            reset,
            newly_sealed,
            tail,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chunks(text: &str, max_chars: usize) -> Vec<String> {
        text_chunks(text, max_chars).unwrap()
    }

    fn speech(text: &str, max_chars: usize) -> Vec<String> {
        speech_chunks(text, max_chars).unwrap()
    }

    fn utf16_len(text: &str) -> usize {
        text.encode_utf16().count()
    }

    fn without_newlines(text: &str) -> String {
        text.replace('\n', "")
    }

    fn lines(text: &str) -> Vec<String> {
        text.split('\n').map(str::to_string).collect()
    }

    /// Kotlin `renderedLines`: each chunk is a separate Text block; within a
    /// block lines are split by `\n` (trailing empty lines included).
    fn rendered_lines(pieces: &[String]) -> Vec<String> {
        pieces
            .iter()
            .flat_map(|piece| piece.split('\n').map(str::to_string))
            .collect()
    }

    /// Kotlin `text.substring(0, units)` for prefix tests on surrogate-free
    /// vectors (test vectors use Chinese/ASCII, where every unit offset is a
    /// char boundary; the helper is lossy only for a mid-pair cut).
    fn prefix_utf16(text: &str, units: usize) -> String {
        let all: Vec<u16> = text.encode_utf16().collect();
        String::from_utf16_lossy(&all[..units.min(all.len())])
    }

    // ── Old TextChunksTest vectors ───────────────────────────────────────────

    #[test]
    fn chunking_preserves_characters_and_line_structure() {
        let cases = vec![
            "短".to_string(),
            "a\nb\nc".to_string(),
            "一".repeat(5_000),
            "段落一\n\n段落二\n\n段落三\n".repeat(400),
            "没有换行的超长单行".repeat(900),
            "混合\ntext with\n中英文 mixed\n".repeat(300),
        ];
        for text in &cases {
            let pieces = chunks(text, 2_000);
            assert_eq!(
                without_newlines(text),
                without_newlines(&pieces.concat()),
                "lost non-newline characters at UTF-16 length {}",
                utf16_len(text)
            );
            if text.contains('\n') {
                assert_eq!(
                    lines(text),
                    rendered_lines(&pieces),
                    "line structure changed at UTF-16 length {}",
                    utf16_len(text)
                );
            }
            assert!(
                pieces.iter().all(|piece| utf16_len(piece) <= 2_000),
                "a chunk exceeded maxChars at UTF-16 length {}",
                utf16_len(text)
            );
        }
        assert_eq!(chunks("只有一行", 2_000), vec!["只有一行"]);
        assert!(chunks("", 2_000).is_empty());
    }

    #[test]
    fn chunk_edges_are_newlines_and_limits_hold() {
        let text = "段落一\n\n段落二\n\n段落三\n".repeat(300);
        let pieces = chunks(&text, 2_000);
        assert!(pieces.len() > 1);
        assert!(pieces[..pieces.len() - 1]
            .iter()
            .all(|piece| !piece.ends_with('\n')));
        assert!(pieces.last().unwrap().ends_with('\n'));

        let no_newline = "没有换行的超长单行".repeat(900);
        let pieces = chunks(&no_newline, 2_000);
        assert!(pieces.iter().all(|piece| utf16_len(piece) <= 2_000));
        assert_eq!(pieces.concat(), no_newline);

        let lines_text = (1..=10)
            .map(|index| format!("第{index}行内容占十个字"))
            .collect::<Vec<_>>()
            .join("\n");
        let pieces = chunks(&lines_text, 25);
        assert!(pieces.len() > 1);
        assert_eq!(lines(&lines_text), rendered_lines(&pieces));
        assert!(pieces[..pieces.len() - 1]
            .iter()
            .all(|piece| !piece.ends_with('\n')));
    }

    #[test]
    fn hard_cut_never_splits_a_surrogate_pair() {
        let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
        for max_chars in [10usize, 2_000] {
            let pieces = chunks(&text, max_chars);
            assert_eq!(pieces.concat(), text);
            assert!(pieces.iter().all(|piece| !piece.is_empty()));
        }
        let pieces = chunks(&text, 10);
        assert!(pieces.iter().all(|piece| utf16_len(piece) >= 2));
        assert!(pieces.iter().all(|piece| utf16_len(piece) <= 10));
        // 9 a's + the pair straddles the 10-unit window: back off one unit.
        assert_eq!(
            pieces,
            vec!["a".repeat(9), format!("😀{}", "b".repeat(8)), "bb".to_string()]
        );

        let emoji = "😀".repeat(50);
        let pieces = chunks(&emoji, 10);
        assert_eq!(pieces.concat(), emoji);
        assert!(pieces.len() == 10);
        assert!(pieces
            .iter()
            .all(|piece| utf16_len(piece) == 10 && piece.chars().all(|c| c == '😀')));

        // The pair ends exactly at the window: no back-off needed.
        let exact = format!("{}😀", "a".repeat(8));
        assert_eq!(chunks(&exact, 10), vec![exact.clone()]);
        assert_eq!(chunks(&exact, 9), vec!["a".repeat(8), "😀".to_string()]);
        // Pair starts exactly at the window boundary: it stays whole.
        let after = format!("{}😀", "a".repeat(10));
        assert_eq!(
            chunks(&after, 10),
            vec!["a".repeat(10), "😀".to_string()]
        );
    }

    // ── Old speech_chunks tests + TTS vectors ────────────────────────────────

    #[test]
    fn speech_chunks_preserve_pairs_and_validate_limit() {
        let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
        let pieces = speech(&text, 10);
        assert_eq!(pieces.concat(), text);
        assert!(pieces.iter().all(|piece| utf16_len(piece) <= 10));
        assert!(speech("", 10).is_empty());

        assert_eq!(speech("abc", 2), vec!["ab", "c"]);
        assert_eq!(chunks("ab\ncd", 3), vec!["ab", "cd"]);
        assert_eq!(speech("😀a", 2), vec!["😀", "a"]);
        // No newline preference for TTS: plain hard cut.
        assert_eq!(speech("ab\ncd", 3), vec!["ab\n", "cd"]);
        // A pair straddling the cut backs off one unit.
        assert_eq!(speech("ab😀", 3), vec!["ab", "😀"]);
        assert_eq!(speech("a😀b", 2), vec!["a", "😀", "b"]);
    }

    #[test]
    fn speech_chunks_tts_auto_read_aloud_vector() {
        let text = format!("{}😀\n中文{}", "a".repeat(3999), "😀\n中文".repeat(1999));
        assert!(utf16_len(&text) > 4_000);
        let pieces = speech(&text, 4_000);
        assert_eq!(pieces.concat(), text);
        assert!(pieces.iter().all(|piece| {
            let len = utf16_len(piece);
            len > 0 && len <= 4_000 && !piece.ends_with('\u{FFFD}')
        }));
        // Every chunk starts on a complete scalar value (never a lone low
        // surrogate) and never ends on a lone high surrogate. A Rust String
        // cannot carry lone surrogates, and `concat() == text` proves no pair
        // was split across chunks.
        assert_eq!(pieces.iter().map(|piece| utf16_len(piece)).sum::<usize>(), utf16_len(&text));
        assert!(speech("", 4_000).is_empty());
    }

    #[test]
    fn invalid_limits_are_rejected_before_empty_input_is_accepted() {
        for max_chars in [0usize, 1] {
            assert_eq!(
                text_chunks("abc", max_chars),
                Err(TextLayoutError::InvalidMaxChars)
            );
            assert_eq!(
                speech_chunks("abc", max_chars),
                Err(TextLayoutError::InvalidMaxChars)
            );
            // Validation precedes the empty-text loop, like Kotlin `require`.
            assert_eq!(
                text_chunks("", max_chars),
                Err(TextLayoutError::InvalidMaxChars)
            );
            assert_eq!(
                speech_chunks("", max_chars),
                Err(TextLayoutError::InvalidMaxChars)
            );
            assert_eq!(
                ChunksSession::new(max_chars).unwrap_err(),
                TextLayoutError::InvalidMaxChars
            );
        }
        assert_eq!(
            TextLayoutError::InvalidMaxChars.message(),
            "maxChars must be >= 2"
        );
    }

    // ── maxChars boundary table ──────────────────────────────────────────────

    #[test]
    fn max_chars_boundaries_and_exact_fit() {
        // Exactly at the limit → one chunk; one over → two chunks.
        assert_eq!(chunks(&"a".repeat(2_000), 2_000), vec!["a".repeat(2_000)]);
        assert_eq!(
            chunks(&"a".repeat(2_001), 2_000),
            vec!["a".repeat(2_000), "a".to_string()]
        );
        assert_eq!(
            chunks(&"a".repeat(4_000), 2_000),
            vec!["a".repeat(2_000), "a".repeat(2_000)]
        );
        assert_eq!(
            chunks(&"a".repeat(4_001), 2_000),
            vec!["a".repeat(2_000), "a".repeat(2_000), "a".to_string()]
        );
        // Minimal allowed limit.
        assert_eq!(chunks("aaaa", 2), vec!["aa", "aa"]);
        assert_eq!(chunks("aaa", 2), vec!["aa", "a"]);
        assert_eq!(chunks("abc", 2), vec!["ab", "c"]);
        assert_eq!(chunks("😀a", 2), vec!["😀", "a"]);
        assert_eq!(chunks("a😀b", 2), vec!["a", "😀", "b"]);
        assert_eq!(chunks("a\nb", 2), vec!["a", "b"]);
        // Huge limit → the whole text is one chunk.
        assert_eq!(chunks("abc", usize::MAX), vec!["abc"]);
        assert_eq!(
            speech(&"中".repeat(1_000), usize::MAX),
            vec!["中".repeat(1_000)]
        );
    }

    #[test]
    fn next_chunk_boundary_table() {
        // start past the end → "" to len.
        assert_eq!(next_chunk("abc", 0, 10), ("abc".to_string(), 3));
        assert_eq!(next_chunk("abc", 3, 10), (String::new(), 3));
        assert_eq!(next_chunk("abc", 99, 10), (String::new(), 3));
        // Window fits / hard cut.
        assert_eq!(next_chunk(&"a".repeat(100), 0, 30), ("a".repeat(30), 30));
        assert_eq!(next_chunk("abc", 0, 2), ("ab".to_string(), 2));
        // Newline inside the window (including at limit - 1) is preferred.
        assert_eq!(next_chunk("ab\ncd", 0, 3), ("ab".to_string(), 3));
        assert_eq!(next_chunk("ab\ncd", 3, 3), ("cd".to_string(), 5));
        assert_eq!(next_chunk("abc\nxyz", 0, 4), ("abc".to_string(), 4));
        assert_eq!(next_chunk("a\nb\nc", 0, 3), ("a".to_string(), 2));
        // Newline run: only the first newline is consumed.
        assert_eq!(next_chunk("a\n\n\nb", 0, 3), ("a".to_string(), 2));
        assert_eq!(next_chunk("aaa\n\nbbb", 0, 5), ("aaa".to_string(), 4));
        // Legacy quirks: newline at `limit` is outside the window; newline at
        // `start` is not a preferred split point.
        assert_eq!(next_chunk("abcd\nxyz", 0, 4), ("abcd".to_string(), 4));
        assert_eq!(next_chunk("\nabc", 0, 3), ("\nab".to_string(), 3));
        // Empty chunk + cursor progress when the newline run reaches `start`.
        assert_eq!(next_chunk("a\n\n\nb", 2, 2), (String::new(), 3));
        // Surrogate pair at the hard cut backs off; pair ending at the cut stays.
        let straddle = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
        assert_eq!(next_chunk(&straddle, 0, 10), ("a".repeat(9), 9));
        let exact = format!("{}😀", "a".repeat(8));
        assert_eq!(next_chunk(&exact, 0, 10), (exact.clone(), 10));
        assert_eq!(next_chunk(&exact, 10, 10), (String::new(), 10));
        assert_eq!(next_chunk("abc", 0, 0), (String::new(), 0));
    }

    #[test]
    fn newline_runs_keep_blank_lines_at_the_next_head() {
        // Run at the boundary: the next chunk starts with the remaining newline;
        // stacking the two Text nodes renders the blank line exactly once.
        assert_eq!(chunks("aaa\n\nbbb", 4), vec!["aaa", "\nbbb"]);
        assert_eq!(chunks("aaa\n\nbbb", 5), vec!["aaa", "\nbbb"]);
        assert_eq!(rendered_lines(&chunks("aaa\n\nbbb", 4)), lines("aaa\n\nbbb"));
        assert_eq!(chunks("aaa\n\nbbb", 8), vec!["aaa\n\nbbb"]);
        // Trailing newline run at the end of the text stays in the last chunk.
        assert_eq!(chunks("a\n\n\nb", 3), vec!["a", "\n\nb"]);
        assert_eq!(rendered_lines(&chunks("a\n\n\nb", 3)), lines("a\n\n\nb"));
        assert_eq!(
            chunks(&("a".repeat(301) + "\n"), 300),
            vec!["a".repeat(300), "a\n".to_string()]
        );
        // Interior newline in a final chunk (window reaches the end) is kept.
        assert_eq!(chunks("a\nb\nc", 3), vec!["a", "b\nc"]);
        assert_eq!(rendered_lines(&chunks("a\nb\nc", 3)), lines("a\nb\nc"));
    }

    #[test]
    fn legacy_boundary_quirks_are_preserved() {
        // Pinned intentionally: these are the observable old Kotlin outputs.
        // 1) A newline run can produce an empty skipped chunk; the remaining
        //    newline count can depend on the window (maxChars 2 vs 3 differ).
        assert_eq!(chunks("a\n\n\nb", 2), vec!["a", "\nb"]);
        assert_eq!(chunks("a\n\n\nb", 3), vec!["a", "\n\nb"]);
        // 2) A newline at exactly `start` is not a split point; the hard cut
        //    can land inside the following line.
        assert_eq!(chunks("\nabc", 3), vec!["\nab", "c"]);
        // 3) A newline one unit past the window stays at the next chunk's
        //    head (the hard cut lands right before it).
        assert_eq!(chunks("abcd\nxyz", 4), vec!["abcd", "\nxyz"]);
        // 4) A newline at `limit - 1` is inside the window and is consumed.
        assert_eq!(chunks("abc\nxyz", 4), vec!["abc", "xyz"]);
        // Long all-newline input: empty chunks are skipped and only the final
        // remainder renders.
        assert_eq!(chunks("\n\n\n", 3), vec!["\n\n\n"]);
        assert_eq!(chunks(&"\n".repeat(10), 3), vec!["\n\n\n"]);
    }

    // ── ChunksSession tests (old StreamingTextChunksTest vectors) ────────────

    #[test]
    fn whole_text_vectors_agree_with_old_kotlin_assertions() {
        // Old TextChunksTest literal expectations.
        assert_eq!(chunks("只有一行", 2_000), vec!["只有一行"]);
        assert!(chunks("", 2_000).is_empty());
        assert_eq!(speech("abc", 2), vec!["ab", "c"]);
        assert_eq!(chunks("ab\ncd", 3), vec!["ab", "cd"]);
        assert_eq!(speech("😀a", 2), vec!["😀", "a"]);
        assert_eq!(
            chunks(&"x".repeat(100), 30)
                .iter()
                .map(|chunk| utf16_len(chunk))
                .collect::<Vec<_>>(),
            vec![30, 30, 30, 10]
        );
        let text = "The quick brown fox jumps over the lazy dog. ".repeat(4_500);
        let pieces = chunks(&text, 2_000);
        assert_eq!(without_newlines(&text), without_newlines(&pieces.concat()));
        assert!((50..=200).contains(&pieces.len()), "pieces={}", pieces.len());
    }

    #[test]
    fn blank_lines_boundary_vector() {
        let mut text = String::new();
        for index in 0..40 {
            text.push_str(&format!("第{index}段：{}\n\n", "字".repeat(120)));
        }
        let pieces = chunks(&text, 300);
        assert_eq!(lines(&text), rendered_lines(&pieces));
    }

    #[test]
    fn session_matches_one_shot_at_every_prefix_and_reports_delta() {
        let max_chars = 120usize;
        let mut text = String::new();
        for index in 0..400 {
            text.push_str(&format!("第 {index} 行：这是一段用来验证分块的思考内容。\n"));
        }
        let total = utf16_len(&text);
        let mut session = ChunksSession::new(max_chars).unwrap();
        let mut sealed: Vec<String> = Vec::new();
        let mut end = 0usize;
        loop {
            let prefix = prefix_utf16(&text, end);
            let response = session.advance(&prefix);
            // Every prefix extends the previous source: never a reset.
            assert!(!response.reset, "unexpected reset at prefix {end}");
            sealed.extend(response.newly_sealed.iter().cloned());
            let mut incremental = sealed.clone();
            if !response.tail.is_empty() {
                incremental.push(response.tail.clone());
            }
            assert_eq!(
                chunks(&prefix, max_chars),
                incremental,
                "prefix at UTF-16 unit {end}"
            );
            assert!(utf16_len(&response.tail) <= max_chars);
            if end == total {
                break;
            }
            end = (end + 13).min(total);
        }

        // First advance from the empty source is not a reset.
        let first = ChunksSession::new(max_chars).unwrap().advance("x");
        assert!(!first.reset);
        assert!(first.newly_sealed.is_empty());
        assert_eq!(first.tail, "x");
        // Empty input: not a reset ("" startsWith ""), no chunks, empty tail.
        let empty = ChunksSession::new(max_chars).unwrap().advance("");
        assert!(!empty.reset);
        assert!(empty.newly_sealed.is_empty());
        assert_eq!(empty.tail, "");

        assert_eq!(
            ChunksSession::new(1).unwrap_err(),
            TextLayoutError::InvalidMaxChars
        );
    }

    #[test]
    fn session_keeps_sealed_prefix_and_resets_on_replacement() {
        let max_chars = 120usize;
        let mut text = String::new();
        for index in 0..40 {
            text.push_str(&format!("第 {index} 行：这是一段用来验证分块的思考内容。\n"));
        }
        let cut = 1_000.min(utf16_len(&text));
        let mut session = ChunksSession::new(max_chars).unwrap();
        let first = session.advance(&prefix_utf16(&text, cut));
        assert!(
            first.newly_sealed.len() >= 2,
            "expected at least 2 sealed chunks, got {}",
            first.newly_sealed.len()
        );

        let longer = format!("{text}追加一行");
        let second = session.advance(&longer);
        assert!(!second.reset);
        let mut after = first.newly_sealed.clone();
        after.extend(second.newly_sealed.iter().cloned());
        if !second.tail.is_empty() {
            after.push(second.tail.clone());
        }
        assert_eq!(chunks(&longer, max_chars), after);

        // Re-advancing the same text reports no new sealed chunks and the same
        // tail (the cache does not re-report).
        let again = session.advance(&longer);
        assert!(!again.reset);
        assert!(again.newly_sealed.is_empty());
        assert_eq!(again.tail, second.tail);

        // Replacing with a shorter prefix is a non-prefix replacement → reset.
        let shorter = prefix_utf16(&text, cut);
        let shortened = session.advance(&shorter);
        assert!(shortened.reset);
        let mut rebuilt = shortened.newly_sealed.clone();
        if !shortened.tail.is_empty() {
            rebuilt.push(shortened.tail.clone());
        }
        assert_eq!(chunks(&shorter, max_chars), rebuilt);

        // Completely different text → reset, rebuilt from scratch.
        let replaced = "换了一段完全不同的思考内容。".repeat(40);
        let third = session.advance(&replaced);
        assert!(third.reset);
        let mut rebuilt = third.newly_sealed.clone();
        if !third.tail.is_empty() {
            rebuilt.push(third.tail.clone());
        }
        assert_eq!(chunks(&replaced, max_chars), rebuilt);

        // Growing again after a reset continues without another reset.
        let grown = format!("{replaced}追加");
        let fourth = session.advance(&grown);
        assert!(!fourth.reset);
        let mut after_grow = third.newly_sealed.clone();
        after_grow.extend(fourth.newly_sealed.iter().cloned());
        if !fourth.tail.is_empty() {
            after_grow.push(fourth.tail.clone());
        }
        assert_eq!(chunks(&grown, max_chars), after_grow);
    }

    #[test]
    fn session_hard_split_and_short_text_edges() {
        // No newline: sealed chunks appear once a full window fits before the
        // end; the tail holds at most max_chars units.
        let max_chars = 10usize;
        let mut session = ChunksSession::new(max_chars).unwrap();
        let first = session.advance(&"字".repeat(9));
        assert!(first.newly_sealed.is_empty());
        assert_eq!(first.tail, "字".repeat(9));
        let second = session.advance(&"字".repeat(10));
        assert!(second.newly_sealed.is_empty());
        assert_eq!(second.tail, "字".repeat(10));
        let third = session.advance(&"字".repeat(11));
        assert_eq!(third.newly_sealed, vec!["字".repeat(10)]);
        assert_eq!(third.tail, "字");
        let fourth = session.advance(&"字".repeat(30));
        // The first chunk was already reported by the previous advance; only
        // the newly sealed middle chunk is reported now.
        assert_eq!(fourth.newly_sealed, vec!["字".repeat(10)]);
        assert_eq!(fourth.tail, "字".repeat(10));
        // A surrogate pair at the cut is never sealed as a split pair.
        let mut session = ChunksSession::new(10).unwrap();
        let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
        let seen = session.advance(&text);
        let mut incremental = seen.newly_sealed.clone();
        incremental.push(seen.tail.clone());
        assert_eq!(incremental.concat(), text);
        assert!(incremental.iter().all(|piece| utf16_len(piece) <= 10));
    }
}
