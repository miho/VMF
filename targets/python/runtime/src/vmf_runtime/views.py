"""Live read-only views and immutable collection implementations (Rules V1-V3, K8)."""

from __future__ import annotations

import weakref
from collections.abc import Iterable, Iterator, Mapping
from typing import Any, Callable, Generic, NoReturn, TypeVar, cast

from ._identity import IdentitySet, WeakIdentityDict
from .changes import ListenerScope, ModelChange, ModelChangeListener, changes_of
from .collections import ScalarList, ScalarMap, ScalarSet, _scalar_key, require_capacity
from .reflection import ModelType, _vmf_lookups_of, _vmf_use_views, find_model_type, model_type_of
from .relationships import ContainmentList, ContainmentSet, ReferenceList, ReferenceSet
from .scalars import same_value

T = TypeVar("T")
K = TypeVar("K")
V = TypeVar("V")


def _require_index(index: int, max_index: int) -> None:
    if isinstance(index, bool) or not isinstance(index, int) or index < 0 or index > max_index:
        raise IndexError(f"Invalid collection index {index}.")


class _FixedList(Generic[T]):
    __slots__ = ("items", "_identity")

    def __init__(self, items: tuple[T, ...], identity: bool = False) -> None:
        self.items = items
        self._identity = identity

    @property
    def count(self) -> int:
        return len(self.items)

    def at(self, index: int) -> T:
        _require_index(index, len(self.items) - 1)
        return self.items[index]

    def index_of(self, value: Any) -> int:
        if self._identity:
            for i, item in enumerate(self.items):
                if item is value:
                    return i
            return -1
        for i, item in enumerate(self.items):
            if same_value(item, value):
                return i
        return -1

    def contains(self, value: Any) -> bool:
        return self.index_of(value) >= 0

    def __iter__(self) -> Iterator[T]:
        return iter(self.items)


class _FixedSet(Generic[T]):
    __slots__ = ("items", "_identity")

    def __init__(self, items: dict[Any, T] | IdentitySet[T], identity: bool = False) -> None:
        self.items = items
        self._identity = identity

    @property
    def count(self) -> int:
        return len(self.items)

    def contains(self, value: Any) -> bool:
        if value is None:
            return False
        if self._identity:
            return value in self.items
        try:
            return _scalar_key(value) in self.items
        except TypeError:
            return False

    def __iter__(self) -> Iterator[T]:
        if isinstance(self.items, IdentitySet):
            return iter(self.items)
        return iter(self.items.values())


class _FixedMap(Generic[K, V]):
    __slots__ = ("items",)

    def __init__(self, items: dict[Any, tuple[K, V]]) -> None:
        self.items = items

    @property
    def count(self) -> int:
        return len(self.items)

    def has(self, key: Any) -> bool:
        if key is None:
            return False
        try:
            return _scalar_key(key) in self.items
        except TypeError:
            return False

    def get(self, key: Any, default: Any = None) -> Any:
        if key is None:
            return default
        try:
            entry = self.items.get(_scalar_key(key))
        except TypeError:
            return default
        return default if entry is None else entry[1]

    def keys(self) -> Iterator[K]:
        for k, _ in self.items.values():
            yield k

    def values(self) -> Iterator[V]:
        for _, v in self.items.values():
            yield v

    def items_iter(self) -> Iterator[tuple[K, V]]:
        return iter(self.items.values())


