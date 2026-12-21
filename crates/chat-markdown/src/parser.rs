//! Pure, line-based Markdown block parser.
//!
//! The parser never mutates or normalizes the source string. It records
//! half-open UTF-8 byte offsets into the original source for every block; all
//! slicing is performed at offsets derived from character boundaries.
//!
//! Supported block forms:
//! - ATX headings (`#` through `######`)
//! - paragraphs (blank-line separated)
//! - fenced code blocks (backtick or tilde, with info/language and closure state)
//! - mermaid fenced code blocks (typed separately)
//! - block quotes (recursively parsed)
//! - ordered/unordered/task lists (recursively parsed items)
//! - GFM pipe tables with alignments
//! - thematic breaks / rules
//! - display math (`$$...$$`, `\[...\]`, standalone LaTeX environments)
//!
//! No Android/Compose rendering and no LaTeX layout are performed here.

use crate::model::{
    Block, BlockKind, ColumnAlignment, DisplayMathBlock, DisplayMathKind, FencedCodeBlock,
    HeadingBlock, ListBlock, ListItem, ListMarker, MermaidBlock, ParagraphBlock, QuoteBlock,
    RuleBlock, TableBlock, TableRow,
};
use crate::span::SourceSpan;

/// A physical line of (or a container-adjusted view into) the parser source.
///
/// `start..end` is the line content excluding its line terminator. For virtual
/// lines inside a quote or list item, `start` points past the stripped
/// container prefix in the same underlying source slice.
#[derive(Debug, Clone, Copy)]
struct Line {
    start: usize,
    end: usize,
    next_start: usize,
}

#[derive(Debug, Clone, Copy)]
struct FenceOpening {
    ch: char,
    len: usize,
    info_start: usize,
    info_end: usize,
}

#[derive(Debug, Clone)]
struct ListMarkerInfo {
    marker: ListMarker,
    indent: usize,
    content_start: usize,
    content_indent: usize,
    ordered: bool,
}

/// Splits `source` into lines, recognizing `\n`, `\r\n`, and lone `\r`.
///
/// A trailing line terminator does not create an extra empty line. Offsets are
/// UTF-8 byte offsets. Scanning byte-wise for ASCII `\r`/`\n` is safe because
/// those bytes never occur inside a multi-byte UTF-8 sequence.
fn split_lines(source: &str) -> Vec<Line> {
    let bytes = source.as_bytes();
    let len = bytes.len();
    let mut lines = Vec::new();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < len {
        match bytes[i] {
            b'\n' => {
                let next = i + 1;
                lines.push(Line {
                    start,
                    end: i,
                    next_start: next,
                });
                start = next;
                i = next;
            }
            b'\r' => {
                let next = if i + 1 < len && bytes[i + 1] == b'\n' {
                    i + 2
                } else {
                    i + 1
                };
                lines.push(Line {
                    start,
                    end: i,
                    next_start: next,
                });
                start = next;
                i = next;
            }
            _ => i += 1,
        }
    }
    if start < len {
        lines.push(Line {
            start,
            end: len,
            next_start: len,
        });
    }
    lines
}

fn is_blank_str(text: &str) -> bool {
    text.chars().all(char::is_whitespace)
}

fn leading_ws_bytes(text: &str) -> usize {
    text.len() - text.trim_start().len()
}

fn parse_fence_opening(text: &str) -> Option<FenceOpening> {
    let leading = leading_ws_bytes(text);
    let rest = &text[leading..];
    let ch = rest.chars().next()?;
    if ch != '`' && ch != '~' {
        return None;
    }
    let run = rest.chars().take_while(|&c| c == ch).count();
    if run < 3 {
        return None;
    }
    // Both fence characters are ASCII, so character count == byte count.
    let after = &rest[run..];
    // CommonMark: a backtick fence's info string may not contain backticks.
    if ch == '`' && after.contains('`') {
        return None;
    }
    let info_leading = leading_ws_bytes(after);
    let info = after.trim();
    let info_start = leading + run + info_leading;
    let info_end = info_start + info.len();
    Some(FenceOpening {
        ch,
        len: run,
        info_start,
        info_end,
    })
}

