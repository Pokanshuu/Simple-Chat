//! Renderer-independent optical parameters. Distances in logical pixels.
#[derive(Debug, Clone, Copy)]
pub struct Lens {
    pub blur: f32,
    pub opacity: f32,
    pub reflection: f32,
    pub rim: f32,
    pub displacement: f32,
    pub response_ms: u16,
}
impl Lens {
    pub fn resolve(dark: bool, intensity: f32) -> Self {
        let s = if intensity.is_finite() {
            intensity.clamp(0., 1.)
        } else {
            0.5
        };
        Self {
            blur: 3. + 9. * s,
            opacity: if dark {
                0.65 - 0.18 * s
            } else {
                0.59 - 0.22 * s
            },
            reflection: (if dark { 0.12 } else { 0.26 }) * (0.5 + s * 0.5),
            rim: (if dark { 0.50 } else { 0.9 }) * (0.6 + s * 0.4),
            displacement: 4. + 10. * s,
            response_ms: 230,
        }
    }
}
#[test]
fn lens_limits_and_fallback() {
    for dark in [true, false] {
        for x in [-1., 0., 0.5, 1., 2., f32::NAN] {
            let l = Lens::resolve(dark, x);
            assert!((0.35..=0.7).contains(&l.opacity));
            assert!((4.0..=14.0).contains(&l.displacement));
            assert!(l.rim > l.reflection && l.rim <= 1.);
        }
    }
}
