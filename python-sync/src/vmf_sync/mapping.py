from __future__ import annotations

from dataclasses import dataclass, field, replace
from typing import Any, Callable, Generic, Iterable, Literal, TypeVar, overload

import vmf_runtime as vmf

L = TypeVar("L")
R = TypeVar("R")
T = TypeVar("T")
A = TypeVar("A")
B = TypeVar("B")
Direction = Literal["left-to-right", "right-to-left"]
Propagation = Literal["left-to-right", "right-to-left", "both"]
Deletion = Literal["reject", "propagate"]
_Mode = Literal["left-to-right", "right-to-left", "both", "check"]


@dataclass(frozen=True)
class SyncIssue:
    code: str
    rule: str
    key: str | None
    properties: tuple[str, ...]
    objects: tuple[object, ...]


@dataclass(frozen=True)
class SyncResult:
    issues: tuple[SyncIssue, ...]
    writes: int
    examined: int

    @property
    def ok(self) -> bool:
        return not self.issues


@dataclass(frozen=True)
class Link(Generic[T]):
    source: T | None
    target: T | None
    connection: object


@dataclass(frozen=True)
class _Side:
    root: object
    items: vmf.ContainmentList[Any, Any]
    key: vmf.PropertyDescriptor[Any, str | None]
    factory: Callable[[str], Any]


@dataclass(frozen=True)
class _Field:
    name: str
    props: tuple[vmf.WritableProperty[Any, Any], vmf.WritableProperty[Any, Any]]
    forward: Callable[[Any], Any]
    reverse: Callable[[Any], Any] | None


@dataclass(frozen=True)
class _Links:
    name: str
    read: tuple[Callable[[], Iterable[Link[Any]]], ...]
    write: tuple[Callable[[Any, Any], None], ...]


@dataclass
class _Row:
    key: str
    items: list[Any] = field(default_factory=lambda: [None, None])
    values: dict[str, list[Any]] = field(default_factory=dict)
    edges: dict[str, list[Any]] = field(default_factory=dict)

    def capture(self, rule: _Field) -> None:
        self.values[rule.name] = [p.get(o) if o is not None else None for p, o in zip(rule.props, self.items)]

    def matches(self, other: _Row) -> bool:
        return all(a is b for a, b in zip(self.items, other.items)) and self.values == other.values


def _issue(code: str, rule: str, key: str | None, props: tuple[str, ...], *objects: Any) -> SyncIssue:
    return SyncIssue(code, rule, key, props, tuple(o for o in objects if o is not None))


def _blank(key: str | None) -> bool:
    # Python's isspace also treats four ASCII information separators as whitespace.
    return not isinstance(key, str) or all(c.isspace() and c not in "\x1c\x1d\x1e\x1f" for c in key)


def _identity(value: T) -> T:
    return value


