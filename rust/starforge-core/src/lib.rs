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



/// Accumulate one interleaved RGB16 FLAT row into three channel histograms.
pub fn accumulate_flat_histograms16(
    flat: &[u16], bias: Option<&[u16]>, histograms: &mut [&mut [u64]; 3],
) -> Result<(), &'static str> {
    if flat.is_empty() || flat.len() % 3 != 0
        || bias.is_some_and(|v| v.len() != flat.len())
        || histograms.iter().any(|h| h.len() != 65_536) {
        return Err("Invalid flat histogram row or bins");
    }
    for (i, &sample) in flat.iter().enumerate() {
        let corrected = bias.map_or(sample, |b| sample.saturating_sub(b[i]));
        let bin = &mut histograms[i % 3][usize::from(corrected)];
        *bin = bin.checked_add(1).ok_or("Flat histogram count overflow")?;
    }
    Ok(())
}

/// C ABI for one RGB16 FLAT histogram row. Histograms are separate R/G/B
/// arrays of 65,536 u64 bins. A null bias pointer means no BIAS correction.
#[no_mangle]
pub unsafe extern "C" fn sf_accumulate_flat_histograms16(
    flat: *const u16, bias: *const u16, sample_count: usize,
    red: *mut u64, green: *mut u64, blue: *mut u64,
) -> i32 {
    if flat.is_null() || red.is_null() || green.is_null() || blue.is_null()
        || sample_count == 0 || sample_count % 3 != 0 {
        return INVALID_ARGUMENT;
    }
    // SAFETY: caller supplies row-sized input and three 65,536-bin writable arrays.
    let f = unsafe { std::slice::from_raw_parts(flat, sample_count) };
    let b = if bias.is_null() { None } else { Some(unsafe { std::slice::from_raw_parts(bias, sample_count) }) };
    let r = unsafe { std::slice::from_raw_parts_mut(red, 65_536) };
    let g = unsafe { std::slice::from_raw_parts_mut(green, 65_536) };
    let bl = unsafe { std::slice::from_raw_parts_mut(blue, 65_536) };
    match accumulate_flat_histograms16(f, b, &mut [r, g, bl]) {
        Ok(()) => OK,
        Err(_) => INVALID_ARGUMENT,
    }
}

/// Exact median of a 65,536-bin unsigned histogram. The complete count
/// is validated with checked arithmetic before the median ranks are selected.
pub fn median_from_histogram16(histogram: &[u64], total: u64) -> Option<f64> {
    if histogram.len() != 65_536 || total == 0 { return None; }
    let mut sum = 0u64;
    for &count in histogram { sum = sum.checked_add(count)?; }
    if sum != total { return None; }
    let lower_target = (total - 1) / 2;
    let upper_target = total / 2;
    let mut cumulative = 0u64;
    let mut lower = None;
    let mut upper = None;
    for (value, &count) in histogram.iter().enumerate() {
        cumulative = cumulative.checked_add(count)?;
        if lower.is_none() && cumulative > lower_target { lower = Some(value as u16); }
        if cumulative > upper_target { upper = Some(value as u16); break; }
    }
    Some((f64::from(lower?) + f64::from(upper?)) * 0.5)
}

/// C ABI for the exact 16-bit histogram median. Returns 0 on success.
#[no_mangle]
pub unsafe extern "C" fn sf_median_from_histogram16(
    histogram: *const u64, total: u64, output: *mut f64,
) -> i32 {
    if histogram.is_null() || output.is_null() { return INVALID_ARGUMENT; }
    // SAFETY: caller supplies exactly 65,536 readable bins and one writable f64.
    let bins = unsafe { std::slice::from_raw_parts(histogram, 65_536) };
    match median_from_histogram16(bins, total) {
        Some(value) => { unsafe { *output = value; } OK }
        None => INVALID_ARGUMENT,
    }
}

