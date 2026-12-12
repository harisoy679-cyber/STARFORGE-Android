# STARFORGE Android DSS Port Status

Upstream reference: https://github.com/deepskystacker/DSS
Upstream branch inspected: master, tree revision `51b86ddbfe74e60ce2b0709ce99a7d6c629f7bea`.
License: BSD-3-Clause; see [LICENSE-DSS.txt](../licenses/LICENSE-DSS.txt).

## Android port boundary

The desktop DSS application is not a drop-in Android library. Its kernel currently depends on Qt types and desktop-oriented services. STARFORGE is therefore extracting compatible processing stages behind JNI rather than copying the desktop UI or claiming the desktop binary is portable.

## Implemented in STARFORGE

- LibRaw DNG decode and 16-bit RGB demosaic pipeline.
- 16-bit RGB Average, Median, and iterative MAD-based Sigma Clipping.
- TIFF 16-bit export implementation already present in the app.
- Experimental monochrome PGM star detection and DARK/FLAT/BIAS calibration adapter.
- New affine registration estimator: local-maximum star candidates, one-to-one nearest-star matching, deterministic RANSAC hypothesis selection, least-squares affine refinement. JNI returns six transform coefficients plus inlier/match counts.

## Not yet a complete DSS port

- Affine registration estimator is currently a standalone PGM JNI primitive; it is not yet applied to RGB light frames before stacking.
- The PGM calibration primitive is not yet connected to the RGB DNG workflow or master-frame creation.
- Full DSS star-pattern matching, distortion models, background calibration, cosmetic correction, drizzle, comet handling, and DSS-compatible weighting/rejection modes are not yet ported.
- The current RGB stacking path still requires equal-sized, already-aligned frames.
- No equivalence claim with desktop DSS; Android device validation and numerical regression fixtures remain required.

## Next integration gates

1. Convert and calibrate RAW frames into a common 16-bit linear representation.
2. Apply affine transforms to each RGB light frame with interpolation and valid-pixel masks.
3. Build master dark/flat/bias frames and support mismatched dark exposure scaling.
4. Connect rejection/weighting and progress/cancellation into the main processing workflow.
5. Run deterministic fixtures and compare outputs against desktop DSS.
6. Build and test arm64-v8a and armeabi-v7a on physical Android devices.