class SyncMapping(Generic[L, R]):
    """Pair members of two containment lists by exact string key. Conversions must be pure."""

    def __init__(self, left_root: object, left_items: vmf.ContainmentList[Any, L],
                 left_key: vmf.PropertyDescriptor[L, str | None], create_left: Callable[[str], L],
                 right_root: object, right_items: vmf.ContainmentList[Any, R],
                 right_key: vmf.PropertyDescriptor[R, str | None], create_right: Callable[[str], R]) -> None:
        if left_root is right_root or left_items is right_items:
            raise ValueError("Independent roots and item lists required")
        self._sides = (_Side(left_root, left_items, left_key, create_left),
                       _Side(right_root, right_items, right_key, create_right))
        self._keys = (left_key.name, right_key.name)
        self._fields: dict[str, _Field] = {}
        self._links: dict[str, _Links] = {}

    def _require_name(self, name: str) -> None:
        if _blank(name) or name == "items" or name in self._fields or name in self._links:
            raise ValueError(f"Invalid or duplicate rule name {name!r}")

    @overload
    def field(self, name: str, left: vmf.WritableProperty[L, A],
              right: vmf.WritableProperty[R, A]) -> SyncMapping[L, R]: ...

    @overload
    def field(self, name: str, left: vmf.WritableProperty[L, A], right: vmf.WritableProperty[R, B],
              forward: Callable[[A], B], reverse: Callable[[B], A] | None = None) -> SyncMapping[L, R]: ...

    def field(self, name: str, left: vmf.WritableProperty[L, Any], right: vmf.WritableProperty[R, Any],
              forward: Callable[..., Any] | None = None,
              reverse: Callable[..., Any] | None = None) -> SyncMapping[L, R]:
        """No conversions means identity. Supplying only forward defines a one-way field."""
        self._require_name(name)
        for side, prop in enumerate((left, right)):
            if not isinstance(prop, vmf.WritableProperty) or prop.kind != "scalar":
                raise ValueError("Expected writable scalar properties")
            if prop.name == self._keys[side] or any(f.props[side].name == prop.name for f in self._fields.values()):
                raise ValueError("Mapped fields must be independent of keys and other fields")
        if forward is None:
            if reverse is not None:
                raise ValueError("Expected a forward conversion")
            forward = reverse = _identity
        self._fields[name] = _Field(name, (left, right), forward, reverse)
        return self

    def links(self, name: str, read_left: Callable[[], Iterable[Link[L]]], write_left: Callable[[L, L | None], None],
              read_right: Callable[[], Iterable[Link[R]]], write_right: Callable[[R, R | None], None]) -> SyncMapping[L, R]:
        """Map at most one outgoing connection per item. A None target requests removal."""
        self._require_name(name)
        self._links[name] = _Links(name, (read_left, read_right), (write_left, write_right))
        return self

    def check(self) -> SyncResult:
        return _Update(self, "check", "reject").apply()

    def transform(self, direction: Direction) -> SyncResult:
        target = self._sides[_destination(direction)]
        if len(target.items):
            return SyncResult((_issue("nonempty-target", "items", None, self._keys, target.root),), 0, 0)
        return self.reconcile(direction, "reject")

    def reconcile(self, direction: Direction, deletion: Deletion) -> SyncResult:
        _destination(direction)
        return _Update(self, direction, deletion).apply()

    def open(self, propagation: Propagation, deletion: Deletion) -> SyncSession:
        if propagation != "both":
            _destination(propagation)
        # Freeze the rules for this session, even if the caller extends the mapping later.
        from copy import copy
        mapping = copy(self)
        mapping._fields = self._fields.copy()
        mapping._links = self._links.copy()
        initial = _Update(mapping, "check", deletion)
        if not initial.apply().ok:
            raise ValueError("Reconcile the models before opening a session")
        return SyncSession(mapping, propagation, deletion, initial.rows)


def _destination(direction: Direction) -> int:
    if direction == "left-to-right":
        return 1
    if direction == "right-to-left":
        return 0
    raise ValueError("Invalid direction")


