//! P2-6 pricing rules: estimated usage cost in CNY.
//!
//! Prices are DeepSeek's published 2026 rates per million tokens: cache-hit
//! input ¥0.50, cache-miss input ¥2.00, output ¥8.00. This is only an
//! estimate (other providers, price changes or gateway billing differ); the
//! UI must keep saying so.
//!
//! The numbers, clamping and the `cost` formula live here so Android and iOS
//! share one implementation; `Pricing.format` (display text) stays on the
//! platform. The FFI surface is `pricingCost` in `chat-core-ffi::net_policy`.
//!
//! Kotlin reference (removed from `data/Pricing.kt`):
//!
//! ```kotlin
//! val prompt = promptTokens.coerceAtLeast(0)
//! val hit = (cacheHitTokens ?: 0).coerceIn(0, prompt)
//! val miss = prompt - hit
//! return hit / 1_000_000.0 * 0.50 +
//!     miss / 1_000_000.0 * 2.00 +
//!     completionTokens.coerceAtLeast(0) / 1_000_000.0 * 8.00
//! ```
//!
//! `cache_hit_tokens == None` means the server did not report cache fields;
//! every input token is then charged at the cache-miss rate (estimate high
//! rather than pretend to know which part hit).

/// Cache-hit input price per million tokens (CNY).
pub const INPUT_CACHE_HIT_PER_MILLION: f64 = 0.50;
/// Cache-miss input price per million tokens (CNY).
pub const INPUT_CACHE_MISS_PER_MILLION: f64 = 2.00;
/// Output price per million tokens (CNY).
pub const OUTPUT_PER_MILLION: f64 = 8.00;

/// Estimated cost in CNY for one usage report.
///
/// * negative `prompt_tokens` / `completion_tokens` clamp to zero;
/// * `cache_hit_tokens` is clamped to `0..=prompt_tokens`, so a hit count
///   larger than the prompt counts the whole prompt as cache-hit and negative
///   hit counts as no hits;
/// * `None` cache-hit counts every prompt token as cache-miss.
///
/// The operation order mirrors the old Kotlin expression
/// (`hit / 1e6 * rate + miss / 1e6 * rate + completion / 1e6 * rate`) so the
/// double result is bit-for-bit identical for the same inputs.
pub fn cost(prompt_tokens: i32, completion_tokens: i32, cache_hit_tokens: Option<i32>) -> f64 {
    let prompt = prompt_tokens.max(0);
    let hit = cache_hit_tokens.unwrap_or(0).clamp(0, prompt);
    let miss = prompt - hit;
    hit as f64 / 1_000_000.0 * INPUT_CACHE_HIT_PER_MILLION
        + miss as f64 / 1_000_000.0 * INPUT_CACHE_MISS_PER_MILLION
        + completion_tokens.max(0) as f64 / 1_000_000.0 * OUTPUT_PER_MILLION
}

#[cfg(test)]
mod tests {
    use super::*;

    fn assert_close(actual: f64, expected: f64) {
        assert!(
            (actual - expected).abs() < 1e-12,
            "expected {expected}, got {actual}"
        );
    }

    #[test]
    fn published_per_million_rates() {
        // ¥0.50 cache-hit input, ¥2.00 cache-miss input, ¥8.00 output.
        assert_eq!(cost(1_000_000, 0, None), 2.0);
        assert_eq!(cost(1_000_000, 0, Some(1_000_000)), 0.5);
        assert_eq!(cost(1_000_000, 1_000_000, Some(1_000_000)), 8.5);
        assert_eq!(cost(1_000_000, 1_000_000, Some(0)), 10.0);
        // 0.1 + 1.6 is not exactly representable; compare with tolerance.
        assert_close(cost(1_000_000, 0, Some(200_000)), 1.7);
        assert_eq!(cost(2_000_000, 2_000_000, Some(1_500_000)), 17.75);
    }

    #[test]
    fn null_cache_counts_every_prompt_token_as_miss() {
        // Server did not report cache fields: estimate high, never pretend hits.
        assert_eq!(cost(1_000_000, 0, None), cost(1_000_000, 0, Some(0)));
        assert_eq!(cost(1_000_000, 0, None), 2.0);
        assert_eq!(cost(500_000, 0, None), 1.0);
        assert_close(cost(1_000_000, 1_000_000, None), 10.0);
    }

    #[test]
    fn negative_inputs_clamp_to_zero() {
        assert_eq!(cost(0, 0, None), 0.0);
        assert_eq!(cost(-1, 0, None), 0.0);
        assert_eq!(cost(0, -1, None), 0.0);
        assert_eq!(cost(-100, -5, Some(-3)), 0.0);
        // Negative prompt clamps to 0, so a hit value clamps to 0 as well.
        assert_eq!(cost(-100, 1_000_000, Some(999)), 8.0);
        // Negative completion clamps, positive prompt still billed as miss.
        assert_eq!(cost(1_000_000, -1, None), 2.0);
    }

    #[test]
    fn cache_hit_clamps_between_zero_and_prompt() {
        // hit > prompt: the whole prompt is cache-hit, miss is 0.
        assert_eq!(cost(1_000_000, 0, Some(2_500_000)), 0.5);
        assert_eq!(cost(500, 0, Some(999)), 500.0 / 1_000_000.0 * 0.50);
        // negative hit: no cache hits, whole prompt is cache-miss.
        assert_eq!(cost(1_000_000, 0, Some(-5)), 2.0);
        assert_eq!(cost(1_000_000, 0, Some(-5)), cost(1_000_000, 0, Some(0)));
    }

    #[test]
    fn zero_and_tiny_amounts_are_not_rounded_away() {
        assert_eq!(cost(0, 0, Some(0)), 0.0);
        // 1 token each is ¥0.000002 + ¥0.000008 in this model.
        assert_close(cost(1, 1, Some(1)), 0.0000005 + 0.000008);
        assert_close(cost(1, 0, None), 0.000002);
        assert_close(cost(3, 0, None), 0.000006);
        // Tiny costs stay positive (formatting is the platform's job).
        assert!(cost(1, 0, Some(1)) > 0.0);
        assert!(cost(1, 0, Some(0)) > 0.0);
    }

    #[test]
    fn large_values_do_not_overflow_or_saturate() {
        let max = i32::MAX;
        assert_close(
            cost(max, max, Some(max)),
            max as f64 / 1_000_000.0 * 0.50 + max as f64 / 1_000_000.0 * 8.00,
        );
        assert_close(
            cost(max, max, None),
            max as f64 / 1_000_000.0 * 2.00 + max as f64 / 1_000_000.0 * 8.00,
        );
        assert!(cost(max, max, None).is_finite());
        assert!(cost(i32::MIN, i32::MIN, Some(i32::MIN)) == 0.0);
    }

    #[test]
    fn operation_order_matches_old_kotlin_expression_exactly() {
        for (prompt, completion, cache) in [
            (4048, 1001, Some(500)),
            (123_456, 7_890, Some(12_345)),
            (999_999, 1, None),
            (1, 999_999, Some(1)),
            (17, 19, Some(23)),
        ] {
            let expected = {
                let prompt = prompt.max(0);
                let hit = cache.unwrap_or(0).clamp(0, prompt);
                let miss = prompt - hit;
                hit as f64 / 1_000_000.0 * 0.50
                    + miss as f64 / 1_000_000.0 * 2.00
                    + completion.max(0) as f64 / 1_000_000.0 * 8.00
            };
            assert_eq!(cost(prompt, completion, cache), expected);
        }
    }
}
