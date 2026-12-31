use super::*;
use serde_json::{Map, Value};

struct ObjectFrame {
    map: Map<String, Value>,
    awaiting_key: Option<String>,
}

enum Container {
    Object(ObjectFrame),
    Array(Vec<Value>),
}

#[derive(Default)]
struct TreeSink {
    stack: Vec<Container>,
    root: Option<Value>,
    string: Option<String>,
}

impl TreeSink {
    fn attach(&mut self, value: Value) {
        match self.stack.last_mut() {
            Some(Container::Object(frame)) => {
                let key = frame.awaiting_key.take().expect("object value without key");
                frame.map.insert(key, value);
            }
            Some(Container::Array(array)) => array.push(value),
            None => self.root = Some(value),
        }
    }
}

impl Sink for TreeSink {
    fn object_start(&mut self) -> Result<(), String> {
        self.stack.push(Container::Object(ObjectFrame {
            map: Map::new(),
            awaiting_key: None,
        }));
        Ok(())
    }

    fn object_end(&mut self) -> Result<(), String> {
        let Some(Container::Object(frame)) = self.stack.pop() else {
            return Err("not an object".into());
        };
        self.attach(Value::Object(frame.map));
        Ok(())
    }

    fn array_start(&mut self) -> Result<(), String> {
        self.stack.push(Container::Array(Vec::new()));
        Ok(())
    }

    fn array_end(&mut self) -> Result<(), String> {
        let Some(Container::Array(array)) = self.stack.pop() else {
            return Err("not an array".into());
        };
        self.attach(Value::Array(array));
        Ok(())
    }

    fn key(&mut self, key: &str) -> Result<(), String> {
        match self.stack.last_mut() {
            Some(Container::Object(frame)) => {
                frame.awaiting_key = Some(key.to_string());
                Ok(())
            }
            _ => Err("key outside object".into()),
        }
    }

    fn string_start(&mut self) -> Result<(), String> {
        self.string = Some(String::new());
        Ok(())
    }

    fn string_chunk(&mut self, chunk: &str) -> Result<(), String> {
        self.string
            .as_mut()
            .ok_or_else(|| "string chunk outside string".to_string())?
            .push_str(chunk);
        Ok(())
    }

    fn string_end(&mut self) -> Result<(), String> {
        let text = self.string.take().unwrap_or_default();
        self.attach(Value::String(text));
        Ok(())
    }

    fn number(&mut self, raw: &str) -> Result<(), String> {
        let value: Value = serde_json::from_str(raw).map_err(|error| error.to_string())?;
        self.attach(value);
        Ok(())
    }

    fn bool_value(&mut self, value: bool) -> Result<(), String> {
        self.attach(Value::Bool(value));
        Ok(())
    }

    fn null_value(&mut self) -> Result<(), String> {
        self.attach(Value::Null);
        Ok(())
    }
}

fn parse_chunks(chunks: &[&str]) -> Result<Value, String> {
    let mut feed = Feed::new();
    let mut sink = TreeSink::default();
    for chunk in chunks {
        feed.feed(chunk, &mut sink)?;
    }
    feed.finish(&mut sink)?;
    sink.root.ok_or_else(|| "no root".to_string())
}

fn parse_whole(text: &str) -> Result<Value, String> {
    parse_chunks(&[text])
}

fn assert_matches_serde(text: &str) {
    let expected: Value = serde_json::from_str(text).expect("fixture is valid JSON");
    assert_eq!(parse_whole(text).expect("whole parse"), expected);
    // Split at every char boundary; every chunking must produce identical output.
    let boundaries: Vec<usize> = text
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(text.len()))
        .collect();
    for index in boundaries.iter().skip(1).take(boundaries.len() - 2) {
        let (a, b) = text.split_at(*index);
        assert_eq!(
            parse_chunks(&[a, b]).unwrap_or_else(|error| panic!("split at {index}: {error}")),
            expected,
            "split at byte {index} of {text}"
        );
    }
    // Also split every single character into its own chunk (worst-case feed).
    let chunks: Vec<&str> = text
        .char_indices()
        .map(|(index, ch)| &text[index..index + ch.len_utf8()])
        .collect();
    assert_eq!(parse_chunks(&chunks).expect("char chunks"), expected);
}

