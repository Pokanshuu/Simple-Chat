//! Time-context tail-note business migrated from data/TimeContext.kt.
//!
//! Kotlin still resolves the device clock + IANA zone into localized pieces
//! (yyyy-MM-dd date, CJK/English weekday, HH:mm, zone id, UTC offset, session
//! start date). Rust owns:
//! - trustworthiness (non-zero, not more than 5 min in the future);
//! - relative span labels with all boundaries (<1m just now, <55m minutes,
//!   <24h hours, <48h fixed 1 day, <30d days, <365d months, else years;
//!   negative → None);
//! - full note assembly (head, optional last-message/session-span clauses,
//!   Chinese/English punctuation, authority line);
//! - the date-only fallback instruction.
//! This keeps the time math testable and off the Compose/date-formatting layer.

pub const CLOCK_TOLERANCE_MS: i64 = 5 * 60_000;
pub const MIN_CONVERSATION_SPAN_MS: i64 = 2 * 24 * 60 * 60_000;
const MINUTE: i64 = 60_000;
const HOUR: i64 = 60 * MINUTE;
const DAY: i64 = 24 * HOUR;
const MONTH: i64 = 30 * DAY;
const YEAR: i64 = 365 * DAY;

pub fn is_trustworthy(millis: i64, now_millis: i64) -> bool {
    millis > 0 && millis <= now_millis.saturating_add(CLOCK_TOLERANCE_MS)
}

fn span(n: i64, zh_unit: &str, en_unit: &str, cjk: bool) -> String {
    if cjk {
        format!("约 {n} {zh_unit}")
    } else if n == 1 {
        format!("about {n} {en_unit}")
    } else {
        format!("about {n} {en_unit}s")
    }
}

pub fn span_label(delta_millis: i64, cjk: bool) -> Option<String> {
    if delta_millis < 0 {
        return None;
    }
    if delta_millis < MINUTE {
        return Some(if cjk { "刚刚".to_string() } else { "just now".to_string() });
    }
    let value = |unit: i64| (delta_millis + unit / 2) / unit;
    Some(if delta_millis < 55 * MINUTE {
        span(value(MINUTE), "分钟", "minute", cjk)
    } else if delta_millis < DAY {
        span(value(HOUR), "小时", "hour", cjk)
    } else if delta_millis < 2 * DAY {
        if cjk { "约 1 天".to_string() } else { "about 1 day".to_string() }
    } else if delta_millis < MONTH {
        span(value(DAY), "天", "day", cjk)
    } else if delta_millis < YEAR {
        span(value(MONTH), "个月", "month", cjk)
    } else {
        span(value(YEAR), "年", "year", cjk)
    })
}

pub struct NotePieces<'a> {
    pub cjk: bool,
    pub now_millis: i64,
    pub last_message_at_millis: i64,
    pub conversation_start_millis: i64,
    pub date: &'a str,
    pub weekday_cjk: &'a str,
    pub weekday_en: &'a str,
    pub time_hhmm: &'a str,
    pub zone_id: &'a str,
    pub offset_label: &'a str,
    pub start_date: &'a str,
    pub include_date: bool,
    pub include_weekday: bool,
}