/// Apply one decoded RGB16 calibration row. The caller owns all row buffers.
/// DARK takes precedence over BIAS for subtraction, matching the existing
/// STARFORGE calibration convention. Flat normalization is per color channel.
pub fn calibrate_rgb16(
    light: &[u16], dark: Option<&[u16]>, flat: Option<&[u16]>,
    bias: Option<&[u16]>, norm: [f64; 3], output: &mut [u16],
) -> Result<(), &'static str> {
    let n = light.len();
    if n == 0 || n % 3 != 0 || output.len() != n
        || dark.is_some_and(|v| v.len() != n)
        || flat.is_some_and(|v| v.len() != n)
        || bias.is_some_and(|v| v.len() != n)
        || norm.iter().any(|v| !v.is_finite() || *v < 0.0) {
        return Err("Invalid RGB16 calibration buffers or normalization");
    }
    for i in 0..n {
        let mut value = f64::from(light[i]);
        let subtract = if let Some(d) = dark { f64::from(d[i]) }
            else if let Some(b) = bias { f64::from(b[i]) } else { 0.0 };
        value = (value - subtract).max(0.0);
        if let Some(f) = flat {
            let channel_norm = norm[i % 3];
            let bias_value = bias.map_or(0.0, |b| f64::from(b[i]));
            let flat_signal = (f64::from(f[i]) - bias_value).max(0.0);
            if channel_norm > 0.0 && flat_signal >= channel_norm * 0.10 {
                let denominator = (channel_norm * 0.25).max(flat_signal);
                value *= channel_norm / denominator;
            } else {
                value = 0.0;
            }
        }
        output[i] = value.round().clamp(0.0, 65535.0) as u16;
    }
    Ok(())
}

