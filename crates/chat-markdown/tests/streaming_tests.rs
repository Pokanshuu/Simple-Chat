use chat_markdown::{
    floor_char_boundary, parse_markdown, Block, BlockKind, DisplayMathKind, ListMarker,
    MarkdownDocument, SourceSpan,
};

const CORPUS: &[&str] = &[
    "# 标题\n\n段落 with emoji 🦀\n\n> quote **bold**\n> second line\n>\n> - [x] done\n> - [ ] todo\n\n- a\n  - nested\n- b\n\n1. one\n\n    indented body\n\n2. two\n\n| A | B |\n| :-- | --: |\n| 1 | 2 |\n| 3 |\n\n---\n\n```rust\nfn main() {}\n```\n\n~~~mermaid\ngraph TD\nA-->B\n~~~\n\n$$\nx^2\n$$\n\n\\[\ny\n\\]\n\n\\begin{equation}\nz\n\\end{equation}\n",
    "```rust\nlet s = \"你好🦀\";\n",
    "```\ncode\n```x\n",
    "````md\n```\ncode\n```\n",
    "~~~mermaid\ngraph LR\nA-->B",
    "$$\nunclosed\n\nnext paragraph\n",
    "| a | b |\n| --- | --- |\n| `x|y` | z |\n",
    "> a\n>> b\n> - c\n  - d\n",
    "line one  \nline two\\\nline three\n\nhead\n====\n",
    "$$ a +\nb\n$$\n\n\\[ c\n\\]\n",
    "\r\n# CRLF\r\n\r\n- x\r\n- y\r\n",
];

fn assert_spans_valid(source: &str, blocks: &[Block]) {
    for block in blocks {
        assert!(
            block.span.slice(source).is_some(),
            "invalid span {:?} for source {source:?}",
            block.span
        );
        match &block.kind {
            BlockKind::FencedCode(code) => assert!(code.content_span.slice(source).is_some()),
            BlockKind::Mermaid(mermaid) => assert!(mermaid.content_span.slice(source).is_some()),
            BlockKind::Quote(quote) => assert_spans_valid(source, &quote.blocks),
            BlockKind::List(list) => {
                for item in &list.items {
                    assert!(item.span.slice(source).is_some());
                    assert_spans_valid(source, &item.blocks);
                }
            }
            BlockKind::Table(table) => {
                assert!(table.header.span.slice(source).is_some());
                assert!(table.delimiter_span.slice(source).is_some());
                for row in &table.rows {
                    assert!(row.span.slice(source).is_some());
                }
            }
            _ => {}
        }
    }
}

fn assert_char_by_char_append_consistency(source: &str) {
    let mut doc = MarkdownDocument::new();
    for (index, ch) in source.char_indices() {
        let end = index + ch.len_utf8();
        doc.append(&source[index..end]);
        let fresh = parse_markdown(&source[..end]);
        assert_eq!(
            doc.blocks(),
            fresh.as_slice(),
            "append mismatch after prefix {:?}",
            &source[..end]
        );
        assert_eq!(doc.source(), &source[..end]);
        assert_spans_valid(doc.source(), doc.blocks());
    }
    let fresh = MarkdownDocument::from_source(source);
    assert_eq!(fresh.blocks(), parse_markdown(source).as_slice());
    assert_eq!(fresh.source(), source);
}

fn assert_chunked_append_consistency(source: &str, chunk_size: usize) {
    let mut doc = MarkdownDocument::new();
    let mut start = 0usize;
    while start < source.len() {
        let mut end = (start + chunk_size).min(source.len());
        while end < source.len() && !source.is_char_boundary(end) {
            end += 1;
        }
        doc.append(&source[start..end]);
        let fresh = parse_markdown(&source[..end]);
        assert_eq!(
            doc.blocks(),
            fresh.as_slice(),
            "chunked append mismatch at prefix {:?}",
            &source[..end]
        );
        assert_eq!(doc.source(), &source[..end]);
        assert_spans_valid(doc.source(), doc.blocks());
        start = end;
    }
}

