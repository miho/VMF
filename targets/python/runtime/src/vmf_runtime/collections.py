"""Managed scalar collections: ScalarList, ScalarSet, and ScalarMap (Rules T5, K1-K12)."""

from __future__ import annotations

import math
from collections.abc import Iterable, Iterator, Mapping
from typing import Any, Callable, Generic, TypeVar

from .changes import (
    Frame,
    ModelChange,
    _vmf_begin,
    _vmf_effect,
    _vmf_end,
    _vmf_watched,
)
from .effects import dict_member_added, dict_member_removed, inserted, removed, replaced
from .scalars import same_stored_value, same_value

T = TypeVar("T")
K = TypeVar("K")
V = TypeVar("V")


def _scalar_key(value: Any) -> Any:
    """Hashable dict key distinguishing bool from int and normalizing NaN."""
    if type(value) is bool:
        return (0, value)
    if isinstance(value, float) and math.isnan(value):
        return (1, "nan")
    return (2, value)


def _unchanged(value: Any) -> Any:
    return value


def require_capacity(upper_bound: int, size: int) -> None:
    if upper_bound >= 0 and size > upper_bound:
        raise ValueError(f"The collection cannot hold more than {upper_bound} elements.")


def _checked_upper_bound(upper_bound: int) -> int:
    if isinstance(upper_bound, bool) or not isinstance(upper_bound, int) or upper_bound < -1:
        raise ValueError(f"Invalid upper bound {upper_bound}.")
    return upper_bound


def _require_member(value: Any) -> None:
    if value is None:
        raise TypeError("A set does not accept None.")


def _require_key(key: Any) -> None:
    if key is None:
        raise TypeError("A map key must not be None.")


def _require_index(index: int, max_index: int) -> None:
    if isinstance(index, bool) or not isinstance(index, int) or index < 0 or index > max_index:
        raise IndexError(f"Invalid collection index {index}.")


