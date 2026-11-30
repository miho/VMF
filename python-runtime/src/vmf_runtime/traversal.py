"""Depth-first graph traversal, enter/exit visitors, and writable cursors (Rules G1-G6)."""

from __future__ import annotations

from collections.abc import Callable, Iterator
from typing import Any, Literal

from ._identity import IdentitySet
from .model_types import is_instance
from .relationships import (
    ContainmentList,
    ContainmentSet,
    ContainmentSlot,
    ReferenceList,
    ReferenceSet,
    _vmf_containment_slot_of,
)
from .snapshot_registry import SnapshotProperty, SnapshotRegistry, SnapshotType
from .views import is_read_only_view, read_only, unwrap_read_only

ModelTraversalStrategy = Literal[
    "containmentTree",
    "uniqueNode",
    "uniqueProperty",
    "containment_tree",
    "unique_node",
    "unique_property",
]

_STRATEGY_MAP: dict[str, str] = {
    "containmentTree": "containmentTree",
    "containment_tree": "containmentTree",
    "uniqueNode": "uniqueNode",
    "unique_node": "uniqueNode",
    "uniqueProperty": "uniqueProperty",
    "unique_property": "uniqueProperty",
}


def _normalize_strategy(strategy: str) -> str:
    canonical = _STRATEGY_MAP.get(strategy)
    if canonical is None:
        raise ValueError(f"Unknown traversal strategy '{strategy}'.")
    return canonical


class _TraversalFrame:
    __slots__ = ("identity", "snap_type", "prop_index", "iterator")

    def __init__(self, identity: object, snap_type: SnapshotType) -> None:
        self.identity = identity
        self.snap_type = snap_type
        self.prop_index = 0
        self.iterator: Iterator[Any] | None = None


class _VisitFrame(_TraversalFrame):
    __slots__ = ("projected",)

    def __init__(self, identity: object, snap_type: SnapshotType, projected: object) -> None:
        super().__init__(identity, snap_type)
        self.projected = projected


def traverse(
    root: object,
    registry: SnapshotRegistry,
    strategy: ModelTraversalStrategy = "unique_node",
) -> Iterator[object]:
    """Traverses the model graph depth-first in VMF property order (Rules G1, G2)."""
    canon = _normalize_strategy(strategy)
    identity, snap_type, viewed = _bind_root(root, registry)
    expanded: IdentitySet[object] = IdentitySet()

    def _project(val: object) -> object:
        return read_only(val) if viewed else val

    if not snap_type.immutable:
        expanded.add(identity)
    yield _project(identity)

    stack: list[_TraversalFrame] = [_TraversalFrame(identity, snap_type)]
    while stack:
        frame = stack[-1]
        child: object | None = None
        if frame.iterator is not None:
            try:
                step_val = next(frame.iterator)
            except StopIteration:
                frame.iterator = None
                continue
            if _is_model_obj(step_val):
                child = step_val
            else:
                continue
        else:
            props = frame.snap_type.properties
            found = False
            while frame.prop_index < len(props):
                prop = props[frame.prop_index]
                frame.prop_index += 1
                if not _follows_edge(prop, canon):
                    continue
                val = prop.get(frame.identity)
                if val is None:
                    continue
                if prop.kind in ("containment", "reference"):
                    if _is_model_obj(val):
                        child = val
                        found = True
                        break
                else:
                    frame.iterator = iter(val)
                    found = True
                    break
            if not found:
                stack.pop()
                continue
            if child is None:
                continue

        child_identity = unwrap_read_only(child)
        child_type = _type_of(child_identity, registry)
        first = child_type.immutable or (child_identity not in expanded)
        if first and not child_type.immutable:
            expanded.add(child_identity)
        if first or canon != "uniqueNode":
            yield _project(child_identity)
        if first:
            stack.append(_TraversalFrame(child_identity, child_type))


