//! Shared Liquid Glass material parameters.
//! The Android renderer uses these values for the RuntimeShader; other renderers
//! can consume the same optics without copying the visual policy.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LiquidGlassOptics {
    pub frost: f32,
    pub clarity: f32,
    pub opacity: f32,
    pub refraction: f32,
    pub rim: f32,
    pub bevel: f32,
    pub power: f32,
    pub dispersion: f32,
    pub saturation: f32,
    pub response_ms: u16,
}
impl LiquidGlassOptics {
    pub fn resolve(dark: bool, intensity: f32) -> Self {
        let s = if intensity.is_finite() {
            intensity.clamp(0., 1.)
        } else {
            0.68
        };
        Self {
            // A clear lens has only a small veil. Blur is applied to the rim only.
            frost: if dark { 0.20 } else { 0.14 },
            clarity: if dark { 0.62 } else { 0.72 },
            opacity: if dark { 0.30 } else { 0.24 },
            refraction: 0.80 + 0.35 * s,
            rim: 0.65 + 0.20 * s,
            bevel: 18.0,
            power: 2.6,
            dispersion: 0.15,
            saturation: 1.12 + 0.18 * s,
            response_ms: 230,
        }
    }
    pub fn fluent_acrylic(dark: bool, intensity: f32) -> [f32; 4] {
        let s = if intensity.is_finite() {
            intensity.clamp(0., 1.)
        } else {
            0.6
        };
        [
            18.0,
            if dark { 0.72 } else { 0.78 },
            0.035 + s * 0.015,
            1.08,
        ]
    }
}
#[test]
fn liquid_is_clear_and_edge_weighted() {
    let l = LiquidGlassOptics::resolve(false, 0.68);
    assert!(l.opacity < 0.35 && l.frost < 0.25 && l.clarity > 0.5);
    assert!(l.refraction > 0.7 && l.dispersion > 0.);
    assert_eq!(l.power, 2.6);
}
#[test]
fn fluent_material_has_blur_tint_noise_and_saturation() {
    let [blur, opacity, noise, saturation] = LiquidGlassOptics::fluent_acrylic(false, 0.7);
    assert!((10.0..=24.0).contains(&blur));
    assert!((0.6..=0.9).contains(&opacity));
    assert!(noise > 0.0 && saturation > 1.0);
}
