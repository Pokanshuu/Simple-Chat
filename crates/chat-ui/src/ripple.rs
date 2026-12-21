//! Bounded touch feedback. The renderer clips the circle to the host shape;
//! there is no hit testing, platform clock or callback in this layer.
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct RippleSpec {
    pub expand_ms: u32,
    pub attack_ms: u32,
    pub fade_ms: u32,
    pub alpha: f32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Phase {
    Held,
    Released { at_ms: f32 },
    Cancelled,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RippleFrame {
    pub center: [f32; 2],
    pub radius: f32,
    pub alpha: f32,
    pub request_frame: bool,
}

impl RippleSpec {
    pub const SIMPLE: Self = Self {
        expand_ms: 260,
        attack_ms: 75,
        fade_ms: 150,
        alpha: 0.10,
    };

    /// `age_ms` is elapsed animation time, already adjusted for the host's
    /// motion scale. A quick release must remain visible even when press and
    /// release arrive in one frame. A cancelled scroll must not flash.
    pub fn sample(
        self,
        size: [f32; 2],
        origin: [f32; 2],
        age_ms: f32,
        phase: Phase,
    ) -> Option<RippleFrame> {
        if size.iter().any(|n| !n.is_finite() || *n <= 0.) || !age_ms.is_finite() {
            return None;
        }
        let age = age_ms.max(0.);
        let expand = self.expand_ms.max(1) as f32;
        let attack = self.attack_ms.max(1) as f32;
        let (opacity, request_frame) = match phase {
            Phase::Cancelled => return None,
            Phase::Held => ((age / attack).min(1.), age < expand.max(attack)),
            Phase::Released { at_ms } => {
                let fade = self.fade_ms.max(1) as f32;
                let since = (age - at_ms.max(expand)).max(0.);
                if since >= fade {
                    return None;
                }
                (1. - since / fade, true)
            }
        };
        let mut center = [0.; 2];
        let mut far = [0.; 2];
        for i in 0..2 {
            center[i] = if origin[i].is_finite() {
                origin[i].clamp(0., size[i])
            } else {
                size[i] * 0.5
            };
            far[i] = center[i].max(size[i] - center[i]);
        }
        let fraction = 1. - (1. - (age / expand).min(1.)).powi(3);
        let initial = size[0].min(size[1]) * 0.15;
        Some(RippleFrame {
            center,
            radius: initial + (far[0].hypot(far[1]) - initial) * fraction,
            alpha: self.alpha.clamp(0., 1.) * opacity,
            request_frame,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{Phase::*, RippleSpec};
    const R: RippleSpec = RippleSpec::SIMPLE;
    #[test]
    fn touches_start_off_center_and_reach_far_corner() {
        let wave = |age| R.sample([800., 100.], [10., 50.], age, Held).unwrap();
        assert_eq!(wave(10.).center, [10., 50.]);
        assert!(wave(30.).radius < wave(100.).radius);
        assert!(wave(260.).radius >= 790f32.hypot(50.));
        assert_eq!(wave(260.), wave(50_000.));
        assert!(!wave(260.).request_frame);
    }
    #[test]
    fn quick_tap_is_visible_but_cancel_is_not() {
        let sample = |age, phase| R.sample([48.; 2], [f32::NAN, 99.], age, phase);
        let tap = Released { at_ms: 0. };
        assert_eq!(sample(0., tap).unwrap().center, [24., 48.]);
        assert_eq!(sample(0., tap).unwrap().alpha, R.alpha);
        assert_eq!(sample(335., tap).unwrap().alpha, R.alpha / 2.);
        assert!(sample(410., tap).is_none());
        assert!(sample(70., Cancelled).is_none());
        assert!(
            sample(5000., Released { at_ms: 5000. })
                .unwrap()
                .request_frame
        );
        assert!(sample(5150., Released { at_ms: 5000. }).is_none());
    }
}
