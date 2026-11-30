"""Host code for the portable model 'externals': Distance value type and codec bindings."""

from __future__ import annotations

import math
from typing import Any


class Distance:
    """Host value for external type Distance; documents write it as {"meters": number}."""

    __slots__ = ("meters",)

    def __init__(self, meters: float) -> None:
        self.meters = float(meters)


def _same_double(left: float, right: float) -> bool:
    if math.isnan(left) and math.isnan(right):
        return True
    if left == 0.0 and right == 0.0:
        return math.copysign(1.0, left) == math.copysign(1.0, right)
    return left == right


def _hash_double(distance: Distance) -> int:
    h = 0
    for ch in repr(distance.meters):
        h = (h * 31 + ord(ch)) & 0xFFFFFFFF
    return h - 0x100000000 if h >= 0x80000000 else h


def _read_distance(data: Any) -> Distance:
    if not isinstance(data, dict) or "meters" not in data:
        raise ValueError("Expected {'meters': number} for Distance.")
    val = data["meters"]
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        raise ValueError("Distance.meters must be a number.")
    return Distance(float(val))


bindings = {
    "externals": {
        "Distance": {
            "write": lambda distance: {"meters": distance.meters},
            "read": _read_distance,
            "equals": lambda left, right: _same_double(left.meters, right.meters),
            "hash_code": _hash_double,
        }
    }
}