def visit(
    root: object,
    registry: SnapshotRegistry,
    on_enter: Callable[[object], None],
    on_exit: Callable[[object], None],
    strategy: ModelTraversalStrategy = "unique_node",
) -> None:
    """Visits expanded nodes with paired LIFO depth-first callbacks (Rules G2, G3)."""
    canon = _normalize_strategy(strategy)
    if not callable(on_enter) or not callable(on_exit):
        raise TypeError("Traversal callbacks must be callable.")
    identity, snap_type, viewed = _bind_root(root, registry)
    expanded: IdentitySet[object] = IdentitySet()

    def _project(val: object) -> object:
        return read_only(val) if viewed else val

    if not snap_type.immutable:
        expanded.add(identity)
    projected_root = _project(identity)
    on_enter(projected_root)

    stack: list[_VisitFrame] = [_VisitFrame(identity, snap_type, projected_root)]
    while stack:
        frame = stack[-1]
        child: object | None = None
        if frame.iterator is not None:
            try:
                step_val = next(frame.iterator)
            except StopIteration:
                frame.iterator = None
                continue
            if _is_model_obj(step_val):
                child = step_val
            else:
                continue
        else:
            props = frame.snap_type.properties
            found = False
            while frame.prop_index < len(props):
                prop = props[frame.prop_index]
                frame.prop_index += 1
                if not _follows_edge(prop, canon):
                    continue
                val = prop.get(frame.identity)
                if val is None:
                    continue
                if prop.kind in ("containment", "reference"):
                    if _is_model_obj(val):
                        child = val
                        found = True
                        break
                else:
                    frame.iterator = iter(val)
                    found = True
                    break
            if not found:
                stack.pop()
                on_exit(frame.projected)
                continue
            if child is None:
                continue

        child_identity = unwrap_read_only(child)
        child_type = _type_of(child_identity, registry)
        first = child_type.immutable or (child_identity not in expanded)
        if first:
            if not child_type.immutable:
                expanded.add(child_identity)
            projected_child = _project(child_identity)
            on_enter(projected_child)
            stack.append(_VisitFrame(child_identity, child_type, projected_child))


def open_containment_cursor(root: object, registry: SnapshotRegistry) -> ModelGraphCursor:
    """Opens a writable depth-first cursor over the containment edges of `root` (Rules G4-G6)."""
    return open_graph_cursor(root, registry, "containment_tree")


def open_graph_cursor(
    root: object,
    registry: SnapshotRegistry,
    strategy: ModelTraversalStrategy = "unique_node",
) -> ModelGraphCursor:
    """Opens a writable depth-first cursor over `root` (Rules G4-G6)."""
    canon = _normalize_strategy(strategy)
    identity, snap_type, viewed = _bind_root(root, registry)
    if viewed or snap_type.immutable:
        raise TypeError("A writable cursor requires a mutable model root.")
    return ModelGraphCursor(identity, snap_type, registry, canon)


class _CursorFrame:
    __slots__ = ("owner", "field", "sequence", "index", "parent")

    def __init__(
        self,
        owner: _CursorEdge,
        field: int,
        sequence: _CursorSequence | None,
        index: int,
        parent: _CursorFrame | None,
    ) -> None:
        self.owner = owner
        self.field = field
        self.sequence = sequence
        self.index = index
        self.parent = parent


class _CursorStep:
    __slots__ = ("edge", "rest")

    def __init__(self, edge: _CursorEdge, rest: _CursorFrame | None) -> None:
        self.edge = edge
        self.rest = rest


class _CursorSequence:
    __slots__ = ("collection", "editable", "_versioned", "_ref_list", "_fallback", "_allow_indexed", "_version")

    def __init__(self, collection: object, allow_indexed: bool) -> None:
        self.collection = collection
        self._allow_indexed = allow_indexed
        self.editable: ContainmentList[Any, Any] | ReferenceList[Any] | None = None
        self._versioned: Any = None
        self._ref_list: ReferenceList[Any] | None = None
        self._fallback: tuple[Any, ...] | None = None
        self._version = 0

        if isinstance(collection, ContainmentList):
            self.editable = collection
            self._versioned = collection
            self.refresh()
        elif isinstance(collection, ReferenceList):
            self.editable = collection
            self._versioned = collection
            self._ref_list = collection
            self.refresh()
        elif isinstance(collection, (ContainmentSet, ReferenceSet)):
            self._versioned = collection
            self._fallback = tuple(collection.to_list())
            self.refresh()
        else:
            self._fallback = tuple(collection)  # type: ignore[arg-type]

    @property
    def can_edit_position(self) -> bool:
        return self.editable is not None

    @property
    def count(self) -> int:
        return self.editable.count if self.editable is not None else len(self._fallback)  # type: ignore[arg-type]

    @property
    def is_live(self) -> bool:
        return self._versioned is None or self._current_version == self._version

    @property
    def _current_version(self) -> int:
        if self._allow_indexed and self._ref_list is not None:
            return self._ref_list._vmf_structure_version
        return self._versioned._vmf_version

    def at(self, index: int) -> Any:
        return self.editable.at(index) if self.editable is not None else self._fallback[index]  # type: ignore[index]

    def refresh(self) -> None:
        if self._versioned is not None:
            self._version = self._current_version

    def require_live(self) -> None:
        if not self.is_live:
            raise _stale_error()


