# chat-markdown

Pure Rust Markdown block parser and streaming document model. It has no
platform, Android, Compose, or LaTeX-layout dependencies.

## Offset unit

All offsets are **UTF-8 byte offsets** into the original source string.
`SourceSpan { start, end }` is a half-open range (`start..end`), and every
span emitted by the parser lies on UTF-8 character boundaries:

```rust
let source = "# 标题\n";
let blocks = chat_markdown::parse_markdown(source);
let span = blocks[0].span;
assert_eq!(span.slice(source), Some("# 标题"));
```

Nested blocks (inside quotes/list items, and table rows) also carry offsets
into the original source. Logical text fields (`text`, `code`, `tex`) have
container markers (`> `, list indentation) stripped and line endings normalized
to `\n`; top-level blocks in LF-only sources have `text`/`code` equal to the
slice of their span.

## Typed blocks

`BlockKind` provides:

| Variant | Payload |
| --- | --- |
| `Heading` | level 1–6, text |
| `Paragraph` | text (soft breaks as `\n`) |
| `FencedCode` | language/info, code, `closed` closure state, fence info |
| `Mermaid` | mermaid fence code, `closed`, fence info |
| `Quote` | recursively parsed child blocks |
| `List` | ordered/unordered, start number, loose flag, items with task state and parsed blocks |
| `Table` | header, alignments, rows, delimiter span |
| `Rule` | marker character |
| `DisplayMath` | `$$…$$`, `\[…\]`, or standalone LaTeX environment |

Unclosed display-math delimiters remain paragraph text, matching the behavior
of the Kotlin reference. Incomplete fenced code (including mermaid) stays a
typed code/mermaid block with `closed = false` until a matching closing fence
arrives.

## Streaming model

`MarkdownDocument` owns the accumulated source and blocks:

- `append(chunk)` re-parses only the previous last top-level block, so earlier
  blocks keep their spans; the result always equals a fresh `parse_markdown`
  of the concatenated source.
- `visible_source(max_bytes)` rounds down to a UTF-8 character boundary.
- `prefix_document(max_bytes)` parses that clamped prefix, so a fence cut in
  the middle of a stream is reported as `closed = false`.

## Non-goals

- No Android rendering or Compose integration.
- No LaTeX layout or math rendering.
- No inline AST parsing (inline Markdown is preserved as text).
- No setext headings, indented code blocks, reference links, or HTML blocks.
