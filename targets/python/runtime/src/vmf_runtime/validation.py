"""Declarative constraint validation: @Multiplicity, @Range, @Length, @Pattern (Rules L1-L8)."""

from __future__ import annotations

import math
import re
import struct
from dataclasses import dataclass
from decimal import Decimal
from typing import Any, Literal

ValidationSeverity = Literal["error", "warning", "info"]


@dataclass(frozen=True)
class ValidationIssue:
    """A failed model constraint."""

    code: str
    path: str
    message: str
    model_code: str
    model_path: str
    severity: ValidationSeverity = "error"


class ModelValidationError(ValueError):
    """Diagnostics recorded at the point where validation failed."""

    def __init__(self, issues: tuple[ValidationIssue, ...]) -> None:
        super().__init__(f"VMF model validation failed ({len(issues)} findings).")
        self.issues = issues


def require_valid(issues: tuple[ValidationIssue, ...]) -> None:
    """Enforce declared or application diagnostics. Warnings are allowed."""
    if any(issue.severity == "error" for issue in issues):
        raise ModelValidationError(tuple(issues))


ValidationTask = tuple[Any, str, str]

_PATTERNS: dict[tuple[str, int], re.Pattern[str]] = {}
_BOUNDS: dict[str, Decimal] = {}


def validate_tree(root: Any) -> tuple[ValidationIssue, ...]:
    """Validates `root` and every contained object iteratively depth-first (Rules L1, L8)."""
    issues: list[ValidationIssue] = []
    pending: list[ValidationTask] = [(root, "", "")]
    while pending:
        model, path, model_path = pending.pop()
        model._vmf_validate_into(issues, path, model_path, pending)
    return tuple(issues)


def check_multiplicity(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    count: int,
    lower: int,
    upper: int,
) -> None:
    if count >= lower and (upper < 0 or count <= upper):
        return
    if lower > 0 and upper >= 0:
        expected = f"between {lower} and {upper}"
    elif lower > 0:
        expected = f"at least {lower}"
    else:
        expected = f"at most {upper}"
    _report(issues, "multiplicity", path, model_path, member_name, model_name, f"Expected {expected}, found {count}.")


def check_range(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    value: int | float | None,
    min_bound: str | None,
    min_inclusive: bool,
    max_bound: str | None,
    max_inclusive: bool,
) -> None:
    if value is None:
        return
    if type(value) is not bool and (isinstance(value, int) or (isinstance(value, float) and math.isfinite(value))):
        dec = Decimal(value) if isinstance(value, int) else Decimal(repr(value))
        min_ok = min_bound is None or (dec >= _bound(min_bound) if min_inclusive else dec > _bound(min_bound))
        max_ok = max_bound is None or (dec <= _bound(max_bound) if max_inclusive else dec < _bound(max_bound))
        if min_ok and max_ok:
            return
    _report(
        issues,
        "range",
        path,
        model_path,
        member_name,
        model_name,
        _range_message(min_bound, min_inclusive, max_bound, max_inclusive),
    )


def check_float_range(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    value: int | float | None,
    float32: bool,
    lowest: float,
    highest: float,
    min_bound: str | None,
    min_inclusive: bool,
    max_bound: str | None,
    max_inclusive: bool,
) -> None:
    if value is None:
        return
    if type(value) is not bool and isinstance(value, (int, float)):
        num = float(value)
        if float32 and math.isfinite(num):
            try:
                num = struct.unpack("!f", struct.pack("!f", num))[0]
            except OverflowError:
                num = math.copysign(math.inf, num)
        if math.isfinite(num) and lowest <= num <= highest:
            return
    _report(
        issues,
        "range",
        path,
        model_path,
        member_name,
        model_name,
        _range_message(min_bound, min_inclusive, max_bound, max_inclusive),
    )


def check_length(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    value: str | None,
    min_len: int,
    max_len: int,
) -> None:
    if value is None:
        return
    # In Python 3, len(str) counts Unicode code points directly.
    count = len(value)
    if count >= min_len and (max_len < 0 or count <= max_len):
        return
    upper = "*" if max_len < 0 else str(max_len)
    _report(issues, "length", path, model_path, member_name, model_name, f"{min_len}..{upper} Unicode code points")


def check_pattern(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    value: str | None,
    schema_pattern: str,
    source: str,
) -> None:
    """Checks a portable @Pattern using re.ASCII and strict end anchor (?![\\s\\S]) (Rule L5)."""
    if value is not None and _compiled(schema_pattern, re.ASCII).search(value) is None:
        _report(issues, "pattern", path, model_path, member_name, model_name, f"a match for /{source}/")


def check_bound_pattern(
    issues: list[ValidationIssue],
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    value: str | None,
    python_pattern: str,
    java_pattern: str,
) -> None:
    """Checks a Python-bound regex (`vmf:pattern:python`) for a Java-only @Pattern."""
    if value is not None and _compiled(python_pattern, 0).search(value) is None:
        _report(issues, "pattern", path, model_path, member_name, model_name, f"a match for /{java_pattern}/")


def _report(
    issues: list[ValidationIssue],
    code: str,
    path: str,
    model_path: str,
    member_name: str,
    model_name: str,
    message: str,
) -> None:
    escaped = model_name.replace("~", "~0").replace("/", "~1")
    issues.append(
        ValidationIssue(
            code=code,
            path=path + member_name,
            message=message,
            model_code="vmf." + code,
            model_path=model_path + "/" + escaped,
            severity="error",
        )
    )


def _range_message(
    min_bound: str | None, min_inclusive: bool, max_bound: str | None, max_inclusive: bool
) -> str:
    lower = "" if min_bound is None else (">= " if min_inclusive else "> ") + min_bound
    upper = "" if max_bound is None else ("<= " if max_inclusive else "< ") + max_bound
    sep = " and " if (min_bound is not None and max_bound is not None) else ""
    return f"a finite number {lower}{sep}{upper}"


def _compiled(pattern: str, flags: int) -> re.Pattern[str]:
    key = (pattern, flags)
    compiled = _PATTERNS.get(key)
    if compiled is None:
        compiled = re.compile(pattern, flags)
        _PATTERNS[key] = compiled
    return compiled


def _bound(text: str) -> Decimal:
    dec = _BOUNDS.get(text)
    if dec is None:
        dec = Decimal(text)
        _BOUNDS[text] = dec
    return dec
