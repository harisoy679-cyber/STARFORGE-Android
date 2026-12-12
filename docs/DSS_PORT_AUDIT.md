# STARFORGE Android DSS Compatibility Audit

Upstream reference: https://github.com/deepskystacker/DSS
Upstream source revision previously inspected: `51b86ddbfe74e60ce2b0709ce99a7d6c629f7bea`.
DSS license: BSD-3-Clause; see [LICENSE-DSS.txt](../licenses/LICENSE-DSS.txt). Third-party dependencies retain their own licenses.

## Current implementation (repository state)

- LibRaw-based DNG decoding to 16-bit RGB PPM.
- 16-bit RGB Average, Median, and iterative MAD-based Sigma Clipping using a 2.5-sigma rejection threshold; a regression case checks cosmic-ray-like outlier rejection while preserving normal low-level sky-signal variation.
- Monochrome 16-bit FITS primary-HDU import (BITPIX=16, NAXIS=2 only).
- 16-bit TIFF export implementation.
- RGB master-frame creation using Median and a connected DARK/FLAT/BIAS calibration path. FLAT normalization uses an exact 16-bit histogram median in both mono and RGB calibration paths, avoiding a full-size temporary vector and reducing sensitivity to outlier pixels.
- Registration from downsampled luminance: local-maximum star detection, greedy one-to-one nearest-neighbour matches, deterministic RANSAC affine fit, and least-squares refinement.
- Affine warp/resampling of RGB light frames and a conservative common-valid crop before stacking.
- Native regression tests for stacking kernels, including full-range 16-bit stress and invalid-input cases.

These are STARFORGE implementations and adapters. They are **not** proof that the corresponding original DSS algorithms have been ported.

## Known gaps versus desktop DSS

- The original DSS processing kernel is not yet compiled as an Android library. The current native engine is a smaller independent implementation, not a complete DSS source port.
- Registration is a basic affine estimator. It lacks DSS-grade star-pattern matching, robust geometric model selection for difficult fields, distortion handling, and extensive registration quality diagnostics.
- Calibration is incomplete: no full DSS-compatible calibration semantics, exposure-scaled dark handling, per-channel/defect-aware calibration validation, or robust master-frame optimization.
- No complete DSS background calibration, cosmetic correction, hot/cold pixel workflows, drizzle, comet mode, or full set of DSS stacking/rejection/weighting options.
- Flat-field normalization now shares a tested exact 16-bit histogram-median helper; this improves robustness and avoids allocating a full flat-value vector. It is not a substitute for full DSS master-flat construction or dark-scaling semantics.
- FITS support is limited to monochrome 2D signed 16-bit primary images. Floating-point, unsigned variants beyond the handled scaling convention, color/multi-plane, Bayer, and multi-HDU workflows are not complete.
- RAW processing needs validation across camera models, CFA patterns, white-balance choices, linearity, and black-level handling against DSS-compatible reference outputs.
- The current processing path needs stronger memory-bounded tiling/streaming for large images and frame counts, reliable cancellation, resumability, and progress reporting.
- No parity claim is justified until identical public LIGHT/DARK/FLAT/BIAS datasets are processed by STARFORGE and desktop DSS and their outputs are quantitatively compared.
- Physical Android performance, thermal behavior, memory pressure, and both supported ABIs still require device testing.

## Required parity gates

1. **Input parity:** validate RAW/DNG, FITS, TIFF, and common image formats against reference files; expand FITS and camera-RAW coverage.
2. **Calibration parity:** implement and test DSS-compatible master bias/dark/flat construction, dark scaling, calibration order, and defect handling.
3. **Registration parity:** replace the simple nearest-star affine matcher with robust pattern-based matching and appropriate transform models; test translation, rotation, scale, and optical distortion.
4. **Stacking parity:** implement the relevant DSS combination, weighting, and rejection modes with documented numerical behavior.
5. **Image-quality parity:** compare calibrated/aligned intermediate frames and final linear outputs using identical datasets; report pixel error, star FWHM/roundness, background noise, and rejected-frame behavior.
6. **Reliability/performance parity:** add memory-bounded processing, cancellation, recovery, and repeatable benchmarks on supported Android devices.
7. **Release gate:** build and validate arm64-v8a and armeabi-v7a; do not label STARFORGE DSS-equivalent until the above gates pass.

## Current conclusion

STARFORGE has a working 16-bit RAW/FITS-limited processing path with calibration, affine alignment, and stacking components, but it is **not yet equivalent to desktop DeepSkyStacker**. This audit is intentionally explicit so incomplete features are not presented as completed.