class ReadOnlyList(Generic[T]):
    """Read-only ordered list: either fixed (immutable values) or a live view over a mutable list."""

    __slots__ = ("_source", "_project", "__weakref__")
    _source: _FixedList[Any] | ScalarList[Any] | ContainmentList[Any, Any] | ReferenceList[Any]
    _project: Callable[[Any], T]

    def __init__(self, source: Any, project: Callable[[Any], T]) -> None:
        object.__setattr__(self, "_source", source)
        object.__setattr__(self, "_project", project)

    def __setattr__(self, name: str, value: Any) -> NoReturn:
        raise AttributeError("ReadOnlyList cannot be modified.")

    def __delattr__(self, name: str) -> NoReturn:
        raise AttributeError("ReadOnlyList cannot be modified.")

    @staticmethod
    def of(
        values: Iterable[T],
        *,
        unique: bool = False,
        upper_bound: int = -1,
        nullable: bool = True,
        identity: bool = False,
        check: Callable[[Any], T] | None = None,
    ) -> ReadOnlyList[T]:
        items: list[T] = []
        for raw in values:
            if raw is None:
                if not nullable:
                    raise TypeError("This list does not accept None elements.")
                val: Any = None
            else:
                val = check(raw) if check is not None else raw
            if unique:
                if identity:
                    if any(other is val for other in items):
                        raise ValueError("A value occurs more than once in this ordered set.")
                elif any(same_value(other, val) for other in items):
                    raise ValueError("A value occurs more than once in this ordered set.")
            items.append(val)
        require_capacity(upper_bound, len(items))
        return ReadOnlyList(_FixedList(tuple(items), identity=identity), lambda v: v)

    @staticmethod
    def _vmf_view(source: Any, project: Callable[[Any], T]) -> ReadOnlyList[T]:
        return ReadOnlyList(source, project)

    @property
    def count(self) -> int:
        return self._source.count

    def __len__(self) -> int:
        return self._source.count

    def at(self, index: int) -> T:
        return self._project(self._source.at(index))

    def __getitem__(self, index: int) -> T:
        return self.at(index)

    def index_of(self, value: Any) -> int:
        return self._source.index_of(unwrap_read_only(value))

    def contains(self, value: Any) -> bool:
        return self._source.contains(unwrap_read_only(value))

    def __contains__(self, value: object) -> bool:
        return self.contains(value)

    def to_list(self) -> list[T]:
        return list(self)

    def __iter__(self) -> Iterator[T]:
        proj = self._project
        for item in self._source:
            yield proj(item)

    def __repr__(self) -> str:
        return f"ReadOnlyList({list(self)!r})"


class ReadOnlySet(Generic[T]):
    """Read-only unordered set: either fixed (immutable values) or a live view over a mutable set."""

    __slots__ = ("_source", "_project", "__weakref__")
    _source: _FixedSet[Any] | ScalarSet[Any] | ContainmentSet[Any, Any] | ReferenceSet[Any]
    _project: Callable[[Any], T]

    def __init__(self, source: Any, project: Callable[[Any], T]) -> None:
        object.__setattr__(self, "_source", source)
        object.__setattr__(self, "_project", project)

    def __setattr__(self, name: str, value: Any) -> NoReturn:
        raise AttributeError("ReadOnlySet cannot be modified.")

    def __delattr__(self, name: str) -> NoReturn:
        raise AttributeError("ReadOnlySet cannot be modified.")

    @staticmethod
    def of(
        values: Iterable[T],
        *,
        upper_bound: int = -1,
        identity: bool = False,
        check: Callable[[Any], T] | None = None,
    ) -> ReadOnlySet[T]:
        if identity:
            id_items: IdentitySet[T] = IdentitySet()
            for raw in values:
                if raw is None:
                    raise TypeError("A set does not accept None.")
                val = check(raw) if check is not None else raw
                id_items.add(val)
            require_capacity(upper_bound, len(id_items))
            return ReadOnlySet(_FixedSet(id_items, identity=True), lambda v: v)
        items: dict[Any, T] = {}
        for raw in values:
            if raw is None:
                raise TypeError("A set does not accept None.")
            val = check(raw) if check is not None else raw
            items.setdefault(_scalar_key(val), val)
        require_capacity(upper_bound, len(items))
        return ReadOnlySet(_FixedSet(items, identity=False), lambda v: v)

    @staticmethod
    def _vmf_view(source: Any, project: Callable[[Any], T]) -> ReadOnlySet[T]:
        return ReadOnlySet(source, project)

    @property
    def count(self) -> int:
        return self._source.count

    def __len__(self) -> int:
        return self._source.count

    def contains(self, value: Any) -> bool:
        return self._source.contains(unwrap_read_only(value))

    def __contains__(self, value: object) -> bool:
        return self.contains(value)

    def to_list(self) -> list[T]:
        return list(self)

    def __iter__(self) -> Iterator[T]:
        proj = self._project
        for item in self._source:
            yield proj(item)

    def __repr__(self) -> str:
        return f"ReadOnlySet({list(self)!r})"


