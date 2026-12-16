"""Containment-scoped incremental queries and property warnings for VMF (W1-W4)."""

from __future__ import annotations

from collections import deque
from collections.abc import Callable, Iterator, Sequence
from dataclasses import dataclass, replace
from types import TracebackType
from typing import Generic, TypeVar, cast

import vmf_runtime as vmf

__all__ = ["LiveQuery", "ModelQuery", "QueryDelta", "QueryIssue"]

T = TypeVar("T")
V = TypeVar("V")


@dataclass(frozen=True, slots=True, eq=False)
class QueryDelta(Generic[T]):
    """Membership changes by identity. Reread issues when a warning moves or changes."""

    added: tuple[T, ...]
    removed: tuple[T, ...]
    issues_changed: bool


@dataclass(frozen=True, slots=True, kw_only=True)
class QueryIssue(vmf.ValidationIssue, Generic[T]):
    object: T
    property: vmf.ModelProperty


@dataclass(frozen=True, slots=True)
class _Condition(Generic[T]):
    matches: Callable[[vmf.ModelChange], bool]
    test: Callable[[T], bool]


@dataclass(frozen=True, slots=True)
class _Rule(Generic[T]):
    condition: _Condition[T]
    bind: Callable[[T], vmf.ModelProperty]
    code: str
    message: str


def _condition(prop: vmf.PropertyDescriptor[T, V], test: Callable[[V], bool]) -> _Condition[T]:
    return _Condition(lambda change: prop.select(change) is not None, lambda item: test(prop.get(item)))


@dataclass(frozen=True, slots=True)
class ModelQuery(Generic[T]):
    """Reusable definition. Each predicate must be a pure function of its one declared dependency."""

    root: object
    model_type: type[T]
    registry: vmf.SnapshotRegistry
    _filter: _Condition[T] | None = None
    _rule: _Rule[T] | None = None

    def __post_init__(self) -> None:
        if vmf.is_read_only_view(self.root):
            raise TypeError("Observe the original model root.")
        if issubclass(self.model_type, vmf.ReadOnlyView):
            raise TypeError("Select the original model type.")

    def where(self, prop: vmf.PropertyDescriptor[T, V], test: Callable[[V], bool]) -> ModelQuery[T]:
        if self._filter is not None:
            raise ValueError("The query already has a filter.")
        return replace(self, _filter=_condition(prop, test))

    def warn_when(
        self, prop: vmf.PropertyDescriptor[T, V], test: Callable[[V], bool], code: str, message: str
    ) -> ModelQuery[T]:
        """Evaluate independently of filter membership, including candidates outside the result."""
        if self._rule is not None:
            raise ValueError("The query already has a warning rule.")
        if not code.strip():
            raise ValueError("A warning needs a code.")
        return replace(self, _rule=_Rule(_condition(prop, test), prop.bind, code, message))

    def observe(self) -> LiveQuery[T]:
        return LiveQuery(self)


_CONTAINMENTS = ("containment", "containmentList", "containmentSet")
_FILTER = 1
_WARNING = 2
_BOTH = _FILTER | _WARNING


def _pointer(name: str) -> str:
    return "/" + name.replace("~", "~0").replace("/", "~1")


def _structural(registry: vmf.SnapshotRegistry, change: vmf.ModelChange) -> bool:
    return any(
        prop.kind in _CONTAINMENTS and (prop.name or prop.wire_name) == change.property
        for prop in registry.type_for_class(type(change.source)).properties
    )


def _locations(query: ModelQuery[T], attachments: set[int]) -> Iterator[tuple[T, str, str, bool]]:
    # Keep both the Python attribute path and the logical JSON pointer used by VMF validation.
    stack = [(query.root, "", "", False)]
    seen: set[int] = set()
    while stack:
        model, path, model_path, attached = stack.pop()
        if id(model) in seen:
            continue
        seen.add(id(model))
        attached = attached or id(model) in attachments
        if vmf.is_instance(model, query.model_type):
            yield cast(T, model), path, model_path, attached
        children: list[tuple[object, str, str, bool]] = []
        for prop in query.registry.type_for_class(type(model)).properties:
            if prop.kind not in _CONTAINMENTS:
                continue
            value = prop.get(model)
            if value is None:
                continue
            name = prop.name or prop.wire_name
            member, logical = path + (prop.member_name or name), model_path + _pointer(name)
            if prop.kind == "containment":
                children.append((value, member + ".", logical, attached))
            else:
                for i, child in enumerate(value):
                    if child is not None:
                        children.append((child, f"{member}[{i}].", f"{logical}/{i}", attached))
        stack.extend(reversed(children))