fn is_closing_fence(text: &str, ch: char, min_len: usize) -> bool {
    let leading = leading_ws_bytes(text);
    let rest = &text[leading..];
    let run = rest.chars().take_while(|&c| c == ch).count();
    if run < min_len {
        return false;
    }
    rest[run..].chars().all(char::is_whitespace)
}

fn parse_rule_text(text: &str) -> Option<char> {
    let trimmed = text.trim();
    let mut chars = trimmed.chars();
    let first = chars.next()?;
    if !matches!(first, '-' | '*' | '_') {
        return None;
    }
    let mut count = 0usize;
    for ch in trimmed.chars() {
        if ch == first {
            count += 1;
        } else if !ch.is_whitespace() {
            return None;
        }
    }
    if count >= 3 {
        Some(first)
    } else {
        None
    }
}

fn parse_heading_text(text: &str) -> Option<(u8, String)> {
    let trimmed = text.trim_start();
    let hashes = trimmed.bytes().take_while(|&b| b == b'#').count();
    if hashes == 0 || hashes > 6 {
        return None;
    }
    let rest = &trimmed[hashes..];
    if let Some(first) = rest.chars().next() {
        if !first.is_whitespace() {
            return None;
        }
    }
    let mut content = rest.trim();
    // Optional ATX closing sequence: `#`s preceded by whitespace (or nothing).
    let without_hashes = content.trim_end_matches('#');
    if without_hashes.len() < content.len() {
        let boundary_ok = without_hashes.is_empty()
            || without_hashes
                .chars()
                .last()
                .is_some_and(char::is_whitespace);
        if boundary_ok {
            content = without_hashes.trim_end();
        }
    }
    Some((hashes as u8, content.to_string()))
}

fn ends_with_unescaped_pipe(trimmed: &str) -> bool {
    if !trimmed.ends_with('|') {
        return false;
    }
    let bytes = trimmed.as_bytes();
    let mut backslashes = 0usize;
    let mut i = bytes.len() - 1;
    while i > 0 && bytes[i - 1] == b'\\' {
        backslashes += 1;
        i -= 1;
    }
    backslashes % 2 == 0
}

/// Splits a GFM table row into trimmed cells.
///
/// Handles optional outer pipes, escaped `\|` pipes, and pipes inside simple
/// inline-code spans.
fn split_table_row(line: &str) -> Option<Vec<String>> {
    let trimmed = line.trim();
    if !trimmed.contains('|') {
        return None;
    }
    let starts_pipe = trimmed.starts_with('|');
    let ends_pipe = ends_with_unescaped_pipe(trimmed);
    let inner = if starts_pipe && ends_pipe {
        if trimmed.len() == 1 {
            ""
        } else {
            &trimmed[1..trimmed.len() - 1]
        }
    } else if starts_pipe {
        &trimmed[1..]
    } else if ends_pipe {
        &trimmed[..trimmed.len() - 1]
    } else {
        trimmed
    };

    let mut cells = Vec::new();
    let mut current = String::new();
    let mut chars = inner.chars().peekable();
    let mut in_code = false;
    while let Some(ch) = chars.next() {
        match ch {
            '\\' => {
                if chars.peek() == Some(&'|') {
                    chars.next();
                    current.push('|');
                } else {
                    current.push(ch);
                }
            }
            '`' => {
                in_code = !in_code;
                current.push(ch);
            }
            '|' if !in_code => {
                cells.push(current.trim().to_string());
                current.clear();
            }
            _ => current.push(ch),
        }
    }
    cells.push(current.trim().to_string());
    Some(cells)
}