class _Update:
    """Compute a complete candidate agreement before running any factory, setter or link writer."""

    def __init__(self, mapping: SyncMapping[Any, Any], mode: _Mode, deletion: Deletion,
                 previous: dict[str, _Row] | None = None, dirty: dict[str, set[str]] | None = None) -> None:
        if deletion not in ("reject", "propagate"):
            raise ValueError("Invalid deletion policy")
        self.mapping = mapping
        self.mode = mode
        self.deletion = deletion
        self.previous = previous if previous is not None else {}
        self.rows: dict[str, _Row] = {}
        self.issues: list[SyncIssue] = []
        self.create: list[tuple[_Row, int]] = []
        self.assign: list[tuple[_Row, int, _Field]] = []
        self.connect: list[tuple[_Row, int, _Links, str | None]] = []
        self.remove: set[int] = set()
        self.full = dirty is None
        if dirty is None:
            self._read()
        else:
            for key, fields in dirty.items():
                old = self.previous[key]
                row = self.rows[key] = replace(old, values=old.values.copy())
                for name in fields:
                    row.capture(mapping._fields[name])
        self.examined = len(self.rows)
        if not self.issues:
            self._plan(dirty)

    def _read(self) -> None:
        ids: tuple[dict[int, str], dict[int, str]] = ({}, {})
        for i, side in enumerate(self.mapping._sides):
            for item in side.items:
                key = side.key.get(item) if item is not None else None
                if key is None or _blank(key):
                    self.issues.append(_issue("invalid-key", "items", None, self.mapping._keys,
                                              side.root if item is None else item))
                    continue
                row = self.rows.setdefault(key, _Row(key))
                if row.items[i] is not None:
                    self.issues.append(_issue("duplicate-key", "items", key, self.mapping._keys, row.items[i], item))
                    continue
                row.items[i] = item
                ids[i][id(item)] = key
        if self.issues:
            return
        for row in self.rows.values():
            for field_rule in self.mapping._fields.values():
                row.capture(field_rule)
            for name in self.mapping._links:
                row.values[name] = [None, None]
                row.edges[name] = [None, None]
        for name, rule in self.mapping._links.items():
            for i, side in enumerate(self.mapping._sides):
                for edge in rule.read[i]():
                    source = ids[i].get(id(edge.source))
                    target = ids[i].get(id(edge.target))
                    if source is None or target is None:
                        key = side.key.get(edge.source) if edge.source is not None else None
                        self.issues.append(_issue("dangling-link", name, key, (name,), edge.source,
                                                  edge.target, edge.connection))
                        continue
                    row = self.rows[source]
                    if row.values[name][i] is not None:
                        self.issues.append(_issue("ambiguous-link", name, source, (name,), *row.items,
                                                  row.edges[name][i], edge.connection))
                    else:
                        row.values[name][i] = target
                        row.edges[name][i] = edge.connection

    def _plan(self, dirty: dict[str, set[str]] | None) -> None:
        for key, row in list(self.rows.items()):
            old = self.previous.get(key)
            if row.items[0] is None or row.items[1] is None:
                missing = 0 if row.items[0] is None else 1
                if self.mode == "check":
                    self.issues.append(_issue("missing-item", "items", key, self.mapping._keys, *row.items))
                    continue
                remove = old is not None if self.mode == "both" else missing != _destination(self.mode)
                if remove:
                    self._delete(row, old, 1 - missing)
                    continue
                self.create.append((row, missing))
            for name in row.values if dirty is None else dirty[key]:
                self._resolve(row, old, name)
        if dirty is None and not self.issues:
            for row in self.rows.values():
                for name, edges in row.edges.items():
                    target = row.values[name][0]
                    if target is not None and target not in self.rows:
                        self.issues.append(_issue("conflict", name, row.key, (name,), *row.items, *edges))

    def _delete(self, row: _Row, old: _Row | None, side: int) -> None:
        if self.mode == "both" and old is not None and any(
                values[side] != old.values[name][side] for name, values in row.values.items()):
            self.issues.append(_issue("conflict", "items", row.key, self.mapping._keys, *old.items, *row.items))
        elif self.deletion == "reject":
            self.issues.append(_issue("deletion-rejected", "items", row.key, self.mapping._keys, *row.items))
        else:
            for name, rule in self.mapping._links.items():
                if row.values[name][side] is not None:
                    self.connect.append((row, side, rule, None))
            self.remove.add(id(row.items[side]))
            del self.rows[row.key]

    def _resolve(self, row: _Row, old: _Row | None, name: str) -> None:
        prop = self.mapping._fields.get(name)
        left, right = row.values[name]
        projected = prop.forward(left) if prop and row.items[0] is not None else left
        if projected == right and (not prop or all(o is not None for o in row.items)):
            return

        def report(code: str) -> None:
            props = tuple(p.name for p in prop.props) if prop else (name,)
            self.issues.append(_issue(code, name, row.key, props, *row.items, *row.edges.get(name, [])))

        if row.items[0] is None:
            dest = 0
        elif row.items[1] is None:
            dest = 1
        elif self.mode == "check":
            report("field-difference" if prop else "link-difference")
            return
        elif self.mode == "both":
            changed_left = old is None or old.values[name][0] != left
            changed_right = old is None or old.values[name][1] != right
            if changed_left == changed_right:
                report("conflict")
                return
            dest = 1 if changed_left else 0
        else:
            dest = _destination(self.mode)

        value = projected if dest else right
        if prop:
            if not dest:
                if prop.reverse is None:
                    report("one-way")
                    return
                value = prop.reverse(right)
                if prop.forward(value) != right:
                    report("invalid-reverse")
                    return
            self.assign.append((row, dest, prop))
        elif value is None and self.deletion == "reject":
            report("deletion-rejected")
            return
        else:
            self.connect.append((row, dest, self.mapping._links[name], value))
        row.values[name][dest] = value

    def apply(self) -> SyncResult:
        if self.issues:
            return SyncResult(tuple(self.issues), 0, self.examined)
        writes = 0
        for row, i in self.create:
            side = self.mapping._sides[i]
            item = side.factory(row.key)
            if item is None or side.key.get(item) != row.key or vmf.containment_link_of(item).owner is not None:
                raise ValueError(f"Expected a new unattached item with key {row.key!r}")
            row.items[i] = item
            side.items.add(item)
            writes += 1
        for row, i, prop in self.assign:
            value = row.values[prop.name][i]
            if prop.props[i].get(row.items[i]) != value:
                prop.props[i].set(row.items[i], value)
                writes += 1
        for row, i, link, target in self.connect:
            link.write[i](row.items[i], None if target is None else self.rows[target].items[i])
            writes += 1
        if self.remove:
            for side in self.mapping._sides:
                for index in reversed(range(len(side.items))):
                    if id(side.items[index]) in self.remove:
                        del side.items[index]
                        writes += 1
        if writes and self.mode != "check" and self.full:
            self.rows = self.verify(self.rows)
        return SyncResult((), writes, self.examined)

    def verify(self, expected: dict[str, _Row]) -> dict[str, _Row]:
        actual = _Update(self.mapping, "check", "reject")
        if (actual.issues or expected.keys() != actual.rows.keys()
                or any(not row.matches(actual.rows[key]) for key, row in expected.items())):
            raise RuntimeError("Unexpected model changes during synchronization")
        return actual.rows


