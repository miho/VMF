"""Host code for the portable model 'delegation': default and replacement behaviors."""

from __future__ import annotations

from collections.abc import Sequence
from types import SimpleNamespace
from typing import Any

_hooks = 0


class DefaultCounter:
    """Default behavior of Counter; each Counter instance gets its own."""

    def __init__(self) -> None:
        self._calls = 0
        self._seen_start = -1
        self._sequence = 0

    def on_counter_instantiated(self, caller: Any) -> None:
        global _hooks
        self._seen_start = caller.start
        caller.note = "hooked"
        caller.start = 99
        _hooks += 1
        self._sequence = _hooks

    def add(self, caller: Any, amount: int) -> int:
        self._calls += 1
        return caller.start + amount

    def label(self, caller: Any, prefix: str | None = "counter") -> str:
        return f"{prefix}:{caller.note}"

    def sum(self, _caller: Any, values: Sequence[int] | None) -> int:
        return sum(values) if values is not None else 0

    def label_at(self, caller: Any, labels: Sequence[str | None] | None, order: Sequence[int] | None) -> str | None:
        return labels[order[0]] if labels is not None and order else None

    def larger(self, caller: Any, other: Any) -> Any:
        return other if other is not None and other.start > caller.start else caller

    def reset(self, caller: Any) -> None:
        caller.start = 0

    def calls(self, _caller: Any) -> int:
        return self._calls

    def start_seen_by_hook(self, _caller: Any) -> int:
        return self._seen_start

    def hooks_since(self, _caller: Any) -> int:
        return _hooks - self._sequence


class AlternativeCounter:
    """Replacement behavior for one Counter."""

    def on_counter_instantiated(self, _caller: Any) -> None:
        raise RuntimeError("A replacement behavior never receives the construction hook.")

    def add(self, _caller: Any, amount: int) -> int:
        return 100 * amount

    def label(self, caller: Any, prefix: str | None = "counter") -> str:
        return f"{prefix}@{caller.start}"

    def sum(self, _caller: Any, values: Sequence[int] | None) -> int:
        return len(values) if values is not None else 0

    def label_at(self, caller: Any, labels: Sequence[str | None] | None, order: Sequence[int] | None) -> str | None:
        return "alternate"

    def larger(self, caller: Any, _other: Any) -> Any:
        return caller

    def reset(self, caller: Any) -> None:
        caller.start = -1

    def calls(self, _caller: Any) -> int:
        return -1

    def start_seen_by_hook(self, _caller: Any) -> int:
        return -1

    def hooks_since(self, _caller: Any) -> int:
        return -1


def _append_origin(origin: str | None, word: str) -> str:
    return word if origin is None else f"{origin},{word}"


def _first_hook(caller: Any) -> None:
    caller.origin = _append_origin(caller.origin, "first")


def _second_hook(caller: Any) -> None:
    caller.origin = _append_origin(caller.origin, "second")


def _own_hook(caller: Any) -> None:
    caller.origin = _append_origin(caller.origin, "own")


def _doubled(caller):
    if caller.count == -1:
        caller.count = 42
    if caller.count == -2:
        caller.notes.add("invalid")
    return 2 * caller.count


bindings = {
    "behaviors": {
        "Counter": lambda: DefaultCounter(),
        "Reading": lambda: SimpleNamespace(doubled=_doubled),
        "Shape": lambda: SimpleNamespace(describe=lambda caller: f"shape {caller.name}"),
        "Tile": lambda: SimpleNamespace(describe=lambda caller: f"tile {caller.name}"),
        "FirstHooked": lambda: SimpleNamespace(
            on_first_hooked_instantiated=_first_hook,
            first_role=lambda _caller: "first role",
        ),
        "SecondHooked": lambda: SimpleNamespace(
            on_second_hooked_instantiated=_second_hook,
            second_role=lambda _caller: "second role",
        ),
        "OwnHooked": lambda: SimpleNamespace(
            on_own_hooked_instantiated=_own_hook,
        ),
    }
}

replacements = {
    "AlternativeCounter": lambda: AlternativeCounter(),
}
