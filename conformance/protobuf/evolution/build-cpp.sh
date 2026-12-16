#!/usr/bin/env bash
set -euo pipefail

src=$(cd "$(dirname "$0")" && pwd)
cd "$1"
for version in v1 v2; do
    schema="models/$version/protobuf"
    out="native/$version"
    mkdir -p "$out"
    "${PROTOC:-protoc}" -I"$schema" --cpp_out="$out" demo/stock/model.proto
    flags=()
    if [ "$version" = v2 ]; then flags+=(-DSECOND_REVISION); fi
    "${CXX:-c++}" -std=c++17 "${flags[@]}" -I"$out" "$src/editor.cpp" "$out/demo/stock/model.pb.cc" \
        -lprotobuf -pthread -o "$out/editor"
done
