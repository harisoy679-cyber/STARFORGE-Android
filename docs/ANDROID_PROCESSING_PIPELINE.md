# Android processing adapter status

This change adds an experimental native 16-bit monochrome PGM adapter to STARFORGE:
- local-maximum star candidate detection with a weighted centroid;
- translation-only frame offset estimation from nearest detected stars;
- DARK/BIAS subtraction and median-normalized FLAT correction;
- Kotlin JNI declarations in `DssNativeBridge`.

## Important limitations

This is **not** the complete DeepSkyStacker engine and is not yet wired into the RGB/DNG stacking workflow. Registration currently estimates translation only; it does not solve rotation, scale, distortion, sub-pixel resampling, robust star-pattern matching, or rejection of false correspondences. The adapter accepts binary PGM (P5), not DNG or TIFF directly. Calibration requires matching dimensions and one master frame of each type. These functions need device tests and numerical validation before production use.

The existing RGB 16-bit stacking pipeline remains separate. Full DSS integration still requires porting and validating the upstream registration, calibration, background calibration, and stacking components with their dependency/licensing boundaries documented.
