//! Chatbox backup pure parsing rules (Round 220).
//!
//! The ZIP container, image byte storage and localized naming callbacks remain
//! in Kotlin. Rust owns field mapping and fallback identity: resource index,
//! image keys, copilots, session message normalization, V2 mapped plan and the
//! legacy name-based UUID fallbacks (reproducing Kotlin List/JsonObject strings).

use chrono::DateTime;
use serde::de::{Deserializer, MapAccess, SeqAccess, Visitor};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashSet};
use std::fmt;

fn primitive_string(value: Option<&Value>) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Number(number) => Some(number.to_string()),
        Value::Bool(flag) => Some(flag.to_string()),
        _ => None,
    }
}

fn is_blank(text: &str) -> bool {
    !text.chars().any(|ch| !ch.is_whitespace())
}

fn objects(value: Option<&Value>) -> Vec<&Map<String, Value>> {
    match value {
        Some(Value::Array(items)) => items.iter().filter_map(Value::as_object).collect(),
        _ => Vec::new(),
    }
}

fn text_of(message: &Map<String, Value>) -> String {
    if let Some(content) = primitive_string(message.get("content")) {
        if !is_blank(&content) {
            return content;
        }
    }
    let merged = objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("text"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n");
    merged.trim().to_string()
}

fn reasoning_of(message: &Map<String, Value>) -> Option<String> {
    let merged = objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("reasoning"))
        .filter_map(|part| primitive_string(part.get("text")))
        .collect::<Vec<_>>()
        .join("\n\n")
        .trim()
        .to_string();
    if is_blank(&merged) {
        None
    } else {
        Some(merged)
    }
}

fn message_image_keys(message: &Map<String, Value>) -> Vec<String> {
    objects(message.get("contentParts"))
        .into_iter()
        .filter(|part| primitive_string(part.get("type")).as_deref() == Some("image"))
        .filter_map(|part| primitive_string(part.get("storageKey")))
        .collect()
}

fn timestamp_of(message: &Map<String, Value>, now: i64) -> i64 {
    let Some(value) = message
        .get("timestamp")
        .or_else(|| message.get("createdAt"))
    else {
        return now;
    };
    if let Some(number) = value.as_i64() {
        return number;
    }
    if let Some(number) = value.as_u64() {
        return i64::try_from(number).unwrap_or(now);
    }
    let Some(text) = primitive_string(Some(value)) else {
        return now;
    };
    if let Ok(number) = text.parse::<i64>() {
        return number;
    }
    DateTime::parse_from_rfc3339(&text)
        .map(|date| date.timestamp_millis())
        .unwrap_or(now)
}

/// Build the `storageKey -> {path, mime}` index from a Chatbox manifest.
/// Only `kind == "image"` resources participate; avatars are ignored.
pub fn index_resources(manifest_json: &str) -> String {
    let Ok(Value::Object(manifest)) = serde_json::from_str::<Value>(manifest_json) else {
        return "{}".to_string();
    };
    let mut indexed: BTreeMap<String, (String, String)> = BTreeMap::new();
    for resource in objects(manifest.get("resources")) {
        if primitive_string(resource.get("kind")).as_deref() != Some("image") {
            continue;
        }
        let Some(path) = primitive_string(resource.get("path")) else {
            continue;
        };
        let mime =
            primitive_string(resource.get("mimeType")).unwrap_or_else(|| "image/jpeg".to_string());
        let keys = match resource.get("originalStorageKeys") {
            Some(Value::Array(items)) => items
                .iter()
                .filter_map(|item| primitive_string(Some(item)))
                .collect::<Vec<_>>(),
            _ => Vec::new(),
        };
        for key in keys {
            indexed.insert(key, (path.clone(), mime.clone()));
        }
    }
    let output: Map<String, Value> = indexed
        .into_iter()
        .map(|(key, (path, mime))| (key, json!({ "path": path, "mime": mime })))
        .collect();
    serde_json::to_string(&Value::Object(output)).unwrap_or_else(|_| "{}".to_string())
}