fn parse_delimiter_row(line: &str) -> Option<Vec<ColumnAlignment>> {
    let trimmed = line.trim();
    if !trimmed.contains('|') {
        return None;
    }
    let cells = split_table_row(line)?;
    if cells.is_empty() {
        return None;
    }
    let mut alignments = Vec::with_capacity(cells.len());
    for cell in cells {
        let cell = cell.trim();
        if cell.is_empty() {
            return None;
        }
        let left = cell.starts_with(':');
        let right = cell.ends_with(':');
        let mut dashes = cell;
        if left {
            dashes = &dashes[1..];
        }
        if right {
            dashes = dashes.strip_suffix(':')?;
        }
        if dashes.is_empty() || !dashes.chars().all(|c| c == '-') {
            return None;
        }
        alignments.push(match (left, right) {
            (true, true) => ColumnAlignment::Center,
            (true, false) => ColumnAlignment::Left,
            (false, true) => ColumnAlignment::Right,
            (false, false) => ColumnAlignment::None,
        });
    }
    Some(alignments)
}

fn parse_list_marker_info(text: &str) -> Option<ListMarkerInfo> {
    let indent = leading_ws_bytes(text);
    let rest = &text[indent..];
    if rest.is_empty() {
        return None;
    }
    let first = rest.chars().next()?;
    let (marker, marker_len) = match first {
        '-' | '*' | '+' => {
            let after = &rest[1..];
            if let Some(next) = after.chars().next() {
                if !next.is_whitespace() {
                    return None;
                }
            }
            (ListMarker::Unordered(first), 1usize)
        }
        '0'..='9' => {
            let digits = rest.bytes().take_while(|b| b.is_ascii_digit()).count();
            if digits == 0 || digits > 9 {
                return None;
            }
            let delimiter = rest[digits..].chars().next()?;
            if delimiter != '.' && delimiter != ')' {
                return None;
            }
            let after = &rest[digits + 1..];
            if let Some(next) = after.chars().next() {
                if !next.is_whitespace() {
                    return None;
                }
            }
            let number: u64 = rest[..digits].parse().ok()?;
            (ListMarker::Ordered { number, delimiter }, digits + 1)
        }
        _ => return None,
    };
    let mut pos = marker_len;
    while pos < rest.len() {
        let ch = rest[pos..].chars().next()?;
        if ch == ' ' || ch == '\t' {
            pos += ch.len_utf8();
        } else {
            break;
        }
    }
    let content_start = indent + pos;
    let content_indent = if pos == marker_len {
        // Marker alone on the line: continuation content is indented by marker + one space.
        indent + marker_len + 1
    } else {
        content_start
    };
    let ordered = marker.is_ordered();
    Some(ListMarkerInfo {
        marker,
        indent,
        content_start,
        content_indent,
        ordered,
    })
}

fn strip_task_marker(text: &str) -> Option<(bool, usize)> {
    let bytes = text.as_bytes();
    if bytes.len() < 3 || bytes[0] != b'[' || bytes[2] != b']' {
        return None;
    }
    let checked = match bytes[1] {
        b' ' => false,
        b'x' | b'X' => true,
        _ => return None,
    };
    let mut advance = 3usize;
    if advance < bytes.len() {
        match bytes[advance] {
            b' ' | b'\t' => {
                while advance < bytes.len() && matches!(bytes[advance], b' ' | b'\t') {
                    advance += 1;
                }
            }
            _ => return None,
        }
    }
    Some((checked, advance))
}

/// Finds the first occurrence of `delimiter` in `line` such that only
/// whitespace follows it.
fn find_closing_delimiter(line: &str, delimiter: &str) -> Option<usize> {
    let mut from = 0usize;
    while let Some(rel) = line[from..].find(delimiter) {
        let pos = from + rel;
        let after = &line[pos + delimiter.len()..];
        if after.chars().all(char::is_whitespace) {
            return Some(pos);
        }
        from = pos + delimiter.len();
    }
    None
}

const STANDALONE_ENVIRONMENTS: &[&str] = &[
    "equation",
    "equation*",
    "align",
    "align*",
    "aligned",
    "alignat",
    "alignat*",
    "alignedat",
    "flalign",
    "flalign*",
    "gather",
    "gather*",
    "gathered",
    "multline",
    "multline*",
    "split",
    "subequations",
    "cases",
    "dcases",
    "rcases",
    "drcases",
    "array",
    "matrix",
    "pmatrix",
    "bmatrix",
    "Bmatrix",
    "vmatrix",
    "Vmatrix",
    "smallmatrix",
];