class _CursorEdge:
    __slots__ = (
        "model",
        "snap_type",
        "owner",
        "prop",
        "sequence",
        "index",
        "insertion_index",
        "inserted",
        "expected",
        "slot",
        "_slot_version",
    )

    def __init__(
        self,
        model: object,
        snap_type: SnapshotType,
        owner: _CursorEdge | None,
        prop: SnapshotProperty | None,
        sequence: _CursorSequence | None,
        index: int,
    ) -> None:
        self.model = model
        self.snap_type = snap_type
        self.owner = owner
        self.prop = prop
        self.sequence = sequence
        self.index = index
        self.insertion_index = index + 1
        self.inserted = False
        self.expected: object | None = model
        self.slot: ContainmentSlot[Any, Any] | None = None
        self._slot_version = 0
        if sequence is None and owner is not None and prop is not None and prop.kind == "containment":
            self.slot = _vmf_containment_slot_of(owner.model, prop.name or prop.wire_name)
            self._slot_version = self.slot._vmf_version if self.slot is not None else 0

    @property
    def _has_writable_owner(self) -> bool:
        return self.owner is not None and not self.owner.snap_type.immutable

    @property
    def can_insert_after(self) -> bool:
        return self._has_writable_owner and self.sequence is not None and self.sequence.can_edit_position

    @property
    def can_replace(self) -> bool:
        if not self._has_writable_owner or self.prop is None:
            return False
        if self.sequence is None:
            return self.prop.kind in ("containment", "reference")
        return self.sequence.can_edit_position and not self.inserted

    def complete_insertion(self) -> None:
        self.inserted = True
        self.insertion_index += 1

    def refresh(self) -> None:
        if self.sequence is not None:
            self.sequence.refresh()
        if self.slot is not None:
            self._slot_version = self.slot._vmf_version

    def read(self) -> Any:
        if self.sequence is not None:
            return self.sequence.at(self.index)
        return self.prop.get(self.owner.model)  # type: ignore[union-attr]

    def is_live(self, include_ancestors: bool) -> bool:
        edge: _CursorEdge | None = self
        while edge is not None and edge.owner is not None:
            if edge.sequence is not None:
                if not edge.sequence.is_live or edge.index >= edge.sequence.count:
                    return False
                if edge.sequence.collection is not edge.prop.get(edge.owner.model):  # type: ignore[union-attr]
                    return False
            if edge.slot is not None and edge.slot._vmf_version != edge._slot_version:
                return False
            if edge.read() is not edge.expected:
                return False
            if not include_ancestors:
                return True
            edge = edge.owner
        return True

    def require_live(self, include_ancestors: bool) -> None:
        if not self.is_live(include_ancestors):
            raise _stale_error()


