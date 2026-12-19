"""External codecs and untyped JSON-like values (Rules X3-X6)."""

from __future__ import annotations

import math
import re
from dataclasses import dataclass
from typing import Any, Callable, Generic, TypeVar

from ._identity import IdentitySet
from .wire_json import JsonNumber, JsonValue, child_path, require_valid_text

T = TypeVar("T")

JsonLike = None | bool | int | float | str | list["JsonLike"] | dict[str, "JsonLike"]


@dataclass(frozen=True)
class ExternalCodec(Generic[T]):
    """Document codec and optional equality/hash for an external host type."""

    write: Callable[[T], JsonLike]
    read: Callable[[JsonLike], T]
    equals: Callable[[T, T], bool] | None = None
    hash_code: Callable[[T], int] | None = None


WireValue = None | bool | str | JsonNumber | list["WireValue"] | dict[str, "WireValue"]

_MAX_DEPTH = 1000
_INT_TOKEN = re.compile(r"^-?[0-9]+\Z")


def to_wire(value: Any, path: str) -> WireValue:
    """Encodes an untyped JSON-like value for document serialization."""
    return _encode(value, path, 0, IdentitySet())


def _encode(value: Any, path: str, depth: int, active: IdentitySet[object]) -> WireValue:
    if depth > _MAX_DEPTH:
        raise _invalid(path, "An untyped value is nested too deeply")
    if value is None:
        return None
    if type(value) is bool:
        return value
    if isinstance(value, str):
        require_valid_text(value, path)
        return value
    if isinstance(value, int):
        return JsonNumber(str(value))
    if isinstance(value, float):
        if not math.isfinite(value):
            raise _invalid(path, f"The number {value} has no JSON form")
        return JsonNumber(repr(value))
    if isinstance(value, (list, tuple)):
        if value in active:
            raise _invalid(path, "An untyped value cannot contain itself")
        active.add(value)
        try:
            return [_encode(item, child_path(path, i), depth + 1, active) for i, item in enumerate(value)]
        finally:
            active.discard(value)
    if isinstance(value, dict):
        if value in active:
            raise _invalid(path, "An untyped value cannot contain itself")
        active.add(value)
        try:
            result: dict[str, WireValue] = {}
            for k, member in value.items():
                if not isinstance(k, str):
                    raise _invalid(path, f"An untyped map key must be a string, got {type(k).__name__}")
                require_valid_text(k, path)
                result[k] = _encode(member, child_path(path, k), depth + 1, active)
            return result
        finally:
            active.discard(value)
    raise _invalid(path, f"A {type(value).__name__} has no JSON form")


def from_wire(value: JsonValue, path: str) -> JsonLike:
    """Decodes an untyped JSON-like value from a parsed wire document."""
    if isinstance(value, JsonNumber):
        if _INT_TOKEN.match(value.text) is not None:
            return int(value.text)
        num = float(value.text)
        if not math.isfinite(num):
            raise _invalid(path, f"The number {value.text} is out of range")
        return num
    if isinstance(value, list):
        return [from_wire(item, child_path(path, i)) for i, item in enumerate(value)]
    if isinstance(value, dict):
        return {k: from_wire(v, child_path(path, k)) for k, v in value.items()}
    return value


def same_json_like(left: Any, right: Any) -> bool:
    """Content equality of untyped values: JSON-tree equality (distinguishing bool from int)."""
    if left is right:
        if isinstance(left, float) and math.isnan(left):
            return True
        return True
    if left is None or right is None:
        return False
    if type(left) is bool or type(right) is bool:
        return type(left) is bool and type(right) is bool and left == right
    if isinstance(left, (int, float)) and isinstance(right, (int, float)):
        if isinstance(left, float) and isinstance(right, float):
            if math.isnan(left) and math.isnan(right):
                return True
            if left == 0.0 and right == 0.0:
                return math.copysign(1.0, left) == math.copysign(1.0, right)
        return left == right
    if isinstance(left, str) and isinstance(right, str):
        return left == right
    if isinstance(left, list) and isinstance(right, list):
        return len(left) == len(right) and all(same_json_like(a, b) for a, b in zip(left, right))
    if isinstance(left, dict) and isinstance(right, dict):
        if len(left) != len(right):
            return False
        for k, v in left.items():
            if k not in right or not same_json_like(v, right[k]):
                return False
        return True
    return False


def hash_json_like(value: Any) -> int:
    """Hash code agreeing with `same_json_like`."""
    if value is None:
        return 0
    if type(value) is bool:
        return 1231 if value else 1237
    if isinstance(value, str):
        return _text_hash(value)
    if isinstance(value, int):
        return _int32(hash(value))
    if isinstance(value, float):
        if math.isfinite(value) and value.is_integer():
            return _int32(hash(int(value)))
        return _text_hash(repr(value))
    if isinstance(value, list):
        h = 1
        for item in value:
            h = _int32(h * 31 + hash_json_like(item))
        return h
    if isinstance(value, dict):
        h = 7
        for k, member in value.items():
            h = _int32(h + (_text_hash(str(k)) ^ hash_json_like(member)))
        return h
    try:
        return _int32(hash(value))
    except TypeError:
        return 0


def _text_hash(text: str) -> int:
    h = 0
    for ch in text:
        h = _int32(h * 31 + ord(ch))
    return h


def _int32(value: int) -> int:
    value &= 0xFFFFFFFF
    return value - 0x100000000 if value >= 0x80000000 else value


def _invalid(path: str, message: str) -> TypeError:
    return TypeError(f"{message} at {path}.")
