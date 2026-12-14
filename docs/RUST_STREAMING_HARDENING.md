# STARFORGE Rust 16-bit streaming integration

The Android 16-bit RGB integration path uses the Rust core through the JNI bridge.
Kotlin remains responsible for import, calibration orchestration, star registration,
alignment, UI state and export. The Rust core handles per-pixel integration.

## Memory and file handling

- The default tile working-buffer budget is 32 MiB and can be changed through
  `NativeBridge.setStackMemoryBudgetMb` (8–1024 MiB).
- Tile sizing accounts for the per-frame RGB16 tile buffers, input/output byte
  staging, output samples, and reusable per-worker robust-method scratch.
- Input PPM16 descriptors are reused through a bounded LRU pool. The pool reserves
  descriptor headroom for Android and other libraries, using the process soft
  `RLIMIT_NOFILE` where available.
- Full-width tiles are read as contiguous blocks. Partial-width tiles use bounded
  row reads.
- Output is written to a unique temporary file in the destination directory and
  renamed only after a complete successful stack. Failed or cancelled runs remove
  their temporary output and do not publish a partial master.

## Progress and cancellation

The Rust integration exports preparation, progress, cancellation and memory-budget
controls through the stable C ABI. Kotlin resets the control state before each stack;
a later cancel signal cannot be erased by entering the native function. Cancellation
is checked during frame validation, input reads and between tiles. The Kotlin manager polls progress while the synchronous
JNI call runs. The UI cancellation action signals both the Rust core and the
worker thread.

A foreground media-processing service on Android 15+ (data-sync fallback on older
supported versions) with a partial wake lock keeps a long user-initiated stacking
run active while STARFORGE is backgrounded. Android's service time limit cancels
the native tile loop so temporary files can be cleaned up.

## Scope and validation

This path stacks already-converted 16-bit P6 PPM frames. RAW/DNG decoding,
calibration, star detection, alignment, and output encoding remain separate
pipeline stages. The 32 MiB value is a budget for the Rust stacking working buffers,
not a promise about total process RSS or OS page cache.

CI must pass Rust unit tests, Android Rust cross-compilation, native regression
tests, APK build, and APK payload verification before a build is considered
release-ready. Device-level tests with large real image sets are still required
to characterize runtime, total memory use and output quality.
