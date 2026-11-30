"""Internal identity-keyed containers immune to structural __eq__ / __hash__."""

from __future__ import annotations

import weakref
from typing import Any, Generic, Iterator, TypeVar

K = TypeVar("K")
V = TypeVar("V")
T = TypeVar("T")


class IdentitySet(Generic[T]):
    """Insertion-ordered set keyed strictly by object identity (id / is)."""

    __slots__ = ("_items",)

    def __init__(self, initial: Iterator[T] | list[T] | tuple[T, ...] | None = None) -> None:
        self._items: dict[int, T] = {}
        if initial is not None:
            for item in initial:
                self._items[id(item)] = item

    def add(self, item: T) -> bool:
        key = id(item)
        if key in self._items:
            return False
        self._items[key] = item
        return True

    def discard(self, item: T) -> bool:
        return self._items.pop(id(item), None) is not None

    def clear(self) -> None:
        self._items.clear()

    def __contains__(self, item: object) -> bool:
        return id(item) in self._items

    def __len__(self) -> int:
        return len(self._items)

    def __iter__(self) -> Iterator[T]:
        return iter(self._items.values())


class IdentityDict(Generic[K, V]):
    """Insertion-ordered mapping keyed strictly by object identity (id / is)."""

    __slots__ = ("_entries",)

    def __init__(self) -> None:
        self._entries: dict[int, tuple[K, V]] = {}

    def get(self, key: object, default: Any = None) -> Any:
        entry = self._entries.get(id(key))
        return default if entry is None else entry[1]

    def set(self, key: K, value: V) -> None:
        self._entries[id(key)] = (key, value)

    def pop(self, key: object, default: Any = None) -> Any:
        entry = self._entries.pop(id(key), None)
        return default if entry is None else entry[1]

    def clear(self) -> None:
        self._entries.clear()

    def __contains__(self, key: object) -> bool:
        return id(key) in self._entries

    def __getitem__(self, key: K) -> V:
        return self._entries[id(key)][1]

    def __setitem__(self, key: K, value: V) -> None:
        self._entries[id(key)] = (key, value)

    def __len__(self) -> int:
        return len(self._entries)

    def values(self) -> Iterator[V]:
        for _, value in self._entries.values():
            yield value

    def items(self) -> Iterator[tuple[K, V]]:
        return iter(self._entries.values())


class WeakIdentityDict(Generic[K, V]):
    """Weakly-keyed dictionary using object identity, immune to structural __eq__/__hash__."""

    __slots__ = ("_entries",)

    def __init__(self) -> None:
        self._entries: dict[int, tuple[weakref.ref[Any], V]] = {}

    def get(self, key: object, default: Any = None) -> Any:
        entry = self._entries.get(id(key))
        if entry is None:
            return default
        ref, value = entry
        if ref() is key:
            return value
        return default

    def __contains__(self, key: object) -> bool:
        entry = self._entries.get(id(key))
        return entry is not None and entry[0]() is key

    def set(self, key: K, value: V) -> None:
        key_id = id(key)
        entries = self._entries

        def _cleanup(dead_ref: weakref.ref[Any], _id: int = key_id) -> None:
            current = entries.get(_id)
            if current is not None and current[0] is dead_ref:
                entries.pop(_id, None)

        entries[key_id] = (weakref.ref(key, _cleanup), value)

    def pop(self, key: object, default: Any = None) -> Any:
        key_id = id(key)
        entry = self._entries.get(key_id)
        if entry is not None and entry[0]() is key:
            self._entries.pop(key_id, None)
            return entry[1]
        return default