/// Collect unique image storage keys referenced by a session, in first-seen
/// order.
pub fn image_keys(session_json: &str) -> String {
    let Ok(Value::Object(session)) = serde_json::from_str::<Value>(session_json) else {
        return "[]".to_string();
    };
    let mut seen = HashSet::new();
    let mut keys = Vec::new();
    for message in objects(session.get("messages")) {
        for key in message_image_keys(message) {
            if seen.insert(key.clone()) {
                keys.push(key);
            }
        }
    }
    serde_json::to_string(&keys).unwrap_or_else(|_| "[]".to_string())
}

struct OrderedObjects(Vec<Value>);

impl<'de> Deserialize<'de> for OrderedObjects {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        struct ObjectsVisitor;

        impl<'de> Visitor<'de> for ObjectsVisitor {
            type Value = OrderedObjects;

            fn expecting(&self, formatter: &mut fmt::Formatter) -> fmt::Result {
                formatter.write_str("an array or object of copilots")
            }

            fn visit_seq<A>(self, mut sequence: A) -> Result<Self::Value, A::Error>
            where
                A: SeqAccess<'de>,
            {
                let mut items = Vec::new();
                while let Some(value) = sequence.next_element::<Value>()? {
                    if value.is_object() {
                        items.push(value);
                    }
                }
                Ok(OrderedObjects(items))
            }

            fn visit_map<A>(self, mut map: A) -> Result<Self::Value, A::Error>
            where
                A: MapAccess<'de>,
            {
                let mut items = Vec::new();
                while let Some((_key, value)) = map.next_entry::<String, Value>()? {
                    if value.is_object() {
                        items.push(value);
                    }
                }
                Ok(OrderedObjects(items))
            }
        }

        deserializer.deserialize_any(ObjectsVisitor)
    }
}

#[derive(Default, Deserialize)]
struct ManifestData {
    #[serde(default)]
    copilots: Option<OrderedObjects>,
}

#[derive(Default, Deserialize)]
struct ManifestCopilots {
    #[serde(default)]
    data: Option<ManifestData>,
}

