//! P1-2a CORE-R UniFFI surface.
//!
//! These functions replace the former hand-written JNI entry points for the
//! reply/request-assembly rules. The rules themselves are pure and live in
//! `chat-runtime`; this module only widens the arguments and results into
//! UniFFI types. Time and locale pieces are always supplied by the host.
//!
//! Typing boundary:
//! - primitives, optionals, and the attachment / generated-image / time-context
//!   records are exposed as UniFFI records and typed arguments;
//! - the large request/response dialects (`anthropic_*`, `request_ordering`,
//!   `tool_policy`, `tool_context`, `reply_timeline`, `image_intent`,
//!   `title_plan`, and the reply-timeline JSON carried through
//!   `message_editing`) keep their existing JSON wire shapes. Those are
//!   persisted blobs / request payloads assembled once per turn, not the hot
//!   streaming path. `ConversationRuntime` and `ReplyAccumulatorCore` carry the
//!   typed streaming path.

use chat_runtime::{
    anthropic_content, anthropic_request, anthropic_sampling, anthropic_turns, attachment_tokens,
    conversation_title, conversation_title_plan, generated_image_reference, image_intent,
    latest_reminder, message_editing, reply_timeline, request_ordering, time_context, tool_context,
    tool_policy, user_content,
};

/// Attachment token-estimation input (mirror of
/// `chat_runtime::attachment_tokens::AttachmentTokenInput`).
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct AttachmentTokenInput {
    pub kind: String,
    pub name: String,
    pub mime: String,
    pub data: String,
    pub file_id: Option<String>,
    pub file_endpoint: Option<String>,
    pub file_account: Option<String>,
    pub remote_image: bool,
    pub original_text_chars: i32,
    pub original_bytes: i64,
}

impl From<AttachmentTokenInput> for attachment_tokens::AttachmentTokenInput {
    fn from(value: AttachmentTokenInput) -> Self {
        Self {
            kind: value.kind,
            name: value.name,
            mime: value.mime,
            data: value.data,
            file_id: value.file_id,
            file_endpoint: value.file_endpoint,
            file_account: value.file_account,
            remote_image: value.remote_image,
            original_text_chars: value.original_text_chars,
            original_bytes: value.original_bytes,
        }
    }
}

impl From<attachment_tokens::AttachmentTokenSummaryData> for AttachmentTokenSummary {
    fn from(value: attachment_tokens::AttachmentTokenSummaryData) -> Self {
        Self {
            tokens: value.tokens,
            unknown_count: value.unknown_count,
        }
    }
}

/// Token estimate for a set of attachments, plus the count whose byte size
/// cannot be converted reliably.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct AttachmentTokenSummary {
    pub tokens: i32,
    pub unknown_count: i32,
}

/// One active-path row reference used by the generated-image look-back rule.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PathMessageRef {
    pub id: String,
    pub role: String,
    pub status: String,
    pub image_generation: bool,
    pub has_image: bool,
}

impl From<PathMessageRef> for generated_image_reference::PathMessageRef {
    fn from(value: PathMessageRef) -> Self {
        Self {
            id: value.id,
            role: value.role,
            status: value.status,
            image_generation: value.image_generation,
            has_image: value.has_image,
        }
    }
}

/// Localized time pieces resolved by the host (clock, IANA zone, language).
/// Mirrors `chat_runtime::time_context::NotePieces` with owned strings.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TimeContextNotePieces {
    pub cjk: bool,
    pub now_millis: i64,
    pub last_message_at_millis: i64,
    pub conversation_start_millis: i64,
    pub date: String,
    pub weekday_cjk: String,
    pub weekday_en: String,
    pub time_hhmm: String,
    pub zone_id: String,
    pub offset_label: String,
    pub start_date: String,
    pub include_date: bool,
    pub include_weekday: bool,
}

// ---------------------------------------------------------------------------
// Anthropic request assembly (JSON request/response dialect, once per turn).
// ---------------------------------------------------------------------------

/// Anthropic turn sanitisation/grouping plan (`chat_runtime::anthropic_turns`).
#[uniffi::export]
pub fn anthropic_turns_plan(request_json: String) -> Option<String> {
    anthropic_turns::plan(&request_json)
}

