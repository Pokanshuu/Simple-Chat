//! SettingsStore remote model-id list codec (migrated from ModelIdList).
//!
//! Persisted form is one model id per line. Rust owns trim/blank filtering,
//! order-preserving de-duplication, the 500-id cap and both directions of the
//! newline codec; Kotlin only converts List<String> ↔ JSON at the JNI edge.

pub const MAX_IDS: usize = 500;

pub fn encode(ids: &[String]) -> String {
    let mut out: Vec<&str> = Vec::new();
    for id in ids {
        let trimmed = id.trim();
        if trimmed.is_empty() || out.contains(&trimmed) {
            continue;
        }
        out.push(trimmed);
        if out.len() == MAX_IDS {
            break;
        }
    }
    out.join("\n")
}

pub fn decode(raw: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    // Match Kotlin lineSequence(): split on LF, CRLF or lone CR; trim each line.
    for line in raw.split(|c| c == '\n' || c == '\r') {
        let trimmed = line.trim();
        if trimmed.is_empty() || out.iter().any(|existing| existing == trimmed) {
            continue;
        }
        out.push(trimmed.to_string());
        if out.len() == MAX_IDS {
            break;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn s(values: &[&str]) -> Vec<String> {
        values.iter().map(|v| v.to_string()).collect()
    }

    #[test]
    fn roundtrip_preserves_order() {
        let ids = s(&["deepseek-flash", "glm-5.2", "qwen3.8-max"]);
        assert_eq!(decode(&encode(&ids)), ids);
    }

    #[test]
    fn decode_drops_blank_lines_and_trims() {
        assert_eq!(
            decode("\ndeepseek-flash \n\n  glm-5.2\n"),
            s(&["deepseek-flash", "glm-5.2"])
        );
        assert!(decode("").is_empty());
        assert!(decode("\n \n").is_empty());
        assert_eq!(decode("a\r\nb\rc"), s(&["a", "b", "c"]));
    }

    #[test]
    fn decode_dedupes_keeping_first_occurrence() {
        assert_eq!(decode("b\na\nb"), s(&["b", "a"]));
    }

    #[test]
    fn encode_trims_drops_blanks_dedupes_and_caps() {
        assert_eq!(encode(&s(&["a", "", " a ", "b"])), "a\nb");
        assert!(encode(&s(&["", "  "])).is_empty());
        let many: Vec<String> = (1..=(MAX_IDS + 50)).map(|i| format!("model-{i}")).collect();
        let encoded = encode(&many);
        let decoded = decode(&encoded);
        assert_eq!(decoded.len(), MAX_IDS);
        assert_eq!(decoded[0], "model-1");
        assert_eq!(decoded[MAX_IDS - 1], format!("model-{MAX_IDS}"));
        // Decoding a too-long persisted list also caps at MAX_IDS.
        assert_eq!(decode(&encoded).len(), MAX_IDS);
    }
}
