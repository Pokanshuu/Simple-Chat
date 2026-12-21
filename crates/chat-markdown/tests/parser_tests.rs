use chat_markdown::{
    parse_markdown, Block, BlockKind, ColumnAlignment, DisplayMathKind, ListMarker, SourceSpan,
};

fn parse(source: &str) -> Vec<Block> {
    let blocks = parse_markdown(source);
    assert_all_spans_valid(source, &blocks);
    blocks
}

fn assert_all_spans_valid(source: &str, blocks: &[Block]) {
    for block in blocks {
        assert!(
            block.span.slice(source).is_some(),
            "invalid block span {:?} in source {source:?}",
            block.span
        );
        assert!(block.span.end <= source.len());
        assert!(source.is_char_boundary(block.span.start));
        assert!(source.is_char_boundary(block.span.end));
        match &block.kind {
            BlockKind::FencedCode(code) => {
                assert!(code.content_span.slice(source).is_some());
            }
            BlockKind::Mermaid(mermaid) => {
                assert!(mermaid.content_span.slice(source).is_some());
            }
            BlockKind::Quote(quote) => assert_all_spans_valid(source, &quote.blocks),
            BlockKind::List(list) => {
                for item in &list.items {
                    assert!(item.span.slice(source).is_some());
                    assert_all_spans_valid(source, &item.blocks);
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

#[test]
fn empty_and_whitespace_sources_have_no_blocks() {
    assert!(parse("").is_empty());
    assert!(parse("   \n\t\n\r\n").is_empty());
}

#[test]
fn headings_are_typed_and_span_the_original_line() {
    let source = "# One\n## Two ##\n### 三 ###\n#### Four\n##### Five\n######\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 6);
    let expected = [
        (1u8, "One"),
        (2, "Two"),
        (3, "三"),
        (4, "Four"),
        (5, "Five"),
        (6, ""),
    ];
    for (block, (level, text)) in blocks.iter().zip(expected) {
        match &block.kind {
            BlockKind::Heading(heading) => {
                assert_eq!(heading.level, level);
                assert_eq!(heading.text, text);
            }
            other => panic!("expected heading, got {other:?}"),
        }
        assert_eq!(block.span.slice(source), source.get(block.span.range()));
    }
    assert_eq!(blocks[0].span, SourceSpan::new(0, 5));
    assert_eq!(blocks[1].span.slice(source), Some("## Two ##"));
    assert_eq!(blocks[2].span.slice(source), Some("### 三 ###"));
}

#[test]
fn heading_requires_space_and_at_most_six_hashes() {
    let source = "#hashtag\n####### seven\n\n#\n##\tTabbed\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 3);
    match &blocks[0].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "#hashtag\n####### seven"),
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::Heading(h) => assert_eq!((h.level, h.text.as_str()), (1, "")),
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[2].kind {
        BlockKind::Heading(h) => assert_eq!((h.level, h.text.as_str()), (2, "Tabbed")),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn headings_after_paragraph_interrupt_it() {
    let source = "para\n# Heading\n\n# Alone\n#hashtag\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 4);
    assert!(matches!(blocks[0].kind, BlockKind::Paragraph(_)));
    match &blocks[1].kind {
        BlockKind::Heading(h) => {
            assert_eq!((h.level, h.text.as_str()), (1, "Heading"));
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[2].kind {
        BlockKind::Heading(h) => assert_eq!((h.level, h.text.as_str()), (1, "Alone")),
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[3].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "#hashtag"),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn paragraphs_preserve_text_and_blank_line_separation() {
    let source = "line one\nline two\n\nline three\n\n\nline four\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 3);
    let texts: Vec<&str> = blocks
        .iter()
        .map(|b| match &b.kind {
            BlockKind::Paragraph(p) => p.text.as_str(),
            other => panic!("expected paragraph, got {other:?}"),
        })
        .collect();
    assert_eq!(texts, vec!["line one\nline two", "line three", "line four"]);
    assert_eq!(blocks[0].span.slice(source), Some("line one\nline two"));
    assert_eq!(blocks[1].span.slice(source), Some("line three"));
    assert_eq!(blocks[2].span.slice(source), Some("line four"));
}

#[test]
fn crlf_lines_are_normalized_in_logical_text_but_spans_match_source() {
    let source = "# Title\r\n\r\npara\r\nline2\r\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::Heading(h) => assert_eq!((h.level, h.text.as_str()), (1, "Title")),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(blocks[0].span.slice(source), Some("# Title"));
    match &blocks[1].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "para\nline2"),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(blocks[1].span.slice(source), Some("para\r\nline2"));
}

#[test]
fn fenced_code_has_language_info_closure_and_offsets() {
    let source = "```rust\nfn main() {\n    println!(\"hi\");\n}\n```\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.language.as_deref(), Some("rust"));
            assert_eq!(code.info, "rust");
            assert_eq!(code.code, "fn main() {\n    println!(\"hi\");\n}");
            assert!(code.closed);
            assert_eq!(code.fence_char, '`');
            assert_eq!(code.fence_len, 3);
            assert_eq!(code.content_span.slice(source), Some(code.code.as_str()));
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        blocks[0].span.slice(source),
        Some("```rust\nfn main() {\n    println!(\"hi\");\n}\n```")
    );
}

#[test]
fn fenced_code_supports_tildes_infos_and_longer_fences() {
    let source = "~~~python extra\nprint(1)\n~~~\n\n````markdown\n```rust\nx\n```\n````\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.language.as_deref(), Some("python"));
            assert_eq!(code.info, "python extra");
            assert_eq!(code.code, "print(1)");
            assert_eq!(code.fence_char, '~');
            assert_eq!(code.fence_len, 3);
            assert!(code.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.language.as_deref(), Some("markdown"));
            assert_eq!(code.code, "```rust\nx\n```");
            assert_eq!(code.fence_len, 4);
            assert!(code.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn fence_closing_must_match_character_length_and_trailing_content() {
    // Each unclosed fence consumes the rest of its own source, so test them
    // independently.
    let cases = [
        ("````\ncode\n```\n", "code\n```", '`', 4),
        ("```\n~~~\ncode\n", "~~~\ncode", '`', 3),
        ("```\ncode\n``` extra\n", "code\n``` extra", '`', 3),
    ];
    for (source, expected_code, fence_char, fence_len) in cases {
        let blocks = parse(source);
        assert_eq!(blocks.len(), 1, "source {source:?}");
        match &blocks[0].kind {
            BlockKind::FencedCode(code) => {
                assert!(!code.closed, "unexpected closed fence for {source:?}");
                assert_eq!(code.code, expected_code);
                assert_eq!(code.fence_char, fence_char);
                assert_eq!(code.fence_len, fence_len);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    // A mismatched marker inside a fence is content; the matching marker still closes it.
    let source = "```\n~~~\ncode\n```\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(code.closed);
            assert_eq!(code.code, "~~~\ncode");
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn incomplete_stream_fence_is_typed_and_consumes_the_rest() {
    let source = "```python\nprint(1)\n\nstill code\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.language.as_deref(), Some("python"));
            assert!(!code.closed);
            assert_eq!(code.code, "print(1)\n\nstill code");
            assert_eq!(
                blocks[0].span.slice(source),
                Some("```python\nprint(1)\n\nstill code")
            );
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn empty_fence_is_closed_with_empty_code() {
    let source = "```\n```\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::FencedCode(code) => {
            assert!(code.closed);
            assert_eq!(code.language, None);
            assert_eq!(code.code, "");
            assert_eq!(code.content_span.slice(source), Some(""));
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn mermaid_fences_are_typed_separately_and_case_insensitively() {
    let source = "```mermaid\ngraph TD\nA-->B\n```\n\n~~~MERMAID\ngraph LR\nC-->D\n~~~\n\n```mermaid\ngraph\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 3);
    match &blocks[0].kind {
        BlockKind::Mermaid(mermaid) => {
            assert_eq!(mermaid.info, "mermaid");
            assert_eq!(mermaid.code, "graph TD\nA-->B");
            assert!(mermaid.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::Mermaid(mermaid) => {
            assert_eq!(mermaid.info, "MERMAID");
            assert_eq!(mermaid.code, "graph LR\nC-->D");
            assert!(mermaid.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[2].kind {
        BlockKind::Mermaid(mermaid) => {
            assert_eq!(mermaid.code, "graph");
            assert!(!mermaid.closed);
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn quotes_parse_children_and_strip_markers_in_logical_text() {
    let source = "> # Title\n>\n> - one\n> - two\n\nAfter\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    assert_eq!(
        blocks[0].span.slice(source),
        Some("> # Title\n>\n> - one\n> - two")
    );
    match &blocks[0].kind {
        BlockKind::Quote(quote) => {
            assert_eq!(quote.blocks.len(), 2);
            match &quote.blocks[0].kind {
                BlockKind::Heading(h) => assert_eq!((h.level, h.text.as_str()), (1, "Title")),
                other => panic!("unexpected {other:?}"),
            }
            assert_eq!(quote.blocks[0].span.slice(source), Some("# Title"));
            match &quote.blocks[1].kind {
                BlockKind::List(list) => {
                    assert_eq!(list.items.len(), 2);
                    match &list.items[0].blocks[0].kind {
                        BlockKind::Paragraph(p) => assert_eq!(p.text, "one"),
                        other => panic!("unexpected {other:?}"),
                    }
                }
                other => panic!("unexpected {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "After"),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn multiline_quote_paragraph_and_nested_quote_have_valid_spans() {
    let source = "> line one\n> line two\n>> deep\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::Quote(quote) => {
            assert_eq!(quote.blocks.len(), 2);
            match &quote.blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "line one\nline two"),
                other => panic!("unexpected {other:?}"),
            }
            assert_eq!(quote.blocks[0].span.start, 2);
            match &quote.blocks[1].kind {
                BlockKind::Quote(nested) => match &nested.blocks[0].kind {
                    BlockKind::Paragraph(p) => assert_eq!(p.text, "deep"),
                    other => panic!("unexpected {other:?}"),
                },
                other => panic!("unexpected {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn unordered_and_ordered_lists_have_items_markers_and_spans() {
    let source = "- one\n- two\n\n3. three\n4. four\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::List(list) => {
            assert!(!list.ordered);
            assert_eq!(list.start_number, None);
            assert!(!list.loose);
            assert_eq!(list.items.len(), 2);
            assert_eq!(list.items[0].marker, ListMarker::Unordered('-'));
            assert_eq!(list.items[1].marker, ListMarker::Unordered('-'));
            match &list.items[0].blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "one"),
                other => panic!("unexpected {other:?}"),
            }
            assert_eq!(list.items[0].span.slice(source), Some("- one"));
            assert_eq!(list.items[1].span.slice(source), Some("- two"));
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(blocks[0].span.slice(source), Some("- one\n- two"));
    match &blocks[1].kind {
        BlockKind::List(list) => {
            assert!(list.ordered);
            assert_eq!(list.start_number, Some(3));
            assert_eq!(list.items.len(), 2);
            match &list.items[0].marker {
                ListMarker::Ordered { number, delimiter } => {
                    assert_eq!((*number, *delimiter), (3, '.'));
                }
                other => panic!("unexpected marker {other:?}"),
            }
            match &list.items[1].marker {
                ListMarker::Ordered { number, delimiter } => {
                    assert_eq!((*number, *delimiter), (4, '.'));
                }
                other => panic!("unexpected marker {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(blocks[1].span.slice(source), Some("3. three\n4. four"));
}

#[test]
fn task_lists_strip_checkboxes_and_record_state() {
    let source = "- [ ] todo\n- [x] done\n- [X] also\n- plain\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::List(list) => {
            let tasks: Vec<Option<bool>> = list.items.iter().map(|item| item.task).collect();
            assert_eq!(tasks, vec![Some(false), Some(true), Some(true), None]);
            let texts: Vec<&str> = list
                .items
                .iter()
                .map(|item| match &item.blocks[0].kind {
                    BlockKind::Paragraph(p) => p.text.as_str(),
                    other => panic!("unexpected {other:?}"),
                })
                .collect();
            assert_eq!(texts, vec!["todo", "done", "also", "plain"]);
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn nested_lists_are_parsed_recursively_with_original_offsets() {
    let source = "- outer\n  - inner one\n  - inner two\n- next\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::List(list) => {
            assert_eq!(list.items.len(), 2);
            let outer = &list.items[0];
            assert_eq!(outer.blocks.len(), 2);
            match &outer.blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "outer"),
                other => panic!("unexpected {other:?}"),
            }
            match &outer.blocks[1].kind {
                BlockKind::List(nested) => {
                    assert_eq!(nested.items.len(), 2);
                    match &nested.items[0].blocks[0].kind {
                        BlockKind::Paragraph(p) => assert_eq!(p.text, "inner one"),
                        other => panic!("unexpected {other:?}"),
                    }
                    assert_eq!(nested.items[0].span.slice(source), Some("- inner one"));
                    assert_eq!(nested.items[1].span.slice(source), Some("- inner two"));
                }
                other => panic!("unexpected {other:?}"),
            }
            match &list.items[1].blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "next"),
                other => panic!("unexpected {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn loose_list_with_indented_body_clamps_excess_indentation() {
    let source = "1. **Title**\n\n    body text\n\n2. second\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 1);
    match &blocks[0].kind {
        BlockKind::List(list) => {
            assert!(list.ordered);
            assert!(list.loose);
            assert_eq!(list.items.len(), 2);
            let first = &list.items[0];
            assert_eq!(first.blocks.len(), 2);
            match &first.blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "**Title**"),
                other => panic!("unexpected {other:?}"),
            }
            match &first.blocks[1].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "body text"),
                other => panic!("unexpected {other:?}"),
            }
            match &list.items[1].blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "second"),
                other => panic!("unexpected {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        blocks[0].span.slice(source),
        Some("1. **Title**\n\n    body text\n\n2. second")
    );
}

#[test]
fn list_continuation_lines_and_termination() {
    let source = "- first line\n  second line\n- next\nparagraph\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::List(list) => {
            assert_eq!(list.items.len(), 2);
            match &list.items[0].blocks[0].kind {
                BlockKind::Paragraph(p) => assert_eq!(p.text, "first line\nsecond line"),
                other => panic!("unexpected {other:?}"),
            }
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "paragraph"),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn tables_parse_header_alignments_rows_and_padding() {
    let source =
        "| Name | Value | Note |\n| :--- | :---: | ---: |\n| a | 1 | x |\n| b | 2 |\n\nAfter\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::Table(table) => {
            assert_eq!(table.header.cells, vec!["Name", "Value", "Note"]);
            assert_eq!(
                table.alignments,
                vec![
                    ColumnAlignment::Left,
                    ColumnAlignment::Center,
                    ColumnAlignment::Right
                ]
            );
            assert_eq!(table.rows.len(), 2);
            assert_eq!(table.rows[0].cells, vec!["a", "1", "x"]);
            assert_eq!(table.rows[1].cells, vec!["b", "2", ""]);
            assert_eq!(
                table.header.span.slice(source),
                Some("| Name | Value | Note |")
            );
            assert_eq!(
                table.delimiter_span.slice(source),
                Some("| :--- | :---: | ---: |")
            );
            assert_eq!(table.rows[0].span.slice(source), Some("| a | 1 | x |"));
            assert_eq!(table.rows[1].span.slice(source), Some("| b | 2 |"));
        }
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(
        blocks[0].span.slice(source),
        Some("| Name | Value | Note |\n| :--- | :---: | ---: |\n| a | 1 | x |\n| b | 2 |")
    );
    match &blocks[1].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "After"),
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn tables_handle_escaped_pipes_inline_code_and_missing_outer_pipes() {
    let source =
        "| a \\| b | c |\n| --- | --- |\n| `x|y` | z |\n\n| h1 | h2\n| -- | --:\n| v1 | v2\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 2);
    match &blocks[0].kind {
        BlockKind::Table(table) => {
            assert_eq!(table.header.cells, vec!["a | b", "c"]);
            assert_eq!(table.rows[0].cells, vec!["`x|y`", "z"]);
            assert_eq!(
                table.alignments,
                vec![ColumnAlignment::None, ColumnAlignment::None]
            );
        }
        other => panic!("unexpected {other:?}"),
    }
    match &blocks[1].kind {
        BlockKind::Table(table) => {
            assert_eq!(table.header.cells, vec!["h1", "h2"]);
            assert_eq!(
                table.alignments,
                vec![ColumnAlignment::None, ColumnAlignment::Right]
            );
            assert_eq!(table.rows[0].cells, vec!["v1", "v2"]);
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn invalid_tables_remain_paragraphs() {
    let sources = [
        "| a | b |\n| c | d |\n",
        "| a | b |\n| --- |\n",
        "| a | b |\n| -- x | --- |\n",
        "| a | b |\n",
    ];
    for source in sources {
        let blocks = parse(source);
        assert_eq!(blocks.len(), 1, "source was {source:?}, blocks {blocks:?}");
        match &blocks[0].kind {
            BlockKind::Paragraph(p) => assert!(!p.text.is_empty()),
            other => panic!("expected paragraph for {source:?}, got {other:?}"),
        }
    }
}

#[test]
fn rules_accept_common_markers_and_reject_short_runs() {
    let source = "---\n***\n___\n- - -\n--\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 5);
    let markers = ['-', '*', '_', '-'];
    for (block, marker) in blocks[..4].iter().zip(markers) {
        match &block.kind {
            BlockKind::Rule(rule) => assert_eq!(rule.marker, marker),
            other => panic!("unexpected {other:?}"),
        }
    }
    match &blocks[4].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "--"),
        other => panic!("unexpected {other:?}"),
    }
    assert_eq!(blocks[3].span.slice(source), Some("- - -"));
}

#[test]
fn display_math_dollar_bracket_and_environment_forms() {
    let source = concat!(
        "$$\nx^2 + y^2 = z^2\n$$\n\n",
        "$$ E = mc^2 $$\n\n",
        "$$ a +\nb\n$$\n\n",
        "\\[ a + b \\]\n\n",
        "\\[\nc + d\n\\]\n\n",
        "\\[ e +\nf\n\\]\n\n",
        "\\begin{equation}\nE = mc^2\n\\end{equation}\n\n",
        "\\begin{align}\na\n\nb\n\\end{align}\n"
    );
    let blocks = parse(source);
    assert_eq!(blocks.len(), 8);
    let expectations = [
        ("x^2 + y^2 = z^2", DisplayMathKind::DoubleDollar),
        ("E = mc^2", DisplayMathKind::DoubleDollar),
        ("a +\nb", DisplayMathKind::DoubleDollar),
        ("a + b", DisplayMathKind::Bracket),
        ("c + d", DisplayMathKind::Bracket),
        ("e +\nf", DisplayMathKind::Bracket),
        (
            "\\begin{equation}\nE = mc^2\n\\end{equation}",
            DisplayMathKind::Environment("equation".to_string()),
        ),
        (
            "\\begin{align}\na\n\nb\n\\end{align}",
            DisplayMathKind::Environment("align".to_string()),
        ),
    ];
    for (block, (tex, kind)) in blocks.iter().zip(expectations) {
        match &block.kind {
            BlockKind::DisplayMath(math) => {
                assert_eq!(math.tex, tex);
                assert_eq!(math.kind, kind);
            }
            other => panic!("unexpected {other:?}"),
        }
    }
    assert_eq!(
        blocks[0].span.slice(source),
        Some("$$\nx^2 + y^2 = z^2\n$$")
    );
    assert_eq!(blocks[1].span.slice(source), Some("$$ E = mc^2 $$"));
}

#[test]
fn unclosed_or_inline_math_stays_paragraph_text() {
    let sources = [
        "$$\nx\n",
        "$$ x\n",
        "$$\na\n\nb\n$$\n",
        "\\[\nx\n",
        "\\begin{equation}\nx\n",
        "\\begin{unknown}\nx\n\\end{unknown}\n",
        "text $$x$$ more\n",
        "$$$$",
    ];
    for source in sources {
        let blocks = parse(source);
        assert!(
            blocks
                .iter()
                .all(|block| !matches!(block.kind, BlockKind::DisplayMath(_))),
            "unexpected display math for {source:?}: {blocks:?}"
        );
        assert!(
            !blocks.is_empty()
                && blocks
                    .iter()
                    .all(|block| matches!(block.kind, BlockKind::Paragraph(_))),
            "expected only paragraph fallback for {source:?}: {blocks:?}"
        );
    }
}

#[test]
fn utf8_offsets_are_bytes_and_land_on_char_boundaries() {
    let source = "# 标题\n\n段落🦀\n\n> 引用\n\n```\n代码\n```\n";
    let blocks = parse(source);
    assert_eq!(blocks.len(), 4);

    // "# " is 2 bytes, 标题 is 6 bytes.
    assert_eq!(blocks[0].span, SourceSpan::new(0, 8));
    assert_eq!(blocks[0].span.slice(source), Some("# 标题"));

    // 段落 is 6 bytes, 🦀 is 4 bytes; paragraph starts after "# 标题\n\n".
    let paragraph_start = source.find("段落").unwrap();
    assert_eq!(blocks[1].span.start, paragraph_start);
    assert_eq!(blocks[1].span.end, paragraph_start + 10);
    assert_eq!(blocks[1].span.slice(source), Some("段落🦀"));
    match &blocks[1].kind {
        BlockKind::Paragraph(p) => assert_eq!(p.text, "段落🦀"),
        other => panic!("unexpected {other:?}"),
    }

    // Quote inner block starts after "> " and slices the Chinese text.
    match &blocks[2].kind {
        BlockKind::Quote(quote) => {
            assert_eq!(quote.blocks.len(), 1);
            assert_eq!(quote.blocks[0].span.slice(source), Some("引用"));
        }
        other => panic!("unexpected {other:?}"),
    }

    match &blocks[3].kind {
        BlockKind::FencedCode(code) => {
            assert_eq!(code.code, "代码");
            assert_eq!(code.content_span.slice(source), Some("代码"));
        }
        other => panic!("unexpected {other:?}"),
    }
}

#[test]
fn mixed_document_keeps_block_order_and_offsets_non_overlapping() {
    let source = "# Title\n\nParagraph\n\n> Quote\n\n- a\n- b\n\n| h |\n| - |\n| v |\n\n---\n\n```mermaid\ngraph TD\n```\n\n\\[\nx\n\\]\n";
    let blocks = parse(source);
    let kinds: Vec<&str> = blocks
        .iter()
        .map(|block| match &block.kind {
            BlockKind::Heading(_) => "heading",
            BlockKind::Paragraph(_) => "paragraph",
            BlockKind::FencedCode(_) => "code",
            BlockKind::Mermaid(_) => "mermaid",
            BlockKind::Quote(_) => "quote",
            BlockKind::List(_) => "list",
            BlockKind::Table(_) => "table",
            BlockKind::Rule(_) => "rule",
            BlockKind::DisplayMath(_) => "math",
        })
        .collect();
    assert_eq!(
        kinds,
        vec![
            "heading",
            "paragraph",
            "quote",
            "list",
            "table",
            "rule",
            "mermaid",
            "math"
        ]
    );
    let mut previous_end = 0;
    for block in &blocks {
        assert!(block.span.start >= previous_end);
        assert!(block.span.start < block.span.end);
        previous_end = block.span.end;
    }
}
