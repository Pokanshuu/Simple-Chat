//! Typed Markdown block model.
//!
//! Every top-level [`Block`] carries a [`SourceSpan`] in UTF-8 byte offsets
//! into the original source. Nested blocks (inside quotes, list items, tables,
//! and tables' rows) carry spans into the same original source as well; their
//! logical text has container prefixes (`> `, list indentation) stripped.
//!
//! Line endings inside logical text fields (`text`, `code`, `tex`) are
//! normalized to `\n`. For a top-level block in an LF-only source, `text` /
//! `code` equals the slice of the block's span.

use crate::span::SourceSpan;
use serde::{Deserialize, Serialize};

/// A parsed top-level block with its original source span.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Block {
    /// Half-open UTF-8 byte range in the original source.
    pub span: SourceSpan,
    /// The typed block payload.
    pub kind: BlockKind,
}

/// All block kinds supported by this parser.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum BlockKind {
    /// ATX heading (`#` .. `######`).
    Heading(HeadingBlock),
    /// Plain paragraph (soft line breaks kept as `\n`).
    Paragraph(ParagraphBlock),
    /// Fenced code block with fence closure state.
    FencedCode(FencedCodeBlock),
    /// Fenced code block whose language is `mermaid`.
    Mermaid(MermaidBlock),
    /// Block quote containing recursively parsed child blocks.
    Quote(QuoteBlock),
    /// Ordered or unordered list.
    List(ListBlock),
    /// GFM pipe table.
    Table(TableBlock),
    /// Thematic break (`---`, `***`, `___`).
    Rule(RuleBlock),
    /// Display mathematics (`$$...$$`, `\[...\]`, or a standalone LaTeX environment).
    DisplayMath(DisplayMathBlock),
}

/// ATX heading.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HeadingBlock {
    /// Heading level, 1 through 6.
    pub level: u8,
    /// Heading text with the leading hashes and optional closing hashes removed.
    pub text: String,
}

/// Paragraph. Inline markup is intentionally left untouched as source text.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ParagraphBlock {
    /// Paragraph text; soft line breaks are kept as `\n`.
    pub text: String,
}

/// A fenced code block (non-mermaid).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FencedCodeBlock {
    /// First whitespace-delimited token of the info string, if any.
    pub language: Option<String>,
    /// Full trimmed info string after the opening fence.
    pub info: String,
    /// Logical code lines joined with `\n` (container prefixes stripped, no trailing fence newline).
    pub code: String,
    /// `true` if a matching closing fence was found; `false` for an incomplete stream fence.
    pub closed: bool,
    /// Fence character: `` ` `` or `~`.
    pub fence_char: char,
    /// Number of fence characters in the opening fence.
    pub fence_len: usize,
    /// Outer bounds of the logical code lines in the original source.
    pub content_span: SourceSpan,
}

/// A fenced code block whose language token is `mermaid` (case-insensitive).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MermaidBlock {
    /// Full trimmed info string after the opening fence.
    pub info: String,
    /// Logical mermaid source lines joined with `\n`.
    pub code: String,
    /// `true` if a matching closing fence was found; `false` for an incomplete stream fence.
    pub closed: bool,
    /// Fence character: `` ` `` or `~`.
    pub fence_char: char,
    /// Number of fence characters in the opening fence.
    pub fence_len: usize,
    /// Outer bounds of the logical code lines in the original source.
    pub content_span: SourceSpan,
}

/// Block quote. Inner blocks are parsed recursively and their spans point into
/// the original source at the quoted content (after `>` and one optional space).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QuoteBlock {
    /// Parsed child blocks.
    pub blocks: Vec<Block>,
}

/// Marker on a single list item.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ListMarker {
    /// Unordered marker: one of `-`, `*`, `+`.
    Unordered(char),
    /// Ordered marker such as `1.` or `2)`.
    Ordered {
        /// Parsed item number.
        number: u64,
        /// Delimiter character: `.` or `)`.
        delimiter: char,
    },
}

impl ListMarker {
    /// Whether this is an ordered marker.
    pub fn is_ordered(&self) -> bool {
        matches!(self, Self::Ordered { .. })
    }
}

/// A single list item.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListItem {
    /// Marker used by this item.
    pub marker: ListMarker,
    /// Task-list state when the item starts with `[ ]` / `[x]`.
    pub task: Option<bool>,
    /// Recursively parsed item content (marker and content indentation stripped).
    pub blocks: Vec<Block>,
    /// Original source span covering the item's marker and content.
    pub span: SourceSpan,
}

/// Ordered or unordered list with contiguous items.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListBlock {
    /// Whether this list uses ordered markers.
    pub ordered: bool,
    /// First ordered item number, or `None` for unordered lists.
    pub start_number: Option<u64>,
    /// `true` if a blank line occurs between or inside items of this list.
    pub loose: bool,
    /// List items in source order.
    pub items: Vec<ListItem>,
}

/// Column alignment from a table delimiter row.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ColumnAlignment {
    /// No alignment marker.
    #[default]
    None,
    /// Left aligned (`:---`).
    Left,
    /// Center aligned (`:---:`).
    Center,
    /// Right aligned (`---:`).
    Right,
}

/// A single table row.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TableRow {
    /// Cell text without outer pipes; normalized to the header column count.
    pub cells: Vec<String>,
    /// Original source span of the row line.
    pub span: SourceSpan,
}

/// GFM pipe table.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TableBlock {
    /// Header row.
    pub header: TableRow,
    /// Column alignments (same length as `header.cells`).
    pub alignments: Vec<ColumnAlignment>,
    /// Body rows, each normalized to `header.cells.len()` cells.
    pub rows: Vec<TableRow>,
    /// Original source span of the delimiter row.
    pub delimiter_span: SourceSpan,
}

/// Thematic break / horizontal rule.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RuleBlock {
    /// Repeated marker character: `-`, `*`, or `_`.
    pub marker: char,
}

/// How a display math block was delimited.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DisplayMathKind {
    /// `$$...$$`.
    DoubleDollar,
    /// `\[...\]`.
    Bracket,
    /// A standalone `\begin{name}...\end{name}` environment.
    Environment(String),
}

/// Display mathematics. Unclosed display delimiters stay as paragraph text,
/// matching the reference behavior.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DisplayMathBlock {
    /// TeX payload: inner text for `$$`/`\[...\]`, full environment source for `\begin{...}`.
    pub tex: String,
    /// Delimiter style.
    pub kind: DisplayMathKind,
}