/// Map Chatbox copilots to presets. Object-form copilots keep their JSON
/// insertion order (and therefore their `sortOrder` and fallback id index).
pub fn parse_copilots(manifest_json: &str, now: i64) -> String {
    let Ok(manifest) = serde_json::from_str::<ManifestCopilots>(manifest_json) else {
        return "[]".to_string();
    };
    let Some(copilots) = manifest.data.and_then(|data| data.copilots) else {
        return "[]".to_string();
    };
    let mut presets = Vec::new();
    for (index, copilot) in copilots.0.iter().enumerate() {
        let Some(copilot) = copilot.as_object() else {
            continue;
        };
        let Some(name) = primitive_string(copilot.get("name")).filter(|text| !is_blank(text))
        else {
            continue;
        };
        let content = primitive_string(copilot.get("prompt"))
            .filter(|text| !is_blank(text))
            .or_else(|| {
                primitive_string(copilot.get("description")).filter(|text| !is_blank(text))
            });
        let Some(content) = content else {
            continue;
        };
        let raw_id = primitive_string(copilot.get("id"))
            .filter(|text| !is_blank(text))
            .unwrap_or_else(|| format!("cb-copilot-{index}"));
        presets.push(json!({
            "id": format!("chatbox-{raw_id}"),
            "name": name,
            "content": content,
            "sortOrder": index,
            "createdAt": now,
            "updatedAt": now,
        }));
    }
    serde_json::to_string(&presets).unwrap_or_else(|_| "[]".to_string())
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MessagePlan {
    id: Option<String>,
    index: usize,
    role: String,
    content: String,
    reasoning: Option<String>,
    timestamp: i64,
    image_keys: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SessionPlan {
    id: Option<String>,
    name: Option<String>,
    provider: String,
    model: String,
    system_prompt: Option<String>,
    messages: Vec<MessagePlan>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MappedMessagePlan {
    id: String,
    parent_id: String,
    variant_index: usize,
    active: bool,
    role: String,
    content: String,
    reasoning: Option<String>,
    image_keys: Vec<String>,
    created_at: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct MappedSessionPlan {
    id: String,
    name: Option<String>,
    title: Option<String>,
    provider: String,
    model: String,
    system_prompt: Option<String>,
    created_at: Option<i64>,
    updated_at: Option<i64>,
    messages: Vec<MappedMessagePlan>,
    missing_image_count: usize,
}

// ---------------------------------------------------------------------------
// Name-based UUID (Kotlin `UUID.nameUUIDFromBytes` = MD5 + UUID v3 bits)
// ---------------------------------------------------------------------------

const MD5_SHIFTS: [u32; 64] = [
    7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, //
    5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, //
    4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, //
    6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
];

const MD5_K: [u32; 64] = [
    0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
    0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
    0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
    0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
    0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
    0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
    0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
    0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
];

/// RFC 1321 MD5. Implemented locally so the pure core keeps its existing
/// dependency set (no new crates) while reproducing Kotlin name-based UUIDs.
fn md5(input: &[u8]) -> [u8; 16] {
    let mut message = input.to_vec();
    let bit_len = (input.len() as u64).wrapping_mul(8);
    message.push(0x80);
    while message.len() % 64 != 56 {
        message.push(0);
    }
    message.extend_from_slice(&bit_len.to_le_bytes());

    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;
    for chunk in message.chunks_exact(64) {
        let mut words = [0u32; 16];
        for (index, word) in chunk.chunks_exact(4).enumerate() {
            words[index] = u32::from_le_bytes([word[0], word[1], word[2], word[3]]);
        }
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (mix, word_index) = match i {
                0..=15 => ((b & c) | (!b & d), i),
                16..=31 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                32..=47 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let previous_d = d;
            d = c;
            c = b;
            let sum = a
                .wrapping_add(mix)
                .wrapping_add(MD5_K[i])
                .wrapping_add(words[word_index]);
            b = b.wrapping_add(sum.rotate_left(MD5_SHIFTS[i]));
            a = previous_d;
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    let mut digest = [0u8; 16];
    digest[0..4].copy_from_slice(&a0.to_le_bytes());
    digest[4..8].copy_from_slice(&b0.to_le_bytes());
    digest[8..12].copy_from_slice(&c0.to_le_bytes());
    digest[12..16].copy_from_slice(&d0.to_le_bytes());
    digest
}

/// Kotlin/Java `UUID.nameUUIDFromBytes(bytes).toString()`.
///
/// Shared with the P1-6 DeepSeek export writer (session ids and image file ids).
pub(crate) fn uuid_v3_name(bytes: &[u8]) -> String {
    let mut hash = md5(bytes);
    hash[6] = (hash[6] & 0x0f) | 0x30;
    hash[8] = (hash[8] & 0x3f) | 0x80;
    let hex: String = hash.iter().map(|byte| format!("{byte:02x}")).collect();
    format!(
        "{}-{}-{}-{}-{}",
        &hex[0..8],
        &hex[8..12],
        &hex[12..16],
        &hex[16..20],
        &hex[20..32]
    )
}

// ---------------------------------------------------------------------------
// Kotlin `List<JsonObject>.toString()` for the legacy missing-session-id fallback
// ---------------------------------------------------------------------------

/// Order-preserving JSON value that keeps number literals verbatim. This is
/// needed only to reproduce the old fallback id
/// `UUID.nameUUIDFromBytes(rawMessages.toString().toByteArray())`: kotlinx
/// serialization re-serializes the parsed message objects compactly in input
/// key order, keeping number spellings (`1.50`, `1e3`) and raw non-ASCII.
#[derive(Debug)]
enum KotlinJson {
    Null,
    Bool(bool),
    Number(String),
    String(String),
    Array(Vec<KotlinJson>),
    Object(Vec<(String, KotlinJson)>),
}

struct KotlinJsonParser<'a> {
    bytes: &'a [u8],
    index: usize,
}

impl<'a> KotlinJsonParser<'a> {
    fn parse(input: &'a str) -> Option<KotlinJson> {
        let mut parser = Self {
            bytes: input.as_bytes(),
            index: 0,
        };
        parser.skip_whitespace();
        let value = parser.value()?;
        parser.skip_whitespace();
        (parser.index == parser.bytes.len()).then_some(value)
    }

    fn skip_whitespace(&mut self) {
        while matches!(self.bytes.get(self.index), Some(b' ' | b'\n' | b'\r' | b'\t')) {
            self.index += 1;
        }
    }

    fn value(&mut self) -> Option<KotlinJson> {
        self.skip_whitespace();
        match *self.bytes.get(self.index)? {
            b'{' => self.object(),
            b'[' => self.array(),
            b'"' => self.string().map(KotlinJson::String),
            b't' => {
                self.literal("true")?;
                Some(KotlinJson::Bool(true))
            }
            b'f' => {
                self.literal("false")?;
                Some(KotlinJson::Bool(false))
            }
            b'n' => {
                self.literal("null")?;
                Some(KotlinJson::Null)
            }
            b'-' | b'0'..=b'9' => self.number(),
            _ => None,
        }
    }

    fn literal(&mut self, text: &str) -> Option<()> {
        let end = self.index + text.len();
        if self.bytes.get(self.index..end)? == text.as_bytes() {
            self.index = end;
            Some(())
        } else {
            None
        }
    }

    fn object(&mut self) -> Option<KotlinJson> {
        self.index += 1;
        let mut entries = Vec::new();
        self.skip_whitespace();
        if self.bytes.get(self.index) == Some(&b'}') {
            self.index += 1;
            return Some(KotlinJson::Object(entries));
        }
        loop {
            self.skip_whitespace();
            let key = self.string()?;
            self.skip_whitespace();
            if self.bytes.get(self.index) != Some(&b':') {
                return None;
            }
            self.index += 1;
            let value = self.value()?;
            entries.push((key, value));
            self.skip_whitespace();
            match self.bytes.get(self.index) {
                Some(b',') => self.index += 1,
                Some(b'}') => {
                    self.index += 1;
                    break;
                }
                _ => return None,
            }
        }
        Some(KotlinJson::Object(entries))
    }

    fn array(&mut self) -> Option<KotlinJson> {
        self.index += 1;
        let mut items = Vec::new();
        self.skip_whitespace();
        if self.bytes.get(self.index) == Some(&b']') {
            self.index += 1;
            return Some(KotlinJson::Array(items));
        }
        loop {
            let value = self.value()?;
            items.push(value);
            self.skip_whitespace();
            match self.bytes.get(self.index) {
                Some(b',') => self.index += 1,
                Some(b']') => {
                    self.index += 1;
                    break;
                }
                _ => return None,
            }
        }
        Some(KotlinJson::Array(items))
    }

    fn string(&mut self) -> Option<String> {
        if self.bytes.get(self.index) != Some(&b'"') {
            return None;
        }
        self.index += 1;
        let mut out = String::new();
        loop {
            match *self.bytes.get(self.index)? {
                b'"' => {
                    self.index += 1;
                    return Some(out);
                }
                b'\\' => {
                    self.index += 1;
                    let escaped = *self.bytes.get(self.index)?;
                    self.index += 1;
                    match escaped {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\u{0008}'),
                        b'f' => out.push('\u{000c}'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'u' => {
                            let code = self.hex4()?;
                            if (0xd800..=0xdbff).contains(&code) {
                                if self.bytes.get(self.index) != Some(&b'\\')
                                    || self.bytes.get(self.index + 1) != Some(&b'u')
                                {
                                    return None;
                                }
                                self.index += 2;
                                let low = self.hex4()?;
                                if !(0xdc00..=0xdfff).contains(&low) {
                                    return None;
                                }
                                let combined =
                                    0x10000 + ((code - 0xd800) << 10) + (low - 0xdc00);
                                out.push(char::from_u32(combined)?);
                            } else {
                                out.push(char::from_u32(code)?);
                            }
                        }
                        _ => return None,
                    }
                }
                0x00..=0x1f => return None,
                _ => {
                    let rest = std::str::from_utf8(&self.bytes[self.index..]).ok()?;
                    let ch = rest.chars().next()?;
                    out.push(ch);
                    self.index += ch.len_utf8();
                }
            }
        }
    }

    fn hex4(&mut self) -> Option<u32> {
        let mut value = 0u32;
        for _ in 0..4 {
            let digit = (*self.bytes.get(self.index)? as char).to_digit(16)?;
            value = (value << 4) | digit;
            self.index += 1;
        }
        Some(value)
    }

    fn number(&mut self) -> Option<KotlinJson> {
        let start = self.index;
        if self.bytes.get(self.index) == Some(&b'-') {
            self.index += 1;
        }
        match self.bytes.get(self.index) {
            Some(b'0') => self.index += 1,
            Some(b'1'..=b'9') => {
                self.index += 1;
                while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                    self.index += 1;
                }
            }
            _ => return None,
        }
        if self.bytes.get(self.index) == Some(&b'.') {
            self.index += 1;
            if !matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                return None;
            }
            while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                self.index += 1;
            }
        }
        if matches!(self.bytes.get(self.index), Some(b'e' | b'E')) {
            self.index += 1;
            if matches!(self.bytes.get(self.index), Some(b'+' | b'-')) {
                self.index += 1;
            }
            if !matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                return None;
            }
            while matches!(self.bytes.get(self.index), Some(b'0'..=b'9')) {
                self.index += 1;
            }
        }
        let raw = std::str::from_utf8(&self.bytes[start..self.index])
            .ok()?
            .to_string();
        Some(KotlinJson::Number(raw))
    }
}

/// kotlinx.serialization `printQuoted`: JSON escapes with lowercase `\u00xx`
/// for other control chars; non-ASCII stays raw.
fn push_kotlin_quoted(out: &mut String, value: &str) {
    out.push('"');
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\u{0008}' => out.push_str("\\b"),
            '\u{0009}' => out.push_str("\\t"),
            '\u{000a}' => out.push_str("\\n"),
            '\u{000c}' => out.push_str("\\f"),
            '\u{000d}' => out.push_str("\\r"),
            control if (control as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", control as u32));
            }
            other => out.push(other),
        }
    }
    out.push('"');
}

