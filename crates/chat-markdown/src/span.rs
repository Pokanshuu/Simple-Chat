//! Source offsets and UTF-8 boundary helpers.
//!
//! All offsets in this crate are **UTF-8 byte offsets** into the original
//! Markdown source string (not UTF-16 code units and not characters). A
//! [`SourceSpan`] is a half-open range `[start, end)` and every span produced
//! by the parser lies on UTF-8 character boundaries, so
//! `source.get(span.start..span.end)` is always valid.

use serde::{Deserialize, Serialize};
use std::ops::Range;

/// Half-open UTF-8 byte range into the original Markdown source.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
pub struct SourceSpan {
    /// Inclusive byte offset of the first byte.
    pub start: usize,
    /// Exclusive byte offset one past the last byte.
    pub end: usize,
}

impl SourceSpan {
    /// Creates a span from byte offsets.
    pub const fn new(start: usize, end: usize) -> Self {
        Self { start, end }
    }

    /// Creates an empty span at `offset`.
    pub const fn empty(offset: usize) -> Self {
        Self {
            start: offset,
            end: offset,
        }
    }

    /// Byte length of the span (saturating if the span is inverted).
    pub const fn len(&self) -> usize {
        self.end.saturating_sub(self.start)
    }

    /// Whether the span contains no bytes.
    pub const fn is_empty(&self) -> bool {
        self.start >= self.end
    }

    /// Converts the span into a standard Rust range.
    pub const fn range(&self) -> Range<usize> {
        self.start..self.end
    }

    /// Whether `offset` lies inside `[start, end)`.
    pub const fn contains_offset(&self, offset: usize) -> bool {
        offset >= self.start && offset < self.end
    }

    /// Returns the source slice for this span, or `None` if the span is
    /// inverted, out of bounds, or not on UTF-8 character boundaries.
    pub fn slice<'a>(&self, source: &'a str) -> Option<&'a str> {
        if self.start > self.end || self.end > source.len() {
            return None;
        }
        if !source.is_char_boundary(self.start) || !source.is_char_boundary(self.end) {
            return None;
        }
        source.get(self.start..self.end)
    }

    /// Like [`SourceSpan::slice`], but yields an empty string for invalid spans.
    pub fn slice_or_empty<'a>(&self, source: &'a str) -> &'a str {
        self.slice(source).unwrap_or("")
    }
}

/// Rounds `index` down to the nearest UTF-8 character boundary in `source`,
/// clamped to `source.len()`.
///
/// This never panics, even when `index` points into the middle of a
/// multi-byte character.
pub fn floor_char_boundary(source: &str, index: usize) -> usize {
    let mut index = index.min(source.len());
    while index > 0 && !source.is_char_boundary(index) {
        index -= 1;
    }
    index
}

/// Rounds `index` up to the nearest UTF-8 character boundary in `source`,
/// clamped to `source.len()`.
pub fn ceil_char_boundary(source: &str, index: usize) -> usize {
    let mut index = index.min(source.len());
    while index < source.len() && !source.is_char_boundary(index) {
        index += 1;
    }
    index
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn boundaries_round_inside_multibyte_characters() {
        let source = "aé中🦀z";
        // 'a'=0..1, 'é'=1..3, '中'=3..6, '🦀'=6..10, 'z'=10..11
        assert_eq!(floor_char_boundary(source, 0), 0);
        assert_eq!(floor_char_boundary(source, 1), 1);
        assert_eq!(floor_char_boundary(source, 2), 1);
        assert_eq!(floor_char_boundary(source, 4), 3);
        assert_eq!(floor_char_boundary(source, 9), 6);
        assert_eq!(floor_char_boundary(source, 100), source.len());

        assert_eq!(ceil_char_boundary(source, 1), 1);
        assert_eq!(ceil_char_boundary(source, 2), 3);
        assert_eq!(ceil_char_boundary(source, 4), 6);
        assert_eq!(ceil_char_boundary(source, 7), 10);
        assert_eq!(ceil_char_boundary(source, 100), source.len());
    }

    #[test]
    fn span_slice_rejects_invalid_ranges() {
        let source = "a中b";
        let valid = SourceSpan::new(1, 4);
        assert_eq!(valid.slice(source), Some("中"));
        assert_eq!(SourceSpan::new(2, 4).slice(source), None);
        assert_eq!(SourceSpan::new(1, 3).slice(source), None);
        assert_eq!(SourceSpan::new(4, 1).slice(source), None);
        assert_eq!(SourceSpan::new(0, 10).slice(source), None);
    }
}