@dataclass(slots=True, eq=False)
class _Row(Generic[T]):
    item: T
    position: int
    path: str
    model_path: str
    included: bool
    issue: QueryIssue[T] | None


def _evaluate(
    query: ModelQuery[T], item: T, position: int, path: str, model_path: str, old: _Row[T] | None, flags: int
) -> _Row[T]:
    included = old.included if old else True
    if flags & _FILTER and query._filter is not None:
        included = query._filter.test(item)
    rule = query._rule
    issue: QueryIssue[T] | None = None
    if rule is not None:
        previous = old.issue if old else None
        report = rule.condition.test(item) if flags & _WARNING else previous is not None
        if report:
            if old and old.model_path == model_path and previous is not None:
                issue = previous
            else:
                prop = rule.bind(item)
                issue = QueryIssue(
                    object=item, property=prop, severity="warning", code=rule.code, model_code=rule.code,
                    path=path + prop.member_name, model_path=model_path + _pointer(prop.name), message=rule.message,
                )
    return _Row(item, position, path, model_path, included, issue)


class _Changes(Generic[T]):
    def __init__(self) -> None:
        self.added: list[_Row[T]] = []
        self.removed: list[_Row[T]] = []
        self.issues_changed = False

    def compare(self, old: _Row[T] | None, current: _Row[T] | None) -> None:
        if current and current.included and not (old and old.included):
            self.added.append(current)
        if old and old.included and not (current and current.included):
            self.removed.append(old)
        if (old.issue if old else None) is not (current.issue if current else None):
            self.issues_changed = True

    def snapshot(self) -> QueryDelta[T]:
        def ordered(rows: list[_Row[T]]) -> tuple[T, ...]:
            return tuple(row.item for row in sorted(rows, key=lambda row: row.position))

        return QueryDelta(ordered(self.added), ordered(self.removed), self.issues_changed)


@dataclass(slots=True, eq=False)
class _Subscription(Generic[T]):
    callback: Callable[[QueryDelta[T]], None] | None


