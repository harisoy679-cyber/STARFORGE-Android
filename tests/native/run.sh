#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# Unit/regression tests and host static library for native integration checks.
(cd "$ROOT/rust/starforge-core" && cargo test --locked --release && cargo build --locked --release)
RUSTLIB="$ROOT/rust/starforge-core/target/release/libstarforge_core.a"
COMMON=(-std=c++17 -O3 -Wall -Wextra -Werror -pthread -I "$ROOT/app/src/main/cpp" -I "$ROOT/rust/include")
BIN="/tmp/starforge-stacking-engine16-test"
c++ "${COMMON[@]}" "$ROOT/tests/native/stacking_engine16_regression.cpp" "$ROOT/app/src/main/cpp/stacking_engine16.cpp" "$RUSTLIB" -ldl -lm -o "$BIN"
"$BIN"
# Build legacy C++ reference with a renamed namespace, then compare every mode.
LEGACY_OBJ="/tmp/starforge-stacking-legacy.o"
c++ -std=c++17 -O3 -Wall -Wextra -pthread -Dstarforge=starforge_legacy -I "$ROOT/app/src/main/cpp" -c "$ROOT/tests/native/legacy/stacking_engine16_legacy.cpp" -o "$LEGACY_OBJ"
PARITY="/tmp/starforge-rust-stacking-parity"
c++ "${COMMON[@]}" "$ROOT/tests/native/rust_stacking_parity.cpp" "$LEGACY_OBJ" "$ROOT/app/src/main/cpp/stacking_engine16.cpp" "$RUSTLIB" -ldl -lm -o "$PARITY"
"$PARITY"
AFFINE_BIN="/tmp/starforge-affine-fit-test"
c++ -std=c++17 -O3 -Wall -Wextra -Werror -I "$ROOT/app/src/main/cpp" "$ROOT/tests/native/affine_fit_regression.cpp" -o "$AFFINE_BIN"
WARP_BIN="/tmp/starforge-warp-rgb16-test"
c++ -std=c++17 -O3 -Wall -Wextra -Werror -pthread -I "$ROOT/app/src/main/cpp" "$ROOT/tests/native/warp_rgb16_regression.cpp" -o "$WARP_BIN"
"$WARP_BIN"
"$AFFINE_BIN"