fn is_standalone_environment(name: &str) -> bool {
    STANDALONE_ENVIRONMENTS.contains(&name)
}

/// Parses `source` into top-level blocks. Offsets are UTF-8 byte offsets into
/// `source`.
pub fn parse_markdown(source: &str) -> Vec<Block> {
    parse_suffix(source, 0)
}

/// Whether paragraph text contains a line that may open display math that is
/// currently unclosed (and therefore fell back to paragraph text).
///
/// Appending a closing delimiter later can turn such a paragraph into a
/// display-math block that absorbs all following top-level blocks, so the
/// streaming document uses this check to choose a safe reparse boundary.
pub(crate) fn contains_potential_display_math_start(text: &str) -> bool {
    text.split('\n').any(|line| {
        let trimmed = line.trim_start();
        if trimmed.starts_with("$$") || trimmed.starts_with("\\[") {
            return true;
        }
        if let Some(rest) = trimmed.strip_prefix("\\begin{") {
            if let Some(end) = rest.find('}') {
                return is_standalone_environment(&rest[..end]);
            }
        }
        false
    })
}

/// Parses `source` whose first byte is at absolute offset `base` in the
/// original document; all returned spans are shifted by `base`.
pub(crate) fn parse_suffix(source: &str, base: usize) -> Vec<Block> {
    let lines = split_lines(source);
    if lines.is_empty() {
        return Vec::new();
    }
    let parser = Parser { source, base };
    parser.parse_lines(&lines)
}

struct Parser<'a> {
    source: &'a str,
    base: usize,
}

impl<'a> Parser<'a> {
    fn span(&self, start: usize, end: usize) -> SourceSpan {
        SourceSpan::new(self.base + start, self.base + end)
    }

