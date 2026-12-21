//! Streaming document model.
//!
//! [`MarkdownDocument`] owns the accumulated source and its parsed blocks. It
//! supports incremental [`MarkdownDocument::append`] calls for streamed model
//! output:
//!
//! - Appending never invalidates completed blocks before the tail. The last
//!   two top-level blocks are re-parsed: the last block can always grow, and a
//!   trailing paragraph such as `2` can turn into a list item marker (`2.`)
//!   that merges into the preceding list (the parser also merges loose list
//!   items across blank lines). Earlier blocks keep their spans and values.
//! - An incomplete fenced code block remains a [`crate::FencedCode`] /
//!   [`crate::Mermaid`] block with `closed == false` until a matching closing
//!   fence arrives.
//! - For every sequence of appends, the result is identical to parsing the
//!   concatenated source from scratch (see the append-consistency tests).
//! - All reveal/prefix helpers round byte limits down to UTF-8 character
//!   boundaries, so splitting a stream in the middle of a multi-byte character
//!   can never panic or produce invalid text.

use crate::model::{Block, BlockKind};
use crate::parser::{contains_potential_display_math_start, parse_suffix};
use crate::span::floor_char_boundary;

/// A Markdown document that can be built incrementally from streamed chunks.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct MarkdownDocument {
    source: String,
    blocks: Vec<Block>,
}

impl MarkdownDocument {
    /// Creates an empty document.
    pub fn new() -> Self {
        Self::default()
    }

    /// Creates a document by parsing `source` in full.
    pub fn from_source(source: impl Into<String>) -> Self {
        let source = source.into();
        let blocks = parse_suffix(&source, 0);
        Self { source, blocks }
    }

    /// Alias for [`MarkdownDocument::from_source`].
    pub fn parse(source: &str) -> Self {
        Self::from_source(source)
    }

    /// The accumulated source text.
    pub fn source(&self) -> &str {
        &self.source
    }

    /// Length of the accumulated source in UTF-8 bytes.
    pub fn source_len(&self) -> usize {
        self.source.len()
    }

    /// Parsed top-level blocks in source order.
    pub fn blocks(&self) -> &[Block] {
        &self.blocks
    }

    /// Consumes the document and returns its blocks.
    pub fn into_blocks(self) -> Vec<Block> {
        self.blocks
    }

    /// Consumes the document and returns its source.
    pub fn into_source(self) -> String {
        self.source
    }

    /// Whether the accumulated source is empty.
    pub fn is_empty(&self) -> bool {
        self.source.is_empty()
    }

    /// Appends a chunk of streamed Markdown and updates the parsed blocks.
    ///
    /// The previous last two top-level blocks are re-parsed (see the module
    /// documentation); all earlier blocks are retained unchanged. The
    /// resulting blocks always equal a fresh parse of the concatenated source.
    pub fn append(&mut self, chunk: &str) -> &[Block] {
        if chunk.is_empty() {
            return &self.blocks;
        }
        let (mut reparse_from, mut keep) = if self.blocks.is_empty() {
            (0, 0)
        } else if self.blocks.len() == 1 {
            (self.blocks[0].span.start, 0)
        } else {
            let tail_start = self.blocks.len() - 2;
            (self.blocks[tail_start].span.start, tail_start)
        };
        // An earlier paragraph with an unclosed display-math opener can turn
        // into display math that absorbs every following block once a closing
        // delimiter is appended. Reparse from the earliest such retained block.
        for (index, block) in self.blocks.iter().enumerate().take(keep) {
            if let BlockKind::Paragraph(paragraph) = &block.kind {
                if contains_potential_display_math_start(&paragraph.text) {
                    keep = index;
                    reparse_from = block.span.start;
                    break;
                }
            }
        }
        self.blocks.truncate(keep);
        self.source.push_str(chunk);
        let tail = parse_suffix(&self.source[reparse_from..], reparse_from);
        self.blocks.extend(tail);
        &self.blocks
    }

    /// Alias for [`MarkdownDocument::append`] that discards the returned slice.
    pub fn push_str(&mut self, chunk: &str) {
        let _ = self.append(chunk);
    }

    /// Replaces the entire document with a fresh full parse of `source`.
    pub fn set_source(&mut self, source: impl Into<String>) {
        let source = source.into();
        self.blocks = parse_suffix(&source, 0);
        self.source = source;
    }

    /// Clears the document.
    pub fn clear(&mut self) {
        self.source.clear();
        self.blocks.clear();
    }

    /// Returns the visible source prefix for `max_bytes` bytes, rounded down to
    /// the nearest UTF-8 character boundary and clamped to the source length.
    ///
    /// This is safe to call with byte offsets that land inside a multi-byte
    /// character.
    pub fn visible_source(&self, max_bytes: usize) -> &str {
        let end = floor_char_boundary(&self.source, max_bytes);
        &self.source[..end]
    }

    /// Parses and returns a document for the visible prefix up to `max_bytes`
    /// (rounded down to a UTF-8 character boundary).
    ///
    /// A fence cut off by the limit is reported as an incomplete (`closed ==
    /// false`) fence in the returned document, exactly as if that prefix had
    /// been streamed so far.
    pub fn prefix_document(&self, max_bytes: usize) -> MarkdownDocument {
        Self::from_source(self.visible_source(max_bytes))
    }

    /// Convenience wrapper returning the blocks of [`MarkdownDocument::prefix_document`].
    pub fn prefix_blocks(&self, max_bytes: usize) -> Vec<Block> {
        self.prefix_document(max_bytes).into_blocks()
    }
}

impl From<&str> for MarkdownDocument {
    fn from(source: &str) -> Self {
        Self::from_source(source)
    }
}

impl From<String> for MarkdownDocument {
    fn from(source: String) -> Self {
        Self::from_source(source)
    }
}