#[test]
fn char_by_char_append_matches_fresh_parse_for_entire_corpus() {
    for source in CORPUS {
        assert_char_by_char_append_consistency(source);
    }
}

#[test]
fn chunked_append_matches_fresh_parse_for_entire_corpus() {
    for source in CORPUS {
        for chunk_size in [1usize, 2, 3, 5, 7, 13] {
            assert_chunked_append_consistency(source, chunk_size);
        }
    }
}

#[test]
fn randomized_fragment_streams_stay_append_consistent() {
    const FRAGMENTS: &[&str] = &[
        "# ",
        "## ",
        "- ",
        "* ",
        "1. ",
        "2)",
        "[ ] ",
        "[x] ",
        "```",
        "~~~",
        "mermaid",
        "rust",
        "\n",
        "\n\n",
        " ",
        "  ",
        "    ",
        "> ",
        "| ",
        "| --- | ",
        "| :-- | --: |",
        "---",
        "$$",
        "\\[",
        "\\]",
        "\\begin{equation}",
        "\\end{equation}",
        "text",
        "中文",
        "🦀",
        "`",
        "$",
        "\\",
        "|",
        ":",
        "=",
    ];
    let mut state: u64 = 0x9E37_79B9_7F4A_7C15;
    let mut next = || {
        state = state
            .wrapping_mul(6364136223846793005)
            .wrapping_add(1442695040888963407);
        (state >> 33) as usize
    };
    for _case in 0..250 {
        let mut source = String::new();
        for _ in 0..30 {
            source.push_str(FRAGMENTS[next() % FRAGMENTS.len()]);
        }
        assert_char_by_char_append_consistency(&source);
    }
}

#[test]
fn empty_append_is_a_noop_and_set_source_reparses() {
    let mut doc = MarkdownDocument::from_source("# One\n\n```\ncode\n```\n");
    let before = doc.blocks().to_vec();
    let after_empty = doc.append("").to_vec();
    assert_eq!(before, after_empty);
    assert_eq!(doc.source(), "# One\n\n```\ncode\n```\n");

    doc.set_source("# Two\n");
    assert_eq!(doc.source(), "# Two\n");
    assert_eq!(doc.blocks(), parse_markdown("# Two\n").as_slice());
    assert_eq!(doc.blocks().len(), 1);

    doc.push_str("body");
    assert_eq!(doc.source(), "# Two\nbody");
    assert_eq!(doc.blocks(), parse_markdown("# Two\nbody").as_slice());

    doc.clear();
    assert!(doc.is_empty());
    assert_eq!(doc.source(), "");
    assert!(doc.blocks().is_empty());
}

#[test]
fn incomplete_fence_streams_open_then_closed_and_reopens_if_rewritten() {
    let mut doc = MarkdownDocument::new();
    doc.append("```");
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.language, None);
            assert_eq!(code.code, "");
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks()[0].span.slice(doc.source()), Some("```"));

    doc.append("rust");
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.language.as_deref(), Some("rust"));
            assert_eq!(code.info, "rust");
        }
        other => panic!("unexpected {other:?}"),
    }

    doc.append("\nlet x = 1;");
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.code, "let x = 1;");
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        doc.blocks()[0].span.slice(doc.source()),
        Some("```rust\nlet x = 1;")
    );

    doc.append("\n");
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.code, "let x = 1;");
        }
        other => panic!("unexpected {other:?}"),
    }

    doc.append("```");
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(code.closed);
            assert_eq!(code.code, "let x = 1;");
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        doc.blocks()[0].span.slice(doc.source()),
        Some("```rust\nlet x = 1;\n```")
    );
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // A closing line at EOF ceases to close once non-whitespace is appended.
    doc.append("x");
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());
    match &doc.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.code, "let x = 1;\n```x");
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        doc.blocks()[0].span.slice(doc.source()),
        Some("```rust\nlet x = 1;\n```x")
    );
}

