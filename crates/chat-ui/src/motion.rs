//! Platform-independent motion and list projection. All times come from the host frame clock.
pub fn reveal_credit(pending: i32, elapsed_ns: i64, fraction: f64) -> f64 {
    let ms = (elapsed_ns as f64 / 1e6).clamp(0., 100.);
    fraction + (0.06 * ms).max(pending as f64 * -(-ms / 100.).exp_m1())
}
pub fn cooldown_ms(cost: i64) -> i64 {
    (cost.clamp(16, 64) - 16) * 2
}
pub fn follow_step(remaining: f32, elapsed_ns: i64) -> f32 {
    if remaining <= 1. {
        return remaining;
    }
    let ms = (elapsed_ns as f64 / 1e6).clamp(1., 32.);
    (remaining as f64 * -(-ms / 38.).exp_m1()) as f32
}
pub fn thumb_fraction(previous: f32, raw: f32, scrolling: bool, growing: bool) -> f32 {
    let raw = raw.clamp(0., 1.);
    if !previous.is_finite() || previous >= 0.995 {
        raw
    } else if scrolling && !growing {
        previous
    } else {
        (previous + (raw - previous) * 0.2).clamp(0., 1.)
    }
}
pub fn preview(content: &str, limit: usize) -> String {
    let line = content
        .split(['\n', '\r'])
        .map(str::trim)
        .find(|l| !l.is_empty())
        .unwrap_or("");
    line.strip_prefix("```")
        .unwrap_or(line)
        .trim_start_matches(['#', '>', '-', '*'])
        .trim()
        .replace('`', "")
        .trim()
        .chars()
        .take(limit)
        .collect()
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn dynamics() {
        assert_eq!(cooldown_ms(15), 0);
        assert_eq!(cooldown_ms(99), 96);
        assert_eq!(follow_step(0.25, 1000), 0.25);
        assert_eq!(
            follow_step(32., 32_000_000),
            follow_step(32., 1_000_000_000)
        );
        assert_eq!(thumb_fraction(0.4, 0.6, true, false), 0.4);
        assert_eq!(thumb_fraction(f32::NAN, 1.3, true, true), 1.0);
        let first = reveal_credit(2, 8_333_333, 0.);
        assert!(first < 1. && reveal_credit(2, 9_000_000, first) >= 1.);
    }
    #[test]
    fn preview_uses_code_points() {
        assert_eq!(preview("\n  ## `🦀中文`\ntext", 2), "🦀中");
    }
}
