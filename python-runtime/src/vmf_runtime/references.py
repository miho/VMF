"""Incoming references in one containment tree (I1-I3)."""

from __future__ import annotations

from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from types import TracebackType

from ._identity import IdentityDict, IdentitySet
from .changes import ModelChange, _vmf_in_atomic_edit, changes_of
from .reflection import ModelProperty, find_model_type, model_type_of
from .snapshot_registry import SnapshotRegistry, SnapshotType
from .traversal import traverse
from .views import unwrap_read_only

_REFERENCES = ("reference", "referenceList", "referenceSet")
_CONTAINMENTS = ("containment", "containmentList", "containmentSet")


@dataclass(frozen=True, slots=True, eq=False)
class ReferenceUsage:
    """One occurrence on the supplied view. Only lists and ordered sets have a zero-based position."""

    owner: object
    property: ModelProperty
    position: int | None


def _target_identity(target: object) -> object:
    if find_model_type(target) is None:
        raise TypeError("Expected a VMF model target.")
    return unwrap_read_only(target)


def _owners(root: object, registry: SnapshotRegistry) -> Iterator[tuple[object, SnapshotType]]:
    # Traversal can visit a shared immutable owner more than once.
    seen: IdentitySet[object] = IdentitySet()
    for owner in traverse(root, registry, "containment_tree"):
        identity = unwrap_read_only(owner)
        if seen.add(identity):
            yield owner, registry.type_for_class(type(identity))


def _references(owner: object, schema: SnapshotType) -> Iterator[tuple[object, str, int | None]]:
    identity = unwrap_read_only(owner)
    for prop in schema.properties:
        if prop.kind not in _REFERENCES:
            continue
        name = prop.name or prop.wire_name
        value = prop.get(identity)
        if value is None:
            continue
        if prop.kind == "reference":
            yield unwrap_read_only(value), name, None
        else:
            for slot, item in enumerate(value):
                if item is not None:
                    yield unwrap_read_only(item), name, slot if prop.kind == "referenceList" else None


def _usage(owner: object, name: str, position: int | None) -> ReferenceUsage:
    prop = model_type_of(owner).property(name)
    if prop is None:
        raise TypeError(f"Missing VMF property {name}")
    return ReferenceUsage(owner, prop, position)


def find_usages(root: object, target: object, registry: SnapshotRegistry) -> tuple[ReferenceUsage, ...]:
    """Scan once in containment order without installing listeners."""
    key = _target_identity(target)
    return tuple(
        _usage(owner, name, position)
        for owner, schema in _owners(root, registry)
        for value, name, position in _references(owner, schema)
        if value is key
    )


@dataclass(eq=False, slots=True)
class _Owner:
    view: object
    schema: SnapshotType
    order: int
    targets: IdentitySet[object] = field(default_factory=IdentitySet)


class _Table:
    def __init__(self, root: object, registry: SnapshotRegistry) -> None:
        self.owners: IdentityDict[object, _Owner] = IdentityDict()
        self.incoming: IdentityDict[object, dict[int, list[ReferenceUsage]]] = IdentityDict()
        self.dirty: set[_Owner] = set()
        for order, (view, schema) in enumerate(_owners(root, registry)):
            owner = _Owner(view, schema, order)
            self.owners[unwrap_read_only(view)] = owner
            self._read(owner)

    def _read(self, owner: _Owner) -> None:
        for target, name, position in _references(owner.view, owner.schema):
            if target not in self.incoming:
                self.incoming[target] = {}
            by_owner = self.incoming[target]
            if owner.targets.add(target):
                by_owner[owner.order] = []
            by_owner[owner.order].append(_usage(owner.view, name, position))

    def invalidate(self, change: ModelChange) -> bool:
        """Return False if containment membership or traversal order may have changed."""
        if change.source not in self.owners:
            return True
        owner = self.owners[change.source]
        for prop in owner.schema.properties:
            if (prop.name or prop.wire_name) != change.property:
                continue
            if prop.kind in _CONTAINMENTS:
                return False
            if prop.kind in _REFERENCES and owner not in self.dirty:
                self.dirty.add(owner)
                for target in owner.targets:
                    by_owner = self.incoming[target]
                    del by_owner[owner.order]
                    if not by_owner:
                        self.incoming.pop(target)
                owner.targets.clear()
            break
        return True

    def lookup(self, key: object) -> tuple[ReferenceUsage, ...]:
        # Read final values once, even if a nested listener delivered changes out of order.
        for owner in self.dirty:
            self._read(owner)
        self.dirty.clear()
        if key not in self.incoming:
            return ()
        matches = self.incoming[key]
        return tuple(usage for order in sorted(matches) for usage in matches[order])


class ReferenceIndex:
    """Single-writer lookup after a mutation or at edit completion. Use with or call close()."""

    def __init__(self, root: object, registry: SnapshotRegistry) -> None:
        self._root: object | None = root
        self._registry = registry
        # A rollback delivers no events. Never cache tentative values.
        self._table: _Table | None = None
        if _vmf_in_atomic_edit():
            registry.type_for_class(type(unwrap_read_only(root)))
        else:
            self._table = _Table(root, registry)
        self._stop: Callable[[], None] | None = None
        if not model_type_of(root).immutable:
            self._stop = changes_of(unwrap_read_only(root)).add_listener(self._changed)

    def _changed(self, change: ModelChange) -> None:
        if self._table is not None and not self._table.invalidate(change):
            self._table = None

    def find_usages(self, target: object) -> tuple[ReferenceUsage, ...]:
        if self._root is None:
            raise RuntimeError("Reference index is closed.")
        if _vmf_in_atomic_edit():
            return find_usages(self._root, target, self._registry)
        key = _target_identity(target)
        try:
            if self._table is None:
                self._table = _Table(self._root, self._registry)
            return self._table.lookup(key)
        except BaseException:
            self._table = None
            raise

    def close(self) -> None:
        if self._stop is not None:
            self._stop()
            self._stop = None
        self._table = None
        self._root = None

    def __enter__(self) -> ReferenceIndex:
        if self._root is None:
            raise RuntimeError("Reference index is closed.")
        return self

    def __exit__(
        self, exc_type: type[BaseException] | None, exc: BaseException | None, tb: TracebackType | None
    ) -> None:
        self.close()
