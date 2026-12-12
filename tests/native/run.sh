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