class SyncSession:
    """Explicit flush boundaries, with retry after conflicts. A thrown error ends the session."""

    def __init__(self, mapping: SyncMapping[Any, Any], mode: Propagation, deletion: Deletion,
                 agreement: dict[str, _Row]) -> None:
        self._mapping: SyncMapping[Any, Any] | None = mapping
        self._mode = mode
        self._deletion = deletion
        self._agreement = agreement
        self._dirty: dict[str, set[str]] = {}
        self._structural = False
        self._flushing = False
        self._index()
        self._stop: list[Callable[[], None]] = []
        try:
            for side in mapping._sides:
                self._stop.append(vmf.changes_of(side.root).add_listener(self._changed, "recursive"))
        except BaseException:
            self.close()
            raise

    def _index(self) -> None:
        self._owners = {id(item): (key, i) for key, row in self._agreement.items()
                        for i, item in enumerate(row.items)}

    def _changed(self, change: vmf.ModelChange) -> None:
        if self._structural or self._mapping is None:
            return
        owner = self._owners.get(id(change.source))
        if owner is not None:
            key, i = owner
            for name, rule in self._mapping._fields.items():
                if rule.props[i].select(change) is not None:
                    self._dirty.setdefault(key, set()).add(name)
                    return
        self._structural = True

    def flush(self) -> SyncResult:
        if self._mapping is None or self._flushing:
            raise RuntimeError("Session is closed or already flushing")
        if not self._structural and not self._dirty:
            return SyncResult((), 0, 0)
        self._flushing = True
        try:
            update = _Update(self._mapping, self._mode, self._deletion, self._agreement,
                             None if self._structural else self._dirty)
            result = update.apply()
            if not result.ok:
                return result
            if update.full:
                self._agreement = update.rows
                self._index()
            else:
                self._agreement.update(update.rows)
                # Keep observing while applying. A synchronous listener can modify another pair.
                if self._structural:
                    self._agreement = update.verify(self._agreement)
                    self._index()
                else:
                    for key, fields in self._dirty.items():
                        row = self._agreement[key]
                        for name in fields:
                            rule = self._mapping._fields[name]
                            if [p.get(o) for p, o in zip(rule.props, row.items)] != row.values[name]:
                                raise RuntimeError("Unexpected field changes during synchronization")
            self._dirty.clear()
            self._structural = False
            return result
        except BaseException:
            self.close()
            raise
        finally:
            self._flushing = False

    def close(self) -> None:
        for stop in self._stop:
            stop()
        self._stop.clear()
        self._mapping = None
        self._dirty.clear()
        self._owners.clear()
        self._agreement.clear()

    def __enter__(self) -> SyncSession:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()
