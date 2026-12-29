use super::*;
use serde_json::Value;

fn chunks(text: &str, max: usize) -> Vec<String> {
    text_chunks(text, max).unwrap()
}

fn lines(text: &str) -> Vec<String> {
    text.split('\n').map(str::to_string).collect()
}

fn rendered(chunks: &[String]) -> Vec<String> {
    chunks
        .iter()
        .flat_map(|chunk| chunk.split('\n').map(str::to_string).collect::<Vec<_>>())
        .collect()
}

#[test]
fn chunking_preserves_characters_and_line_structure() {
    let cases = [
        "短".to_string(),
        "a\nb\nc".to_string(),
        "一".repeat(5_000),
        "段落一\n\n段落二\n\n段落三\n".repeat(400),
        "没有换行的超长单行".repeat(900),
        "混合\ntext with\n中英文 mixed\n".repeat(300),
    ];
    for text in cases {
        let pieces = chunks(&text, 2_000);
        assert_eq!(
            text.replace('\n', ""),
            pieces.join("").replace('\n', ""),
            "lost non-newline characters at length {}",
            text.chars().count()
        );
        if text.contains('\n') {
            assert_eq!(lines(&text), rendered(&pieces));
        }
    }
    assert_eq!(chunks("只有一行", 2_000), vec!["只有一行"]);
    assert!(chunks("", 2_000).is_empty());
}

#[test]
fn chunk_edges_are_newlines_and_limits_hold() {
    let text = "段落一\n\n段落二\n\n段落三\n".repeat(300);
    let pieces = chunks(&text, 2_000);
    assert!(pieces[..pieces.len() - 1]
        .iter()
        .all(|piece| !piece.ends_with('\n')));
    assert!(pieces.last().unwrap().ends_with('\n'));

    let text = "没有换行的超长单行".repeat(900);
    assert!(chunks(&text, 2_000)
        .iter()
        .all(|piece| piece.encode_utf16().count() <= 2_000));

    let text = (1..=10)
        .map(|index| format!("第{index}行内容占十个字"))
        .collect::<Vec<_>>()
        .join("\n");
    let pieces = chunks(&text, 25);
    assert!(pieces.len() > 1);
    assert_eq!(lines(&text), rendered(&pieces));
    assert!(pieces[..pieces.len() - 1]
        .iter()
        .all(|piece| !piece.ends_with('\n')));
}

#[test]
fn hard_cut_never_splits_a_surrogate_pair() {
    let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
    let pieces = chunks(&text, 10);
    assert_eq!(text, pieces.join(""));
    assert_eq!(chunks(&text, 2_000).join(""), text);
    assert!(pieces.iter().all(|piece| piece.chars().count() >= 2));
    let text = "😀".repeat(50);
    let pieces = chunks(&text, 10);
    assert_eq!(text, pieces.join(""));
    assert!(pieces
        .iter()
        .all(|piece| piece.encode_utf16().count() <= 10));
    assert!(text_chunks("abc", 1).is_none());
}

#[test]
fn streaming_matches_one_shot_at_every_prefix_and_reports_delta() {
    let max = 120;
    let text: String = (0..400)
        .map(|index| format!("第 {index} 行：这是一段用来验证分块的思考内容。\n"))
        .collect();
    let mut session = ChunksSession::new(max).unwrap();
    let mut sealed = Vec::new();
    let mut end = 0usize;
    loop {
        let prefix = &text[..end];
        let response: Value = serde_json::from_str(&session.advance_json(prefix)).unwrap();
        if response["reset"].as_bool().unwrap() {
            sealed.clear();
        }
        for item in response["sealed"].as_array().unwrap() {
            sealed.push(item.as_str().unwrap().to_string());
        }
        let tail = response["tail"].as_str().unwrap().to_string();
        let mut incremental = sealed.clone();
        if !tail.is_empty() {
            incremental.push(tail.clone());
        }
        assert_eq!(chunks(prefix, max), incremental, "prefix at byte {end}");
        assert!(tail.encode_utf16().count() <= max);
        if end == text.len() {
            break;
        }
        end = (end + 13).min(text.len());
        while !text.is_char_boundary(end) {
            end += 1;
        }
    }
    let first: Value =
        serde_json::from_str(&ChunksSession::new(max).unwrap().advance_json("x")).unwrap();
    assert!(first["sealed"].as_array().unwrap().is_empty());
    assert_eq!(first["tail"], "x");
}

