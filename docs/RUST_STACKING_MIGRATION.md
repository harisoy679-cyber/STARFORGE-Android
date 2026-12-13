# Rust 16-bit stacking migration

The 16-bit RGB integration API now routes through `rust/starforge-core` while
preserving the existing C++ function signatures used by JNI.

Supported methods (same numeric IDs as the existing engine):
- 0: Average
- 1: Median
- 2: MAD Sigma Clipping
- 3: Kappa-Sigma
- 4: Median Kappa-Sigma

Optional masks exclude invalid warped pixels rather than treating them as black.
The original C++ implementation is retained under
`tests/native/legacy/stacking_engine16_legacy.cpp` and is used for randomized
bit-exact differential tests against the Rust-backed public API.

CI runs Rust regression tests, 100-frame and 1,000-frame synthetic stress
cases, native C++ regression tests, and randomized masked/unmasked parity
comparisons. These tests validate the integration kernel; they do not yet
measure full-resolution Android memory use or establish device-level throughput.

The parallel tile worker closure was corrected after the first CI parser check; the next CI run is the authoritative validation of this revision.
