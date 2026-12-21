//! Pure Rust Markdown block parser and streaming document model.
//!
//! This crate is platform-independent: it performs no Android/Compose
//! rendering and no LaTeX layout. It turns Markdown source text into typed,
//! byte-offset-annotated blocks for a renderer or downstream consumer to use.
//!
//! # Offset unit
//!
//! **All source offsets are UTF-8 byte offsets** into the original source
//! string. A [`SourceSpan`] is half-open (`start..end`), so it can be applied
//! directly with `source.get(span.start..span.end)`. Every span produced by
//! the parser lies on UTF-8 character boundaries.
//!
//! Nested blocks (inside quotes and list items, and table rows) also use
//! offsets into the original source. Their logical text fields (`text`,
//! `code`, `tex`) have container markers stripped and line endings normalized
//! to `\n`; the enclosing span records the bounds in the original source.
//!
//! # Supported blocks
//!
//! [`BlockKind`] distinguishes:
//!
//! - [`BlockKind::Heading`] — ATX headings (`#` .. `######`)
//! - [`BlockKind::Paragraph`] — paragraphs separated by blank lines
//! - [`BlockKind::FencedCode`] — backtick/tilde fences with `language`, `info`,
//!   `code`, and `closed`
//! - [`BlockKind::Mermaid`] — fences whose language token is `mermaid`
//! - [`BlockKind::Quote`] — block quotes with recursively parsed children
//! - [`BlockKind::List`] — ordered/unordered/task lists with parsed items
//! - [`BlockKind::Table`] — pipe tables with header, alignments, and rows
//! - [`BlockKind::Rule`] — thematic breaks
//! - [`BlockKind::DisplayMath`] — `$$...$$`, `\[...\]`, and standalone LaTeX
//!   environments
//!
//! # Streaming
//!
//! [`MarkdownDocument`] maintains the accumulated source and blocks while
//! chunks are appended. Incomplete code fences stay open (`closed == false`)
//! until a matching closing fence arrives. [`MarkdownDocument::visible_source`]
//! and [`MarkdownDocument::prefix_document`] clamp byte limits to UTF-8
//! character boundaries.
//!
//! ```
//! use chat_markdown::{BlockKind, MarkdownDocument};
//!
//! let mut doc = MarkdownDocument::new();
//! doc.append("# Title\n\n```rust\nlet x = 1;");
//! assert!(matches!(doc.blocks()[0].kind, BlockKind::Heading(_)));
//! match &doc.blocks()[1].kind {
//!     BlockKind::FencedCode(code) => {
//!         assert_eq!(code.language.as_deref(), Some("rust"));
//!         assert_eq!(code.code, "let x = 1;");
//!         assert!(!code.closed);
//!     }
//!     other => panic!("unexpected block: {other:?}"),
//! }
//! doc.append("\n```");
//! match &doc.blocks()[1].kind {
//!     BlockKind::FencedCode(code) => assert!(code.closed),
//!     other => panic!("unexpected block: {other:?}"),
//! }
//! // Blocks equal a fresh parse of the accumulated source.
//! assert_eq!(doc.blocks(), chat_markdown::parse_markdown(doc.source()).as_slice());
//! ```

mod model;
mod parser;
mod span;
mod stream;

pub use model::{
    Block, BlockKind, ColumnAlignment, DisplayMathBlock, DisplayMathKind, FencedCodeBlock,
    HeadingBlock, ListBlock, ListItem, ListMarker, MermaidBlock, ParagraphBlock, QuoteBlock,
    RuleBlock, TableBlock, TableRow,
};
pub use parser::parse_markdown;
pub use span::{ceil_char_boundary, floor_char_boundary, SourceSpan};
pub use stream::MarkdownDocument;

mod render_batch;
pub use render_batch::render_ranges;
