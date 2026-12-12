#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BIN="/tmp/starforge-stacking-engine16-test"
c++ -std=c++17 -O3 -Wall -Wextra -Werror \
  -I "$ROOT/app/src/main/cpp" \
  "$ROOT/tests/native/stacking_engine16_regression.cpp" \
  "$ROOT/app/src/main/cpp/stacking_engine16.cpp" \
  -o "$BIN"
"$BIN"

AFFINE_BIN="/tmp/starforge-affine-fit-test"
c++ -std=c++17 -O3 -Wall -Wextra -Werror \
  -I "$ROOT/app/src/main/cpp" \
  "$ROOT/tests/native/affine_fit_regression.cpp" \
  -o "$AFFINE_BIN"

WARP_BIN="/tmp/starforge-warp-rgb16-test"
c++ -std=c++17 -O3 -Wall -Wextra -Werror -pthread \
  -I "$ROOT/app/src/main/cpp" \
  "$ROOT/tests/native/warp_rgb16_regression.cpp" \
  -o "$WARP_BIN"
"$WARP_BIN"
"$AFFINE_BIN"
