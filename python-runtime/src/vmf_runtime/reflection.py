"""Reflection metadata for VMF model types and properties (Rules F1-F3)."""

from __future__ import annotations

from dataclasses import dataclass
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
class ModelType:
    """Reflection metadata of a model type."""

    name: str
    immutable: bool
    properties: tuple[ModelProperty, ...]
    annotations: tuple[ModelAnnotation, ...]

    def property(self, name: str) -> ModelProperty | None:
        for prop in self.properties:
            if prop.name == name:
                return prop
        return None

    def annotation_values(self, key: str) -> tuple[str, ...]:
        return tuple(a.value for a in self.annotations if a.key == key)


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
    )
    _declared[cls] = model_type
    _lookups[id(model_type)] = tuple(key_lookups)


def _vmf_lookups_of(model_type: ModelType) -> tuple[str, ...]:
    return _lookups.get(id(model_type), ())


def _vmf_use_views(lookup: Callable[[object], object]) -> None:
    global _unwrap
    _unwrap = lookup


def model_type_of(value: object) -> ModelType:
    """Returns the reflection metadata of a model object, immutable value, or read-only view."""
    model_type = find_model_type(value)
    if model_type is None:
        raise TypeError("Expected a VMF model object.")
    return model_type


def find_model_type(value: object) -> ModelType | None:
    """Returns the reflection metadata of a model object, or None for other values."""
    if value is None:
        return None
    model = _unwrap(value)
    return _declared.get(type(model))
