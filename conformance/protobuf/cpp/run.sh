#!/usr/bin/env bash
set -euo pipefail

src=$(cd "$(dirname "$0")" && pwd)
cd "${1:-$src/../../../core/build/protobuf}"
mkdir -p cpp
base=eu/mihosoft/vmf/portable
"${PROTOC:-protoc}" -Igenerated --cpp_out=cpp "$base/documents/model.proto" "$base/generics/model.proto"
"${CXX:-c++}" -std=c++17 -Icpp "$src/catalog.cpp" "cpp/$base/"{documents,generics}/model.pb.cc \
    -lprotobuf -pthread -o cpp/catalog
cpp/catalog catalog.pb cpp-reply.pb codes.pb cpp-codes.pb