/// Anthropic content-block construction plan (`chat_runtime::anthropic_content`).
#[uniffi::export]
pub fn anthropic_content_plan(request_json: String) -> Option<String> {
    anthropic_content::plan(&request_json)
}

/// Anthropic sampling-budget plan (`chat_runtime::anthropic_sampling`).
#[uniffi::export]
pub fn anthropic_sampling_plan(request_json: String) -> Option<String> {
    anthropic_sampling::plan(&request_json)
}

/// Full Anthropic request assembly plan (`chat_runtime::anthropic_request`).
#[uniffi::export]
pub fn anthropic_request_plan(request_json: String) -> Option<String> {
    anthropic_request::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Request ordering and tool budget accounting.
// ---------------------------------------------------------------------------

/// Which active-path messages are sent / which compaction applies.
#[uniffi::export]
pub fn request_ordering_plan(request_json: String) -> Option<String> {
    request_ordering::plan(&request_json)
}

/// Runtime tool gate + live tool-history token accounting.
#[uniffi::export]
pub fn tool_policy_plan(request_json: String) -> Option<String> {
    tool_policy::plan(&request_json)
}

/// Next-turn tool declaration/instruction token accounting.
#[uniffi::export]
pub fn tool_context_plan(request_json: String) -> Option<String> {
    tool_context::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Reply timeline view.
// ---------------------------------------------------------------------------

/// Derive timeline steps, answer markdown and sources from reply blocks.
#[uniffi::export]
pub fn reply_timeline_plan(request_json: String) -> Option<String> {
    reply_timeline::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Image intent.
// ---------------------------------------------------------------------------

/// Classify image-generation intent and tool exposure.
#[uniffi::export]
pub fn image_intent_plan(request_json: String) -> Option<String> {
    image_intent::plan(&request_json)
}

// ---------------------------------------------------------------------------
// Message editing (reply blocks cross as the persisted timeline JSON dialect).
// ---------------------------------------------------------------------------

/// Append the inherited-thinking suffix once.
#[uniffi::export]
pub fn message_mark_inherited_thinking(text: String) -> String {
    message_editing::mark_inherited_thinking(&text)
}

/// Initial value of the "thinking" field in the edit dialog; `None` when the
/// reply has no editable reasoning.
#[uniffi::export]
pub fn message_editable_reasoning(reasoning: String, timeline_json: String) -> Option<String> {
    let timeline = message_editing::decode_timeline_json(&timeline_json)?;
    let reasoning = if reasoning.trim().is_empty() {
        None
    } else {
        Some(reasoning.as_str())
    };
    message_editing::editable_reasoning_of(reasoning, &timeline)
}

/// Read-only inherited thinking blocks taken from an original assistant reply.
/// Returns the reply-blocks JSON, or `None` when the timeline cannot be parsed.
#[uniffi::export]
pub fn message_inherited_thinking(
    assistant: bool,
    timeline_json: String,
    reasoning: String,
    reasoning_seconds: i64,
) -> Option<String> {
    let timeline = message_editing::decode_timeline_json(&timeline_json)?;
    let reasoning = if reasoning.trim().is_empty() {
        None
    } else {
        Some(reasoning.as_str())
    };
    let seconds = if reasoning_seconds > 0 {
        Some(reasoning_seconds)
    } else {
        None
    };
    let blocks = message_editing::inherited_thinking_from(assistant, &timeline, reasoning, seconds);
    message_editing::encode_timeline_json(&blocks)
}

/// Inherited thinking blocks for "edit and continue", honoring edited reasoning.
#[uniffi::export]
pub fn message_inherited_thinking_for_edit(
    assistant: bool,
    timeline_json: String,
    reasoning: String,
    reasoning_seconds: i64,
    has_edited_reasoning: bool,
    edited_reasoning: String,
) -> Option<String> {
    let timeline = message_editing::decode_timeline_json(&timeline_json)?;
    let reasoning = if reasoning.trim().is_empty() {
        None
    } else {
        Some(reasoning.as_str())
    };
    let edited = if has_edited_reasoning {
        Some(edited_reasoning.as_str())
    } else {
        None
    };
    let seconds = if reasoning_seconds > 0 {
        Some(reasoning_seconds)
    } else {
        None
    };
    let blocks = message_editing::inherited_thinking_for_edit(
        assistant,
        &timeline,
        reasoning,
        seconds,
        edited,
    );
    message_editing::encode_timeline_json(&blocks)
}

/// Rewrite the thinking blocks of a timeline with the edited reasoning.
#[uniffi::export]
pub fn message_rewrite_timeline_reasoning(
    timeline_json: String,
    reasoning: String,
) -> Option<String> {
    let timeline = message_editing::decode_timeline_json(&timeline_json)?;
    let reasoning = if reasoning.trim().is_empty() {
        None
    } else {
        Some(reasoning.as_str())
    };
    let out = message_editing::rewrite_timeline_reasoning(&timeline, reasoning);
    message_editing::encode_timeline_json(&out)
}

/// Rewrite the answer text blocks of a timeline with the edited text.
#[uniffi::export]
pub fn message_rewrite_timeline_text(timeline_json: String, text: String) -> Option<String> {
    let timeline = message_editing::decode_timeline_json(&timeline_json)?;
    let out = message_editing::rewrite_timeline_text(&timeline, &text);
    message_editing::encode_timeline_json(&out)
}

// ---------------------------------------------------------------------------
// Attachment token accounting, outgoing eligibility and user-content assembly.
// ---------------------------------------------------------------------------

/// Estimate tokens for attachments; unknown binary sizes are counted, not
/// guessed.
#[uniffi::export]
pub fn attachment_token_summary(attachments: Vec<AttachmentTokenInput>) -> AttachmentTokenSummary {
    let inputs: Vec<_> = attachments.into_iter().map(Into::into).collect();
    attachment_tokens::attachment_token_summary(&inputs).into()
}

/// Whether an outgoing message has non-blank content, a file id, or inline
/// text/image data.
#[uniffi::export]
pub fn message_is_sendable_outgoing(
    content: String,
    attachments: Vec<AttachmentTokenInput>,
) -> bool {
    let inputs: Vec<_> = attachments.into_iter().map(Into::into).collect();
    attachment_tokens::is_sendable_outgoing(&content, &inputs)
}

/// OpenAI-compatible `user` content JSON (string or image/text block array).
/// The result is the JSON wire value consumed by the Kotlin `JsonElement`
/// mapper; this is one of the JSON-blob exceptions in the P1-2 typing rule.
#[uniffi::export]
pub fn user_content_json(text: String, attachments: Vec<AttachmentTokenInput>) -> String {
    let inputs: Vec<_> = attachments.into_iter().map(Into::into).collect();
    user_content::user_content_json(&text, &inputs)
}

// ---------------------------------------------------------------------------
// Generated-image reference rules.
// ---------------------------------------------------------------------------

/// Look back from the latest user turn for a generated image; explicit
/// references may look back six messages, otherwise one.
#[uniffi::export]
pub fn generated_image_recent_id(
    path: Vec<PathMessageRef>,
    latest_user_id: String,
    explicit_reference: bool,
) -> Option<String> {
    let path: Vec<_> = path.into_iter().map(Into::into).collect();
    generated_image_reference::recent_generated_image_id(&path, &latest_user_id, explicit_reference)
}

/// Only the latest user turn without an image attachment gets the visual
/// follow-up attachment.
#[uniffi::export]
pub fn message_should_attach_visual_follow_up(
    role_user: bool,
    id: String,
    has_latest_user: bool,
    latest_user_id: String,
    has_image_attachment: bool,
    has_image: bool,
) -> bool {
    generated_image_reference::should_attach_visual_follow_up(
        role_user,
        &id,
        has_latest_user,
        &latest_user_id,
        has_image_attachment,
        has_image,
    )
}

/// Stable head-context explanation for a generated image reference.
#[uniffi::export]
pub fn generated_image_head_context(mentions_generated_image: bool) -> String {
    generated_image_reference::head_context_for_generated_image(mentions_generated_image)
}

// ---------------------------------------------------------------------------
// Conversation title.
// ---------------------------------------------------------------------------

/// Fallback title derived from the first user message.
#[uniffi::export]
pub fn title_derived(first_user_message: String, fallback: String) -> String {
    conversation_title::derived_title(&first_user_message, &fallback)
}

/// Clean a model-generated title; `None` when nothing usable remains.
#[uniffi::export]
pub fn title_clean_generated(raw: String) -> Option<String> {
    conversation_title::clean_generated_title(&raw)
}

/// Whether a title is still one of the localized fallbacks.
#[uniffi::export]
pub fn title_is_auto(title: String) -> bool {
    conversation_title::is_auto_title(&title)
}

/// Local title generation / server inline-title request plan (JSON request and
/// response dialect; the `action` is `skip`, `mark` or `generate`).
#[uniffi::export]
pub fn title_plan(request_json: String) -> Option<String> {
    conversation_title_plan::plan(&request_json)
}

/// P2-10: normalize a newly created conversation's title/system prompt.
///
/// `title` is trimmed and falls back to the host-localized `default_title` when
/// blank; `system_prompt` is trimmed, with blank becoming `None`. Returns JSON
/// `{"title": "...", "systemPrompt": "..." | null}`.
#[uniffi::export]
pub fn conversation_create_plan(
    title: String,
    default_title: String,
    system_prompt: Option<String>,
) -> String {
    conversation_title::create_plan_json(&title, &default_title, system_prompt.as_deref())
}

// ---------------------------------------------------------------------------
// Latest reminder (time/location reminder string).
// ---------------------------------------------------------------------------

/// Normalize a free-text region so it cannot add comma-separated fields.
#[uniffi::export]
pub fn latest_reminder_normalize_region(raw: String) -> String {
    latest_reminder::normalize_region(&raw)
}

/// Build the `date,weekday,region,platform,language` reminder string.
#[uniffi::export]
pub fn latest_reminder_format(
    date: String,
    weekday: String,
    region: String,
    platform: String,
    language_label: String,
) -> String {
    latest_reminder::format_latest_reminder(&date, &weekday, &region, &platform, &language_label)
}

// ---------------------------------------------------------------------------
// Time context.
// ---------------------------------------------------------------------------

/// Whether a timestamp is usable: non-zero and not more than five minutes in
/// the future.
#[uniffi::export]
pub fn time_context_is_trustworthy(millis: i64, now_millis: i64) -> bool {
    time_context::is_trustworthy(millis, now_millis)
}

/// Relative time span label; negative deltas return `None`.
#[uniffi::export]
pub fn time_context_span_label(delta_millis: i64, cjk: bool) -> Option<String> {
    time_context::span_label(delta_millis, cjk)
}

/// Assemble the full time-context tail note from host-resolved pieces.
#[uniffi::export]
pub fn time_context_build_note(pieces: TimeContextNotePieces) -> String {
    let note = time_context::NotePieces {
        cjk: pieces.cjk,
        now_millis: pieces.now_millis,
        last_message_at_millis: pieces.last_message_at_millis,
        conversation_start_millis: pieces.conversation_start_millis,
        date: &pieces.date,
        weekday_cjk: &pieces.weekday_cjk,
        weekday_en: &pieces.weekday_en,
        time_hhmm: &pieces.time_hhmm,
        zone_id: &pieces.zone_id,
        offset_label: &pieces.offset_label,
        start_date: &pieces.start_date,
        include_date: pieces.include_date,
        include_weekday: pieces.include_weekday,
    };
    time_context::build_note(&note)
}

/// Date-only fallback instruction used when the clock is untrusted or time
/// awareness is disabled.
#[uniffi::export]
pub fn time_context_date_instruction(date: String) -> String {
    time_context::date_instruction(&date)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_attachment_surface_matches_core_rules() {
        let image = AttachmentTokenInput {
            kind: "IMAGE".into(),
            name: "shot.png".into(),
            mime: "image/jpeg".into(),
            data: "AAAA".into(),
            ..Default::default()
        };
        let summary = attachment_token_summary(vec![image.clone()]);
        assert_eq!(summary.tokens, 1024);
        assert_eq!(summary.unknown_count, 0);
        assert!(!message_is_sendable_outgoing("  ".into(), vec![]));
        assert!(message_is_sendable_outgoing("hi".into(), vec![]));
        assert!(message_is_sendable_outgoing("".into(), vec![image]));
        assert_eq!(
            user_content_json("hello".into(), vec![]),
            "\"hello\""
        );
    }

    #[test]
    fn typed_generated_image_surface_tracks_lookback() {
        let msg = |id: &str, role: &str, status: &str, generation: bool, image: bool| PathMessageRef {
            id: id.into(),
            role: role.into(),
            status: status.into(),
            image_generation: generation,
            has_image: image,
        };
        let path = vec![
            msg("generated", "ASSISTANT", "DONE", true, true),
            msg("answer", "ASSISTANT", "DONE", false, false),
            msg("edit", "USER", "DONE", false, false),
        ];
        assert_eq!(
            generated_image_recent_id(path.clone(), "edit".into(), true).as_deref(),
            Some("generated")
        );
        assert_eq!(generated_image_recent_id(path, "edit".into(), false), None);
        assert!(message_should_attach_visual_follow_up(
            true, "u1".into(), true, "u1".into(), false, true
        ));
        assert!(!message_should_attach_visual_follow_up(
            true, "u1".into(), true, "u1".into(), true, true
        ));
        assert!(generated_image_head_context(false).is_empty());
        assert!(generated_image_head_context(true).starts_with("The user refers"));
    }

    #[test]
    fn typed_title_and_time_context_surface() {
        assert_eq!(title_derived("  第一行  \n第二行".into(), "新对话".into()), "第一行");
        assert_eq!(title_clean_generated("标题：灯塔。".into()).as_deref(), Some("灯塔"));
        assert_eq!(title_clean_generated("《》".into()), None);
        assert!(title_is_auto("新对话".into()));
        assert!(!title_is_auto("灯塔".into()));
        assert!(time_context_is_trustworthy(1_000, 1_000));
        assert!(!time_context_is_trustworthy(0, 1_000));
        assert_eq!(time_context_span_label(-1, true), None);
        assert_eq!(
            time_context_span_label(3 * 60_000, true).as_deref(),
            Some("约 3 分钟")
        );
        let pieces = TimeContextNotePieces {
            cjk: true,
            now_millis: 1_000,
            last_message_at_millis: -1,
            conversation_start_millis: -1,
            date: "2026-12-30".into(),
            weekday_cjk: "星期三".into(),
            weekday_en: "Wednesday".into(),
            time_hhmm: "10:00".into(),
            zone_id: "Asia/Shanghai".into(),
            offset_label: "UTC+08:00".into(),
            start_date: "".into(),
            include_date: true,
            include_weekday: true,
        };
        let note = time_context_build_note(pieces);
        assert!(note.starts_with("[时间上下文] 2026-12-30 星期三 10:00"));
        assert!(time_context_date_instruction("2026-12-30".into()).contains("2026-12-30"));
    }

    #[test]
    fn latest_reminder_and_message_editing_surface() {
        assert_eq!(latest_reminder_normalize_region("杭州, 浙江\n".into()), "杭州 浙江");
        assert_eq!(
            latest_reminder_format(
                "2026-11-14".into(),
                "星期六".into(),
                "杭州".into(),
                "App".into(),
                "中文".into(),
            ),
            "2026-11-14,星期六,杭州,App,中文"
        );
        assert_eq!(
            message_mark_inherited_thinking("思考".into()),
            "思考（此思维沿用修改前回复）"
        );
        let timeline = r#"[{"type":"text","text":"old"}]"#;
        let rewritten = message_rewrite_timeline_text(timeline.into(), "new".into()).unwrap();
        assert!(rewritten.contains("\"new\""));
        assert!(message_rewrite_timeline_text("not json".into(), "new".into()).is_none());
    }

    #[test]
    fn json_plan_surface_remains_reachable() {
        let request = r#"{"op":"userParam","includeAttachments":true,"content":"hi","attachments":[]}"#;
        let raw = anthropic_content_plan(request.into()).expect("content plan");
        assert!(raw.contains("\"content\""));
        assert_eq!(title_plan(r#"{"op":"unknown"}"#.into()), None);
        assert_eq!(reply_timeline_plan(r#"{"op":"build","blocks":[],"streaming":false}"#.into()).is_some(), true);
    }
}