fn write_kotlin_json(out: &mut String, value: &KotlinJson) {
    match value {
        KotlinJson::Null => out.push_str("null"),
        KotlinJson::Bool(true) => out.push_str("true"),
        KotlinJson::Bool(false) => out.push_str("false"),
        KotlinJson::Number(raw) => out.push_str(raw),
        KotlinJson::String(text) => push_kotlin_quoted(out, text),
        KotlinJson::Array(items) => {
            out.push('[');
            for (index, item) in items.iter().enumerate() {
                if index > 0 {
                    out.push(',');
                }
                write_kotlin_json(out, item);
            }
            out.push(']');
        }
        KotlinJson::Object(entries) => {
            out.push('{');
            for (index, (key, item)) in entries.iter().enumerate() {
                if index > 0 {
                    out.push(',');
                }
                push_kotlin_quoted(out, key);
                out.push(':');
                write_kotlin_json(out, item);
            }
            out.push('}');
        }
    }
}

/// Reproduce `root["messages"].asObjectList().toString()` from the old Kotlin
/// fallback: `root["messages"].asObjectList()` returns a Kotlin `List<JsonObject>`;
/// `List.toString()` joins elements with `", "` (comma + space), while each
/// `JsonObject.toString()` is compact in original key order with number spellings
/// preserved. That exact string is hashed with UUID v3 (MD5).
fn kotlin_messages_array_string(raw_session: &str) -> Option<String> {
    let root = KotlinJsonParser::parse(raw_session)?;
    let KotlinJson::Object(entries) = root else {
        return None;
    };
    let messages = entries
        .into_iter()
        .find(|(key, _)| key == "messages")
        .map(|(_, value)| value);
    let objects: Vec<KotlinJson> = match messages {
        Some(KotlinJson::Array(items)) => items
            .into_iter()
            .filter(|item| matches!(item, KotlinJson::Object(_)))
            .collect(),
        _ => Vec::new(),
    };
    let mut out = String::from("[");
    for (index, item) in objects.iter().enumerate() {
        if index > 0 {
            out.push_str(", ");
        }
        write_kotlin_json(&mut out, item);
    }
    out.push(']');
    Some(out)
}

