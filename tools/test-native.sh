#!/bin/sh
# Tests of our engine changes that need no model and no phone.
set -e
cd "$(dirname "$0")/.."
E=native/sdcpp; OUT=${TMPDIR:-/tmp}/hexposure-tests; mkdir -p "$OUT"
${CXX:-c++} -std=c++17 -O1 -I$E/src -I$E/include -I$E/ggml/include -o "$OUT/tiling" native/tests/tiling.cpp
"$OUT/tiling"
