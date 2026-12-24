"""Managed containment and bidirectional reference relationships (Rules C1-C5, R1-R4, K3, K6)."""

from __future__ import annotations

from collections.abc import Iterator
from dataclasses import dataclass
from typing import Any, Callable, Generic, Sequence, TypeVar

from ._identity import IdentitySet
from .changes import (
    Frame,
    ModelChange,
    Watch,
    _vmf_begin,
    _vmf_require_endpoints,
    _vmf_effect,
    _vmf_end,
    _vmf_created,
    _vmf_require_editable,
    _vmf_use_containers,
    _vmf_watched,
    _vmf_watching,
)
from .model_types import is_instance
from .scalars import same_stored_value

TParent = TypeVar("TParent")
TChild = TypeVar("TChild")
T = TypeVar("T")


def _identity_index(items: list[Any], target: object) -> int:
    for index, candidate in enumerate(items):
        if candidate is target:
            return index
    return -1


def _identity_contains(items: Sequence[Any], target: object) -> bool:
    for candidate in items:
        if candidate is target:
            return True
    return False


def _require_index(index: int, max_index: int) -> None:
    if isinstance(index, bool) or not isinstance(index, int) or index < 0 or index > max_index:
        raise IndexError(f"Invalid collection index {index}.")


def _require_object(value: Any) -> None:
    if value is None or isinstance(value, (bool, int, float, str, bytes)):
        raise TypeError("A model relationship requires a non-null model object.")


def _require_type(value: Any, target_type: Callable[[], type] | type | None) -> None:
    if target_type is None:
        return
    expected = target_type() if callable(target_type) and not isinstance(target_type, type) else target_type
    if not is_instance(value, expected):
        raise TypeError(f"Expected an instance of '{expected.__name__}', got '{type(value).__name__}'.")


def _nothing() -> None:
    pass


class ContainmentLink:
    """Tracks a child's single containing relationship across owner and child model types."""

    __slots__ = ("_vmf_attachment", "_vmf_watch")

    def __init__(self) -> None:
        self._vmf_attachment: Any = None
        self._vmf_watch: Watch | None = None
        _vmf_created(self)

    @property
    def owner(self) -> object | None:
        att = self._vmf_attachment
        return None if att is None else att.owner

    @property
    def collection(self) -> object | None:
        att = self._vmf_attachment
        return None if att is None else att._vmf_collection

    @property
    def property(self) -> str | None:
        att = self._vmf_attachment
        return None if att is None else att.property

    def detach(self, child: object) -> bool:
        att = self._vmf_attachment
        if att is None:
            return False
        frame = _vmf_begin(child, _vmf_watched(child))
        att._vmf_leave(child, frame)
        _vmf_end(frame)
        return True


def container_of(link: ContainmentLink, owner_type: type[T], properties: Sequence[str]) -> T | None:
    """Returns the owner if it is an instance of `owner_type` and holds the child in one of `properties`."""
    att = link._vmf_attachment
    if att is not None and is_instance(att.owner, owner_type) and att.property in properties:
        return att.owner  # type: ignore[return-value]
    return None


def containment_link_of(child: object) -> ContainmentLink:
    link = _link_of(child)
    if link is None:
        raise TypeError("Only mutable model objects can be contained.")
    return link


def _link_of(model: object) -> ContainmentLink | None:
    link = getattr(model, "_vmf_container_link", None)
    return link if isinstance(link, ContainmentLink) else None


def _require_link(child: object, link: Any) -> ContainmentLink:
    if not isinstance(link, ContainmentLink):
        raise TypeError("The child does not have a VMF containment link.")
    if getattr(child, "_vmf_container_link", None) is not link:
        raise TypeError("A model object keeps its VMF containment link in '_vmf_container_link'.")
    return link


_vmf_use_containers(_link_of)


def _require_no_cycle(owner: object, child: object) -> None:
    current: object | None = owner
    while current is not None:
        if current is child:
            raise ValueError("The containment edit would create a cycle.")
        link = _link_of(current)
        current = link.owner if link is not None else None


def _container_changed(
    frame: Frame, child: object, prop: str | None, old_owner: object | None, new_owner: object | None
) -> None:
    if prop is not None:
        _vmf_effect(
            frame,
            ModelChange(source=child, property=prop, kind="set", old_value=old_owner, new_value=new_owner),
            _nothing,
            _nothing,
            inverse=True,
        )


@dataclass(frozen=True)
class ContainmentKey(Generic[TChild]):
    """Key rule of a keyed containment (`@Keyed(by = ...)`)."""

    property: str
    of: Callable[[TChild], Any]
    identity: bool = False

    def _matches(self, stored: Any, key: Any) -> bool:
        # A Python int is also valid input for a floating-point lookup.
        if isinstance(stored, float) and type(key) is int:
            key = float(key)
        return same_stored_value(stored, key, identity=self.identity)