class LiveQuery(Generic[T]):
    """A single-writer observation. Use as a context manager or call close()."""

    def __init__(self, query: ModelQuery[T]) -> None:
        stream = None if vmf.model_type_of(query.root).immutable else vmf.changes_of(query.root)
        if stream and (stream.is_editing or stream.is_in_atomic_edit):
            raise RuntimeError("Start observing outside an edit.")
        self._query: ModelQuery[T] | None = query
        # The row holds its item alive. Never key by a mutable model's content hash.
        self._rows: dict[int, _Row[T]] = {}
        self._count = 0
        self._items: tuple[T, ...] | None = None
        self._issues: tuple[QueryIssue[T], ...] | None = None
        self._listeners: list[_Subscription[T]] = []
        self._notifications: deque[tuple[QueryDelta[T], tuple[_Subscription[T], ...]]] = deque()
        self._publishing = False
        self._pending: list[vmf.ModelChange] | None = None
        self._stops: list[Callable[[], None]] = []
        self._rebuild(query, {}, set())
        if stream is None:
            return

        def immediate(change: vmf.ModelChange) -> None:
            if self._query is None or stream.is_editing:
                return
            if self._pending is not None:
                self._pending.append(change)
            elif _structural(self._query.registry, change):
                # Include initialization by a later insertion listener.
                self._pending = [change]
                stream.when_observation_ready(self._flush)
            else:
                self._refresh((change,))

        self._stops.append(stream.after_edit(lambda batch: self._refresh(batch.changes)))
        self._stops.append(stream.add_listener(immediate))

    @property
    def count(self) -> int:
        return self._count

    @property
    def items(self) -> tuple[T, ...]:
        if self._items is None:
            self._items = tuple(row.item for row in self._rows.values() if row.included)
        return self._items

    @property
    def issues(self) -> tuple[QueryIssue[T], ...]:
        if self._issues is None:
            self._issues = tuple(row.issue for row in self._rows.values() if row.issue is not None)
        return self._issues

    def on_changed(self, callback: Callable[[QueryDelta[T]], None]) -> Callable[[], None]:
        if self._query is None:
            raise RuntimeError("Query is closed.")
        listeners = self._listeners
        entry = _Subscription(callback)
        listeners.append(entry)

        def unsubscribe() -> None:
            if entry.callback is not None:
                entry.callback = None
                listeners.remove(entry)

        return unsubscribe

    def _flush(self) -> None:
        pending, self._pending = self._pending, None
        if pending:
            self._refresh(pending)

    def _refresh(self, events: Sequence[vmf.ModelChange]) -> None:
        query = self._query
        if query is None:
            return
        dirty: dict[int, int] = {}
        attachments: set[int] | None = None
        for change in events:
            if _structural(query.registry, change):
                # A detached subtree may have changed outside our stream before reattachment.
                if attachments is None:
                    attachments = set()
                if change.kind == "set":
                    attachments.add(id(change.new_value))
                elif change.kind in ("add", "replace"):
                    attachments.update(id(value) for value in change.values or ())
            key = id(change.source)
            if key not in self._rows:
                continue
            flags = 0
            if query._filter and query._filter.matches(change):
                flags |= _FILTER
            if query._rule and query._rule.condition.matches(change):
                flags |= _WARNING
            if flags:
                dirty[key] = dirty.get(key, 0) | flags
        if attachments is None and not dirty:
            return
        changes: _Changes[T] = _Changes()
        try:
            if attachments is not None:
                self._rebuild(query, dirty, attachments, changes)
                self._items = self._issues = None
            else:
                for key, flags in dirty.items():
                    old = self._rows[key]
                    current = _evaluate(query, old.item, old.position, old.path, old.model_path, old, flags)
                    self._rows[key] = current
                    changes.compare(old, current)
                self._count += len(changes.added) - len(changes.removed)
                if changes.added or changes.removed:
                    self._items = None
                if changes.issues_changed:
                    self._issues = None
        except BaseException:
            self.close()
            raise
        if self._listeners and (changes.added or changes.removed or changes.issues_changed):
            self._publish(changes.snapshot())

    def _rebuild(
        self, query: ModelQuery[T], dirty: dict[int, int], attached: set[int], changes: _Changes[T] | None = None
    ) -> None:
        rows: dict[int, _Row[T]] = {}
        count = 0
        for item, path, model_path, attached_here in _locations(query, attached):
            key = id(item)
            old = self._rows.get(key)
            flags = _BOTH if old is None or attached_here else dirty.get(key, 0)
            current = _evaluate(query, item, len(rows), path, model_path, old, flags)
            rows[key] = current
            count += int(current.included)
            if changes:
                changes.compare(old, current)
        if changes:
            for key, old in self._rows.items():
                if key not in rows:
                    changes.compare(old, None)
        self._rows = rows
        self._count = count

    def _publish(self, delta: QueryDelta[T]) -> None:
        # A listener can issue another edit. Snapshot the recipients at the time of each change.
        self._notifications.append((delta, tuple(self._listeners)))
        if self._publishing:
            return
        self._publishing = True
        failure: BaseException | None = None
        try:
            while self._notifications:
                change, listeners = self._notifications.popleft()
                for entry in listeners:
                    if entry.callback is not None:
                        try:
                            entry.callback(change)
                        except BaseException as error:
                            if failure is None:
                                failure = error
        finally:
            self._publishing = False
        if failure is not None:
            raise failure

    def close(self) -> None:
        for stop in self._stops:
            stop()
        self._stops.clear()
        self._query = self._pending = None
        self._rows.clear()
        self._count = 0
        self._items = self._issues = None
        self._notifications.clear()
        for listener in self._listeners:
            listener.callback = None
        self._listeners.clear()

    def __enter__(self) -> LiveQuery[T]:
        if self._query is None:
            raise RuntimeError("Query is closed.")
        return self

    def __exit__(
        self, exc_type: type[BaseException] | None, exc: BaseException | None, tb: TracebackType | None
    ) -> None:
        self.close()
