#!/usr/bin/env bash
set -euo pipefail

src=examples/grpc-polyglot
out=core/build/grpc/cpp
model=eu/mihosoft/vmf/portable/documents/model
mkdir -p "$out"
"${PROTOC:-protoc}" -Icore/build/protobuf/generated -I"$src" \
    --cpp_out="$out" "$model.proto" workshop_service.proto
"${PROTOC:-protoc}" -Icore/build/protobuf/generated -I"$src" \
    --grpc_out="$out" --plugin=protoc-gen-grpc="${GRPC_CPP_PLUGIN:-$(command -v grpc_cpp_plugin)}" \
    workshop_service.proto
"${CXX:-c++}" -std=c++17 -I"$out" "$src/cpp/client.cpp" "$out/$model.pb.cc" \
    "$out/workshop_service.pb.cc" "$out/workshop_service.grpc.pb.cc" \
    $(pkg-config --cflags --libs grpc++ protobuf) -o "$out/client"
