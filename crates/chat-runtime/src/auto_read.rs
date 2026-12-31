//! P2-7: auto read-aloud decision for a completed live reply (formerly
//! `ui/chat/AutoReadAloud.kt::autoReadReply`). Playback/lifecycle stays on the
//! host; only the eligibility rule lives here.

use serde_json::Value;

/// Host supplies the candidate messages as
/// `[{id, role, status, content}, ...]`; `role` / `status` are wire enum names.
/// Returns the index of the first message matching the live completed reply.
pub fn auto_read_reply_index(
    event_conversation_id: &str,
    message_id: &str,
    current_conversation_id: Option<&str>,
    enabled: bool,
    available: bool,
    messages_json: &str,
) -> Option<u32> {
    if !enabled || !available || current_conversation_id != Some(event_conversation_id) {
        return None;
    }
    let Ok(Value::Array(messages)) = serde_json::from_str::<Value>(messages_json) else {
        return None;
    };
    messages.iter().enumerate().find_map(|(index, message)| {
        let id_matches = message.get("id").and_then(Value::as_str) == Some(message_id);
        let role_matches = message.get("role").and_then(Value::as_str) == Some("ASSISTANT");
        let status_matches = message.get("status").and_then(Value::as_str) == Some("DONE");
        let has_content = message
            .get("content")
            .and_then(Value::as_str)
            .is_some_and(|content| !content.trim().is_empty());
        (id_matches && role_matches && status_matches && has_content)
            .then_some(u32::try_from(index).unwrap_or(u32::MAX))
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn messages(overrides: &str) -> String {
        format!(
            r#"[{{"id":"u","role":"USER","status":"DONE","content":"question"}},{overrides}]"#
        )
    }

    fn reply(role: &str, status: &str, content: &str) -> String {
        format!(
            r#"{{"id":"a","role":"{role}","status":"{status}","content":"{content}"}}"#
        )
    }

    #[test]
    fn reads_only_the_current_completed_reply() {
        let good = messages(&reply("ASSISTANT", "DONE", "new reply"));
        assert_eq!(auto_read_reply_index("c", "a", Some("c"), true, true, &good), Some(1));
        assert_eq!(auto_read_reply_index("c", "a", Some("other"), true, true, &good), None);
        assert_eq!(auto_read_reply_index("c", "a", None, true, true, &good), None);
        assert_eq!(auto_read_reply_index("c", "a", Some("c"), false, true, &good), None);
        assert_eq!(auto_read_reply_index("c", "a", Some("c"), true, false, &good), None);
    }

    #[test]
    fn rejects_non_reply_roles_statuses_and_blank_content() {
        for bad in [
            reply("USER", "DONE", "new reply"),
            reply("ASSISTANT", "STREAMING", "new reply"),
            reply("ASSISTANT", "STOPPED", "new reply"),
            reply("ASSISTANT", "ERROR", "new reply"),
            reply("ASSISTANT", "DONE", " "),
            reply("ASSISTANT", "DONE", ""),
        ] {
            let payload = messages(&bad);
            assert_eq!(
                auto_read_reply_index("c", "a", Some("c"), true, true, &payload),
                None,
                "should reject: {bad}"
            );
        }
        // Another message id is not the completed live reply.
        let payload = messages(&reply("ASSISTANT", "DONE", "new reply"));
        assert_eq!(auto_read_reply_index("c", "other", Some("c"), true, true, &payload), None);
        assert_eq!(auto_read_reply_index("c", "a", Some("c"), true, true, "not json"), None);
    }

    #[test]
    fn returns_the_first_matching_index_when_ids_repeat() {
        let payload = format!(
            "[{},{}]",
            reply("USER", "DONE", "first"),
            reply("ASSISTANT", "DONE", "second")
        );
        assert_eq!(auto_read_reply_index("c", "a", Some("c"), true, true, &payload), Some(1));
    }
}
