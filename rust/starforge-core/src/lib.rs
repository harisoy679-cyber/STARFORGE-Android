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


/// Tile-bounded C ABI extraction. tile_samples is the maximum number of f32
/// samples processed per iteration and must be a multiple of three.
/// No frame-sized temporary allocation is performed.
#[no_mangle]
pub unsafe extern "C" fn sf_extract_star_layer_tiled(
    original: *const f32, starless: *const f32, stars_out: *mut f32,
    sample_count: usize, tile_samples: usize,
) -> i32 {
    if original.is_null() || starless.is_null() || stars_out.is_null()
        || !valid_rgb_len(sample_count) || !valid_rgb_len(tile_samples) {
        return INVALID_ARGUMENT;
    }
    // SAFETY: caller guarantees readable input buffers and a writable,
    // non-overlapping output buffer, each with sample_count valid f32 samples.
    // Construct only tile-sized slices so even the borrowed working set is bounded.
    let mut start = 0usize;
    while start < sample_count {
        let count = tile_samples.min(sample_count - start);
        let src = unsafe { std::slice::from_raw_parts(original.add(start), count) };
        let base = unsafe { std::slice::from_raw_parts(starless.add(start), count) };
        let out = unsafe { std::slice::from_raw_parts_mut(stars_out.add(start), count) };
        if extract_star_layer(src, base, out).is_err() {
            return if src.iter().chain(base.iter()).any(|v| !v.is_finite()) {
                INVALID_VALUE
            } else { INVALID_ARGUMENT };
        }
        start += count;
    }
    OK
}

/// Tile-bounded C ABI compositor. All inputs and output are interleaved
/// linear-light RGB32F. The caller owns storage; no full-frame copy is made.
#[no_mangle]
pub unsafe extern "C" fn sf_composite_layers_tiled(
    starless: *const f32, stars: *const f32, opacity: f32, output: *mut f32,
    sample_count: usize, tile_samples: usize,
) -> i32 {
    if starless.is_null() || stars.is_null() || output.is_null()
        || !valid_rgb_len(sample_count) || !valid_rgb_len(tile_samples) {
        return INVALID_ARGUMENT;
    }
    if !opacity.is_finite() { return INVALID_VALUE; }
    // SAFETY: caller guarantees readable input buffers and a writable,
    // non-overlapping output buffer, each with sample_count valid f32 samples.
    // Construct only tile-sized slices so even the borrowed working set is bounded.
    let mut start = 0usize;
    while start < sample_count {
        let count = tile_samples.min(sample_count - start);
        let base = unsafe { std::slice::from_raw_parts(starless.add(start), count) };
        let star = unsafe { std::slice::from_raw_parts(stars.add(start), count) };
        let out = unsafe { std::slice::from_raw_parts_mut(output.add(start), count) };
        if composite_layers(base, star, opacity, out).is_err() {
            return if base.iter().chain(star.iter()).any(|v| !v.is_finite()) {
                INVALID_VALUE
            } else { INVALID_ARGUMENT };
        }
        start += count;
    }
    OK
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
    fn tiled_kernels_match_whole_buffer_and_handle_partial_final_tile() {
        let original = [0.2, 0.4, 0.8, 0.05, 0.01, 0.3, 0.7, 0.6, 0.2];
        let starless = [0.1, 0.35, 0.7, 0.08, 0.02, 0.1, 0.5, 0.5, 0.1];
        let mut stars = [0.0; 9];
        let mut tiled_stars = [0.0; 9];
        extract_star_layer(&original, &starless, &mut stars).unwrap();
        let status = unsafe { sf_extract_star_layer_tiled(original.as_ptr(), starless.as_ptr(), tiled_stars.as_mut_ptr(), 9, 6) };
        assert_eq!(status, OK);
        assert_eq!(tiled_stars, stars);

        let mut expected = [0.0; 9];
        let mut tiled = [0.0; 9];
        composite_layers(&starless, &stars, 0.65, &mut expected).unwrap();
        let status = unsafe { sf_composite_layers_tiled(starless.as_ptr(), stars.as_ptr(), 0.65, tiled.as_mut_ptr(), 9, 6) };
        assert_eq!(status, OK);
        assert_eq!(tiled, expected);
    }

    #[test]
    fn tiled_kernels_reject_zero_or_non_rgb_tile_sizes() {
        let src = [0.0; 6];
        let mut out = [0.0; 6];
        assert_eq!(unsafe { sf_composite_layers_tiled(src.as_ptr(), src.as_ptr(), 1.0, out.as_mut_ptr(), 6, 0) }, INVALID_ARGUMENT);
        assert_eq!(unsafe { sf_composite_layers_tiled(src.as_ptr(), src.as_ptr(), 1.0, out.as_mut_ptr(), 6, 4) }, INVALID_ARGUMENT);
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


pub mod stacking;
pub mod streaming;

/// C ABI for 16-bit RGB frame integration. Each frame contains pixel_count * 3
/// samples; optional masks contain one byte per pixel. Returns false on invalid input.
#[no_mangle]
pub unsafe extern "C" fn sf_stack_rgb16(
    frames: *const *const u16, masks: *const *const u8,
    frame_count: usize, pixel_count: usize, method: i32, output: *mut u16,
) -> bool {
    if frames.is_null() || output.is_null() || frame_count < 2 || pixel_count == 0 {
        return false;
    }
    let Some(sample_count) = pixel_count.checked_mul(3) else { return false; };
    // SAFETY: caller must provide frame_count pointers, each readable for
    // sample_count u16 values, and output writable for sample_count u16 values.
    let frame_ptrs = unsafe { std::slice::from_raw_parts(frames, frame_count) };
    if frame_ptrs.iter().any(|p| p.is_null()) { return false; }
    let frame_slices: Vec<&[u16]> = frame_ptrs.iter()
        .map(|&p| unsafe { std::slice::from_raw_parts(p, sample_count) }).collect();
    let mask_slices: Option<Vec<&[u8]>> = if masks.is_null() { None } else {
        let ptrs = unsafe { std::slice::from_raw_parts(masks, frame_count) };
        if ptrs.iter().any(|p| p.is_null()) { return false; }
        Some(ptrs.iter().map(|&p| unsafe { std::slice::from_raw_parts(p, pixel_count) }).collect())
    };
    let out = unsafe { std::slice::from_raw_parts_mut(output, sample_count) };
    stacking::stack_rgb16(&frame_slices, mask_slices.as_deref(), pixel_count, method, out)
}

/// Version of the portable STARFORGE Rust core.
#[no_mangle]
pub extern "C" fn sf_core_version() -> *const std::os::raw::c_char {
    concat!(env!("CARGO_PKG_VERSION"), "\0").as_ptr().cast()
}
