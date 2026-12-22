//! Compatibility for the optional acrylic effect in Simple.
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
#[test]
fn fluent_material_has_blur_tint_noise_and_saturation() {
    let [blur, opacity, noise, saturation] = fluent_acrylic(false, 0.7);
    assert!((10.0..=24.0).contains(&blur));
    assert!((0.6..=0.9).contains(&opacity));
    assert!(noise > 0.0 && saturation > 1.0);
}