    fn line_text(&self, line: Line) -> &'a str {
        &self.source[line.start..line.end]
    }

    fn parse_lines(&self, lines: &[Line]) -> Vec<Block> {
        let mut blocks = Vec::new();
        let mut i = 0usize;
        while i < lines.len() {
            if is_blank_str(self.line_text(lines[i])) {
                i += 1;
                continue;
            }
            if let Some((block, next)) = self.parse_fence(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_display_math(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_rule(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_heading(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_quote(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_table(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            if let Some((block, next)) = self.parse_list(lines, i) {
                blocks.push(block);
                i = next;
                continue;
            }
            let (block, next) = self.parse_paragraph(lines, i);
            blocks.push(block);
            i = next;
        }
        blocks
    }

    fn parse_fence(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let opener_line = lines[i];
        let opener_text = self.line_text(opener_line);
        let opener = parse_fence_opening(opener_text)?;
        let info = &opener_text[opener.info_start..opener.info_end];
        let language = info
            .split_whitespace()
            .next()
            .filter(|token| !token.is_empty())
            .map(str::to_string);

        let mut code_lines: Vec<Line> = Vec::new();
        let mut close_index = None;
        let mut j = i + 1;
        while j < lines.len() {
            if is_closing_fence(self.line_text(lines[j]), opener.ch, opener.len) {
                close_index = Some(j);
                break;
            }
            code_lines.push(lines[j]);
            j += 1;
        }

        let code = code_lines
            .iter()
            .map(|&line| self.line_text(line))
            .collect::<Vec<_>>()
            .join("\n");
        let closed = close_index.is_some();
        let block_start = opener_line.start;
        let block_end = match close_index {
            Some(close) => lines[close].end,
            None => lines[lines.len() - 1].end,
        };
        let content_span = match (code_lines.first(), code_lines.last()) {
            (Some(first), Some(last)) => self.span(first.start, last.end),
            _ => match close_index {
                Some(close) => self.span(lines[close].start, lines[close].start),
                None => {
                    let at = opener_line.next_start.min(self.source.len());
                    self.span(at, at)
                }
            },
        };
        let next = close_index.map_or(lines.len(), |close| close + 1);
        let is_mermaid = language
            .as_deref()
            .is_some_and(|lang| lang.eq_ignore_ascii_case("mermaid"));

        let kind = if is_mermaid {
            BlockKind::Mermaid(MermaidBlock {
                info: info.to_string(),
                code,
                closed,
                fence_char: opener.ch,
                fence_len: opener.len,
                content_span,
            })
        } else {
            BlockKind::FencedCode(FencedCodeBlock {
                language,
                info: info.to_string(),
                code,
                closed,
                fence_char: opener.ch,
                fence_len: opener.len,
                content_span,
            })
        };
        Some((
            Block {
                span: self.span(block_start, block_end),
                kind,
            },
            next,
        ))
    }

    fn parse_display_math(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let first_line = lines[i];
        let first_text = self.line_text(first_line);
        let trimmed = first_text.trim();
        if trimmed.starts_with("$$") {
            return self.parse_dollar_math(lines, i, trimmed);
        }
        if trimmed.starts_with("\\[") {
            return self.parse_bracket_math(lines, i, trimmed);
        }
        if trimmed.starts_with("\\begin{") {
            return self.parse_environment_math(lines, i, trimmed);
        }
        None
    }

    fn parse_dollar_math(&self, lines: &[Line], i: usize, trimmed: &str) -> Option<(Block, usize)> {
        let after_open = &trimmed[2..];
        if let Some(before_close) = after_open.strip_suffix("$$") {
            if before_close.contains("$$") {
                return None;
            }
            let tex = before_close.trim();
            if tex.is_empty() {
                return None;
            }
            let block = Block {
                span: self.span(lines[i].start, lines[i].end),
                kind: BlockKind::DisplayMath(DisplayMathBlock {
                    tex: tex.to_string(),
                    kind: DisplayMathKind::DoubleDollar,
                }),
            };
            return Some((block, i + 1));
        }
        // A `$$` that is not at the end of the opening line cannot be standalone.
        if after_open.contains("$$") {
            return None;
        }

        let mut parts: Vec<&str> = Vec::new();
        if !after_open.trim().is_empty() {
            parts.push(after_open.trim());
        }
        let mut j = i + 1;
        while j < lines.len() {
            let line = lines[j];
            let text = self.line_text(line);
            if is_blank_str(text) {
                // Mirrors the reference `mathClose`: `$$` display math may not
                // span a blank line.
                return None;
            }
            let tj = text.trim();
            if let Some(pos) = find_closing_delimiter(tj, "$$") {
                let before = tj[..pos].trim();
                if !before.is_empty() {
                    parts.push(before);
                }
                let tex = parts.join("\n");
                let tex = tex.trim();
                if tex.is_empty() {
                    return None;
                }
                let block = Block {
                    span: self.span(lines[i].start, line.end),
                    kind: BlockKind::DisplayMath(DisplayMathBlock {
                        tex: tex.to_string(),
                        kind: DisplayMathKind::DoubleDollar,
                    }),
                };
                return Some((block, j + 1));
            }
            if tj.contains("$$") {
                return None;
            }
            parts.push(tj);
            j += 1;
        }
        None
    }

    fn parse_bracket_math(
        &self,
        lines: &[Line],
        i: usize,
        trimmed: &str,
    ) -> Option<(Block, usize)> {
        let after_open = &trimmed[2..];
        if after_open.contains("\\]") {
            let before_close = after_open.strip_suffix("\\]")?;
            if before_close.contains("\\]") {
                return None;
            }
            let tex = before_close.trim();
            if tex.is_empty() {
                return None;
            }
            let block = Block {
                span: self.span(lines[i].start, lines[i].end),
                kind: BlockKind::DisplayMath(DisplayMathBlock {
                    tex: tex.to_string(),
                    kind: DisplayMathKind::Bracket,
                }),
            };
            return Some((block, i + 1));
        }

        let mut parts: Vec<&str> = Vec::new();
        if !after_open.trim().is_empty() {
            parts.push(after_open.trim());
        }
        let mut j = i + 1;
        while j < lines.len() {
            let line = lines[j];
            let text = self.line_text(line);
            if is_blank_str(text) {
                return None;
            }
            let tj = text.trim();
            if let Some(pos) = find_closing_delimiter(tj, "\\]") {
                let before = tj[..pos].trim();
                if !before.is_empty() {
                    parts.push(before);
                }
                let tex = parts.join("\n");
                let tex = tex.trim();
                if tex.is_empty() {
                    return None;
                }
                let block = Block {
                    span: self.span(lines[i].start, line.end),
                    kind: BlockKind::DisplayMath(DisplayMathBlock {
                        tex: tex.to_string(),
                        kind: DisplayMathKind::Bracket,
                    }),
                };
                return Some((block, j + 1));
            }
            if tj.contains("\\]") {
                return None;
            }
            parts.push(tj);
            j += 1;
        }
        None
    }

    fn parse_environment_math(
        &self,
        lines: &[Line],
        i: usize,
        trimmed: &str,
    ) -> Option<(Block, usize)> {
        let first_line = lines[i];
        let after_begin = &trimmed["\\begin{".len()..];
        let close_brace = after_begin.find('}')?;
        let name = &after_begin[..close_brace];
        if !is_standalone_environment(name) {
            return None;
        }
        let close_marker = format!("\\end{{{name}}}");
        let opener_len = "\\begin{".len() + close_brace + 1;

        if trimmed.ends_with(&close_marker) {
            // Ensure the closing marker comes after the opening environment
            // name and is not empty.
            let pos = trimmed.len() - close_marker.len();
            if pos <= opener_len {
                return None;
            }
            let before = &trimmed[..pos];
            if before.contains(&close_marker) {
                return None;
            }
            let block = Block {
                span: self.span(first_line.start, first_line.end),
                kind: BlockKind::DisplayMath(DisplayMathBlock {
                    tex: trimmed.to_string(),
                    kind: DisplayMathKind::Environment(name.to_string()),
                }),
            };
            return Some((block, i + 1));
        }
        if trimmed.contains(&close_marker) {
            // A closing marker with trailing non-whitespace on the opening line.
            return None;
        }

        let mut parts: Vec<String> = vec![trimmed.to_string()];
        let mut j = i + 1;
        while j < lines.len() {
            let line = lines[j];
            let raw = self.line_text(line);
            let tj = raw.trim();
            if !tj.is_empty() && tj.contains(&close_marker) {
                if !tj.ends_with(&close_marker) {
                    return None;
                }
                let leading = leading_ws_bytes(raw);
                let trimmed_line_len = raw.trim_end().len();
                // Include from the raw line start through the closing marker.
                let line_end_in_trimmed = tj.len();
                let close_end = (leading + line_end_in_trimmed).min(trimmed_line_len);
                parts.push(raw[..close_end].to_string());
                let tex = parts.join("\n");
                let block = Block {
                    span: self.span(first_line.start, line.end),
                    kind: BlockKind::DisplayMath(DisplayMathBlock {
                        tex,
                        kind: DisplayMathKind::Environment(name.to_string()),
                    }),
                };
                return Some((block, j + 1));
            }
            parts.push(raw.to_string());
            j += 1;
        }
        None
    }

    fn parse_rule(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let text = self.line_text(lines[i]);
        let marker = parse_rule_text(text)?;
        Some((
            Block {
                span: self.span(lines[i].start, lines[i].end),
                kind: BlockKind::Rule(RuleBlock { marker }),
            },
            i + 1,
        ))
    }

    fn parse_heading(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let text = self.line_text(lines[i]);
        let (level, heading_text) = parse_heading_text(text)?;
        Some((
            Block {
                span: self.span(lines[i].start, lines[i].end),
                kind: BlockKind::Heading(HeadingBlock {
                    level,
                    text: heading_text,
                }),
            },
            i + 1,
        ))
    }

    fn parse_quote(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let first_text = self.line_text(lines[i]);
        let first_trimmed = first_text.trim_start();
        if !first_trimmed.starts_with('>') {
            return None;
        }
        let mut inner_lines: Vec<Line> = Vec::new();
        let block_start = lines[i].start;
        let mut block_end = lines[i].end;
        let mut j = i;
        while j < lines.len() {
            let original = lines[j];
            let text = self.line_text(original);
            let trimmed = text.trim_start();
            if !trimmed.starts_with('>') {
                break;
            }
            let leading = text.len() - trimmed.len();
            let mut content_start = leading + 1; // '>' is one ASCII byte
            let bytes = text.as_bytes();
            if content_start < bytes.len()
                && (bytes[content_start] == b' ' || bytes[content_start] == b'\t')
            {
                content_start += 1;
            }
            inner_lines.push(Line {
                start: original.start + content_start,
                end: original.end,
                next_start: original.next_start,
            });
            block_end = original.end;
            j += 1;
        }
        let blocks = self.parse_lines(&inner_lines);
        Some((
            Block {
                span: self.span(block_start, block_end),
                kind: BlockKind::Quote(QuoteBlock { blocks }),
            },
            j,
        ))
    }

    fn parse_table(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let header_line = lines[i];
        let header_text = self.line_text(header_line);
        if !header_text.trim_start().starts_with('|') {
            return None;
        }
        let delimiter_index = i + 1;
        if delimiter_index >= lines.len() {
            return None;
        }
        let header_cells = split_table_row(header_text)?;
        let delimiter_line = lines[delimiter_index];
        let alignments = parse_delimiter_row(self.line_text(delimiter_line))?;
        if header_cells.is_empty() || alignments.len() != header_cells.len() {
            return None;
        }

        let column_count = header_cells.len();
        let mut rows = Vec::new();
        let mut j = delimiter_index + 1;
        let mut last_end = delimiter_line.end;
        while j < lines.len() {
            let line = lines[j];
            let text = self.line_text(line);
            if is_blank_str(text) || !text.trim_start().starts_with('|') {
                break;
            }
            let Some(mut cells) = split_table_row(text) else {
                break;
            };
            if cells.len() < column_count {
                cells.resize(column_count, String::new());
            } else if cells.len() > column_count {
                cells.truncate(column_count);
            }
            rows.push(TableRow {
                cells,
                span: self.span(line.start, line.end),
            });
            last_end = line.end;
            j += 1;
        }

        let header = TableRow {
            cells: header_cells,
            span: self.span(header_line.start, header_line.end),
        };
        let delimiter_span = self.span(delimiter_line.start, delimiter_line.end);
        let block = Block {
            span: self.span(header_line.start, last_end),
            kind: BlockKind::Table(TableBlock {
                header,
                alignments,
                rows,
                delimiter_span,
            }),
        };
        Some((block, j))
    }

    fn parse_list(&self, lines: &[Line], i: usize) -> Option<(Block, usize)> {
        let first_info = parse_list_marker_info(self.line_text(lines[i]))?;
        let ordered = first_info.ordered;
        let start_number = match first_info.marker {
            ListMarker::Ordered { number, .. } => Some(number),
            ListMarker::Unordered(_) => None,
        };
        let base_indent = first_info.indent;
        let block_start = lines[i].start;
        let mut block_end = lines[i].end;
        let mut items: Vec<ListItem> = Vec::new();
        let mut loose = false;
        let mut cur = i;
        let next_index;

        loop {
            let Some(info) = parse_list_marker_info(self.line_text(lines[cur])) else {
                next_index = cur;
                break;
            };
            if info.ordered != ordered {
                next_index = cur;
                break;
            }
            let item_line_index = cur;
            let item_line = lines[cur];
            let mut first_start = item_line.start + info.content_start;
            let first_end = item_line.end;
            let mut task = None;
            if first_start <= first_end {
                let content_text = &self.source[first_start..first_end];
                if let Some((checked, advance)) = strip_task_marker(content_text) {
                    task = Some(checked);
                    first_start += advance;
                }
            }
            let mut item_lines: Vec<Line> = Vec::new();
            if first_start < first_end {
                item_lines.push(Line {
                    start: first_start,
                    end: first_end,
                    next_start: item_line.next_start,
                });
            } else {
                item_lines.push(Line {
                    start: first_end,
                    end: first_end,
                    next_start: item_line.next_start,
                });
            }

            let mut item_last_line_index = cur;
            let mut pending_blanks: Vec<usize> = Vec::new();
            let mut j = cur + 1;
            while j < lines.len() {
                let line = lines[j];
                let text = self.line_text(line);
                if is_blank_str(text) {
                    pending_blanks.push(j);
                    j += 1;
                    continue;
                }
                if let Some(mnext) = parse_list_marker_info(text) {
                    if mnext.indent <= info.indent {
                        break;
                    }
                }
                let leading = leading_ws_bytes(text);
                if info.content_indent > 0 && leading >= info.content_indent {
                    if !pending_blanks.is_empty() {
                        loose = true;
                        for &blank_index in &pending_blanks {
                            let blank = lines[blank_index];
                            item_lines.push(Line {
                                start: blank.start,
                                end: blank.end,
                                next_start: blank.next_start,
                            });
                        }
                        pending_blanks.clear();
                    }
                    let after_start = line.start + info.content_indent;
                    let after_text = &self.source[after_start..line.end];
                    let trimmed = after_text.trim_start();
                    let new_start = if trimmed.is_empty() {
                        after_start
                    } else if parse_list_marker_info(after_text).is_some() {
                        // Preserve relative indentation for nested list markers.
                        after_start
                    } else {
                        // Clamp excess indentation on body continuations to the
                        // item's content indent (matches list-indent normalization).
                        line.start + leading
                    };
                    item_lines.push(Line {
                        start: new_start,
                        end: line.end,
                        next_start: line.next_start,
                    });
                    item_last_line_index = j;
                    j += 1;
                    continue;
                }
                break;
            }

            let item_blocks = self.parse_lines(&item_lines);
            let item_span = self.span(
                lines[item_line_index].start,
                lines[item_last_line_index].end,
            );
            block_end = lines[item_last_line_index].end;
            items.push(ListItem {
                marker: info.marker.clone(),
                task,
                blocks: item_blocks,
                span: item_span,
            });

            if j < lines.len() {
                if let Some(mnext) = parse_list_marker_info(self.line_text(lines[j])) {
                    if mnext.ordered == ordered && mnext.indent <= base_indent {
                        if !pending_blanks.is_empty() {
                            loose = true;
                        }
                        cur = j;
                        continue;
                    }
                }
            }
            next_index = j;
            break;
        }

        if items.is_empty() {
            return None;
        }
        let block = Block {
            span: self.span(block_start, block_end),
            kind: BlockKind::List(ListBlock {
                ordered,
                start_number,
                loose,
                items,
            }),
        };
        Some((block, next_index))
    }

    fn starts_block(&self, lines: &[Line], index: usize) -> bool {
        let line = lines[index];
        let text = self.line_text(line);
        if parse_fence_opening(text).is_some() {
            return true;
        }
        let trimmed = text.trim_start();
        if (trimmed.starts_with("$$")
            || trimmed.starts_with("\\[")
            || trimmed.starts_with("\\begin{"))
            && self.parse_display_math(lines, index).is_some()
        {
            return true;
        }
        if parse_rule_text(text).is_some() {
            return true;
        }
        if parse_heading_text(text).is_some() {
            return true;
        }
        if trimmed.starts_with('>') {
            return true;
        }
        if trimmed.starts_with('|') && self.parse_table(lines, index).is_some() {
            return true;
        }
        if parse_list_marker_info(text).is_some() {
            return true;
        }
        false
    }

    fn parse_paragraph(&self, lines: &[Line], i: usize) -> (Block, usize) {
        let start = lines[i].start;
        let mut j = i + 1;
        while j < lines.len() {
            if is_blank_str(self.line_text(lines[j])) {
                break;
            }
            if self.starts_block(lines, j) {
                break;
            }
            j += 1;
        }
        let end = lines[j - 1].end;
        let text = lines[i..j]
            .iter()
            .map(|&line| self.line_text(line))
            .collect::<Vec<_>>()
            .join("\n");
        (
            Block {
                span: self.span(start, end),
                kind: BlockKind::Paragraph(ParagraphBlock { text }),
            },
            j,
        )
    }
}
