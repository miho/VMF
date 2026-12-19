#!/usr/bin/env bash
# Compile every generated translation unit, including packages unused by the sample client.
set -euo pipefail

src=$(cd "$(dirname "$0")" && pwd)
source "$src/protobuf-flags.sh"
cd "${1:-$src/../../../core/build/protobuf}"
mkdir -p native-all
cd generated
schemas=()
while IFS= read -r -d '' schema; do
    schemas+=("$schema")
done < <(find . -name '*.proto' -print0)
"${PROTOC:-protoc}" -I. --cpp_out=../native-all "${schemas[@]}"
cd ../native-all
printf '%s\0' "${schemas[@]%.proto}" | xargs -0 -P 2 -I '{}' "${CXX:-c++}" -std=c++17 "${protobuf_cflags[@]}" -fsyntax-only -I. '{}.pb.cc'
echo "C++17 checked ${#schemas[@]} generated translation units."