#[test]
fn streaming_mermaid_fence_keeps_closure_state() {
    let mut doc = MarkdownDocument::new();
    doc.append("~~~mermaid\ngraph TD\nA-->B");
    match &doc.blocks()[0].kind {
        BlockKind::Mermaid(mermaid) => {
            assert!(!mermaid.closed);
            assert_eq!(mermaid.code, "graph TD\nA-->B");
            assert_eq!(mermaid.fence_char, '~');
        }
        other => panic!("unexpected {other:?}"),
    }
    doc.append("\n~~~");
    match &doc.blocks()[0].kind {
        BlockKind::Mermaid(mermaid) => {
            assert!(mermaid.closed);
            assert_eq!(mermaid.code, "graph TD\nA-->B");
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());
}

#[test]
fn append_preserves_completed_prefix_blocks() {
    let mut doc = MarkdownDocument::from_source("```\ncode\n```\n\nFirst para\n\nTail");
    let before = doc.blocks().to_vec();
    assert_eq!(before.len(), 3);

    doc.append(" grows");
    let after = doc.blocks();
    assert_eq!(after.len(), 3);
    assert_eq!(after[0], before[0]);
    assert_eq!(after[1], before[1]);
    assert_eq!(after[2].span.start, before[2].span.start);
    assert_eq!(after[2].span.end, before[2].span.end + " grows".len());
    match &after[2].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "Tail grows"),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(after, parse_markdown(doc.source()).as_slice());
}

#[test]
fn appending_new_blocks_after_closed_fence_keeps_the_fence_stable() {
    let mut doc = MarkdownDocument::from_source("```\nx\n```");
    let fence = doc.blocks()[0].clone();
    assert!(matches!(
        &fence.kind,
        BlockKind::FencedCode(code) if code.closed
    ));
    doc.append("\n\nAfter\n");
    assert_eq!(doc.blocks()[0], fence);
    assert_eq!(doc.blocks().len(), 2);
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());
}

