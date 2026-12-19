"""Snapshot type and property metadata registry for serialization, equality, copy, and traversal."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Callable, Literal, Mapping, Sequence

from .json_values import ExternalCodec
from .model_types import is_subtype

TYPE_FIELD = "@vmf-type"
ID_FIELD = "@vmf-id"

ScalarType = Literal[
    "string",
    "boolean",
    "int8",
    "int16",
    "int32",
    "int64",
    "float32",
    "float64",
    "char",
    "uuid",
    "object",
    "external",
]

PropertyKind = Literal[
    "scalar",
    "scalarList",
    "scalarSet",
    "scalarMap",
    "containment",
    "containmentList",
    "containmentSet",
    "reference",
    "referenceList",
    "referenceSet",
]

EqualityMode = Literal["instance", "containment_and_external", "all"]


@dataclass(frozen=True)
class ProtobufMetadata:
    """Locked type or field number and wire representation of a concrete message."""

    number: int
    signature: str
    enum_numbers: tuple[tuple[str, int], ...] = ()


@dataclass(frozen=True)
class SnapshotProperty:
    wire_name: str
    kind: PropertyKind
    get: Callable[[object], Any]
    name: str | None = None
    member_name: str | None = None
    set: Callable[[object, Any], None] | None = None
    add: Callable[[object, Any], None] | None = None
    put: Callable[[object, Any, Any], None] | None = None
    scalar_type: ScalarType | None = None
    key_type: ScalarType | None = None
    nullable: bool | None = None
    write_null: bool = False
    id_property: bool = False
    has_default: bool = False
    literals: tuple[str, ...] | None = None
    codec: Callable[[], ExternalCodec[Any]] | None = None
    model_type: Callable[[], type] | None = None
    opposite: str | None = None
    keyed_by_reference: bool = False
    ignored_for_equals: bool = False
    protobuf: ProtobufMetadata | None = None


@dataclass(frozen=True)
class SnapshotType:
    wire_name: str
    runtime_type: type
    create: Callable[[], object]
    properties: tuple[SnapshotProperty, ...]
    write_type: bool = False
    immutable: bool = False
    create_with: Callable[[Mapping[str, Any]], object] | None = None
    id_property: SnapshotProperty | None = None
    equality: EqualityMode = "instance"
    protobuf: ProtobufMetadata | None = None


class SnapshotRegistry:
    """Allowlist of concrete model types and wire aliases independent of Python class names."""

    __slots__ = ("_types_by_name", "_types_by_class", "_output_aliases")

    def __init__(
        self,
        types: Sequence[SnapshotType],
        aliases: Mapping[str, str] | None = None,
    ) -> None:
        self._types_by_name: dict[str, SnapshotType] = {}
        self._types_by_class: dict[type, SnapshotType] = {}
        self._output_aliases: dict[str, str] = {}

        for source in types:
            if (
                source.wire_name.strip() == ""
                or source.wire_name in self._types_by_name
                or source.runtime_type in self._types_by_class
            ):
                raise TypeError(f"Invalid or duplicate registered VMF type '{source.wire_name}'.")
            seen_names: set[str] = set()
            id_prop: SnapshotProperty | None = None
            props: list[SnapshotProperty] = []
            for prop in source.properties:
                wname = prop.wire_name
                if wname.strip() == "" or wname == TYPE_FIELD or wname == ID_FIELD or wname in seen_names:
                    raise TypeError(f"Invalid or duplicate VMF field '{source.wire_name}.{wname}'.")
                seen_names.add(wname)
                if prop.kind == "scalar" and prop.id_property:
                    if id_prop is not None:
                        raise TypeError(f"VMF type '{source.wire_name}' declares multiple @Id properties.")
                    if prop.scalar_type not in ("string", "uuid"):
                        raise TypeError(
                            f"VMF @Id property '{source.wire_name}.{wname}' must be a string or uuid scalar."
                        )
                    id_prop = prop
                props.append(prop)
            registered = SnapshotType(
                wire_name=source.wire_name,
                runtime_type=source.runtime_type,
                create=source.create,
                properties=tuple(props),
                write_type=source.write_type,
                immutable=source.immutable,
                create_with=source.create_with,
                id_property=id_prop,
                equality=source.equality,
                protobuf=source.protobuf,
            )
            self._types_by_name[registered.wire_name] = registered
            self._types_by_class[registered.runtime_type] = registered

        if aliases:
            for alias, canonical in aliases.items():
                found = self._types_by_name.get(canonical)
                if found is None or found.wire_name != canonical:
                    raise TypeError(f"Unknown VMF type '{canonical}' for alias '{alias}'.")
                if alias == canonical:
                    continue
                if (
                    alias.strip() == ""
                    or alias in self._types_by_name
                    or canonical in self._output_aliases
                ):
                    raise TypeError(f"Conflicting VMF type alias '{alias}' for '{canonical}'.")
                self._types_by_name[alias] = found
                self._output_aliases[canonical] = alias

    @property
    def types(self) -> tuple[SnapshotType, ...]:
        return tuple(self._types_by_class.values())

    def type_for_class(self, runtime_type: type, path: str = "$") -> SnapshotType:
        found = self._types_by_class.get(runtime_type)
        if found is None:
            raise TypeError(f"Unregistered VMF class '{runtime_type.__name__}' at {path}.")
        return found

    def type_for_name(self, wire_name: str, expected_type: type, path: str = "$") -> SnapshotType:
        found = self._types_by_name.get(wire_name)
        if found is None:
            raise TypeError(f"Unregistered VMF type '{wire_name}' at {path}.")
        if not is_subtype(found.runtime_type, expected_type):
            raise TypeError(
                f"VMF type '{wire_name}' is not compatible with '{expected_type.__name__}' at {path}."
            )
        return found

    def output_name(self, snapshot_type: SnapshotType) -> str:
        return self._output_aliases.get(snapshot_type.wire_name, snapshot_type.wire_name)