pub fn build_note(p: &NotePieces<'_>) -> String {
    let head = if p.cjk {
        let mut h = String::from("[时间上下文] ");
        if p.include_date {
            h.push_str(p.date);
            h.push(' ');
        } else {
            h.push_str("现在 ");
        }
        if p.include_weekday {
            h.push_str(p.weekday_cjk);
            h.push(' ');
        }
        h.push_str(p.time_hhmm);
        h.push('（');
        h.push_str(p.zone_id);
        h.push('，');
        h.push_str(p.offset_label);
        h.push('）');
        h
    } else {
        let mut h = String::from("[Time context] ");
        if p.include_date {
            h.push_str(p.date);
            h.push(' ');
        } else {
            h.push_str("now ");
        }
        if p.include_weekday {
            h.push_str(p.weekday_en);
            h.push(' ');
        }
        h.push_str(p.time_hhmm);
        h.push_str(" (");
        h.push_str(p.zone_id);
        h.push_str(", ");
        h.push_str(p.offset_label);
        h.push(')');
        h
    };

    let mut clauses: Vec<String> = Vec::new();
    if is_trustworthy(p.last_message_at_millis, p.now_millis) {
        if let Some(label) = span_label(p.now_millis - p.last_message_at_millis, p.cjk) {
            if !label.is_empty() {
                if p.cjk {
                    clauses.push(if label == "刚刚" {
                        "距上一条消息不到 1 分钟".to_string()
                    } else {
                        format!("距上一条消息{label}")
                    });
                } else {
                    clauses.push(if label == "just now" {
                        "less than a minute since the previous message".to_string()
                    } else {
                        format!("{label} since the previous message")
                    });
                }
            }
        }
    }
    if is_trustworthy(p.conversation_start_millis, p.now_millis) {
        let span_ms = p.now_millis - p.conversation_start_millis;
        if span_ms >= MIN_CONVERSATION_SPAN_MS {
            let span_text = span_label(span_ms, p.cjk).unwrap_or_default();
            clauses.push(if p.cjk {
                format!("本会话开始于 {}（{span_text}前）", p.start_date)
            } else {
                format!("this conversation started on {} ({span_text} ago)", p.start_date)
            });
        }
    }

    let body = if clauses.is_empty() {
        head
    } else {
        let joined = clauses.join(if p.cjk { "；" } else { "; " });
        if p.cjk {
            format!("{head}；\n{joined}。")
        } else {
            format!("{head};\n{joined}.")
        }
    };
    let authority = if p.cjk {
        "以上时间由设备时钟生成，优先于对话中其他时间说法。"
    } else {
        "Generated from the device clock; it takes precedence over other times mentioned in the conversation."
    };
    format!("{body}\n{authority}")
}