#[test]
fn parses_nested_objects_arrays_scalars_and_escapes_across_chunks() {
    assert_matches_serde(
        r#"{ "a" : [1, -2, 3.5e2, true, false, null, "x"], "b": {"c": {"d": []}}, "e": {} }"#,
    );
    assert_matches_serde(
        r#"{"text":"line\nquote\"slash\\tab\tback\bform\fret\rslash\/","emoji":"😀中文","empty":""}"#,
    );
    assert_matches_serde(r#"{"escaped":"\u4e2d\u6587 \uD83D\uDE00 \uD83D\uDE00"}"#);
    assert_matches_serde("[true,false,null,0,-0.0,1e10,1234567890123456789]");
    // Old JsonStream accepted raw control characters in strings; keep parity.
    let value = parse_whole("{\"control\":\"raw\nnewline\ttab\"}").unwrap();
    assert_eq!(value["control"], "raw\nnewline\ttab");
}

#[test]
fn unicode_escape_and_surrogate_pair_split_between_chunks() {
    // Every \u digit / surrogate half can arrive in a different chunk.
    let text = r#"{"a":"\u4e2d\uD83D\uDE00\uD83D\uDE00","b":"tail"}"#;
    let chunks: Vec<&str> = text
        .char_indices()
        .map(|(index, ch)| &text[index..index + ch.len_utf8()])
        .collect();
    let value = parse_chunks(&chunks).expect("char-by-char");
    assert_eq!(value["a"], "中😀😀");
    assert_eq!(value["b"], "tail");

    // High surrogate at end of one chunk, low surrogate at start of the next.
    let value = parse_chunks(&[r#"{"a":"\uD83D"#, r#"\uDE00"#, r#"","b":1}"#]).unwrap();
    assert_eq!(value["a"], "😀");

    // An unpaired surrogate becomes U+FFFD instead of invalid UTF-8.
    let value = parse_whole(r#"{"a":"\uD800x","b":"\uDC00"}"#).unwrap();
    assert_eq!(value["a"], "\u{FFFD}x");
    assert_eq!(value["b"], "\u{FFFD}");
}

#[test]
fn key_and_token_may_span_chunks() {
    let value = parse_chunks(&[r#"{"long_key_na"#, r#"me": 123"#, "45, \"k2\": tru", r#"e, "k3": null}"#])
        .unwrap();
    assert_eq!(value["long_key_name"], 12345);
    assert_eq!(value["k2"], true);
    assert_eq!(value["k3"], Value::Null);

    // A token ending exactly at EOF is finalized by finish().
    assert_eq!(parse_whole(r#"{"n":123}"#).unwrap()["n"], 123);
    assert_eq!(parse_whole("123").unwrap(), 123);
}

#[test]
fn lenient_trailing_commas_are_accepted_like_old_json_stream() {
    // Old JsonStream accepted trailing commas in objects/arrays; keep parity.
    assert_eq!(
        parse_whole(r#"{"a":[1,2,],"b":1,}"#).unwrap(),
        serde_json::json!({"a":[1,2],"b":1})
    );
}

#[test]
fn malformed_documents_return_errors() {
    for bad in [
        "",
        "   ",
        "{",
        "{\"a\":",
        "{\"a\":1",
        "{\"a\":1]",
        "{\"a\" 1}",
        "{\"a\":\"unterminated}",
        "{\"a\":\"\\q\"}",
        "{\"a\":\"\\u12\"}",
        "{\"a\":\"\\uZZZZ\"}",
        "{\"a\":tru}",
        "{\"a\":1} trailing",
        "[1,2]x",
        "{\"a\":1}{\"b\":2}",
    ] {
        assert!(parse_whole(bad).is_err(), "expected error for {bad:?}");
    }
    // `{}` is valid; scalar roots are structurally valid to the parser (schema
    // handlers reject them where an object is required).
    assert_eq!(parse_whole("{}").unwrap(), serde_json::json!({}));
    assert_eq!(parse_whole("[1,2]").unwrap(), serde_json::json!([1, 2]));
}

struct IgnoreAllSink {
    chars: usize,
    objects: usize,
    arrays: usize,
}

impl Sink for IgnoreAllSink {
    fn object_start(&mut self) -> Result<(), String> {
        self.objects += 1;
        Ok(())
    }
    fn object_end(&mut self) -> Result<(), String> {
        Ok(())
    }
    fn array_start(&mut self) -> Result<(), String> {
        self.arrays += 1;
        Ok(())
    }
    fn array_end(&mut self) -> Result<(), String> {
        Ok(())
    }
    fn key(&mut self, _: &str) -> Result<(), String> {
        Ok(())
    }
    fn string_start(&mut self) -> Result<(), String> {
        Ok(())
    }
    fn string_chunk(&mut self, chunk: &str) -> Result<(), String> {
        // A sink that ignores a giant string never has to retain it; this
        // test mainly proves chunks can stream through without size checks.
        self.chars += chunk.len();
        Ok(())
    }
    fn string_end(&mut self) -> Result<(), String> {
        Ok(())
    }
    fn number(&mut self, _: &str) -> Result<(), String> {
        Ok(())
    }
    fn bool_value(&mut self, _: bool) -> Result<(), String> {
        Ok(())
    }
    fn null_value(&mut self) -> Result<(), String> {
        Ok(())
    }
}

#[test]
fn large_string_streams_through_in_bounded_chunks() {
    let mut feed = Feed::new();
    let mut sink = IgnoreAllSink {
        chars: 0,
        objects: 0,
        arrays: 0,
    };
    feed.feed("{\"big\":\"", &mut sink).unwrap();
    let chunk = "x".repeat(64 * 1024);
    for _ in 0..128 {
        feed.feed(&chunk, &mut sink).unwrap();
    }
    feed.feed(r#"","small":"ok"}"#, &mut sink).unwrap();
    feed.finish(&mut sink).unwrap();
    // Plus the 2 bytes of the trailing `"ok"` string.
    assert_eq!(sink.chars, 128 * 64 * 1024 + 2);
}