class ContainmentList(Generic[TParent, TChild]):
    """Ordered identity collection maintaining single-owner containment and optional uniqueness by key."""

    __slots__ = (
        "owner",
        "property",
        "_get_link",
        "opposite",
        "_target_type",
        "_items",
        "_key",
        "_indexed",
        "_vmf_collection",
        "_vmf_version",
        "__weakref__",
    )

    def __init__(
        self,
        owner: TParent,
        prop: str,
        get_link: Callable[[TChild], ContainmentLink],
        opposite: str | None = None,
        *,
        key: ContainmentKey[TChild] | None = None,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner: object = owner
        self.property = prop
        self._get_link = get_link
        self.opposite = opposite
        self._target_type = target_type
        self._items: list[TChild] = []
        self._key = key
        self._indexed = True
        self._vmf_collection: object = self
        self._vmf_version = 0

    @property
    def count(self) -> int:
        return len(self._items)

    def __len__(self) -> int:
        return len(self._items)

    def at(self, index: int) -> TChild:
        _require_index(index, len(self._items) - 1)
        return self._items[index]

    def __getitem__(self, index: int) -> TChild:
        return self.at(index)

    def __setitem__(self, index: int, child: TChild) -> None:
        self.set(index, child)

    def __delitem__(self, index: int) -> None:
        self.remove_at(index)

    def index_of(self, child: object) -> int:
        return _identity_index(self._items, child)

    def contains(self, child: object) -> bool:
        if child is None:
            return False
        link = _link_of(child)
        return link is not None and link._vmf_attachment is self

    def __contains__(self, child: object) -> bool:
        return self.contains(child)

    def find_by_key(self, key: Any) -> TChild | None:
        if self._key is None:
            raise TypeError(f"'{self.property}' is not a keyed containment.")
        if key is None:
            raise TypeError("A lookup key must not be None.")
        for child in self._items:
            if self._key._matches(self._key.of(child), key):
                return child
        return None

    def add(self, child: TChild) -> bool:
        _require_object(child)
        _require_type(child, self._target_type)
        if self.contains(child):
            return False
        self._attach(len(self._items), child)
        return True

    def insert(self, index: int, child: TChild) -> None:
        _require_index(index, len(self._items))
        _require_object(child)
        _require_type(child, self._target_type)
        if self.contains(child):
            raise ValueError("The child is already in this containment.")
        self._attach(index, child)

    def set(self, index: int, child: TChild) -> TChild:
        _require_index(index, len(self._items) - 1)
        _require_object(child)
        _require_type(child, self._target_type)
        previous = self._items[index]
        if previous is child:
            return previous
        if self.contains(child):
            raise ValueError("The child is already in this containment.")
        if self._key is not None:
            self._require_keys((child,), (previous,))
        _require_no_cycle(self.owner, child)
        link = _require_link(child, self._get_link(child))
        frame = _vmf_begin(self.owner, _vmf_watched(previous) or _vmf_watched(child))
        if link._vmf_attachment is not None:
            link._vmf_attachment._vmf_leave(child, frame)
        previous_link = self._get_link(previous)
        link._vmf_attachment = self
        previous_link._vmf_attachment = None
        self._items[index] = child
        self._vmf_version += 1
        if frame is not None:
            _exchanged(frame, self, self._items, index, previous, previous_link, child, link)
            _container_changed(frame, previous, self.opposite, self.owner, None)
            _container_changed(frame, child, self.opposite, None, self.owner)
        _vmf_end(frame)
        return previous

    def remove(self, child: object) -> bool:
        index = self.index_of(child)
        if index < 0:
            return False
        self.remove_at(index)
        return True

    def remove_at(self, index: int) -> TChild:
        _require_index(index, len(self._items) - 1)
        child = self._items[index]
        frame = _vmf_begin(self.owner, _vmf_watched(child))
        self._remove_at(index, frame)
        _vmf_end(frame)
        return child

    def clear(self) -> None:
        if not self._items:
            return
        frame = _vmf_begin(self.owner, _vmf_watching())
        children = tuple(self._items)
        self._items.clear()
        self._vmf_version += 1
        links = tuple(self._get_link(child) for child in children)
        for link in links:
            link._vmf_attachment = None
        if frame is not None:
            indices = self._positions(tuple(range(len(children))))

            def _undo() -> None:
                self._items.extend(children)
                self._vmf_version += 1
                for lnk in links:
                    lnk._vmf_attachment = self

            def _redo() -> None:
                self._items.clear()
                self._vmf_version += 1
                for lnk in links:
                    lnk._vmf_attachment = None

            _vmf_effect(
                frame,
                ModelChange(
                    source=self.owner,
                    property=self.property,
                    kind="remove",
                    values=children,
                    indices=indices,
                ),
                _undo,
                _redo,
                place=self, clear=True,
            )
            for child in children:
                _container_changed(frame, child, self.opposite, self.owner, None)
        _vmf_end(frame)

    def move(self, old_index: int, new_index: int) -> None:
        child = self.at(old_index)
        _require_index(new_index, len(self._items) - 1)
        if old_index == new_index:
            return
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
        self._items.pop(old_index)
        if frame is not None:
            _versioned_removed(frame, self, self._items, old_index, child)
        self._items.insert(new_index, child)
        self._vmf_version += 1
        if frame is not None:
            _versioned_inserted(frame, self, self._items, new_index, child)
        _vmf_end(frame)

    def to_list(self) -> list[TChild]:
        return list(self._items)

    def __iter__(self) -> Iterator[TChild]:
        return iter(self._items)

    def __repr__(self) -> str:
        return f"ContainmentList({len(self._items)} items)"

    def _vmf_unordered(self, collection: object) -> None:
        self._vmf_collection = collection
        self._indexed = False

    def _vmf_leave(self, child: object, frame: Frame | None) -> None:
        _vmf_require_editable(self.owner)
        self._remove_at(_identity_index(self._items, child), frame)

    def _vmf_require_key(self, child: object, prop: str, value: Any) -> None:
        if self._key is not None and prop == self._key.property:
            self._require_keys((), (), changed=child, value=value)

    def _positions(self, indices: tuple[int, ...]) -> tuple[int, ...] | None:
        return indices if self._indexed else None

    def _require_keys(
        self,
        incoming: Sequence[TChild],
        outgoing: Sequence[TChild],
        *,
        changed: Any = None,
        value: Any = None,
    ) -> None:
        key_rule = self._key
        if key_rule is None:
            return
        if changed is not None and not _identity_contains(self._items, changed):
            return
        existing_keys = [
            key_rule.of(child)
            for child in self._items
            if child is not changed and not _identity_contains(outgoing, child)
        ]

        def _check(candidate: Any) -> None:
            if candidate is None:
                raise TypeError(f"A keyed entry needs a '{key_rule.property}'.")
            if any(key_rule._matches(other, candidate) for other in existing_keys):
                raise ValueError(f"Another entry already has this '{key_rule.property}'.")
            existing_keys.append(candidate)

        if changed is not None:
            _check(value)
        for child in incoming:
            _check(key_rule.of(child))

    def _attach(self, index: int, child: TChild) -> None:
        if self._key is not None:
            self._require_keys((child,), ())
        _require_no_cycle(self.owner, child)
        link = _require_link(child, self._get_link(child))
        frame = _vmf_begin(self.owner, _vmf_watched(self.owner) or _vmf_watched(child))
        if link._vmf_attachment is not None:
            link._vmf_attachment._vmf_leave(child, frame)
        link._vmf_attachment = self
        self._items.insert(index, child)
        self._vmf_version += 1
        if frame is not None:
            _attached(frame, self, self._items, index, child, link, self._positions((index,)))
            _container_changed(frame, child, self.opposite, None, self.owner)
        _vmf_end(frame)

    def _remove_at(self, index: int, frame: Frame | None) -> None:
        child = self._items[index]
        link = self._get_link(child)
        if link._vmf_attachment is not self:
            raise RuntimeError("The child and its containment are inconsistent.")
        self._items.pop(index)
        self._vmf_version += 1
        link._vmf_attachment = None
        if frame is not None:
            _detached(frame, self, self._items, index, child, link, self._positions((index,)))
            _container_changed(frame, child, self.opposite, self.owner, None)


def _attached(
    frame: Frame,
    place: Any,
    items: list[Any],
    index: int,
    child: Any,
    link: ContainmentLink,
    indices: tuple[int, ...] | None,
) -> None:
    def _undo() -> None:
        items.pop(index)
        place._vmf_version += 1
        link._vmf_attachment = None

    def _redo() -> None:
        items.insert(index, child)
        place._vmf_version += 1
        link._vmf_attachment = place

    _vmf_effect(
        frame,
        ModelChange(source=place.owner, property=place.property, kind="add", values=(child,), indices=indices),
        _undo,
        _redo,
        place=place, index=index,
        insertion_size=len(items) - 1 if indices is not None else None,
    )


def _detached(
    frame: Frame,
    place: Any,
    items: list[Any],
    index: int,
    child: Any,
    link: ContainmentLink,
    indices: tuple[int, ...] | None,
) -> None:
    def _undo() -> None:
        items.insert(index, child)
        place._vmf_version += 1
        link._vmf_attachment = place

    def _redo() -> None:
        items.pop(index)
        place._vmf_version += 1
        link._vmf_attachment = None

    _vmf_effect(
        frame,
        ModelChange(source=place.owner, property=place.property, kind="remove", values=(child,), indices=indices),
        _undo,
        _redo,
        place=place, index=index,
        insertion_size=len(items) if indices is not None else None,
    )


def _exchanged(
    frame: Frame,
    place: Any,
    items: list[Any],
    index: int,
    previous: Any,
    previous_link: ContainmentLink,
    child: Any,
    link: ContainmentLink,
) -> None:
    def _undo() -> None:
        items[index] = previous
        place._vmf_version += 1
        link._vmf_attachment = None
        previous_link._vmf_attachment = place

    def _redo() -> None:
        items[index] = child
        place._vmf_version += 1
        previous_link._vmf_attachment = None
        link._vmf_attachment = place

    _vmf_effect(
        frame,
        ModelChange(
            source=place.owner,
            property=place.property,
            kind="replace",
            values=(child,),
            replaced=(previous,),
            indices=(index,),
        ),
        _undo,
        _redo,
        place=place, index=index,
    )


def _versioned_inserted(frame: Frame, lst: Any, items: list[Any], index: int, value: Any) -> None:
    has_struct = hasattr(lst, "_vmf_structure_version")

    def _undo() -> None:
        items.pop(index)
        lst._vmf_version += 1
        if has_struct:
            lst._vmf_structure_version += 1

    def _redo() -> None:
        items.insert(index, value)
        lst._vmf_version += 1
        if has_struct:
            lst._vmf_structure_version += 1

    _vmf_effect(
        frame,
        ModelChange(source=lst.owner, property=lst.property, kind="add", values=(value,), indices=(index,)),
        _undo,
        _redo,
        insertion_size=len(items) - 1,
    )


def _versioned_removed(frame: Frame, lst: Any, items: list[Any], index: int, value: Any) -> None:
    has_struct = hasattr(lst, "_vmf_structure_version")

    def _undo() -> None:
        items.insert(index, value)
        lst._vmf_version += 1
        if has_struct:
            lst._vmf_structure_version += 1

    def _redo() -> None:
        items.pop(index)
        lst._vmf_version += 1
        if has_struct:
            lst._vmf_structure_version += 1

    _vmf_effect(
        frame,
        ModelChange(source=lst.owner, property=lst.property, kind="remove", values=(value,), indices=(index,)),
        _undo,
        _redo,
        insertion_size=len(items),
    )


def _versioned_replaced(
    frame: Frame, lst: Any, items: list[Any], index: int, previous: Any, value: Any
) -> None:
    def _undo() -> None:
        items[index] = previous
        lst._vmf_version += 1

    def _redo() -> None:
        items[index] = value
        lst._vmf_version += 1

    _vmf_effect(
        frame,
        ModelChange(
            source=lst.owner,
            property=lst.property,
            kind="replace",
            values=(value,),
            replaced=(previous,),
            indices=(index,),
        ),
        _undo,
        _redo,
    )


class ContainmentSet(Generic[TParent, TChild]):
    """Unordered containment (`@Contains Set<T>`): each child once by identity, optionally keyed."""

    __slots__ = ("owner", "property", "opposite", "_children", "__weakref__")

    def __init__(
        self,
        owner: TParent,
        prop: str,
        get_link: Callable[[TChild], ContainmentLink],
        opposite: str | None = None,
        *,
        key: ContainmentKey[TChild] | None = None,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner: object = owner
        self.property = prop
        self.opposite = opposite
        self._children: ContainmentList[TParent, TChild] = ContainmentList(
            owner, prop, get_link, opposite, key=key, target_type=target_type
        )
        self._children._vmf_unordered(self)

    @property
    def count(self) -> int:
        return self._children.count

    def __len__(self) -> int:
        return self._children.count

    def contains(self, child: object) -> bool:
        return self._children.contains(child)

    def __contains__(self, child: object) -> bool:
        return self._children.contains(child)

    def find_by_key(self, key: Any) -> TChild | None:
        return self._children.find_by_key(key)

    def add(self, child: TChild) -> bool:
        return self._children.add(child)

    def remove(self, child: object) -> bool:
        return self._children.remove(child)

    def clear(self) -> None:
        self._children.clear()

    def to_list(self) -> list[TChild]:
        return self._children.to_list()

    def __iter__(self) -> Iterator[TChild]:
        return iter(self._children)

    def __repr__(self) -> str:
        return f"ContainmentSet({self.count} items)"

    @property
    def _vmf_version(self) -> int:
        return self._children._vmf_version


class ContainmentSlot(Generic[TParent, TChild]):
    """Single-valued containment property."""

    __slots__ = ("owner", "property", "_get_link", "opposite", "_target_type", "_value", "_vmf_version")

    def __init__(
        self,
        owner: TParent,
        prop: str,
        get_link: Callable[[TChild], ContainmentLink],
        opposite: str | None = None,
        *,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner: object = owner
        self.property = prop
        self._get_link = get_link
        self.opposite = opposite
        self._target_type = target_type
        self._value: TChild | None = None
        self._vmf_version = 0

    @property
    def value(self) -> TChild | None:
        return self._value

    @property
    def _vmf_collection(self) -> object:
        return self

    def set(self, child: TChild | None) -> None:
        previous = self._value
        if child is previous:
            return
        link: ContainmentLink | None = None
        if child is not None:
            _require_object(child)
            _require_type(child, self._target_type)
            _require_no_cycle(self.owner, child)
            link = _require_link(child, self._get_link(child))
        frame = _vmf_begin(
            self.owner,
            _vmf_watched(previous if previous is not None else self.owner)
            or (child is not None and _vmf_watched(child)),
        )
        if child is not None and link is not None and link._vmf_attachment is not None:
            link._vmf_attachment._vmf_leave(child, frame)
        self._assign(child, frame)
        _vmf_end(frame)

    def _vmf_leave(self, child: object, frame: Frame | None) -> None:
        _vmf_require_editable(self.owner)
        if child is self._value:
            self._assign(None, frame)

    def _assign(self, child: TChild | None, frame: Frame | None) -> None:
        previous = self._value
        if previous is child:
            return
        previous_link = None if previous is None else self._get_link(previous)
        link = None if child is None else self._get_link(child)
        if link is not None:
            link._vmf_attachment = self
        if previous_link is not None:
            previous_link._vmf_attachment = None
        self._value = child
        self._vmf_version += 1
        if frame is not None:
            _slot_assigned(frame, self, previous, previous_link, child, link)
            if previous is not None:
                _container_changed(frame, previous, self.opposite, self.owner, None)
            if child is not None:
                _container_changed(frame, child, self.opposite, None, self.owner)


def _slot_assigned(
    frame: Frame,
    slot: ContainmentSlot[Any, Any],
    previous: Any,
    previous_link: ContainmentLink | None,
    child: Any,
    link: ContainmentLink | None,
) -> None:
    def _apply(to_val: Any, from_lnk: ContainmentLink | None, to_lnk: ContainmentLink | None) -> None:
        slot._value = to_val
        slot._vmf_version += 1
        if from_lnk is not None:
            from_lnk._vmf_attachment = None
        if to_lnk is not None:
            to_lnk._vmf_attachment = slot

    _vmf_effect(
        frame,
        ModelChange(source=slot.owner, property=slot.property, kind="set", old_value=previous, new_value=child),
        lambda: _apply(previous, link, previous_link),
        lambda: _apply(child, previous_link, link),
        place=slot,
    )


class ReferenceSet(Generic[T]):
    """Unordered identity set of model references with optional opposite synchronization."""

    __slots__ = ("owner", "property", "_opposite", "_target_type", "_items", "_vmf_version", "__weakref__")

    def __init__(
        self,
        owner: object,
        prop: str,
        opposite: str | None = None,
        *,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._opposite = opposite
        self._target_type = target_type
        self._items: IdentitySet[T] = IdentitySet()
        self._vmf_version = 0

    @property
    def count(self) -> int:
        return len(self._items)

    def __len__(self) -> int:
        return len(self._items)

    def contains(self, item: object) -> bool:
        return item in self._items

    def __contains__(self, item: object) -> bool:
        return item in self._items

    def add(self, item: T) -> bool:
        _require_object(item)
        _require_type(item, self._target_type)
        if item in self._items:
            return False
        if self._opposite is not None:
            _require_linkable(item, self._opposite, self.owner, self.property)
        frame = _vmf_begin(self.owner, self._watched())
        if self._opposite is not None:
            _link_from(item, self._opposite, self.owner, self.property, frame)
        self._add(item, frame)
        _vmf_end(frame)
        return True

    def remove(self, item: object) -> bool:
        if item not in self._items:
            return False
        if self._opposite is not None:
            _vmf_require_endpoints(self.owner, item)
        frame = _vmf_begin(self.owner, self._watched())
        self._delete(item, frame)  # type: ignore[arg-type]
        if self._opposite is not None:
            _unlink(item, self._opposite, self.owner, frame)
        _vmf_end(frame)
        return True

    def clear(self) -> None:
        if len(self._items) == 0:
            return
        if self._opposite is not None:
            for item in self._items:
                _vmf_require_endpoints(self.owner, item)
        frame = _vmf_begin(self.owner, self._watched())
        items = tuple(self._items)
        self._items.clear()
        self._vmf_version += 1
        if frame is not None:
            def _undo() -> None:
                for it in items:
                    self._items.add(it)
                self._vmf_version += 1

            def _redo() -> None:
                self._items.clear()
                self._vmf_version += 1

            _vmf_effect(
                frame,
                ModelChange(source=self.owner, property=self.property, kind="remove", values=items),
                _undo,
                _redo,
                clear=True,
            )
        if self._opposite is not None:
            for it in items:
                _unlink(it, self._opposite, self.owner, frame)
        _vmf_end(frame)

    def to_list(self) -> list[T]:
        return list(self._items)

    def __iter__(self) -> Iterator[T]:
        return iter(self._items)

    def __repr__(self) -> str:
        return f"ReferenceSet({self.count} items)"

    def _vmf_link_append(self, item: object, frame: Frame | None) -> None:
        if item not in self._items:
            self._add(item, frame)  # type: ignore[arg-type]

    def _vmf_link_remove(self, item: object, frame: Frame | None) -> None:
        if item in self._items:
            self._delete(item, frame)  # type: ignore[arg-type]

    def _vmf_append_raw(self, item: object) -> None:
        self._items.add(item)  # type: ignore[arg-type]

    def _watched(self) -> bool:
        return _vmf_watched(self.owner) if self._opposite is None else _vmf_watching()

    def _add(self, item: T, frame: Frame | None) -> None:
        self._items.add(item)
        self._vmf_version += 1
        if frame is not None:
            def _undo() -> None:
                self._items.discard(item)
                self._vmf_version += 1

            def _redo() -> None:
                self._items.add(item)
                self._vmf_version += 1

            _vmf_effect(
                frame,
                ModelChange(source=self.owner, property=self.property, kind="add", values=(item,)),
                _undo,
                _redo,
            )

    def _delete(self, item: T, frame: Frame | None) -> None:
        self._items.discard(item)
        self._vmf_version += 1
        if frame is not None:
            def _undo() -> None:
                self._items.add(item)
                self._vmf_version += 1

            def _redo() -> None:
                self._items.discard(item)
                self._vmf_version += 1

            _vmf_effect(
                frame,
                ModelChange(source=self.owner, property=self.property, kind="remove", values=(item,)),
                _undo,
                _redo,
            )


class ReferenceSlot(Generic[T]):
    """Storage of a single-valued reference that has an opposite."""

    __slots__ = ("owner", "property", "_target_type", "_value")

    def __init__(
        self,
        owner: object,
        prop: str,
        *,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._target_type = target_type
        self._value: T | None = None

    @property
    def value(self) -> T | None:
        return self._value

    def _vmf_assign(self, value: object | None, frame: Frame | None) -> None:
        previous = self._value
        if previous is value:
            return
        self._value = value  # type: ignore[assignment]
        if frame is not None:
            _ref_slot_assigned(frame, self, previous, value)

    def _vmf_initialize(self, value: object | None) -> None:
        self._value = value  # type: ignore[assignment]


def _ref_slot_assigned(frame: Frame, slot: ReferenceSlot[Any], previous: Any, value: Any) -> None:
    def _undo() -> None:
        slot._value = previous

    def _redo() -> None:
        slot._value = value

    _vmf_effect(
        frame,
        ModelChange(source=slot.owner, property=slot.property, kind="set", old_value=previous, new_value=value),
        _undo,
        _redo,
    )


def _vmf_containment_slot_of(model: object, prop: str) -> ContainmentSlot[Any, Any] | None:
    candidate = getattr(model, "_vmf_slot_" + prop, None)
    return candidate if isinstance(candidate, ContainmentSlot) else None


def _vmf_slot_of(model: object, prop: str) -> ReferenceSlot[Any]:
    candidate = getattr(model, "_vmf_ref_" + prop, None)
    if not isinstance(candidate, ReferenceSlot):
        raise TypeError(f"'{prop}' is not a single-valued reference with an opposite.")
    return candidate


def _end_of(model: object, prop: str) -> Any:
    slot = getattr(model, "_vmf_ref_" + prop, None)
    if isinstance(slot, ReferenceSlot):
        return slot
    many = getattr(model, "_vmf_end_" + prop, None)
    if isinstance(many, (ReferenceList, ReferenceSet)):
        return many
    raise TypeError(f"'{prop}' is not a reference with an opposite.")


def _update_opposite(frame: Frame | None, write: Callable[..., None], value: object | None) -> None:
    # Preserve the effect for observers and undo. A normal setter already recreates it during replay.
    if frame is None:
        write(value, frame)
        return
    frame.journal_opposite = True
    try:
        write(value, frame)
    finally:
        frame.journal_opposite = False


def _unlink(target: object, opposite: str, owner: object, frame: Frame | None) -> None:
    end = _end_of(target, opposite)
    if isinstance(end, ReferenceSlot):
        if end.value is owner:
            _update_opposite(frame, end._vmf_assign, None)
    else:
        _update_opposite(frame, end._vmf_link_remove, owner)


def _require_linkable(item: object, opposite: str, owner: object, prop: str) -> None:
    end = _end_of(item, opposite)
    _vmf_require_endpoints(owner, item, end.value if isinstance(end, ReferenceSlot) else None)
    if isinstance(end, ReferenceSlot):
        previous = end.value
        if previous is not None and previous is not owner:
            _end_of(previous, prop)


def _link_from(item: object, opposite: str, owner: object, prop: str, frame: Frame | None) -> None:
    end = _end_of(item, opposite)
    if isinstance(end, ReferenceSlot):
        previous = end.value
        if previous is not None and previous is not owner:
            previous_end = _end_of(previous, prop)
            if not isinstance(previous_end, ReferenceSlot):
                previous_end._vmf_link_remove(item, frame)
        _update_opposite(frame, end._vmf_assign, owner)
    elif not end.contains(owner):
        _update_opposite(frame, end._vmf_link_append, owner)


def set_reference(own: ReferenceSlot[Any], value: object | None, opposite: str) -> None:
    """Sets a single-valued reference with opposite and keeps both ends consistent."""
    previous = own.value
    if previous is value:
        return
    if value is not None:
        _require_object(value)
        _require_type(value, own._target_type)
    owner = own.owner
    _vmf_require_editable(owner)
    target = None if value is None else _end_of(value, opposite)
    partner = target.value if isinstance(target, ReferenceSlot) else None
    _vmf_require_endpoints(owner, previous, value, partner)
    frame = _vmf_begin(
        owner,
        _vmf_watched(owner)
        or (previous is not None and _vmf_watched(previous))
        or (value is not None and _vmf_watched(value))
        or (partner is not None and _vmf_watched(partner)),
    )
    if partner is not None and partner is not owner:
        partner_end = _end_of(partner, own.property)
        if isinstance(partner_end, ReferenceSlot):
            partner_end._vmf_assign(None, frame)
    if previous is not None:
        _unlink(previous, opposite, owner, frame)
    own._vmf_assign(value, frame)
    if isinstance(target, ReferenceSlot):
        _update_opposite(frame, target._vmf_assign, owner)
    elif target is not None and not target.contains(owner):
        _update_opposite(frame, target._vmf_link_append, owner)
    _vmf_end(frame)


def will_set(link: ContainmentLink, owner: object, prop: str, value: Any) -> None:
    """Called by a generated setter before storing a new value; checks keyed containment and editability."""
    att = link._vmf_attachment
    if att is not None:
        req = getattr(att, "_vmf_require_key", None)
        if req is not None:
            req(owner, prop, value)
    _vmf_require_editable(owner)


def did_set(owner: object, prop: str, field_name: str, previous: Any, value: Any) -> None:
    """Called by a generated setter after storing the value; records and notifies listeners."""
    frame = _vmf_begin(owner, _vmf_watched(owner))
    if frame is not None:
        def _undo() -> None:
            setattr(owner, field_name, previous)

        def _redo() -> None:
            setattr(owner, field_name, value)

        _vmf_effect(
            frame,
            ModelChange(source=owner, property=prop, kind="set", old_value=previous, new_value=value),
            _undo,
            _redo,
        )
        _vmf_end(frame)


class ReferenceList(Generic[T]):
    """Ordered list of model references (optionally unique / with bidirectional opposite)."""

    __slots__ = (
        "owner",
        "property",
        "_opposite",
        "_unique",
        "_target_type",
        "_items",
        "_vmf_version",
        "_vmf_structure_version",
        "__weakref__",
    )

    def __init__(
        self,
        owner: object,
        prop: str,
        opposite: str | None = None,
        *,
        unique: bool = False,
        target_type: Callable[[], type] | type | None = None,
    ) -> None:
        self.owner = owner
        self.property = prop
        self._opposite = opposite
        self._unique = bool(unique) or opposite is not None
        self._target_type = target_type
        self._items: list[T] = []
        self._vmf_version = 0
        self._vmf_structure_version = 0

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

    def __setitem__(self, index: int, item: T) -> None:
        self.set(index, item)

    def __delitem__(self, index: int) -> None:
        self.remove_at(index)

    def index_of(self, item: object) -> int:
        return _identity_index(self._items, item)

    def contains(self, item: object) -> bool:
        return _identity_index(self._items, item) >= 0

    def __contains__(self, item: object) -> bool:
        return self.contains(item)

    def add(self, item: T) -> bool:
        _require_object(item)
        _require_type(item, self._target_type)
        if self._opposite is not None:
            if self._linked(item):
                return False
            _require_linkable(item, self._opposite, self.owner, self.property)
        elif self._unique and self.contains(item):
            return False
        frame = _vmf_begin(self.owner, self._watched())
        if self._opposite is not None:
            _link_from(item, self._opposite, self.owner, self.property, frame)
        self._insert(len(self._items), item, frame)
        _vmf_end(frame)
        return True

    def insert(self, index: int, item: T) -> None:
        _require_index(index, len(self._items))
        _require_object(item)
        _require_type(item, self._target_type)
        if self._unique and self.contains(item):
            raise ValueError("The reference is already in this list.")
        if self._opposite is not None:
            _require_linkable(item, self._opposite, self.owner, self.property)
        frame = _vmf_begin(self.owner, self._watched())
        if self._opposite is not None:
            _link_from(item, self._opposite, self.owner, self.property, frame)
        self._insert(index, item, frame)
        _vmf_end(frame)

    def set(self, index: int, item: T) -> T:
        _require_index(index, len(self._items) - 1)
        _require_object(item)
        _require_type(item, self._target_type)
        previous = self._items[index]
        if previous is item:
            return previous
        if self._unique and self.contains(item):
            raise ValueError("The reference is already in this list.")
        if self._opposite is None:
            frame = _vmf_begin(self.owner, _vmf_watched(self.owner))
            self._items[index] = item
            self._vmf_version += 1
            if frame is not None:
                _versioned_replaced(frame, self, self._items, index, previous, item)
            _vmf_end(frame)
            return previous
        _vmf_require_endpoints(self.owner, previous)
        _require_linkable(item, self._opposite, self.owner, self.property)
        frame = _vmf_begin(self.owner, _vmf_watching())
        structure = self._vmf_structure_version
        self._remove_at(index, frame)
        _link_from(item, self._opposite, self.owner, self.property, frame)
        self._insert(index, item, frame)
        self._vmf_structure_version = structure
        _vmf_end(frame)
        return previous

    def remove(self, item: object) -> bool:
        index = self.index_of(item)
        if index < 0:
            return False
        self.remove_at(index)
        return True

    def remove_at(self, index: int) -> T:
        _require_index(index, len(self._items) - 1)
        item = self._items[index]
        if self._opposite is not None:
            _vmf_require_endpoints(self.owner, item)
        frame = _vmf_begin(self.owner, self._watched())
        self._remove_at(index, frame)
        _vmf_end(frame)
        return item

    def clear(self) -> None:
        if not self._items:
            return
        if self._opposite is not None:
            for item in self._items:
                _vmf_require_endpoints(self.owner, item)
        frame = _vmf_begin(self.owner, self._watched())
        items = tuple(self._items)
        self._items.clear()
        self._vmf_version += 1
        self._vmf_structure_version += 1
        if frame is not None:
            indices = tuple(range(len(items)))

            def _undo() -> None:
                self._items.extend(items)
                self._vmf_version += 1
                self._vmf_structure_version += 1

            def _redo() -> None:
                self._items.clear()
                self._vmf_version += 1
                self._vmf_structure_version += 1

            _vmf_effect(
                frame,
                ModelChange(
                    source=self.owner,
                    property=self.property,
                    kind="remove",
                    values=items,
                    indices=indices,
                ),
                _undo,
                _redo,
                clear=True,
            )
        if self._opposite is not None:
            for it in items:
                _unlink(it, self._opposite, self.owner, frame)
        _vmf_end(frame)

    def to_list(self) -> list[T]:
        return list(self._items)

    def __iter__(self) -> Iterator[T]:
        return iter(self._items)

    def __repr__(self) -> str:
        return f"ReferenceList({self.count} items)"

    def _vmf_link_append(self, item: object, frame: Frame | None) -> None:
        self._insert(len(self._items), item, frame)  # type: ignore[arg-type]

    def _vmf_link_remove(self, item: object, frame: Frame | None) -> None:
        index = _identity_index(self._items, item)
        if index >= 0:
            self._items.pop(index)
            self._vmf_version += 1
            self._vmf_structure_version += 1
            if frame is not None:
                _versioned_removed(frame, self, self._items, index, item)

    def _vmf_append_raw(self, item: object) -> None:
        self._items.append(item)  # type: ignore[arg-type]

    def _watched(self) -> bool:
        return _vmf_watched(self.owner) if self._opposite is None else _vmf_watching()

    def _insert(self, index: int, item: T, frame: Frame | None) -> None:
        self._items.insert(index, item)
        self._vmf_version += 1
        self._vmf_structure_version += 1
        if frame is not None:
            _versioned_inserted(frame, self, self._items, index, item)

    def _remove_at(self, index: int, frame: Frame | None) -> None:
        item = self._items[index]
        self._items.pop(index)
        self._vmf_version += 1
        self._vmf_structure_version += 1
        if frame is not None:
            _versioned_removed(frame, self, self._items, index, item)
        if self._opposite is not None:
            _unlink(item, self._opposite, self.owner, frame)

    def _linked(self, item: T) -> bool:
        end = _end_of(item, self._opposite)  # type: ignore[arg-type]
        if isinstance(end, ReferenceSlot):
            return end.value is self.owner
        return self.contains(item)
