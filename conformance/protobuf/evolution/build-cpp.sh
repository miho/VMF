#!/usr/bin/env bash
set -euo pipefail

src=$(cd "$(dirname "$0")" && pwd)
source "$src/../cpp/protobuf-flags.sh"
cd "$1"
mkdir -p native
"${PROTOC:-protoc}" -I"$src/../../../resources/schema" --cpp_out=native journal-v1.proto
"${CXX:-c++}" -std=c++17 "${protobuf_cflags[@]}" -Inative -c native/journal-v1.pb.cc -o native/journal.o
for version in v1 v2; do
    schema="models/$version/protobuf"
    out="native/$version"
    mkdir -p "$out"
    "${PROTOC:-protoc}" -I"$schema" --cpp_out="$out" demo/stock/model.proto probe/plant/model.proto
    flags=()
    if [ "$version" = v2 ]; then flags+=(-DSECOND_REVISION); fi
    "${CXX:-c++}" -std=c++17 "${protobuf_cflags[@]}" "${flags[@]}" -I"$out" -Inative "$src/editor.cpp" native/journal.o "$out/demo/stock/model.pb.cc" "$out/probe/plant/model.pb.cc" \
        "${protobuf_libs[@]}" -pthread -o "$out/editor"
done
