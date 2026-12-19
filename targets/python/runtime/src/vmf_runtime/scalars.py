"""Runtime scalar type checks, numeric range enforcement, and value comparisons."""

from __future__ import annotations

import math
import re
import uuid as _uuid
from typing import Any, Callable, Collection

UNSET: Any = object()

_UUID_PATTERN = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\Z"
)

MIN_INT8 = -(1 << 7)
MAX_INT8 = (1 << 7) - 1
MIN_INT16 = -(1 << 15)
MAX_INT16 = (1 << 15) - 1
MIN_INT32 = -(1 << 31)
MAX_INT32 = (1 << 31) - 1
MIN_INT64 = -(1 << 63)
MAX_INT64 = (1 << 63) - 1


def same_value(left: Any, right: Any) -> bool:
    """Value equality for scalar collections and keys (SameValueZero, distinguishing bool from int)."""
    if left is right:
        return True
    if type(left) is bool or type(right) is bool:
        return type(left) is bool and type(right) is bool and left == right
    if isinstance(left, float) and isinstance(right, float):
        if math.isnan(left) and math.isnan(right):
            return True
    return bool(left == right)


def same_stored_value(left: Any, right: Any, *, identity: bool = False) -> bool:
    """No-op comparison for property setters (Rule E2/Q4): identity for models, Object.is semantics for scalars."""
    if identity:
        return left is right
    if left is right:
        return True
    if left is None or right is None:
        return False
    if type(left) is bool or type(right) is bool:
        return type(left) is bool and type(right) is bool and left == right
    if isinstance(left, float) and isinstance(right, float):
        if math.isnan(left) and math.isnan(right):
            return True
        if left == 0.0 and right == 0.0:
            return math.copysign(1.0, left) == math.copysign(1.0, right)
        return left == right
    if isinstance(left, (int, str)) and isinstance(right, (int, str)):
        return type(left) is type(right) and left == right
    return False


def check_bool(value: Any, nullable: bool = False) -> bool | None:
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a bool, not None.")
    if not isinstance(value, bool):
        raise TypeError(f"Expected a bool, got {type(value).__name__}.")
    return value


def _check_int(value: Any, low: int, high: int, label: str, nullable: bool) -> int | None:
    if value is None:
        if nullable:
            return None
        raise TypeError(f"Expected an {label} int, not None.")
    if isinstance(value, bool) or not isinstance(value, int):
        raise TypeError(f"Expected an {label} int, got {type(value).__name__}.")
    if value < low or value > high:
        raise ValueError(f"Value {value} is out of range for {label} ({low}..{high}).")
    return value


def check_int8(value: Any, nullable: bool = False) -> int | None:
    return _check_int(value, MIN_INT8, MAX_INT8, "int8", nullable)


def check_int16(value: Any, nullable: bool = False) -> int | None:
    return _check_int(value, MIN_INT16, MAX_INT16, "int16", nullable)


def check_int32(value: Any, nullable: bool = False) -> int | None:
    return _check_int(value, MIN_INT32, MAX_INT32, "int32", nullable)


def check_int64(value: Any, nullable: bool = False) -> int | None:
    return _check_int(value, MIN_INT64, MAX_INT64, "int64", nullable)


def check_float32(value: Any, nullable: bool = False) -> float | None:
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a float32 number, not None.")
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise TypeError(f"Expected a float32 number, got {type(value).__name__}.")
    return float(value)


def check_float64(value: Any, nullable: bool = False) -> float | None:
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a float64 number, not None.")
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise TypeError(f"Expected a float64 number, got {type(value).__name__}.")
    return float(value)


def check_char(value: Any, nullable: bool = False) -> str | None:
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a single UTF-16 character, not None.")
    if not isinstance(value, str) or len(value) != 1 or ord(value) > 0xFFFF:
        raise ValueError(f"Expected a single UTF-16 code unit, got {value!r}.")
    return value


def check_str(value: Any, nullable: bool = True) -> str | None:
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a str, not None.")
    if not isinstance(value, str):
        raise TypeError(f"Expected a str, got {type(value).__name__}.")
    return value


def check_enum(literals: Collection[str], nullable: bool = True) -> Callable[[Any], str | None]:
    allowed = frozenset(literals)
    expected = ", ".join(repr(x) for x in literals)

    def _check(value: Any) -> str | None:
        if value is None:
            if nullable:
                return None
            raise TypeError(f"Expected one of {expected}, not None.")
        if not isinstance(value, str) or value not in allowed:
            raise ValueError(f"Expected one of {expected}, got {value!r}.")
        return value

    return _check


def canonical_uuid(value: Any, nullable: bool = True) -> str | None:
    """Normalizes a UUID string or uuid.UUID to canonical lowercase 8-4-4-4-12 form."""
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a UUID string, not None.")
    if isinstance(value, _uuid.UUID):
        return str(value).lower()
    if not isinstance(value, str) or _UUID_PATTERN.match(value) is None:
        raise TypeError(f"'{value}' is not a UUID of 8-4-4-4-12 hexadecimal digits.")
    return value.lower()


def untyped(value: Any) -> Any:
    """Passes an untyped JSON-like value through unchanged."""
    return value


def check_number(value: Any, nullable: bool = True) -> int | float | None:
    """Checks an open Number-bounded generic scalar value (int or float, never bool)."""
    if value is None:
        if nullable:
            return None
        raise TypeError("Expected a number, not None.")
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise TypeError(f"Expected a number, got {type(value).__name__}.")
    return value


def check_model(model_type: type, value: Any, nullable: bool = True) -> Any:
    """Checks that `value` is None (if nullable) or an instance of `model_type`."""
    if value is None:
        if nullable:
            return None
        raise TypeError(f"Expected an instance of '{model_type.__name__}', not None.")
    from .model_types import is_instance

    if not is_instance(value, model_type):
        raise TypeError(f"Expected an instance of '{model_type.__name__}', got '{type(value).__name__}'.")
    return value


def check_scalar(kind: str, nullable: bool = False) -> Callable[[Any], Any]:
    if kind == "boolean":
        return lambda v: check_bool(v, nullable)
    if kind == "int8":
        return lambda v: check_int8(v, nullable)
    if kind == "int16":
        return lambda v: check_int16(v, nullable)
    if kind == "int32":
        return lambda v: check_int32(v, nullable)
    if kind == "int64":
        return lambda v: check_int64(v, nullable)
    if kind == "float32":
        return lambda v: check_float32(v, nullable)
    if kind == "float64":
        return lambda v: check_float64(v, nullable)
    if kind == "char":
        return lambda v: check_char(v, nullable)
    if kind == "string":
        return lambda v: check_str(v, nullable)
    if kind == "uuid":
        return lambda v: canonical_uuid(v, nullable)
    if kind == "object":
        return untyped
    return untyped