class ReadOnlyMap(Generic[K, V]):
    """Read-only insertion-ordered map: either fixed (immutable values) or a live view."""

    __slots__ = ("_source", "__weakref__")
    _source: _FixedMap[K, V] | ScalarMap[K, V]

    def __init__(self, source: Any) -> None:
        object.__setattr__(self, "_source", source)

    def __setattr__(self, name: str, value: Any) -> NoReturn:
        raise AttributeError("ReadOnlyMap cannot be modified.")

    def __delattr__(self, name: str) -> NoReturn:
        raise AttributeError("ReadOnlyMap cannot be modified.")

    @staticmethod
    def of(
        entries: Mapping[K, V] | Iterable[tuple[K, V]],
        *,
        upper_bound: int = -1,
        key_check: Callable[[Any], K] | None = None,
        value_check: Callable[[Any], V] | None = None,
    ) -> ReadOnlyMap[K, V]:
        pairs = entries.items() if isinstance(entries, Mapping) else entries
        items: dict[Any, tuple[K, V]] = {}
        for raw_key, raw_val in pairs:
            if raw_key is None:
                raise TypeError("A map key must not be None.")
            k = key_check(raw_key) if key_check is not None else raw_key
            v = None if raw_val is None else (value_check(raw_val) if value_check is not None else raw_val)
            skey = _scalar_key(k)
            if skey in items:
                raise ValueError("A key occurs more than once in this map.")
            items[skey] = (k, v)  # type: ignore[assignment]
        require_capacity(upper_bound, len(items))
        return ReadOnlyMap(_FixedMap(items))

    @staticmethod
    def _vmf_view(source: Any) -> ReadOnlyMap[K, V]:
        return ReadOnlyMap(source)

    @property
    def count(self) -> int:
        return self._source.count

    def __len__(self) -> int:
        return self._source.count

    def has(self, key: Any) -> bool:
        return self._source.has(key)

    def __contains__(self, key: object) -> bool:
        return self._source.has(key)

    def get(self, key: Any, default: Any = None) -> Any:
        return self._source.get(key, default)

    def __getitem__(self, key: K) -> V:
        if not self._source.has(key):
            raise KeyError(key)
        return cast(V, self._source.get(key))

    def keys(self) -> Iterator[K]:
        return self._source.keys()

    def values(self) -> Iterator[V]:
        return self._source.values()

    def items(self) -> Iterator[tuple[K, V]]:
        if isinstance(self._source, _FixedMap):
            return self._source.items_iter()
        return self._source.items()

    def entries(self) -> Iterator[tuple[K, V]]:
        return self.items()

    def to_dict(self) -> dict[K, V]:
        return {k: v for k, v in self.items()}

    def __iter__(self) -> Iterator[K]:
        return self.keys()

    def __repr__(self) -> str:
        return f"ReadOnlyMap({self.to_dict()!r})"


# A live projection keeps its source alive. Its source-to-view cache must not
# also retain the projection, or the two global caches keep both alive forever.
_views: WeakIdentityDict[object, weakref.ReferenceType[ReadOnlyView]] = WeakIdentityDict()
_models: WeakIdentityDict[object, object] = WeakIdentityDict()
_list_views: WeakIdentityDict[object, weakref.ReferenceType[object]] = WeakIdentityDict()
_view_classes: dict[int, type[ReadOnlyView]] = {}


def _unwrap_for_reflection(value: object) -> object:
    model = _models.get(value)
    return value if model is None else model


_vmf_use_views(_unwrap_for_reflection)


class ReadOnlyModelChanges:
    """Observation of a model object through its read-only view."""

    __slots__ = ("_model",)

    def __init__(self, model: object) -> None:
        self._model = model

    def add_listener(
        self, listener: ModelChangeListener, scope: ListenerScope = "recursive"
    ) -> Callable[[], None]:
        return changes_of(self._model).add_listener(lambda change: listener(_project_change(change)), scope)


class ReadOnlyView:
    """Base class for live read-only projections of mutable VMF model objects."""

    __slots__ = ("__weakref__",)

    def __init__(self) -> None:
        raise TypeError("Read-only views are created by as_read_only().")

    def __setattr__(self, name: str, value: Any) -> NoReturn:
        raise AttributeError(f"Cannot modify read-only view of '{self.vmf_type.name}'.")

    def __delattr__(self, name: str) -> NoReturn:
        raise AttributeError(f"Cannot modify read-only view of '{self.vmf_type.name}'.")

    def as_read_only(self) -> Any:
        return self

    def content_equals(self, other: object) -> bool:
        backing: Any = _model_of(self)
        return cast(bool, backing.content_equals(unwrap_read_only(other)))

    def content_hash_code(self) -> int:
        backing: Any = _model_of(self)
        return cast(int, backing.content_hash_code())

    @property
    def vmf_changes(self) -> ReadOnlyModelChanges:
        return ReadOnlyModelChanges(_model_of(self))

    @property
    def vmf_type(self) -> ModelType:
        return model_type_of(_model_of(self))

    def __eq__(self, other: object) -> bool:
        if self is other:
            return True
        backing: Any = _model_of(self)
        if getattr(backing, "_vmf_equality_mode", "instance") == "instance":
            return False
        return bool(backing == unwrap_read_only(other))

    def __hash__(self) -> int:
        backing: Any = _model_of(self)
        if getattr(backing, "_vmf_equality_mode", "instance") == "instance":
            return object.__hash__(self)
        return hash(backing)

    def __repr__(self) -> str:
        return f"ReadOnlyView({self.vmf_type.name})"


