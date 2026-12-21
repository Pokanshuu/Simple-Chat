//! Horizontal edge sheet, independent of gesture dispatch, frame clock and renderer.
//! Positive deltas and velocities always point right. Distances use host pixels.
#[derive(Debug, Copy, Clone, PartialEq)]
pub enum Edge {
    Left,
    Right,
}

#[derive(Debug, Copy, Clone)]
pub struct EdgeSheet {
    pub edge: Edge,
    pub open_fraction: f32,
    pub fling_px_s: f32,
    /// Natural frequency of a critically damped, unit-mass spring.
    pub frequency: f32,
}

/// Waiting stores the accumulated *finger* displacement, not the panel offset.
#[derive(Debug, Copy, Clone, PartialEq)]
pub enum Gesture {
    Waiting(f32),
    Yield,
    Dragging(f32),
}

impl EdgeSheet {
    pub const MESSAGE_INDEX: Self = Self {
        edge: Edge::Right,
        open_fraction: 0.25,
        fling_px_s: 800.,
        frequency: 20.,
    };

    fn opening(self, x: f32) -> f32 {
        match self.edge {
            Edge::Left => x,
            Edge::Right => -x,
        }
    }

    /// Yield is terminal: the opposite drawer owns the whole gesture, even if
    /// the finger reverses direction. Once captured, never subtract slop again.
    pub fn moved(self, previous: Gesture, width: f32, visible: f32, dx: f32, slop: f32) -> Gesture {
        use Gesture::*;
        if !width.is_finite() || width <= 0. || !visible.is_finite() || !dx.is_finite() {
            return Yield;
        }
        let delta = match previous {
            Yield => return Yield,
            Waiting(acc) => {
                let total = acc + dx;
                if !total.is_finite() || (visible <= 0. && self.opening(total) < 0.) {
                    return Yield;
                }
                let threshold = slop.max(0.);
                if total.abs() < threshold || total == 0. {
                    return Waiting(total);
                }
                total - threshold.copysign(total)
            }
            Dragging(_) => dx,
        };
        Dragging((visible + self.opening(delta)).clamp(0., width))
    }

    /// Only call for captured drags. A tap on the scrim must not reopen it.
    pub fn should_open(self, width: f32, visible: f32, velocity: f32) -> bool {
        if !width.is_finite() || width <= 0. {
            return false;
        }
        if velocity.is_finite() && self.fling_px_s > 0. && velocity.abs() >= self.fling_px_s {
            return self.opening(velocity) > 0.;
        }
        visible >= width * self.open_fraction.clamp(0., 1.)
    }

    /// Fractional endpoints survive viewport changes. The host stops requesting
    /// frames on exact equality; no integration error after a dropped frame.
    pub fn settle(self, start: f32, open: bool, width: f32, elapsed_s: f32) -> f32 {
        let end = if open { 1. } else { 0. };
        let t = elapsed_s.max(0.) * self.frequency;
        if !start.is_finite() || !t.is_finite() || self.frequency <= 0. || width <= 0. {
            return end;
        }
        let offset = (start.clamp(0., 1.) - end) * (1. + t) * (-t).exp();
        if offset.abs() * width <= 0.01 {
            end
        } else {
            (end + offset).clamp(0., 1.)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{Edge, EdgeSheet, Gesture::*};
    const PANEL: EdgeSheet = EdgeSheet::MESSAGE_INDEX;
    #[test]
    fn capture_once_and_allow_reversal() {
        let waiting = PANEL.moved(Waiting(0.), 400., 0., -5., 8.);
        assert_eq!(waiting, Waiting(-5.));
        let captured = PANEL.moved(waiting, 400., 0., -3., 8.);
        assert_eq!(captured, Dragging(0.));
        assert_eq!(PANEL.moved(captured, 400., 0., -1., 8.), Dragging(1.));
        assert_eq!(PANEL.moved(captured, 400., 1., 2., 8.), Dragging(0.));
        assert_eq!(
            PANEL.moved(Waiting(-2.), 400., 0., -500., 8.),
            Dragging(400.)
        );
        assert_eq!(
            PANEL.moved(Waiting(0.), 400., 400., 20., 8.),
            Dragging(388.)
        );
    }
    #[test]
    fn closed_panel_yields_immediately() {
        let gesture = PANEL.moved(Waiting(0.), 400., 0., 1., 8.);
        assert_eq!(gesture, Yield);
        assert_eq!(PANEL.moved(gesture, 400., 0., -300., 8.), Yield);
        assert_eq!(PANEL.moved(Waiting(0.), 0., 0., -100., 8.), Yield);
        assert_eq!(PANEL.moved(Waiting(0.), 400., 0., f32::NAN, 8.), Yield);
    }
    #[test]
    fn inclusive_velocity_beats_distance() {
        assert!(PANEL.should_open(400., 1., -800.));
        assert!(!PANEL.should_open(400., 399., 800.));
        assert!(!PANEL.should_open(400., 99., -799.));
        assert!(PANEL.should_open(400., 100., 799.));
        assert!(!PANEL.should_open(0., 0., -1000.));
    }
    #[test]
    fn both_edges_are_mirrors() {
        let left = EdgeSheet {
            edge: Edge::Left,
            ..PANEL
        };
        for x in -500..=500 {
            let x = x as f32;
            match (
                left.moved(Waiting(0.), 400., 80., x, 8.),
                PANEL.moved(Waiting(0.), 400., 80., -x, 8.),
            ) {
                (Waiting(a), Waiting(b)) => assert_eq!(a, -b),
                (Dragging(a), Dragging(b)) => assert_eq!(a, b),
                (Yield, Yield) => {}
                pair => panic!("mismatched gestures: {pair:?}"),
            }
            assert_eq!(
                left.should_open(400., 80., 2. * x),
                PANEL.should_open(400., 80., -2. * x)
            );
        }
    }
    #[test]
    fn spring_can_be_interrupted_without_jumping() {
        let mut last = 0.;
        for frame in 0..120 {
            let p = PANEL.settle(0., true, 400., frame as f32 / 120.);
            assert!((last..=1.).contains(&p));
            last = p;
        }
        assert_eq!(last, 1.);
        let middle = PANEL.settle(0., true, 400., 0.05);
        assert!((middle - 0.2642411).abs() < 1e-6);
        assert_eq!(PANEL.settle(middle, false, 900., 0.), middle);
        assert_eq!(PANEL.settle(middle, false, 900., 1.), 0.);
    }
}
