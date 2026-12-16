"""Internal, bounded Protobuf wire primitives. Nested inputs share the input buffer."""

from __future__ import annotations

import math
import struct

VARINT, WIDE, BLOCK, WORD = 0, 1, 2, 5
REF, ID, CLEARED = 2045, 2046, 2047
MASK = (1 << 64) - 1


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def encoding(kind: str) -> int:
    if kind in ("boolean", "char", "int8", "int16", "int32", "int64") or kind.startswith("enum:"):
        return VARINT
    if kind == "float32":
        return WORD
    if kind == "float64":
        return WIDE
    return BLOCK


class Output:
    def __init__(self, limit: int, depth: int) -> None:
        self.limit, self.depth = limit, depth
        self.data = bytearray()

    def child(self, message: bool = True) -> Output:
        require(not message or self.depth > 1, "Protobuf depth limit exceeded")
        return Output(self.limit - len(self.data), self.depth - int(message))

    def _append(self, data: bytes | bytearray) -> None:
        require(len(data) <= self.limit - len(self.data), "Protobuf size limit exceeded")
        self.data.extend(data)

    def uint(self, number: int) -> None:
        require(0 <= number <= MASK, "Unsigned varint out of range")
        while number >= 128:
            require(len(self.data) < self.limit, "Protobuf size limit exceeded")
            self.data.append(128 | (number & 127))
            number >>= 7
        require(len(self.data) < self.limit, "Protobuf size limit exceeded")
        self.data.append(number)

    def signed(self, number: int, zigzag: bool = False) -> None:
        require(type(number) is int and -(1 << 63) <= number < 1 << 63, "Expected signed int64")
        self.uint(((number << 1) ^ (number >> 63)) if zigzag else number & MASK)

    def tag(self, number: int, wire: int) -> None:
        self.uint((number << 3) | wire)

    def fixed(self, number: int, size: int) -> None:
        self._append(number.to_bytes(size, "little"))

    def real(self, number: float, size: int) -> None:
        if math.isnan(number):
            self.fixed(0x7FC00000 if size == 4 else 0x7FF8000000000000, size)
        else:
            self._append(struct.pack("<f" if size == 4 else "<d", number))

    def text(self, value: str) -> None:
        require(isinstance(value, str), "Expected Protobuf string")
        require(len(value) <= self.limit - len(self.data), "Protobuf size limit exceeded")
        data = value.encode("utf-8")
        self.uint(len(data))
        self._append(data)

    def message(self, number: int, nested: Output) -> None:
        self.tag(number, BLOCK)
        self.uint(len(nested.data))
        self._append(nested.data)


class Input:
    def __init__(self, data: memoryview, depth: int) -> None:
        self.data, self.depth = data, depth
        self.pos = 0

    def __bool__(self) -> bool:
        return self.pos < len(self.data)

    def _take(self, count: int) -> memoryview:
        start = self.pos
        require(count <= len(self.data) - start, "Truncated Protobuf field")
        self.pos += count
        return self.data[start:self.pos]

    def uint(self) -> int:
        result = 0
        for shift in range(0, 64, 7):
            require(self.pos < len(self.data), "Truncated varint")
            byte = self.data[self.pos]
            self.pos += 1
            require(shift < 63 or byte <= 1, "Varint overflow")
            result |= (byte & 127) << shift
            if byte < 128:
                return result
        raise ValueError("Invalid varint")

    def signed(self, zigzag: bool = False) -> int:
        value = self.uint()
        if zigzag:
            return (value >> 1) ^ -(value & 1)
        return value if value < 1 << 63 else value - (1 << 64)

    def tag(self) -> tuple[int, int]:
        value = self.uint()
        wire = value & 7
        require(8 <= value <= 0xFFFFFFFF and wire in (VARINT, WORD, WIDE, BLOCK), "Invalid Protobuf tag")
        return value >> 3, wire

    def fixed(self, size: int) -> int:
        return int.from_bytes(self._take(size), "little")

    def real(self, size: int) -> float:
        return struct.unpack("<f" if size == 4 else "<d", self._take(size))[0]

    def text(self) -> str:
        return str(self._take(self.uint()), "utf-8")

    def child(self, message: bool = True) -> Input:
        require(not message or self.depth > 1, "Protobuf depth limit exceeded")
        return Input(self._take(self.uint()), self.depth - int(message))

    def skip(self, wire: int) -> None:
        if wire == VARINT:
            self.uint()
        else:
            self._take(self.uint() if wire == BLOCK else 4 if wire == WORD else 8)