#[test]
fn streaming_keeps_sealed_prefix_and_resets_on_replacement() {
    let max = 120;
    let text: String = (0..40)
        .map(|index| format!("第 {index} 行：这是一段用来验证分块的思考内容。\n"))
        .collect();
    let mut session = ChunksSession::new(max).unwrap();
    let mut cut = 1_000.min(text.len());
    while !text.is_char_boundary(cut) {
        cut -= 1;
    }
    let first: Value = serde_json::from_str(&session.advance_json(&text[..cut])).unwrap();
    let first_sealed = first["sealed"].as_array().unwrap().clone();
    assert!(first_sealed.len() >= 2);

    let longer = format!("{text}追加一行");
    let second: Value = serde_json::from_str(&session.advance_json(&longer)).unwrap();
    assert!(!second["reset"].as_bool().unwrap());
    let mut after: Vec<String> = first_sealed
        .iter()
        .map(|item| item.as_str().unwrap().to_string())
        .collect();
    for item in second["sealed"].as_array().unwrap() {
        after.push(item.as_str().unwrap().to_string());
    }
    let appended_tail = second["tail"].as_str().unwrap();
    if !appended_tail.is_empty() {
        after.push(appended_tail.to_string());
    }
    assert_eq!(chunks(&longer, max), after);

    let replaced = "换了一段完全不同的思考内容。".repeat(40);
    let third: Value = serde_json::from_str(&session.advance_json(&replaced)).unwrap();
    assert!(third["reset"].as_bool().unwrap());
    let mut rebuilt = Vec::new();
    for item in third["sealed"].as_array().unwrap() {
        rebuilt.push(item.as_str().unwrap().to_string());
    }
    let tail = third["tail"].as_str().unwrap();
    if !tail.is_empty() {
        rebuilt.push(tail.to_string());
    }
    assert_eq!(chunks(&replaced, max), rebuilt);
    assert!(ChunksSession::new(1).is_none());
}

#[test]
fn message_pages_preserve_unicode_and_search_hits_across_boundaries() {
    let mut text = "a".repeat(MESSAGE_PAGE_CHARS - 1);
    text.push('😀');
    text.push_str(&"中".repeat(MESSAGE_PAGE_CHARS - 2));
    text.push('😀');
    text.push_str("end");
    let first = message_page(&text, 0, -1, -1);
    let pages: Vec<MessagePage> = (0..first.count)
        .map(|index| message_page(&text, index as i64, -1, -1))
        .collect();
    let mut joined = String::new();
    for page in &pages {
        let start = page.start;
        let end = page.end;
        // Own slice by UTF-16 offsets: use helper-backed offsets via chars is unnecessary
        // because all boundaries are already guaranteed not to split a pair.
        joined.push_str(&units_to_string(&units_of(&text)[start..end]));
    }
    assert_eq!(text, joined);
    for pair in pages.windows(2) {
        assert_eq!(pair[0].end, pair[1].start);
    }
    for page in &pages {
        let units = units_of(&text);
        assert!(!is_low(units[page.start]));
        assert!(!is_high(units[page.end - 1]));
    }

    let query = "跨边界😀命中";
    let hit = MESSAGE_PAGE_CHARS - 2;
    let mut text = "a".repeat(hit);
    text.push_str(query);
    text.push_str(&"b".repeat(16));
    let first = message_page(
        &text,
        0,
        hit as i64,
        (hit + query.encode_utf16().count()) as i64,
    );
    let second = message_page(
        &text,
        1,
        hit as i64,
        (hit + query.encode_utf16().count()) as i64,
    );
    let units = units_of(&text);
    assert_eq!(query, units_to_string(&units[hit..first.end]));
    assert_eq!(first.end, second.start);
    let combined = format!(
        "{}{}",
        units_to_string(&units[first.start..first.end]),
        units_to_string(&units[second.start..second.end])
    );
    assert_eq!(text, combined);

    let empty = message_page("", i64::MAX, -1, -1);
    assert_eq!(
        (empty.start, empty.end, empty.index, empty.count),
        (0, 0, 0, 1)
    );
    let text = "x".repeat(MESSAGE_PAGE_CHARS);
    let page = message_page(&text, i64::MAX, -1, -1);
    assert_eq!(
        (page.start, page.end, page.index, page.count),
        (0, text.len(), 0, 1)
    );
    assert_eq!(message_page(&text, -10, -1, -1).index, 0);
}

fn units_to_string(units: &[u16]) -> String {
    String::from_utf16_lossy(units)
}

#[test]
fn speech_chunks_preserve_pairs_and_validate_limit() {
    let text = format!("{}😀{}", "a".repeat(9), "b".repeat(10));
    let pieces = speech_chunks(&text, 10).unwrap();
    assert_eq!(text, pieces.join(""));
    assert!(pieces
        .iter()
        .all(|piece| piece.encode_utf16().count() <= 10));
    assert!(speech_chunks("", 10).unwrap().is_empty());
    assert!(speech_chunks("abc", 1).is_none());

    let raw = plan(r#"{"op":"speechChunks","text":"abc","maxChars":2}"#).unwrap();
    assert_eq!(raw, r#"["ab","c"]"#);
    let raw = plan(r#"{"op":"textChunks","text":"ab\ncd","maxChars":3}"#).unwrap();
    assert_eq!(raw, r#"["ab","cd"]"#);
    assert!(plan(r#"{"op":"textChunks","text":"abc","maxChars":1}"#).is_none());
}