def read_only(model: object) -> Any:
    """Returns the cached live read-only view of `model` (immutable values and views return themselves)."""
    if model in _models:
        return model
    model_type = model_type_of(model)
    if model_type.immutable:
        return model
    cached = _views.get(model)
    view = cached() if cached is not None else None
    if view is None:
        view_cls = _view_class(model_type)
        view = object.__new__(view_cls)
        _models.set(view, model)
        _views.set(model, weakref.ref(view))
    return view


def unwrap_read_only(value: T) -> T:
    """Returns the underlying model object for a read-only view, or `value` unchanged."""
    if value is None:
        return value
    backing = _models.get(value)
    return value if backing is None else cast(T, backing)


def is_read_only_view(value: object) -> bool:
    return value is not None and value in _models


def reject_edit(*_args: Any, **_kwargs: Any) -> NoReturn:
    raise TypeError("An immutable model object cannot be changed.")


def _model_of(view: object) -> object:
    model = _models.get(view)
    if model is None:
        raise TypeError("Expected a read-only view.")
    return model


def _view_class(model_type: ModelType) -> type[ReadOnlyView]:
    cls = _view_classes.get(id(model_type))
    if cls is not None:
        return cls
    namespace: dict[str, Any] = {"__slots__": ()}
    for prop in model_type.properties:
        member = prop.member_name

        def _make_getter(attr: str) -> property:
            def _getter(self: ReadOnlyView) -> Any:
                return _project(getattr(_model_of(self), attr))

            return property(_getter)

        namespace[member] = _make_getter(member)

    for lookup in _vmf_lookups_of(model_type):
        def _make_lookup(method_name: str) -> Callable[..., Any]:
            def _lookup(self: ReadOnlyView, key: Any) -> Any:
                backing = _model_of(self)
                return _project(getattr(backing, method_name)(unwrap_read_only(key)))

            return _lookup

        namespace[lookup] = _make_lookup(lookup)

    short_name = model_type.name.rsplit(".", 1)[-1]
    cls = type(f"ReadOnly{short_name}View", (ReadOnlyView,), namespace)
    _view_classes[id(model_type)] = cls
    return cls


def _project(value: Any) -> Any:
    if value is None or isinstance(value, (bool, int, float, str, bytes)) or value in _models:
        return value
    if isinstance(
        value,
        (ScalarList, ContainmentList, ReferenceList, ReferenceSet, ScalarSet, ContainmentSet, ScalarMap),
    ):
        cached = _list_views.get(value)
        view = cached() if cached is not None else None
        if view is None:
            if isinstance(value, ScalarMap):
                view = ReadOnlyMap._vmf_view(value)
            elif isinstance(value, (ReferenceSet, ScalarSet, ContainmentSet)):
                view = ReadOnlySet._vmf_view(value, _project)
            else:
                view = ReadOnlyList._vmf_view(value, _project)
            _list_views.set(value, weakref.ref(view))
        return view
    return value if find_model_type(value) is None else read_only(value)


def _project_change(change: ModelChange) -> ModelChange:
    return ModelChange(
        source=_project(change.source),
        is_replay=change.is_replay,
        property=change.property,
        kind=change.kind,
        old_value=_project(change.old_value) if change.kind == "set" else None,
        new_value=_project(change.new_value) if change.kind == "set" else None,
        values=tuple(_project(v) for v in change.values) if change.values is not None else None,
        replaced=tuple(_project(v) for v in change.replaced) if change.replaced is not None else None,
        indices=change.indices,
        keys=tuple(_project(k) for k in change.keys) if change.keys is not None else None,
    )