#[test]
fn block_transitions_while_streaming_stay_consistent() {
    // Rule that becomes a paragraph.
    let mut doc = MarkdownDocument::new();
    doc.append("---");
    assert!(matches!(doc.blocks()[0].kind, BlockKind::Rule(_)));
    doc.append("-");
    assert!(matches!(doc.blocks()[0].kind, BlockKind::Rule(_)));
    doc.append("x");
    match &doc.blocks()[0].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "----x"),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // Table grows rows.
    let mut doc = MarkdownDocument::new();
    doc.append("| a | b |\n| --- | --- |");
    match &doc.blocks()[0].kind {
        BlockKind::Table(table) => assert!(table.rows.is_empty()),
        other => panic!("unexpected {other:?}"),
    }
    doc.append("\n| c | d |");
    match &doc.blocks()[0].kind {
        BlockKind::Table(table) => assert_eq!(table.rows.len(), 1),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // List grows items.
    let mut doc = MarkdownDocument::new();
    doc.append("- a\n");
    assert_eq!(doc.blocks().len(), 1);
    doc.append("- b\n");
    match &doc.blocks()[0].kind {
        BlockKind::List(list) => {
            assert_eq!(list.items.len(), 2);
            assert_eq!(list.items[1].marker, ListMarker::Unordered('-'));
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // Quote grows lines.
    let mut doc = MarkdownDocument::new();
    doc.append("> a\n");
    doc.append("> b\n");
    match &doc.blocks()[0].kind {
        BlockKind::Quote(quote) => match &quote.blocks[0].kind {
            BlockKind::Paragraph(p) => assert_eq!(p.text, "a\nb"),
            other => panic!("unexpected {other:?}"),
        },
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // Unclosed display math becomes typed math when closed.
    let mut doc = MarkdownDocument::new();
    doc.append("$$\nx\n");
    assert!(matches!(doc.blocks()[0].kind, BlockKind::Paragraph(_)));
    doc.append("$$\n");
    match &doc.blocks()[0].kind {
        BlockKind::DisplayMath(math) => {
            assert_eq!(math.tex, "x");
            assert_eq!(math.kind, DisplayMathKind::DoubleDollar);
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());

    // Heading text grows.
    let mut doc = MarkdownDocument::new();
    doc.append("# Tit");
    match &doc.blocks()[0].kind {
        BlockKind::Heading(h) => assert_eq!(h.text, "Tit"),
        other => panic!("unexpected {other:?}"),
    }
    doc.append("le");
    match &doc.blocks()[0].kind {
        BlockKind::Heading(h) => assert_eq!(h.text, "Title"),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(doc.blocks(), parse_markdown(doc.source()).as_slice());
}

#[test]
fn visible_source_and_prefix_document_are_utf8_boundary_safe() {
    let source = "# 标题\n\n段落🦀\n\n```rust\nlet s = \"你好\";\n```\n";
    let doc = MarkdownDocument::from_source(source);
    for cut in 0..=source.len() + 8 {
        let visible = doc.visible_source(cut);
        let expected_len = floor_char_boundary(source, cut.min(source.len()));
        assert_eq!(visible.len(), expected_len, "cut {cut}");
        assert!(source.is_char_boundary(visible.len()));
        assert!(source.starts_with(visible));

        let prefix = doc.prefix_document(cut);
        assert_eq!(prefix.source(), visible);
        assert_eq!(prefix.blocks(), parse_markdown(visible).as_slice());
        assert_eq!(doc.prefix_blocks(cut), parse_markdown(visible));
        assert_spans_valid(prefix.source(), prefix.blocks());
    }
}

#[test]
fn prefix_cut_inside_multibyte_character_never_panics() {
    let source = "😀\n\n```\n中\n```\n";
    let doc = MarkdownDocument::from_source(source);
    let middle = source.find('中').unwrap() + 1;
    let visible = doc.visible_source(middle);
    assert_eq!(visible, "😀\n\n```\n");
    assert!(source.is_char_boundary(visible.len()));

    let prefix = doc.prefix_document(middle);
    assert_eq!(prefix.source(), visible);
    assert_eq!(prefix.blocks(), parse_markdown(visible).as_slice());
    match &prefix.blocks()[1].kind {
        BlockKind::FencedCode(code) => {
            assert!(!code.closed);
            assert_eq!(code.code, "");
        }
        other => panic!("unexpected {other:?}"),
    }

    // Cutting at the full length is the complete document.
    let full = doc.prefix_document(source.len() + 100);
    assert_eq!(full, doc);
    match &full.blocks()[1].kind {
        BlockKind::FencedCode(code) => {
            assert!(code.closed);
            assert_eq!(code.code, "中");
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn prefix_of_fence_is_reported_as_incomplete_until_closing_fence_is_visible() {
    let source = "```rust\nlet x = 1;\n```\n";
    let doc = MarkdownDocument::from_source(source);
    let before_close = source.find("\n```\n").unwrap();
    let prefix = doc.prefix_document(before_close);
    match &prefix.blocks()[0].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.language.as_deref(), Some("rust"));
            assert_eq!(code.code, "let x = 1;");
            assert!(!code.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
    let complete = doc.prefix_document(source.len());
    match &complete.blocks()[0].kind {
        BlockKind::FencedCode(code) => assert!(code.closed),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn from_impls_and_span_helpers() {
    let from_str: MarkdownDocument = "hello".into();
    let from_string: MarkdownDocument = String::from("hello").into();
    assert_eq!(from_str, from_string);
    assert_eq!(from_str.blocks(), parse_markdown("hello").as_slice());
    let span = SourceSpan::new(0, 5);
    assert_eq!(span.slice("hello"), Some("hello"));
    assert_eq!(SourceSpan::new(0, 2).slice("中"), None);
}