class ModelGraphCursor:
    """Writable depth-first cursor supporting replace_current and insert_after_current (Rules G4-G6)."""

    __slots__ = (
        "_registry",
        "_strategy",
        "_expanded",
        "_root",
        "_remaining",
        "_current",
        "_pending",
        "_expanding_current",
        "_ended",
        "_closed",
        "_editing",
    )

    def __init__(
        self, root: object, snap_type: SnapshotType, registry: SnapshotRegistry, strategy: str
    ) -> None:
        self._registry = registry
        self._strategy = strategy
        self._expanded: IdentitySet[object] = IdentitySet()
        self._root = _CursorEdge(root, snap_type, None, None, None, 0)
        self._remaining: _CursorFrame | None = None
        self._current: _CursorEdge | None = None
        self._pending: _CursorStep | None = None
        self._expanding_current = False
        self._ended = False
        self._closed = False
        self._editing = False

    def __enter__(self) -> ModelGraphCursor:
        return self

    def __exit__(self, *_exc: Any) -> Literal[False]:
        self.close()
        return False

    @property
    def current(self) -> object:
        self._require_open()
        if self._current is None:
            raise RuntimeError("The cursor is not positioned on an object.")
        return self._current.model

    @property
    def can_replace(self) -> bool:
        return self._current is not None and self._current.can_replace and self._selection_is_live()

    @property
    def can_insert_after(self) -> bool:
        return self._current is not None and self._current.can_insert_after and self._selection_is_live()

    def peek(self) -> object | None:
        step = self._peek_step()
        return None if step is None else step.edge.model

    def move_next(self) -> bool:
        step = self._peek_step()
        if step is None:
            self._current = None
            self._expanding_current = False
            self._ended = True
            return False
        self._current = step.edge
        first = step.edge.snap_type.immutable or (step.edge.model not in self._expanded)
        if first and not step.edge.snap_type.immutable:
            self._expanded.add(step.edge.model)
        self._expanding_current = first
        self._remaining = _CursorFrame(step.edge, 0, None, 0, step.rest) if first else step.rest
        self._pending = None
        return True

    def replace_current(self, replacement: object | None) -> None:
        edge = self._editable_edge(insert=False)
        self._check_child(edge, replacement)
        if edge.prop.kind != "referenceList" and edge.expected is replacement:  # type: ignore[union-attr]
            return
        lst = edge.sequence.editable if edge.sequence is not None else None
        count = lst.count if lst is not None else 0
        list_version = lst._vmf_version if lst is not None else 0
        slot_version = edge.slot._vmf_version if edge.slot is not None else None

        def _op() -> None:
            if lst is not None:
                lst.set(edge.index, replacement)
            elif edge.prop.kind in ("containment", "reference"):  # type: ignore[union-attr]
                edge.prop.set(edge.owner.model, replacement)  # type: ignore[union-attr,misc]

        def _update() -> bool:
            if lst is not None and (lst.count != count or lst._vmf_version == list_version):
                return False
            if slot_version is not None and edge.slot._vmf_version == slot_version:  # type: ignore[union-attr]
                return False
            if edge.read() is not replacement:
                return False
            edge.expected = replacement
            edge.refresh()
            if self._is_containment_traversal:
                self._prune_replaced_containment(edge, replacement)
            return True

        self._run_edit(_op, _update)

    def insert_after_current(self, child: object) -> None:
        edge = self._editable_edge(insert=True)
        self._check_child(edge, child)
        lst = edge.sequence.editable  # type: ignore[union-attr]
        assert lst is not None
        if _is_containment_property(edge.prop) and lst.contains(child):  # type: ignore[arg-type]
            raise ValueError("Inserting here would reposition a child already owned by this list.")
        insert_index = edge.insertion_index
        count = lst.count
        list_version = lst._vmf_version

        def _op() -> None:
            lst.insert(insert_index, child)

        def _update() -> bool:
            if (
                lst.count != count + 1
                or lst._vmf_version == list_version
                or lst.at(insert_index) is not child
                or edge.read() is not edge.expected
            ):
                return False
            self._advance_after_insertion(edge)
            return True

        self._run_edit(_op, _update)

    def close(self) -> None:
        if self._closed:
            return
        if self._editing:
            raise RuntimeError("The cursor cannot be closed while an edit is in progress.")
        self._closed = True
        self._current = None
        self._remaining = None
        self._pending = None
        self._expanded.clear()

    @property
    def _is_containment_traversal(self) -> bool:
        return self._strategy == "containmentTree"

    def _selection_is_live(self) -> bool:
        if self._closed or self._editing or self._current is None:
            return False
        if not self._current.is_live(self._is_containment_traversal):
            return False
        return (
            not self._is_containment_traversal
            or self._pending is None
            or self._pending.edge.is_live(True)
        )

    def _editable_edge(self, *, insert: bool) -> _CursorEdge:
        self._require_idle()
        edge = self._current
        if edge is None:
            raise RuntimeError("The cursor is not positioned on a model slot.")
        edge.require_live(self._is_containment_traversal)
        if self._is_containment_traversal and self._pending is not None:
            self._pending.edge.require_live(True)
        if not (edge.can_insert_after if insert else edge.can_replace):
            raise RuntimeError("This traversal edge does not support the requested edit.")
        return edge

    def _check_child(self, edge: _CursorEdge, child: object | None) -> None:
        prop = edge.prop
        assert prop is not None
        if child is None:
            if edge.sequence is not None:
                raise TypeError("Ordered model lists do not accept None elements.")
            return
        if not _is_model_obj(child):
            raise TypeError("Expected a model object.")
        if is_read_only_view(child):
            raise TypeError("Expected a writable model object.")
        target_type = _type_of(child, self._registry)
        if _is_containment_property(prop) and target_type.immutable:
            raise TypeError("Immutable objects cannot be placed in a containment property.")
        expected = prop.model_type()  # type: ignore[misc]
        if not is_instance(child, expected):
            raise TypeError(f"Expected a model object compatible with '{expected.__name__}'.")

    def _run_edit(self, operation: Callable[[], None], update: Callable[[], bool]) -> None:
        self._editing = True
        completed = False
        try:
            operation()
            completed = True
        finally:
            self._editing = False
            self._pending = None
            if completed and not update():
                raise _stale_error()

    def _prune_replaced_containment(self, selected: _CursorEdge, replacement: object | None) -> None:
        if (
            not self._expanding_current
            or self._remaining is None
            or self._remaining.owner is not selected
            or replacement is selected.model
        ):
            return
        self._remaining = self._remaining.parent
        self._expanding_current = False

    def _advance_after_insertion(self, edge: _CursorEdge) -> None:
        edge.sequence.refresh()  # type: ignore[union-attr]
        edge.complete_insertion()
        frame = self._remaining
        if frame is None:
            return
        if self._expanding_current:
            if frame.parent is not None:
                p = frame.parent
                frame.parent = _CursorFrame(p.owner, p.field, p.sequence, p.index + 1, p.parent)
        else:
            self._remaining = _CursorFrame(frame.owner, frame.field, frame.sequence, frame.index + 1, frame.parent)

    def _peek_step(self) -> _CursorStep | None:
        self._require_idle()
        if self._ended:
            return None
        if not self._is_containment_traversal:
            return _CursorStep(self._root, None) if self._current is None else self._find_next()
        if self._current is not None:
            self._current.require_live(True)
        if self._pending is None:
            self._pending = _CursorStep(self._root, None) if self._current is None else self._find_next()
        if self._pending is not None:
            self._pending.edge.require_live(True)
        return self._pending

    def _find_next(self) -> _CursorStep | None:
        frame = self._remaining
        while frame is not None:
            owner = frame.owner
            props = owner.snap_type.properties
            if frame.field >= len(props):
                frame = frame.parent
                continue
            prop = props[frame.field]
            if not _follows_edge(prop, self._strategy):
                frame = _CursorFrame(owner, frame.field + 1, None, 0, frame.parent)
                continue
            next_field = _CursorFrame(owner, frame.field + 1, None, 0, frame.parent)
            if prop.kind in ("containment", "reference"):
                child = prop.get(owner.model)
                if _is_model_obj(child):
                    nxt = self._next_model(child)
                    if nxt is not None:
                        return _CursorStep(
                            _CursorEdge(nxt[0], nxt[1], owner, prop, None, 0),
                            next_field,
                        )
            else:
                collection = prop.get(owner.model)
                if collection is not None:
                    seq = frame.sequence or _CursorSequence(
                        collection,
                        not self._is_containment_traversal and not _is_containment_property(prop),
                    )
                    seq.require_live()
                    if seq.collection is not collection:
                        raise _stale_error()
                    for idx in range(frame.index, seq.count):
                        member = seq.at(idx)
                        if not _is_model_obj(member):
                            continue
                        nxt = self._next_model(member)
                        if nxt is None:
                            continue
                        return _CursorStep(
                            _CursorEdge(nxt[0], nxt[1], owner, prop, seq, idx),
                            _CursorFrame(owner, frame.field, seq, idx + 1, frame.parent),
                        )
            frame = next_field
        return None

    def _next_model(self, value: object) -> tuple[object, SnapshotType] | None:
        identity = unwrap_read_only(value)
        snap_type = _type_of(identity, self._registry)
        if self._strategy == "uniqueNode" and not snap_type.immutable and identity in self._expanded:
            return None
        return identity, snap_type

    def _require_open(self) -> None:
        if self._closed:
            raise RuntimeError("The cursor has been closed.")

    def _require_idle(self) -> None:
        self._require_open()
        if self._editing:
            raise RuntimeError("The cursor is already editing its current slot.")


def _bind_root(root: object, registry: SnapshotRegistry) -> tuple[object, SnapshotType, bool]:
    if not _is_model_obj(root):
        raise TypeError("Expected a VMF model object.")
    viewed = is_read_only_view(root)
    identity = unwrap_read_only(root)
    return identity, _type_of(identity, registry), viewed


def _type_of(model: object, registry: SnapshotRegistry) -> SnapshotType:
    return registry.type_for_class(type(model), "$")


def _follows_edge(prop: SnapshotProperty, strategy: str) -> bool:
    if prop.kind in ("containment", "containmentList", "containmentSet"):
        return True
    if prop.kind in ("reference", "referenceList", "referenceSet"):
        return strategy != "containmentTree"
    return False


def _is_containment_property(prop: SnapshotProperty) -> bool:
    return prop.kind in ("containment", "containmentList", "containmentSet")


def _is_model_obj(value: object) -> bool:
    return value is not None and not isinstance(value, (bool, int, float, str, bytes))


def _stale_error() -> RuntimeError:
    return RuntimeError("A model edge used by this cursor has changed.")
