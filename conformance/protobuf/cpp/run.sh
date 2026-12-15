#!/usr/bin/env bash
set -euo pipefail

src=$(cd "$(dirname "$0")" && pwd)
cd "${1:-$src/../../../core/build/protobuf}"
mkdir -p cpp
model=eu/mihosoft/vmf/portable/documents/model
protoc -Igenerated --cpp_out=cpp "$model.proto"
"${CXX:-c++}" -std=c++17 -Icpp "$src/catalog.cpp" "cpp/$model.pb.cc" -lprotobuf -pthread -o cpp/catalog
cpp/catalog catalog.pb cpp-reply.pb
