# STARFORGE for Android

STARFORGE is an independent Android astrophotography processing and stacking application. Its goal is to reach feature and output-quality parity with desktop [DeepSkyStacker (DSS)](https://github.com/deepskystacker/DSS), while using an Android-native interface and processing pipeline.

> **Development status:** active, incomplete DSS-compatibility project. Current components include 16-bit DNG decoding through LibRaw, limited monochrome 16-bit FITS import, RGB calibration, basic affine star registration/alignment, Average/Median/MAD Sigma Clipping/Kappa-Sigma/Median Kappa-Sigma stacking, and 16-bit TIFF export. The original DSS processing kernel is not yet fully ported. STARFORGE must not be described as DSS-equivalent until the compatibility gates in [the DSS port audit](docs/DSS_PORT_AUDIT.md) pass.

## Targets

- `arm64-v8a` (primary)
- `armeabi-v7a` (secondary / compatibility)

## Technology

- Kotlin + Android Gradle Plugin
- C++23 native processing via Android NDK
- JNI + CMake
- LibRaw for camera RAW/DNG decoding
- The upstream Skyshot C++ astrometric/star-detection dependency used by current DSS, pinned to `97f65a400852ff4cc3aba0328910509a34e4fbdc` and built for Android NDK
- GitHub Actions for native tests and APK packaging

## Current processing pipeline

1. Import supported DNG, image, or limited monochrome 16-bit FITS frames.
2. Convert supported inputs to a common 16-bit RGB working representation.
3. Optionally create master DARK/FLAT/BIAS frames and calibrate LIGHT frames using median-normalized 16-bit flat correction.
4. Detect stars in downsampled luminance frames and estimate a basic affine transform.
5. Warp frames to a common valid region.
6. Stack with Average, Median, iterative MAD-based Sigma Clipping, Mean-centered Kappa-Sigma, or robust Median Kappa-Sigma rejection.
7. Export using the available 16-bit output/export path.

## Important limitations

- The registration and calibration components are independent STARFORGE implementations, not full DSS kernel ports.
- FITS import is limited to 2D monochrome BITPIX=16 primary-HDU images.
- DSS-grade pattern matching, distortion models, background calibration, cosmetic correction, drizzle, comet mode, and full weighting/rejection choices are not yet implemented.
- Android device performance and numerical parity against desktop DSS remain unverified.

See [docs/DSS_PORT_AUDIT.md](docs/DSS_PORT_AUDIT.md) for the detailed gap list and measurable release gates.

## Build locally

Install JDK 17, Android SDK (platform 35), Android NDK, CMake 3.22.1, and a compatible Gradle installation.

```bash
gradle assembleDebug
```

The debug APK is produced at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Build on GitHub

The workflow `.github/workflows/unpack-starter.yml` runs native regression tests, builds LibRaw for Android, builds and verifies the APK, then packages the source ZIP and uploads artifacts.

## Licensing

DSS source is distributed under the BSD 3-Clause License. See [LICENSE-DSS.txt](licenses/LICENSE-DSS.txt). Retain upstream copyright notices and license text in source and binary distributions. Every bundled dependency must retain and satisfy its own license; DSS's license does not relicense third-party dependencies.

STARFORGE is an independent project and is not an official DeepSkyStacker product. Do not imply DSS endorsement.


## Public export workflow

After a successful 16-bit integration, STARFORGE can publish the lossless TIFF or FITS result to `Downloads/STARFORGE` on Android 10 and newer. The app writes the completed file through MediaStore and only clears the pending state after the copy succeeds; failed copies are removed rather than left as incomplete downloads.


### Frame-quality diagnostics

The 16-bit LIGHT workflow measures a star-field quality estimate for each downsampled luminance frame. It records detected-star count, median 5x5-aperture FWHM estimate, median ellipticity estimate, and a compactness-weighted score. The highest-scoring frame is selected as the affine-registration reference; per-frame quality scores are included in the registration report. This metric is a reference-selection aid, not a substitute for a full photometric frame-weighting model.
