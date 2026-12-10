# DeepSkyStacker Android Port Audit

Audit basis: upstream repository `deepskystacker/DSS`, default branch, files inspected during initial preparation:
- root `CMakeLists.txt`
- `DeepSkyStackerKernel/CMakeLists.txt`
- `DeepSkyStackerKernel/pch.h`
- `DeepSkyStackerKernel/imageloader.cpp`
- `DeepSkyStackerKernel/StackingEngine.h`
- `DeepSkyStackerCL/CMakeLists.txt`
- `vcpkg.json`
- `LICENSE`

## Confirmed constraints

1. The root build declares C++23 and requires Qt 6.12.1 with multiple Qt components. It also configures vcpkg and a desktop-oriented set of targets.
2. `DeepSkyStackerKernel` is not presently a Qt-free library. Its precompiled header includes Qt Core, Gui, and Widgets types, and the kernel target links Qt Widgets and Network.
3. The kernel source list includes image loading, registration, stacking, calibration, bitmap, RAW, TIFF, FITS, settings, task, and logging code. This is a useful map for extracting a headless processing path.
4. The kernel has a separate `DeepSkyStackerAVX` static target. AVX-specific compiler flags are applied conditionally for x86 builds; Android ARM builds must not receive those x86 flags. A portable path must be verified, and ARM NEON work should be a later optimization.
5. The CLI target links the kernel and several image/metadata libraries. It is not itself an Android application shell.
6. The vcpkg manifest lists Boost components, CFITSIO, Exiv2, Expat, LibRaw, SkyShot Solver, SMTP MIME, TIFF, and ZLIB. The exact Android subset must be established by tracing symbols/includes and building one dependency at a time. Do not assume every listed package is needed by the minimal engine.

## Initial extraction candidates

These are candidates for investigation, not yet certified as portable:
- `MemoryBitmap`, `ColorBitmap`, `GrayBitmap`, `MultiBitmap`
- `RAWUtils` and image decode pathways
- `MatchingStars`, `RegisterCore`, `RegisterEngine`
- `BackgroundCalibration`, `DarkFrame`, `FlatFrame`, `MasterFrames`
- `StackingEngine`, `StackingTasks`, `StackedBitmap`, `DeepStack`

## Refactoring boundary

The Android application should call a stable C ABI/JNI façade. The façade should own:
- input file descriptors or app-private paths (not arbitrary desktop paths)
- frame lists and calibration grouping
- progress and cancellation callbacks
- output destination and format
- bounded-memory execution policy

The core adapter should not expose Qt widgets, QAbstractItemModel, QSettings, QClipboard, desktop dialogs, or UI event loops to Kotlin.

Some Qt Core/Gui utilities may be retained temporarily if Android Qt builds are practical, but the current root desktop build must not be reused unchanged.

## Required next investigations

- Trace `StackingEngine` construction and its dependency on `CAllStackingTasks`, settings, `QDateTime`, and progress interfaces.
- Trace `RegisterEngine` / `MatchingStars` call graph and identify Qt-only portions.
- Trace `LoadPicture` and RAW decoder paths for Android file access and DNG compatibility.
- Audit SkyShot Solver's role and its own license/build support for both Android ABIs.
- Audit all third-party licenses and notices before bundling.
- Build the smallest native target for `arm64-v8a`, then repeat for `armeabi-v7a`.
- Add deterministic desktop-vs-Android output comparisons using legally redistributable test frames.

## Status

This is a source-level first-pass audit, not a completed dependency audit and not evidence that the DSS engine has compiled on Android.