/// C ABI for one RGB16 calibration row. Flags: bit 0 DARK, bit 1 FLAT,
/// bit 2 BIAS. Pointers for absent frames may be null.
#[no_mangle]
pub unsafe extern "C" fn sf_calibrate_rgb16(
    light: *const u16, dark: *const u16, flat: *const u16, bias: *const u16,
    norm: *const f64, sample_count: usize, flags: u32, output: *mut u16,
) -> i32 {
    if light.is_null() || norm.is_null() || output.is_null()
        || sample_count == 0 || sample_count % 3 != 0
        || (flags & 1 != 0 && dark.is_null())
        || (flags & 2 != 0 && flat.is_null())
        || (flags & 4 != 0 && bias.is_null()) || flags & !7 != 0 {
        return INVALID_ARGUMENT;
    }
    // SAFETY: caller provides row-sized buffers and non-overlapping output.
    let l = unsafe { std::slice::from_raw_parts(light, sample_count) };
    let n = unsafe { std::slice::from_raw_parts(norm, 3) };
    let d = if flags & 1 != 0 { Some(unsafe { std::slice::from_raw_parts(dark, sample_count) }) } else { None };
    let f = if flags & 2 != 0 { Some(unsafe { std::slice::from_raw_parts(flat, sample_count) }) } else { None };
    let b = if flags & 4 != 0 { Some(unsafe { std::slice::from_raw_parts(bias, sample_count) }) } else { None };
    let out = unsafe { std::slice::from_raw_parts_mut(output, sample_count) };
    match calibrate_rgb16(l, d, f, b, [n[0], n[1], n[2]], out) {
        Ok(()) => OK,
        Err(_) => INVALID_ARGUMENT,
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

#[cfg(test)]
mod calibration_tests {
    use super::*;

    #[test]
    fn calibration_matches_dark_bias_and_flat_rules() {
        let light = [1000, 2000, 3000, 400, 500, 600];
        let dark = [100, 200, 300, 50, 60, 70];
        let bias = [10, 20, 30, 5, 6, 7];
        let flat = [1000, 2000, 3000, 0, 0, 0];
        let norm = [1000.0, 2000.0, 3000.0];
        let mut out = [0u16; 6];
        calibrate_rgb16(&light, Some(&dark), Some(&flat), Some(&bias), norm, &mut out).unwrap();
        assert_eq!(out, [909, 1818, 2727, 0, 0, 0]);
    }

    #[test]
    fn dark_takes_precedence_over_bias_and_flat_gain_is_capped_at_four() {
        let light = [1000, 1000, 1000];
        let dark = [100, 100, 100];
        let bias = [900, 900, 900];
        let flat = [1000, 1000, 1000];
        let mut out = [0u16; 3];
        calibrate_rgb16(&light, Some(&dark), Some(&flat), Some(&bias),
            [1000.0; 3], &mut out).unwrap();
        assert_eq!(out, [3600; 3]);
    }

    #[test]
    fn invalid_or_mismatched_calibration_rows_are_rejected() {
        let mut out = [0u16; 3];
        assert!(calibrate_rgb16(&[1, 2], None, None, None, [1.0; 3], &mut [0u16; 2]).is_err());
        assert!(calibrate_rgb16(&[1, 2, 3], Some(&[1, 2]), None, None,
            [1.0; 3], &mut out).is_err());
    }
}

#[cfg(test)]
mod flat_histogram_tests {
    use super::*;

    #[test]
    fn odd_and_even_histograms_preserve_exact_median() {
        let mut bins = vec![0u64; 65_536];
        bins[100] = 1; bins[200] = 1; bins[300] = 1;
        assert_eq!(median_from_histogram16(&bins, 3), Some(200.0));
        bins[400] = 1;
        assert_eq!(median_from_histogram16(&bins, 4), Some(250.0));
    }

    #[test]
    fn rejects_incomplete_overflowing_and_empty_histograms() {
        assert_eq!(median_from_histogram16(&[1, 2], 3), None);
        let mut bins = vec![0u64; 65_536];
        bins[1] = 2;
        assert_eq!(median_from_histogram16(&bins, 3), None);
        bins[2] = u64::MAX;
        assert_eq!(median_from_histogram16(&bins, 3), None);
        assert_eq!(median_from_histogram16(&vec![0u64; 65_536], 0), None);
    }
}

#[cfg(test)]
mod flat_histogram_accumulation_tests {
    use super::*;

    #[test]
    fn accumulates_interleaved_rgb_with_saturating_bias_subtraction() {
        let flat = [10, 20, 30, 5, 25, 40];
        let bias = [3, 25, 10, 8, 5, 50];
        let mut r = vec![0u64; 65_536];
        let mut g = vec![0u64; 65_536];
        let mut b = vec![0u64; 65_536];
        accumulate_flat_histograms16(&flat, Some(&bias), &mut [&mut r, &mut g, &mut b]).unwrap();
        assert_eq!(r[7], 1); assert_eq!(r[0], 1);
        assert_eq!(g[0], 1); assert_eq!(g[20], 1);
        assert_eq!(b[20], 1); assert_eq!(b[0], 1);
    }

    #[test]
    fn rejects_wrong_row_and_histogram_lengths() {
        let flat = [1u16, 2, 3];
        let mut short = [0u64; 8];
        let mut red = vec![0u64; 65_536];
        let mut green = vec![0u64; 65_536];
        let mut blue = vec![0u64; 65_536];
        assert!(accumulate_flat_histograms16(
            &flat, Some(&[1, 2]), &mut [&mut red, &mut green, &mut blue]
        ).is_err());
        assert!(accumulate_flat_histograms16(
            &flat, None, &mut [&mut short, &mut green, &mut blue]
        ).is_err());
    }
}


/// Edge-aware 3x3 chroma denoise for one big-endian RGB16 scanline.
/// Rows are tightly packed P6 RGB samples. Only the current row is written.
pub fn denoise_chroma_row16(prev: &[u8], current: &[u8], next: &[u8], width: usize, strength: f64, output: &mut [u8]) -> Result<(), &'static str> {
    let Some(row_bytes) = width.checked_mul(6) else { return Err("row size overflow"); };
    if width == 0 || prev.len() != row_bytes || current.len() != row_bytes || next.len() != row_bytes || output.len() != row_bytes
        || !strength.is_finite() || !(0.0..=1.0).contains(&strength) {
        return Err("invalid RGB16 denoise row");
    }
    const KR: f64 = 0.2126;
    const KG: f64 = 0.7152;
    const KB: f64 = 0.0722;
    const INV_SIGMA2: f64 = 1.0 / (2.0 * 0.018 * 0.018 * 65535.0 * 65535.0);
    let chroma_blend = 0.72 * strength;
    let luma_blend = 0.10 * strength;
    let read = |row: &[u8], i: usize| -> f64 { f64::from(u16::from_be_bytes([row[i], row[i + 1]])) };
    let write = |row: &mut [u8], i: usize, value: f64| {
        let v = value.round().clamp(0.0, 65535.0) as u16;
        row[i..i + 2].copy_from_slice(&v.to_be_bytes());
    };
    for x in 0..width {
        let center = x * 6;
        let r0 = read(current, center);
        let g0 = read(current, center + 2);
        let b0 = read(current, center + 4);
        let center_y = KR*r0 + KG*g0 + KB*b0;
        let center_cr = r0-center_y;
        let center_cb = b0-center_y;
        let mut sum_w=0.0; let mut sum_y=0.0; let mut sum_cr=0.0; let mut sum_cb=0.0;
        for dy in -1isize..=1 {
            let row = if dy < 0 { prev } else if dy > 0 { next } else { current };
            for dx in -1isize..=1 {
                let xx = (x as isize + dx).clamp(0, width as isize - 1) as usize;
                let k = xx * 6;
                let rr=read(row,k); let gg=read(row,k+2); let bb=read(row,k+4);
                let sample_y=KR*rr+KG*gg+KB*bb;
                let d=sample_y-center_y;
                let spatial=if dx==0 && dy==0 {1.0} else if dx==0 || dy==0 {0.60653066} else {0.36787944};
                let weight=spatial*(-(d*d)*INV_SIGMA2).exp();
                sum_w+=weight; sum_y+=weight*sample_y;
                sum_cr+=weight*(rr-sample_y); sum_cb+=weight*(bb-sample_y);
            }
        }
        let denom=sum_w.max(1e-12);
        let filtered_y=sum_y/denom;
        let filtered_cr=sum_cr/denom;
        let filtered_cb=sum_cb/denom;
        let yyv=center_y+(filtered_y-center_y)*luma_blend;
        let cr=center_cr+(filtered_cr-center_cr)*chroma_blend;
        let cb=center_cb+(filtered_cb-center_cb)*chroma_blend;
        let rr=(yyv+cr).clamp(0.0,65535.0);
        let bb=(yyv+cb).clamp(0.0,65535.0);
        let gg=((yyv-KR*rr-KB*bb)/KG).clamp(0.0,65535.0);
        write(output,center,rr); write(output,center+2,gg); write(output,center+4,bb);
    }
    Ok(())
}

/// C ABI: big-endian RGB16 rows, returns 0 on success, 1 on invalid arguments.
#[no_mangle]
pub unsafe extern "C" fn sf_denoise_chroma_row16(prev: *const u8, current: *const u8, next: *const u8, width: usize, strength: f64, output: *mut u8) -> i32 {
    if prev.is_null() || current.is_null() || next.is_null() || output.is_null() || width == 0 || !strength.is_finite() || !(0.0..=1.0).contains(&strength) {
        return INVALID_ARGUMENT;
    }
    let Some(len)=width.checked_mul(6) else { return INVALID_ARGUMENT; };
    // SAFETY: caller provides four valid non-overlapping row buffers of width * 6 bytes.
    let p=unsafe { std::slice::from_raw_parts(prev,len) };
    let c=unsafe { std::slice::from_raw_parts(current,len) };
    let n=unsafe { std::slice::from_raw_parts(next,len) };
    let o=unsafe { std::slice::from_raw_parts_mut(output,len) };
    match denoise_chroma_row16(p,c,n,width,strength,o) { Ok(())=>OK, Err(_)=>INVALID_ARGUMENT }
}

#[cfg(test)]
mod chroma_denoise_tests {
    use super::*;
    #[test]
    fn zero_strength_is_exact_identity_and_constant_rows_are_preserved() {
        let row: Vec<u8> = (0..5).flat_map(|_| [0x12,0x34,0x23,0x45,0x34,0x56]).collect();
        let mut out=vec![0u8;row.len()];
        denoise_chroma_row16(&row,&row,&row,5,0.0,&mut out).unwrap();
        assert_eq!(out,row);
        denoise_chroma_row16(&row,&row,&row,5,0.8,&mut out).unwrap();
        assert_eq!(out,row);
    }
    #[test]
    fn rejects_bad_lengths_and_strength() {
        let row=[0u8;6]; let mut out=[0u8;6];
        assert!(denoise_chroma_row16(&row,&row,&row,2,0.5,&mut out).is_err());
        assert!(denoise_chroma_row16(&row,&row,&row,1,1.1,&mut out).is_err());
    }
}
