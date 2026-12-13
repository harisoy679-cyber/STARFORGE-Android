//! STARFORGE portable processing kernels.
//!
//! Pixel data is interleaved RGB32F in linear-light space. The caller owns
//! buffers; kernels do not allocate frame-sized intermediates. Star residuals
//! remain signed so that starless + stars reconstructs the source without
//! clipping negative model residuals.

const OK: i32 = 0;
const INVALID_ARGUMENT: i32 = 1;
const INVALID_VALUE: i32 = 2;

fn valid_rgb_len(len: usize) -> bool {
    len > 0 && len % 3 == 0
}

/// Extract signed star residuals: stars = original - starless.
///
/// Keeping residuals signed is intentional. Clamping here would permanently
/// discard information where the starless model slightly exceeds the source.
pub fn extract_star_layer(original: &[f32], starless: &[f32], stars: &mut [f32]) -> Result<(), &'static str> {
    if !valid_rgb_len(original.len()) || original.len() != starless.len() || original.len() != stars.len() {
        return Err("RGB buffer lengths must match and contain complete RGB pixels");
    }
    if original.iter().chain(starless.iter()).any(|v| !v.is_finite()) {
        return Err("Input contains a non-finite sample");
    }
    for ((dst, &src), &base) in stars.iter_mut().zip(original).zip(starless) {
        *dst = src - base;
    }
    Ok(())
}

/// Composite in linear-light space: output = starless + opacity * stars.
/// Opacity is clamped to [0, 1]. Output is not clipped to display range.
pub fn composite_layers(starless: &[f32], stars: &[f32], opacity: f32, output: &mut [f32]) -> Result<(), &'static str> {
    if !valid_rgb_len(starless.len()) || starless.len() != stars.len() || starless.len() != output.len() {
        return Err("RGB buffer lengths must match and contain complete RGB pixels");
    }
    if !opacity.is_finite() || starless.iter().chain(stars.iter()).any(|v| !v.is_finite()) {
        return Err("Input contains a non-finite sample or opacity");
    }
    let alpha = opacity.clamp(0.0, 1.0);
    for ((dst, &base), &star) in output.iter_mut().zip(starless).zip(stars) {
        *dst = base + alpha * star;
    }
    Ok(())
}

/// C ABI status: 0 success, 1 invalid pointer/length, 2 non-finite input.
#[no_mangle]
pub unsafe extern "C" fn sf_extract_star_layer(
    original: *const f32, starless: *const f32, stars_out: *mut f32, sample_count: usize,
) -> i32 {
    if original.is_null() || starless.is_null() || stars_out.is_null() || !valid_rgb_len(sample_count) {
        return INVALID_ARGUMENT;
    }
    // SAFETY: caller guarantees all pointers address sample_count valid f32 values
    // and output does not alias either input buffer.
    let src = unsafe { std::slice::from_raw_parts(original, sample_count) };
    let base = unsafe { std::slice::from_raw_parts(starless, sample_count) };
    let out = unsafe { std::slice::from_raw_parts_mut(stars_out, sample_count) };
    match extract_star_layer(src, base, out) {
        Ok(()) => OK,
        Err(_) if src.iter().chain(base.iter()).any(|v| !v.is_finite()) => INVALID_VALUE,
        Err(_) => INVALID_ARGUMENT,
    }
}

/// C ABI status: 0 success, 1 invalid pointer/length, 2 non-finite input.
#[no_mangle]
pub unsafe extern "C" fn sf_composite_layers(
    starless: *const f32, stars: *const f32, opacity: f32, output: *mut f32, sample_count: usize,
) -> i32 {
    if starless.is_null() || stars.is_null() || output.is_null() || !valid_rgb_len(sample_count) {
        return INVALID_ARGUMENT;
    }
    // SAFETY: caller guarantees all pointers address sample_count valid f32 values
    // and output does not alias either input buffer.
    let base = unsafe { std::slice::from_raw_parts(starless, sample_count) };
    let star = unsafe { std::slice::from_raw_parts(stars, sample_count) };
    let out = unsafe { std::slice::from_raw_parts_mut(output, sample_count) };
    match composite_layers(base, star, opacity, out) {
        Ok(()) => OK,
        Err(_) if !opacity.is_finite() || base.iter().chain(star.iter()).any(|v| !v.is_finite()) => INVALID_VALUE,
        Err(_) => INVALID_ARGUMENT,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracted_layers_reconstruct_source_exactly_at_full_opacity() {
        let original = [0.2, 0.4, 0.8, 0.05, 0.01, 0.3];
        let starless = [0.1, 0.35, 0.7, 0.08, 0.02, 0.1];
        let mut stars = [0.0; 6];
        let mut output = [0.0; 6];
        extract_star_layer(&original, &starless, &mut stars).unwrap();
        composite_layers(&starless, &stars, 1.0, &mut output).unwrap();
        assert_eq!(output, original);
        assert!(stars[3] < 0.0, "signed residuals must not be clipped");
    }

    #[test]
    fn opacity_zero_returns_starless_and_half_scales_residual() {
        let base = [0.1, 0.2, 0.3];
        let stars = [0.4, -0.2, 0.1];
        let mut output = [0.0; 3];
        composite_layers(&base, &stars, 0.0, &mut output).unwrap();
        assert_eq!(output, base);
        composite_layers(&base, &stars, 0.5, &mut output).unwrap();
        let expected = [0.3_f32, 0.1_f32, 0.35_f32];
        for (actual, expected) in output.iter().zip(expected) {
            assert!((actual - expected).abs() <= 1.0e-6, "expected {expected}, got {actual}");
        }
    }

    #[test]
    fn clamps_opacity_and_rejects_bad_buffers() {
        let base = [0.0; 3];
        let stars = [1.0; 3];
        let mut output = [0.0; 3];
        composite_layers(&base, &stars, 2.0, &mut output).unwrap();
        assert_eq!(output, [1.0; 3]);
        assert!(extract_star_layer(&[0.0; 2], &[0.0; 2], &mut [0.0; 2]).is_err());
        assert!(composite_layers(&[0.0; 3], &[f32::NAN; 3], 1.0, &mut output).is_err());
    }
}