fn fallback_session_id(raw_session: &str) -> Option<String> {
    Some(uuid_v3_name(
        kotlin_messages_array_string(raw_session)?.as_bytes(),
    ))
}

// ---------------------------------------------------------------------------
// Session plans
// ---------------------------------------------------------------------------

struct RawMessage {
    raw_id: Option<String>,
    index: usize,
    role: String,
    content: String,
    reasoning: Option<String>,
    image_keys: Vec<String>,
    timestamp: i64,
}

struct ParsedSession {
    id: Option<String>,
    name: Option<String>,
    provider: String,
    model: String,
    system_prompt: Option<String>,
    messages: Vec<RawMessage>,
}

fn parse_session_parts(session_json: &str, now: i64) -> Option<ParsedSession> {
    let value: Value = serde_json::from_str(session_json).ok()?;
    let session = value.as_object()?;
    let raw_messages = objects(session.get("messages"));

    let mut prompts = Vec::new();
    for message in &raw_messages {
        if primitive_string(message.get("role")).as_deref() == Some("system") {
            let text = text_of(message);
            if !is_blank(&text) {
                prompts.push(text);
            }
        }
    }
    let system_prompt = if prompts.is_empty() {
        None
    } else {
        let joined = prompts.join("\n\n");
        if is_blank(&joined) {
            None
        } else {
            Some(joined)
        }
    };

    let settings = session.get("settings").and_then(Value::as_object);
    let provider = settings
        .and_then(|value| primitive_string(value.get("provider")))
        .map(|provider| provider.to_uppercase())
        .filter(|provider| !is_blank(provider))
        .unwrap_or_else(|| "DEEPSEEK".to_string());
    let model = settings
        .and_then(|value| primitive_string(value.get("modelId")))
        .unwrap_or_default();

    let mut messages = Vec::new();
    for (index, message) in raw_messages.iter().enumerate() {
        let role = primitive_string(message.get("role")).unwrap_or_default();
        if role != "user" && role != "assistant" {
            continue;
        }
        let content = text_of(message);
        let reasoning = reasoning_of(message);
        let image_keys = message_image_keys(message);
        if is_blank(&content)
            && reasoning.as_deref().map_or(true, is_blank)
            && image_keys.is_empty()
        {
            continue;
        }
        messages.push(RawMessage {
            raw_id: primitive_string(message.get("id")),
            index,
            role,
            content,
            reasoning,
            image_keys,
            timestamp: timestamp_of(message, now),
        });
    }

    Some(ParsedSession {
        id: primitive_string(session.get("id")),
        name: primitive_string(session.get("name")),
        provider,
        model,
        system_prompt,
        messages,
    })
}

