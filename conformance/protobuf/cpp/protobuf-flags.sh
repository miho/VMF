#!/usr/bin/env bash
# Newer Protobuf packages also link Abseil. Allow older installations without a .pc file.
protobuf_cflags=()
protobuf_libs=(-lprotobuf)
if command -v pkg-config >/dev/null && pkg-config --exists protobuf; then
    cflags=$(pkg-config --cflags protobuf)
    libs=$(pkg-config --libs protobuf)
    read -r -a protobuf_cflags <<< "$cflags"
    read -r -a protobuf_libs <<< "$libs"
fi
