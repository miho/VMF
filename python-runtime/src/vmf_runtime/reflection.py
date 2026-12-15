"""Reflection metadata, construction and delegated calls on VMF models."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Callable, Sequence


@dataclass(frozen=True)
class ModelAnnotation:
    """A key/value pair of an `@Annotation` (including reserved `vmf:*` keys)."""

    key: str
    value: str


@dataclass(frozen=True)
class ModelProperty:
    """A property of a model type in VMF property order and its annotations in declaration order."""

    name: str
    member_name: str
    annotations: tuple[ModelAnnotation, ...]

    def annotation_values(self, key: str) -> tuple[str, ...]:
        """The values of the annotations with this key, in declaration order."""
        return tuple(a.value for a in self.annotations if a.key == key)


@dataclass(frozen=True)
class ModelMethod:
    """A generated operation. The final type of a variadic signature describes one item."""

    name: str
    member_name: str
    return_type: str
    argument_types: tuple[str, ...]
    is_var_args: bool
    _owner: type = field(repr=False)

    def accepts_arity(self, count: int) -> bool:
        return count >= len(self.argument_types) - 1 if self.is_var_args else count == len(self.argument_types)

    def invoke(self, receiver: object, *args: object) -> object:
        """Call the generated method on a model object, respecting current behavior overrides."""
        if _unwrap(receiver) is not receiver or not isinstance(receiver, self._owner):
            raise TypeError(f"Expected a {self._owner.__name__} model object for {self.name}")
        if not self.accepts_arity(len(args)):
            raise TypeError(f"Invalid argument count for {self.name}")
        return getattr(receiver, self.member_name)(*args)


@dataclass(frozen=True)
class ModelType:
    """Reflection metadata of a model type."""

    name: str
    immutable: bool
    properties: tuple[ModelProperty, ...]
    annotations: tuple[ModelAnnotation, ...]
    _factory: type | None = field(default=None, repr=False, compare=False)
    methods: tuple[ModelMethod, ...] = ()

    @property
    def can_instantiate(self) -> bool:
        return self._factory is not None

    def new_instance(self) -> object:
        """Create an independent model with the generated defaults."""
        constructor = self._constructor()
        return constructor()

    def new_builder(self) -> ModelBuilder:
        """Stage initial values by logical property name for the generated constructor."""
        return ModelBuilder(self)

    def _constructor(self) -> type:
        if self._factory is None:
            raise TypeError(f"Cannot construct {self.name}: expected a concrete VMF model type.")
        return self._factory

    def property(self, name: str) -> ModelProperty | None:
        for prop in self.properties:
            if prop.name == name:
                return prop
        return None

    def method(self, name: str, arity: int | None = None) -> ModelMethod | None:
        """Select one logical method, specifying the number of arguments for overloads."""
        matches = [m for m in self.methods if m.name == name and (arity is None or m.accepts_arity(arity))]
        if len(matches) > 1:
            raise ValueError(f"Overloaded method {self.name}.{name}: specify arity")
        return matches[0] if matches else None

    def annotation_values(self, key: str) -> tuple[str, ...]:
        return tuple(a.value for a in self.annotations if a.key == key)


class ModelBuilder:
    """Initial values for one reflected model type."""

    def __init__(self, declaration: ModelType) -> None:
        self._type = declaration
        self._constructor = declaration._constructor()
        self._inputs: dict[str, object] = {}

    def with_value(self, name: str, value: object) -> ModelBuilder:
        prop = self._type.property(name)
        if prop is None:
            raise ValueError(f"No builder input for {self._type.name}.{name}")
        self._inputs[prop.member_name] = value
        return self

    def build(self) -> object:
        return self._constructor(**self._inputs)


AnnotationPairs = Sequence[tuple[str, str]]

_declared: dict[type, ModelType] = {}
_lookups: dict[int, tuple[str, ...]] = {}
_unwrap: Callable[[object], object] = lambda value: value


def declare_model_type(
    cls: type,
    name: str,
    immutable: bool,
    annotations: AnnotationPairs,
    properties: Sequence[tuple[str, str, AnnotationPairs]],
    key_lookups: Sequence[str] = (),
    methods: Sequence[tuple[str, str, str, tuple[str, ...], bool]] = (),
) -> None:
    """Internal: registers reflection metadata for a generated model class."""
    prop_list = tuple(
        ModelProperty(
            name=prop_name,
            member_name=member_name,
            annotations=tuple(ModelAnnotation(k, v) for k, v in pairs),
        )
        for prop_name, member_name, pairs in properties
    )
    type_annotations = tuple(ModelAnnotation(k, v) for k, v in annotations)
    model_type = ModelType(
        name=name,
        immutable=immutable,
        properties=prop_list,
        annotations=type_annotations,
        _factory=None if any(a.key == "vmf:type:interface-only" for a in type_annotations) else cls,
        methods=tuple(ModelMethod(*method, cls) for method in methods),
    )
    _declared[cls] = model_type
    _lookups[id(model_type)] = tuple(key_lookups)


def _vmf_lookups_of(model_type: ModelType) -> tuple[str, ...]:
    return _lookups.get(id(model_type), ())


def _vmf_use_views(lookup: Callable[[object], object]) -> None:
    global _unwrap
    _unwrap = lookup


def model_type_of(value: object) -> ModelType:
    """Returns the reflection metadata of a model class, instance, or read-only view."""
    model_type = _declared.get(value) if isinstance(value, type) else find_model_type(value)
    if model_type is None:
        raise TypeError("Expected a VMF model object.")
    return model_type


def find_model_type(value: object) -> ModelType | None:
    """Returns the reflection metadata of a model object, or None for other values."""
    if value is None:
        return None
    model = _unwrap(value)
    return _declared.get(type(model))