/// Legacy flat plan (`chatboxParseSession`): unchanged shape and semantics for
/// backward compatibility. `id` stays raw/nullable and timestamp aggregation,
/// fallback UUIDs and image filtering remain on the caller side for this export.
///
/// Invalid JSON (or a non-object root) returns `None`; a valid session with no
/// user/assistant messages yields an empty plan.
pub fn parse_session(session_json: &str, now: i64) -> Option<String> {
    let parsed = parse_session_parts(session_json, now)?;
    let plan = SessionPlan {
        id: parsed.id,
        name: parsed.name,
        provider: parsed.provider,
        model: parsed.model,
        system_prompt: parsed.system_prompt,
        messages: parsed
            .messages
            .into_iter()
            .map(|message| MessagePlan {
                id: message.raw_id,
                index: message.index,
                role: message.role,
                content: message.content,
                reasoning: message.reasoning,
                timestamp: message.timestamp,
                image_keys: message.image_keys,
            })
            .collect(),
    };
    Some(serde_json::to_string(&plan).unwrap_or_else(|_| "{}".to_string()))
}

/// V3-shaped V2 session plan (P0-4): resolves ids, the linear parent chain,
/// `variantIndex`/`active`, min/max timestamps, title fallback indication and
/// the count of image references the host could not resolve.
///
/// Input `available_image_keys_json` is the JSON string array of storage keys
/// the host actually resolved to attachments. Pure-image candidate messages are
/// kept only when at least one of their keys is available — mirroring the old
/// Kotlin "resolve attachments, then drop empty messages" pass — while every
/// unavailable key of every candidate message is counted in
/// `missingImageCount`. Invalid session JSON, a non-object root or malformed
/// `availableImageKeys` JSON returns `None`.
pub fn plan_session(
    session_json: &str,
    available_image_keys_json: &str,
    now: i64,
) -> Option<String> {
    let available: HashSet<String> =
        serde_json::from_str::<Vec<String>>(available_image_keys_json).ok()?.into_iter().collect();
    let parsed = parse_session_parts(session_json, now)?;

    let session_id = match parsed.id.clone().filter(|id| !is_blank(id)) {
        Some(id) => id,
        None => fallback_session_id(session_json)?,
    };

    let mut parent_id = String::new();
    let mut messages: Vec<MappedMessagePlan> = Vec::new();
    let mut created_at: Option<i64> = None;
    let mut updated_at: Option<i64> = None;
    let mut missing_image_count: usize = 0;

    for message in &parsed.messages {
        for key in &message.image_keys {
            if !available.contains(key) {
                missing_image_count += 1;
            }
        }
        let has_available_image = message.image_keys.iter().any(|key| available.contains(key));
        let keep = !is_blank(&message.content)
            || message
                .reasoning
                .as_deref()
                .map_or(false, |reasoning| !is_blank(reasoning))
            || has_available_image;
        if !keep {
            continue;
        }
        let id = match message.raw_id.clone().filter(|id| !is_blank(id)) {
            Some(id) => id,
            None => uuid_v3_name(format!("{session_id}#{}", message.index).as_bytes()),
        };
        created_at = Some(created_at.map_or(message.timestamp, |value| value.min(message.timestamp)));
        updated_at = Some(updated_at.map_or(message.timestamp, |value| value.max(message.timestamp)));
        messages.push(MappedMessagePlan {
            id: id.clone(),
            parent_id: parent_id.clone(),
            variant_index: 0,
            active: true,
            role: message.role.clone(),
            content: message.content.clone(),
            reasoning: message.reasoning.clone(),
            image_keys: message.image_keys.clone(),
            created_at: message.timestamp,
        });
        parent_id = id;
    }

    // `title = None` tells the host to use its localized fallback title (same
    // contract as V3); `name` keeps the raw source name for EMPTY failure rows.
    let title = parsed
        .name
        .clone()
        .filter(|name| !is_blank(name));
    let output = MappedSessionPlan {
        id: session_id,
        name: parsed.name,
        title,
        provider: parsed.provider,
        model: parsed.model,
        system_prompt: parsed.system_prompt,
        created_at,
        updated_at,
        messages,
        missing_image_count,
    };
    Some(serde_json::to_string(&output).ok()?)
}

#[cfg(test)]
#[path = "chatbox_backup_tests.rs"]
mod tests;