pub fn date_instruction(date: &str) -> String {
    format!(
        "The local date for interpreting relative dates in this turn is {date}. Preserve explicit dates from the active conversation."
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn span_labels_cover_all_boundaries_and_negative() {
        assert_eq!(span_label(-1, true), None);
        assert_eq!(span_label(0, true).as_deref(), Some("刚刚"));
        assert_eq!(span_label(59_999, false).as_deref(), Some("just now"));
        assert_eq!(span_label(60_000, true).as_deref(), Some("约 1 分钟"));
        assert_eq!(span_label(60_000, false).as_deref(), Some("about 1 minute"));
        assert_eq!(span_label(90_000, true).as_deref(), Some("约 2 分钟"));
        assert_eq!(span_label(54 * MINUTE, true).as_deref(), Some("约 54 分钟"));
        assert_eq!(span_label(55 * MINUTE, true).as_deref(), Some("约 1 小时"));
        assert_eq!(span_label(90 * MINUTE, false).as_deref(), Some("about 2 hours"));
        assert_eq!(span_label(23 * HOUR, true).as_deref(), Some("约 23 小时"));
        assert_eq!(span_label(24 * HOUR, true).as_deref(), Some("约 1 天"));
        assert_eq!(span_label(47 * HOUR, true).as_deref(), Some("约 1 天"));
        assert_eq!(span_label(48 * HOUR, true).as_deref(), Some("约 2 天"));
        assert_eq!(span_label(30 * DAY, true).as_deref(), Some("约 1 个月"));
        assert_eq!(span_label(365 * DAY, true).as_deref(), Some("约 1 年"));
        assert_eq!(span_label(730 * DAY, false).as_deref(), Some("about 2 years"));
    }

    #[test]
    fn trustworthiness_boundaries() {
        let now = 1_000_000_000i64;
        assert!(!is_trustworthy(0, now));
        assert!(!is_trustworthy(-5, now));
        assert!(is_trustworthy(now, now));
        assert!(is_trustworthy(now + 5 * MINUTE, now));
        assert!(!is_trustworthy(now + 5 * MINUTE + 1, now));
        assert!(!is_trustworthy(now + 1, 0));
        assert!(is_trustworthy(1, now));
    }

    fn pieces<'a>(cjk: bool, now: i64, last: i64, start: i64, start_date: &'a str, include_date: bool) -> NotePieces<'a> {
        NotePieces {
            cjk,
            now_millis: now,
            last_message_at_millis: last,
            conversation_start_millis: start,
            date: "2026-11-14",
            weekday_cjk: "星期六",
            weekday_en: "Saturday",
            time_hhmm: "12:30",
            zone_id: "Asia/Shanghai",
            offset_label: "UTC+08:00",
            start_date,
            include_date,
            include_weekday: true,
        }
    }

    #[test]
    fn chinese_full_note_with_clauses_and_untrustworthy_omission() {
        let now = 1_000_000_000_000i64;
        let note = build_note(&pieces(true, now, now - 3 * MINUTE, now - 8 * DAY, "2026-11-06", true));
        assert!(note.starts_with("[时间上下文] 2026-11-14 星期六 12:30（Asia/Shanghai，UTC+08:00）；\n"));
        assert!(note.contains("距上一条消息约 3 分钟；本会话开始于 2026-11-06（约 8 天前）。"));
        assert!(note.ends_with("以上时间由设备时钟生成，优先于对话中其他时间说法。"));
        // Untrustworthy last/start → omitted entirely, not "unknown".
        let bare = build_note(&pieces(true, now, now + 6 * MINUTE, 0, "2026-11-06", true));
        assert!(!bare.contains("距上一条"));
        assert!(!bare.contains("本会话"));
        assert!(!bare.contains("未知"));
        assert_eq!(bare, "[时间上下文] 2026-11-14 星期六 12:30（Asia/Shanghai，UTC+08:00）\n以上时间由设备时钟生成，优先于对话中其他时间说法。");
        // Session younger than 2 days gets no span clause.
        let young = build_note(&pieces(true, now, 0, now - 47 * HOUR, "2026-11-12", true));
        assert!(!young.contains("本会话"));
        // Just-now wording.
        let just = build_note(&pieces(true, now, now - 30_000, 0, "", true));
        assert!(just.contains("距上一条消息不到 1 分钟"));
    }

    #[test]
    fn english_note_and_include_flags() {
        let now = 1_000_000_000_000i64;
        let note = build_note(&pieces(false, now, now - 90 * MINUTE, now - 3 * DAY, "2026-11-11", true));
        assert!(note.starts_with("[Time context] 2026-11-14 Saturday 12:30 (Asia/Shanghai, UTC+08:00);\n"));
        assert!(note.contains("about 2 hours since the previous message; this conversation started on 2026-11-11 (about 3 days ago)."));
        assert!(note.ends_with("Generated from the device clock; it takes precedence over other times mentioned in the conversation."));
        let just = build_note(&pieces(false, now, now - 30_000, 0, "", true));
        assert!(just.contains("less than a minute since the previous message"));
        // includeDate=false keeps the "now" wording; weekday still follows its flag.
        let mut p = pieces(true, now, 0, 0, "", false);
        p.include_weekday = false;
        let no_date = build_note(&p);
        assert!(no_date.starts_with("[时间上下文] 现在 12:30（Asia/Shanghai，UTC+08:00）"));
        let mut en = pieces(false, now, 0, 0, "", false);
        en.include_weekday = false;
        assert!(build_note(&en).starts_with("[Time context] now 12:30 (Asia/Shanghai, UTC+08:00)"));
    }

    #[test]
    fn date_instruction_is_stable() {
        assert_eq!(
            date_instruction("2026-11-14"),
            "The local date for interpreting relative dates in this turn is 2026-11-14. Preserve explicit dates from the active conversation."
        );
    }
}