class ScalarList(Generic[T]):
    """Ordered list of scalar values, optionally unique (ORDERED_SET), bounded, or non-nullable."""

    __slots__ = ("owner", "property", "_items", "_unique", "_upper_bound", "_nullable", "_check", "__weakref__")

    def __init__(
        self,
        owner: object,
        prop: str,
        *,
        unique: bool = False,
        upper_bound: int = -1,
        nullable: bool = True,
        check: Callable[[Any], T] | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._items: list[T] = []
        self._unique = bool(unique)
        self._upper_bound = _checked_upper_bound(upper_bound)
        self._nullable = bool(nullable)
        self._check: Callable[[Any], T] = check if check is not None else _unchanged

    @property
    def count(self) -> int:
        return len(self._items)

    def __len__(self) -> int:
        return len(self._items)

    def at(self, index: int) -> T:
        _require_index(index, len(self._items) - 1)
        return self._items[index]

    def __getitem__(self, index: int) -> T:
        return self.at(index)

    def __setitem__(self, index: int, value: T) -> None:
        self.set(index, value)

    def __delitem__(self, index: int) -> None:
        self.remove_at(index)

    def index_of(self, value: Any) -> int:
        for i, item in enumerate(self._items):
            if same_value(item, value):
                return i
        return -1

    def contains(self, value: Any) -> bool:
        return self.index_of(value) >= 0

    def __contains__(self, value: object) -> bool:
        return self.contains(value)

    def add(self, value: T) -> bool:
        checked = self._validate(value)
        if self._unique and self.contains(checked):
            return False
        require_capacity(self._upper_bound, len(self._items) + 1)
        self._insert(len(self._items), checked)
        return True

    def add_all(self, values: Iterable[T]) -> bool:
        added: list[T] = []
        for raw in values:
            checked = self._validate(raw)
            if not self._unique or (
                not self.contains(checked) and not any(same_value(item, checked) for item in added)
            ):
                added.append(checked)
        if not added:
            return False
        require_capacity(self._upper_bound, len(self._items) + len(added))
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        start = len(self._items)
        self._items.extend(added)
        if frame is not None:
            added_tuple = tuple(added)
            indices = tuple(range(start, start + len(added_tuple)))

            def _undo() -> None:
                del self._items[start : start + len(added_tuple)]

            def _redo() -> None:
                self._items[start:start] = added_tuple

            _vmf_effect(
                frame,
                ModelChange(
                    source=self.owner,
                    property=self.property,
                    kind="add",
                    values=added_tuple,
                    indices=indices,
                ),
                _undo,
                _redo,
                insertion_size=start,
            )
        _vmf_end(frame)
        return True

    def insert(self, index: int, value: T) -> None:
        _require_index(index, len(self._items))
        checked = self._validate(value)
        if self._unique and self.contains(checked):
            raise ValueError("The value is already in this ordered set.")
        require_capacity(self._upper_bound, len(self._items) + 1)
        self._insert(index, checked)

    def set(self, index: int, value: T) -> T:
        _require_index(index, len(self._items) - 1)
        checked = self._validate(value)
        previous = self._items[index]
        if same_stored_value(previous, checked):
            return previous
        if self._unique:
            existing = self.index_of(checked)
            if existing >= 0 and existing != index:
                raise ValueError("The value is already in this ordered set at another index.")
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items[index] = checked
        if frame is not None:
            replaced(frame, self.owner, self.property, self._items, index, previous, checked)
        _vmf_end(frame)
        return previous

    def remove(self, value: Any) -> bool:
        index = self.index_of(value)
        if index < 0:
            return False
        self.remove_at(index)
        return True

    def remove_at(self, index: int) -> T:
        _require_index(index, len(self._items) - 1)
        value = self._items[index]
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items.pop(index)
        if frame is not None:
            removed(frame, self.owner, self.property, self._items, index, value)
        _vmf_end(frame)
        return value

    def clear(self) -> None:
        if not self._items:
            return
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        values = tuple(self._items)
        self._items.clear()
        if frame is not None:
            indices = tuple(range(len(values)))

            def _undo() -> None:
                self._items.extend(values)

            def _redo() -> None:
                self._items.clear()

            _vmf_effect(
                frame,
                ModelChange(
                    source=self.owner,
                    property=self.property,
                    kind="remove",
                    values=values,
                    indices=indices,
                ),
                _undo,
                _redo,
                clear=True,
            )
        _vmf_end(frame)

    def to_list(self) -> list[T]:
        return list(self._items)

    def __iter__(self) -> Iterator[T]:
        return iter(self._items)

    def __repr__(self) -> str:
        return f"ScalarList({self._items!r})"

    def _validate(self, value: Any) -> T:
        if value is None:
            if not self._nullable:
                raise TypeError("This list does not accept None elements.")
            return None  # type: ignore[return-value]
        return self._check(value)

    def _insert(self, index: int, value: T) -> None:
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items.insert(index, value)
        if frame is not None:
            inserted(frame, self.owner, self.property, self._items, index, value)
        _vmf_end(frame)


class ScalarSet(Generic[T]):
    """Unordered set of non-null scalar values with optional upper bound (Rules K1, K5)."""

    __slots__ = ("owner", "property", "_items", "_upper_bound", "_check", "__weakref__")

    def __init__(
        self,
        owner: object,
        prop: str,
        upper_bound: int = -1,
        *,
        check: Callable[[Any], T] | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._items: dict[Any, T] = {}
        self._upper_bound = _checked_upper_bound(upper_bound)
        self._check: Callable[[Any], T] = check if check is not None else _unchanged

    @property
    def count(self) -> int:
        return len(self._items)

    def __len__(self) -> int:
        return len(self._items)

    def contains(self, value: Any) -> bool:
        if value is None:
            return False
        try:
            return _scalar_key(value) in self._items
        except TypeError:
            return False

    def __contains__(self, value: object) -> bool:
        return self.contains(value)

    def add(self, value: T) -> bool:
        _require_member(value)
        checked = self._check(value)
        key = _scalar_key(checked)
        if key in self._items:
            return False
        require_capacity(self._upper_bound, len(self._items) + 1)
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items[key] = checked
        if frame is not None:
            dict_member_added(frame, self.owner, self.property, self._items, key, checked)
        _vmf_end(frame)
        return True

    def add_all(self, values: Iterable[T]) -> bool:
        added: dict[Any, T] = {}
        for raw in values:
            _require_member(raw)
            checked = self._check(raw)
            key = _scalar_key(checked)
            if key not in self._items and key not in added:
                added[key] = checked
        if not added:
            return False
        require_capacity(self._upper_bound, len(self._items) + len(added))
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items.update(added)
        if frame is not None:
            pairs = tuple(added.items())
            vals = tuple(added.values())

            def _undo() -> None:
                for k, _ in pairs:
                    self._items.pop(k, None)

            def _redo() -> None:
                for k, v in pairs:
                    self._items[k] = v

            _vmf_effect(
                frame,
                ModelChange(source=self.owner, property=self.property, kind="add", values=vals),
                _undo,
                _redo,
            )
        _vmf_end(frame)
        return True

    def remove(self, value: Any) -> bool:
        if value is None:
            return False
        try:
            key = _scalar_key(value)
        except TypeError:
            return False
        if key not in self._items:
            return False
        stored = self._items[key]
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        del self._items[key]
        if frame is not None:
            dict_member_removed(frame, self.owner, self.property, self._items, key, stored)
        _vmf_end(frame)
        return True

    def clear(self) -> None:
        if not self._items:
            return
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        pairs = tuple(self._items.items())
        vals = tuple(self._items.values())
        self._items.clear()
        if frame is not None:
            def _undo() -> None:
                for k, v in pairs:
                    self._items[k] = v

            def _redo() -> None:
                self._items.clear()

            _vmf_effect(
                frame,
                ModelChange(source=self.owner, property=self.property, kind="remove", values=vals),
                _undo,
                _redo,
                clear=True,
            )
        _vmf_end(frame)

    def to_list(self) -> list[T]:
        return list(self._items.values())

    def __iter__(self) -> Iterator[T]:
        return iter(self._items.values())

    def __repr__(self) -> str:
        return f"ScalarSet({list(self._items.values())!r})"


class ScalarMap(Generic[K, V]):
    """Insertion-ordered map of non-null scalar keys to nullable scalar values (Rules K4, K5)."""

    __slots__ = ("owner", "property", "_entries", "_upper_bound", "_key_check", "_value_check", "__weakref__")

    def __init__(
        self,
        owner: object,
        prop: str,
        upper_bound: int = -1,
        *,
        key_check: Callable[[Any], K] | None = None,
        value_check: Callable[[Any], V] | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._entries: dict[Any, tuple[K, V]] = {}
        self._upper_bound = _checked_upper_bound(upper_bound)
        self._key_check: Callable[[Any], K] = key_check if key_check is not None else _unchanged
        self._value_check: Callable[[Any], V] = value_check if value_check is not None else _unchanged

    @property
    def count(self) -> int:
        return len(self._entries)

    def __len__(self) -> int:
        return len(self._entries)

    def has(self, key: Any) -> bool:
        if key is None:
            return False
        try:
            return _scalar_key(key) in self._entries
        except TypeError:
            return False

    def __contains__(self, key: object) -> bool:
        return self.has(key)

    def get(self, key: Any, default: Any = None) -> Any:
        if key is None:
            return default
        try:
            entry = self._entries.get(_scalar_key(key))
        except TypeError:
            return default
        return default if entry is None else entry[1]

    def __getitem__(self, key: K) -> V:
        if key is None:
            raise KeyError(key)
        entry = self._entries.get(_scalar_key(key))
        if entry is None:
            raise KeyError(key)
        return entry[1]

    def __setitem__(self, key: K, value: V) -> None:
        self.put(key, value)

    def __delitem__(self, key: K) -> None:
        if not self.remove(key):
            raise KeyError(key)

    def put(self, key: K, value: V) -> V | None:
        _require_key(key)
        checked_key = self._key_check(key)
        checked_val = None if value is None else self._value_check(value)
        skey = _scalar_key(checked_key)
        existing = self._entries.get(skey)
        if existing is None:
            require_capacity(self._upper_bound, len(self._entries) + 1)
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._put(skey, checked_key, checked_val, frame)  # type: ignore[arg-type]
        _vmf_end(frame)
        return None if existing is None else existing[1]

    def add(self, key: K, value: V) -> None:
        _require_key(key)
        checked_key = self._key_check(key)
        if _scalar_key(checked_key) in self._entries:
            raise ValueError("The map already has this key.")
        self.put(checked_key, value)

    def put_all(self, entries: Mapping[K, V] | Iterable[tuple[K, V]]) -> None:
        pairs = entries.items() if isinstance(entries, Mapping) else entries
        pending: dict[Any, tuple[K, V]] = {}
        for raw_key, raw_val in pairs:
            _require_key(raw_key)
            checked_key = self._key_check(raw_key)
            checked_val = None if raw_val is None else self._value_check(raw_val)
            pending[_scalar_key(checked_key)] = (checked_key, checked_val)  # type: ignore[assignment]
        size = len(self._entries)
        for skey in pending:
            if skey not in self._entries:
                size += 1
        require_capacity(self._upper_bound, size)
        if pending:
            frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
            for skey, (k, v) in pending.items():
                self._put(skey, k, v, frame)
            _vmf_end(frame)

    def remove(self, key: Any) -> bool:
        if key is None:
            return False
        try:
            skey = _scalar_key(key)
        except TypeError:
            return False
        if skey not in self._entries:
            return False
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        if frame is not None:
            _entry_removed(frame, self.owner, self.property, self._entries, skey)
        del self._entries[skey]
        _vmf_end(frame)
        return True

    def clear(self) -> None:
        if not self._entries:
            return
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        saved = tuple(self._entries.items())
        keys = tuple(k for _, (k, _) in saved)
        vals = tuple(v for _, (_, v) in saved)
        self._entries.clear()
        if frame is not None:
            def _undo() -> None:
                for skey, pair in saved:
                    self._entries[skey] = pair

            def _redo() -> None:
                self._entries.clear()

            _vmf_effect(
                frame,
                ModelChange(
                    source=self.owner, property=self.property, kind="remove", keys=keys, values=vals
                ),
                _undo,
                _redo,
                clear=True,
            )
        _vmf_end(frame)

    def keys(self) -> Iterator[K]:
        for k, _ in self._entries.values():
            yield k

    def values(self) -> Iterator[V]:
        for _, v in self._entries.values():
            yield v

    def items(self) -> Iterator[tuple[K, V]]:
        return iter(self._entries.values())

    def entries(self) -> Iterator[tuple[K, V]]:
        return iter(self._entries.values())

    def to_dict(self) -> dict[K, V]:
        return {k: v for k, v in self._entries.values()}

    def __iter__(self) -> Iterator[K]:
        return self.keys()

    def __repr__(self) -> str:
        return f"ScalarMap({self.to_dict()!r})"

    def _put(self, skey: Any, key: K, value: V, frame: Frame | None) -> None:
        existing = self._entries.get(skey)
        if existing is not None:
            orig_key, previous = existing
            self._entries[skey] = (orig_key, value)
            if frame is not None:
                _entry_replaced(frame, self.owner, self.property, self._entries, skey, orig_key, previous, value)
        else:
            self._entries[skey] = (key, value)
            if frame is not None:
                _entry_added(frame, self.owner, self.property, self._entries, skey, key, value)


def _entry_removed(
    frame: Frame, owner: object, prop: str, entries: dict[Any, tuple[Any, Any]], skey: Any
) -> None:
    key, value = entries[skey]
    index = 0
    for i, candidate in enumerate(entries.keys()):
        if candidate == skey:
            index = i
            break

    def _undo() -> None:
        restored = list(entries.items())
        restored.insert(index, (skey, (key, value)))
        entries.clear()
        entries.update(restored)

    def _redo() -> None:
        entries.pop(skey, None)

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="remove", keys=(key,), values=(value,)),
        _undo,
        _redo,
    )


def _entry_replaced(
    frame: Frame,
    owner: object,
    prop: str,
    entries: dict[Any, tuple[Any, Any]],
    skey: Any,
    key: Any,
    previous: Any,
    stored: Any,
) -> None:
    def _undo() -> None:
        entries[skey] = (key, previous)

    def _redo() -> None:
        entries[skey] = (key, stored)

    _vmf_effect(
        frame,
        ModelChange(
            source=owner,
            property=prop,
            kind="replace",
            keys=(key,),
            values=(stored,),
            replaced=(previous,),
        ),
        _undo,
        _redo,
    )


def _entry_added(
    frame: Frame,
    owner: object,
    prop: str,
    entries: dict[Any, tuple[Any, Any]],
    skey: Any,
    key: Any,
    stored: Any,
) -> None:
    def _undo() -> None:
        entries.pop(skey, None)

    def _redo() -> None:
        entries[skey] = (key, stored)

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="add", keys=(key,), values=(stored,)),
        _undo,
        _redo,
    )
