# STARFORGE Rust migration

The migration is incremental. Kotlin remains the Android UI and existing C++ remains
the production engine until each Rust replacement has matching regression tests and
Android-device validation.

## Stage 1

`starforge-core` establishes a dependency-free Rust library and a stable C ABI for
linear-light RGB32F layer operations. It does not yet replace the current stacking,
RAW/DNG, registration, GraXpert, or ONNX paths.

Layer contract:
- Input pixels are interleaved RGB float32 in linear-light space.
- Star residual = original - starless; residuals are signed and never clipped.
- Composite = starless + opacity * star residual.
- Kernels operate on caller-owned buffers and allocate no frame-sized temporary.
- Buffer length must be a non-zero multiple of three; non-finite inputs are rejected.

## Migration sequence

1. Portable Rust kernels and host tests (this stage).
2. Android NDK builds for arm64-v8a and armeabi-v7a, then JNI adapter.
3. Tiled image-buffer API and memory/performance benchmarks on Android.
4. Port isolated post-processing and layer operations, validating against C++.
5. Rust now owns the production 16-bit RGB integration kernel; C++ JNI and file/tile orchestration remain compatibility layers. Keep the legacy C++ kernel in host regression tests until parity and device validation are complete.
6. Port calibration and post-processing one operation at a time, with numerical parity tests.
7. Port RAW/DNG and star registration last; retain fallback until device tests pass.

Do not remove C++ sources or change production call sites merely because the Rust
crate compiles on a desktop host.


## Stage 2 — Android NDK integration

CI cross-compiles the Rust core as a static archive for `aarch64-linux-android`
and `armv7-linux-androideabi`, then links the matching archive into
`libstarforge_native.so`. Kotlin continues to own the UI and calls native code
through the existing JNI bridge. `NativeBridge.rustCoreSelfTest()` exercises the
linked Rust compositor with a small RGB32F sample.

This stage proves Android ABI compilation and native linking in CI; it does not
claim measured device performance or replace production stacking paths.


## Stage 3 — Rust 16-bit RGB integration

The Android starforge_native library now calls the Rust sf_stack_rgb16
kernel through a small C++ compatibility shim. The existing JNI entry points,
PPM16 tile reader, masks, and Kotlin workflow remain unchanged. This keeps the
migration boundary narrow while the five integration methods move to Rust.

CI runs Rust unit/regression tests, including a 2,000-frame compact stress case,
then cross-compiles static archives for arm64-v8a and armeabi-v7a before CMake
links the Android library. The C++ implementation remains available to host
regression tests for differential comparison. This does not yet migrate RAW,
calibration, registration, or post-processing.
