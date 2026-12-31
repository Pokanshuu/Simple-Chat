//! P2-4: "continue reply" admission rule (formerly `ui/chat/ContinuePolicy.kt`).
//!
//! A reply can be continued only when it is the last visible message on the
//! active path, it is a completed assistant reply with a timeline (the
//! Anthropic-style extension channel), it did not use server tools, and it was
//! either stopped by the user or truncated at `max_tokens`. `stop_reason` is
//! deliberately ignored for all other statuses: content moderation/refusal is
//! the server's concern, not a client-side continuation gate.

/// Server-side stop reason for an output-limit truncation.
pub const STOP_REASON_MAX_TOKENS: &str = "max_tokens";

/// Timeline block kinds that make a reply ineligible for continuation.
const BLOCKING_BLOCK_KINDS: [&str; 3] = ["tool_use", "search_result", "fetch_result"];

/// `role` / `status` are the wire enum names (`ASSISTANT`, `STOPPED`, `DONE`).
/// `timeline_kinds` are the serialized reply-block discriminator values.
pub fn can_continue_reply(
    is_last_on_path: bool,
    role: &str,
    streaming: bool,
    timeline_kinds: &[String],
    status: &str,
    stop_reason: Option<&str>,
) -> bool {
    if !is_last_on_path
        || role != "ASSISTANT"
        || streaming
        || timeline_kinds.is_empty()
        || timeline_kinds
            .iter()
            .any(|kind| BLOCKING_BLOCK_KINDS.contains(&kind.as_str()))
    {
        return false;
    }
    match status {
        "STOPPED" => true,
        "DONE" => stop_reason == Some(STOP_REASON_MAX_TOKENS),
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn kinds(values: &[&str]) -> Vec<String> {
        values.iter().map(|value| value.to_string()).collect()
    }

    #[test]
    fn stopped_last_reply_can_continue() {
        assert!(can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &kinds(&["thinking", "text"]),
            "STOPPED",
            None
        ));
        // `stop_reason` is not an admission criterion for STOPPED replies.
        assert!(can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &kinds(&["text"]),
            "STOPPED",
            Some("refusal")
        ));
    }

    #[test]
    fn only_max_tokens_done_reply_can_continue() {
        assert!(can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &kinds(&["text"]),
            "DONE",
            Some("max_tokens")
        ));
        assert!(!can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &kinds(&["text"]),
            "DONE",
            Some("end_turn")
        ));
        assert!(!can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &kinds(&["text"]),
            "DONE",
            None
        ));
    }

    #[test]
    fn rejection_matrix_matches_the_old_policy() {
        let text = kinds(&["text"]);
        assert!(!can_continue_reply(
            false,
            "ASSISTANT",
            false,
            &text,
            "STOPPED",
            None
        ));
        assert!(!can_continue_reply(
            true,
            "USER",
            false,
            &text,
            "STOPPED",
            None
        ));
        assert!(!can_continue_reply(
            true,
            "ASSISTANT",
            true,
            &text,
            "STREAMING",
            None
        ));
        assert!(!can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &[],
            "STOPPED",
            None
        ));
        assert!(!can_continue_reply(
            true,
            "ASSISTANT",
            false,
            &text,
            "ERROR",
            None
        ));
        for blocking in BLOCKING_BLOCK_KINDS {
            assert!(!can_continue_reply(
                true,
                "ASSISTANT",
                false,
                &kinds(&["text", blocking]),
                "STOPPED",
                None
            ));
        }
    }
}
