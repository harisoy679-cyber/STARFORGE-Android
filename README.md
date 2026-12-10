# STARFORGE for Android

An independent Android astrophotography stacking application whose planned native processing core is adapted from the
[DeepSkyStacker (DSS)](https://github.com/deepskystacker/DSS) project.

> **Development status:** bootstrap scaffold only. The Android shell and JNI/CMake boundary are present; the DSS
> processing engine has **not** yet been ported or linked. No star detection, registration, calibration, or stacking
> functionality is claimed by this starter.

## Targets

- `arm64-v8a` (primary)
- `armeabi-v7a` (secondary / compatibility)

## Technology

- Kotlin + Android Gradle Plugin
- C++23 native layer via Android NDK
- JNI boundary
- CMake
- GitHub Actions APK build

## Repository layout

```text
app/
  src/main/
    cpp/                 # Native bridge and future DSS adapter
    java/.../             # Kotlin Android shell
    AndroidManifest.xml
cmake/                   # Android-specific CMake helpers
licenses/                # Upstream and dependency notices
.github/workflows/       # CI APK build
```

## Build locally

Install JDK 17, Android SDK (platform 35), Android NDK, CMake 3.22.1, and Gradle 8.11.1.

```bash
gradle assembleDebug
```

The APK is produced at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Build on GitHub

Push this project to a new GitHub repository. The workflow
`.github/workflows/android.yml` builds a debug APK containing both configured ABIs and uploads it as an artifact.

## Native engine porting plan

1. Establish a reproducible Android NDK build of the JNI shell.
2. Inventory DSS kernel source files and all direct/indirect Qt and third-party dependencies.
3. Define a small platform-neutral adapter API around DSS image loading, registration, calibration, and stacking.
4. Replace or isolate desktop-only Qt facilities where necessary; do not remove Qt dependencies blindly.
5. Audit SIMD paths: x86 AVX code cannot be compiled as ARM instructions. Keep a portable implementation and add ARM NEON optimizations only after correctness tests.
6. Port and validate dependencies individually for both ABIs.
7. Add DNG/TIFF/FITS test fixtures and compare results against desktop DSS.
8. Implement memory-bounded processing, cancellation, progress callbacks, and safe temporary-file handling.

## Important source audit findings

The inspected upstream DSS CMake files currently declare C++23 and require Qt 6.12.1 plus several third-party
packages. The kernel target itself links Qt modules and has AVX-specific source groups. Therefore, the kernel is
**not** a drop-in standalone Android library. The correct next step is a dependency and source-boundary audit,
followed by incremental porting and tests.

Do not claim a full DSS port until the original processing routines are actually compiled and exercised on-device.

## Licensing

DSS source is distributed under the BSD 3-Clause License. See [`licenses/LICENSE-DSS.txt`](licenses/LICENSE-DSS.txt).
Retain upstream copyright notices and license text in source and binary distributions. Each bundled dependency
must retain and satisfy its own license; DSS's license does not relicense third-party dependencies.

STARFORGE is an independent project name and is not an official DeepSkyStacker product. Do not use DSS names or
contributors to imply endorsement.
