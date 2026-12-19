"""Reference-aware and plain JSON snapshot reader/writer (Rules J1-J7, K11-K12, X1-X5)."""

from __future__ import annotations

import json
import math
import re
from dataclasses import dataclass
from typing import Any, Callable, Iterable, Literal, TypeVar

from ._identity import IdentityDict, IdentitySet
from .json_values import ExternalCodec, from_wire, to_wire
from .model_types import is_instance
from .scalars import (
    MAX_INT8,
    MAX_INT16,
    MAX_INT32,
    MAX_INT64,
    MIN_INT8,
    MIN_INT16,
    MIN_INT32,
    MIN_INT64,
    canonical_uuid,
    same_value,
)
from .snapshot_registry import (
    ID_FIELD,
    TYPE_FIELD,
    ScalarType,
    SnapshotProperty,
    SnapshotRegistry,
    SnapshotType,
)
from .wire_json import JsonNumber, JsonValue, child_path, parse_json, require_valid_text

T = TypeVar("T")

ReferenceMode = Literal["ids", "reject", "omit"]

_SNAPSHOT_FIELDS = frozenset((TYPE_FIELD, ID_FIELD))
_INT_TOKEN = re.compile(r"^-?[0-9]+\Z")
_MAX_FLOAT32 = 3.4028234663852886e38
_INTEGRAL_RANGES: dict[str, tuple[int, int]] = {
    "int8": (MIN_INT8, MAX_INT8),
    "int16": (MIN_INT16, MAX_INT16),
    "int32": (MIN_INT32, MAX_INT32),
    "int64": (MIN_INT64, MAX_INT64),
}


class _EncodedFields:
    """Ordered JSON object fields preserving exact insertion order."""

    __slots__ = ("fields",)

    def __init__(self, fields: list[tuple[str, Any]]) -> None:
        self.fields = fields


@dataclass
class _ScalarSpec:
    scalar_type: ScalarType
    nullable: bool | None = None
    literals: tuple[str, ...] | None = None
    codec: Callable[[], ExternalCodec[Any]] | None = None


@dataclass
class _Definition:
    instance: object
    type: SnapshotType
    expected_type: type
    fields: list[tuple[str, str, Any]]
    alias: bool = False


class _ImmutableValue:
    __slots__ = ("definition",)

    def __init__(self, definition: _Definition) -> None:
        self.definition = definition


class _NativeRecord(dict[str, Any]):
    """Decoded model fields with typed scalars, ready for the normal snapshot factories."""

    def __init__(self) -> None:
        super().__init__()
        self.scalars: dict[str, Any] = {}


class _Capture:
    def __init__(self, native_depth: int | None = None) -> None:
        self.native_depth = native_depth
        self.depth = 0
        self.contained: IdentitySet[object] = IdentitySet()
        self.uses: list[_ReferenceUse] = []
        # A placeholder keeps traversal order and detects cycles while building a definition.
        self.immutable: IdentityDict[object, _Definition | None] = IdentityDict()
        self.identified: IdentitySet[object] = IdentitySet()


@dataclass
class _ReferenceUse:
    target: object
    path: str


@dataclass
class _PendingReference:
    path: str
    expected_type: type
    assign: Callable[[object], None]
    ref_id: str | None = None
    value: object | None = None
    attach: bool = False


class SnapshotJson:
    """Reads and writes VMF JSON snapshots using registered model types."""

    @staticmethod
    def write(root: object, registry: SnapshotRegistry) -> str:
        return _write(root, _native_type(root, "$"), registry, references=True)

    @staticmethod
    def read(json_text: str, root_type: type[T], registry: SnapshotRegistry) -> T:
        return _read(json_text, root_type, registry, references=True)

    @staticmethod
    def write_plain(
        root: T,
        root_type: type[T],
        registry: SnapshotRegistry,
        references: Literal["reject", "omit"] = "reject",
    ) -> str:
        if references not in ("reject", "omit"):
            raise TypeError(f"Plain JSON rejects or omits references, not '{references}'.")
        return _write(root, root_type, registry, references=False, omit=(references == "omit"))

    @staticmethod
    def read_plain(json_text: str, root_type: type[T], registry: SnapshotRegistry) -> T:
        return _read(json_text, root_type, registry, references=False)


def _write(
    root: object,
    root_type: type,
    registry: SnapshotRegistry,
    *,
    references: bool,
    omit: bool = False,
) -> str:
    definition, ids, synthetic_ids, order_index = _capture_snapshot(root, root_type, registry, references, omit)
    return _stringify(_encode(definition, registry, references, ids, synthetic_ids, order_index))


def _capture_snapshot(
    root: object, root_type: type, registry: SnapshotRegistry, references: bool, omit: bool,
    native_depth: int | None = None,
) -> tuple[_Definition, IdentityDict[object, str], IdentitySet[object], IdentityDict[object, int]]:
    """Capture relationships and allocate IDs once. Native writers handle their own scalar fields."""
    state = _Capture(native_depth)
    definition = _capture(root, root_type, "$", registry, references, state, omit)
    contained, uses = state.contained, state.uses
    targets: IdentitySet[object] = IdentitySet()
    for use in uses:
        if use.target not in contained:
            raise _invalid(use.path, "Reference target is outside the root containment tree")
        targets.add(use.target)

    ids: IdentityDict[object, str] = IdentityDict()
    synthetic_ids: IdentitySet[object] = IdentitySet()
    order_index: IdentityDict[object, int] = IdentityDict()

    if references:
        used_ids: set[str] = set()
        position = 0
        for node in contained:
            order_index.set(node, position)
            position += 1
            snap_type = registry.type_for_class(_native_type(node, "$"), "$")
            if snap_type.id_property is None:
                continue
            raw = snap_type.id_property.get(node)
            if raw is None:
                if node in targets:
                    prop_label = snap_type.id_property.name or snap_type.id_property.wire_name
                    raise _invalid(
                        "$",
                        f"Cannot write reference to '{snap_type.wire_name}': its @Id property '{prop_label}' is null",
                    )
                continue
            id_text = str(raw)
            if len(id_text) == 0:
                prop_label = snap_type.id_property.name or snap_type.id_property.wire_name
                raise _invalid("$", f"Empty @Id value on '{snap_type.wire_name}.{prop_label}'")
            if id_text in used_ids:
                raise _invalid("$", f"Duplicate @Id '{id_text}' in snapshot")
            used_ids.add(id_text)
            ids.set(node, id_text)

        next_id = 1
        # Allocate immutable ids after mutable targets so existing reference numbers stay stable.
        identified = [node for node in contained if node in targets]
        identified.extend(node for node, _ in state.immutable.items() if node in state.identified)
        for node in identified:
            if node not in ids:
                synthetic = str(next_id)
                next_id += 1
                while synthetic in used_ids:
                    synthetic = str(next_id)
                    next_id += 1
                used_ids.add(synthetic)
                ids.set(node, synthetic)
                synthetic_ids.add(node)

    return definition, ids, synthetic_ids, order_index


def _capture(
    instance: object,
    expected_type: type,
    path: str,
    registry: SnapshotRegistry,
    references: bool,
    state: _Capture,
    omit: bool,
    in_set: bool = False,
) -> _Definition:
    contained, uses = state.contained, state.uses
    actual_type = _native_type(instance, path)
    snap_type = registry.type_for_class(actual_type, path)
    _require_model(instance, expected_type, path)
    if state.native_depth is not None and state.depth >= state.native_depth:
        raise ValueError("Protobuf depth limit exceeded")
    if state.native_depth is None and not references and actual_type is not expected_type:
        raise _invalid(
            path,
            f"Plain JSON requires a discriminator to restore '{snap_type.wire_name}' as '{expected_type.__name__}'",
        )
    if not snap_type.immutable:
        if instance in contained:
            raise _invalid(path, "Object occurs more than once in the containment tree")
        contained.add(instance)
    else:
        if instance in state.immutable:
            previous = state.immutable[instance]
            if previous is None:
                raise _invalid(path, "Cyclic immutable definition")
            if references:
                state.identified.add(instance)
                if state.native_depth is not None:
                    return previous  # The binary writer chooses the first use in tag order.
                return _Definition(instance, snap_type, expected_type, [], alias=True)
        state.immutable[instance] = None

    state.depth += 1
    fields: list[tuple[str, str, Any]] = []
    for prop in snap_type.properties:
        if state.native_depth is not None and prop.scalar_type is not None:
            continue
        name = prop.wire_name
        field_path = child_path(path, name)
        value = prop.get(instance)
        kind = prop.kind
        if kind in ("scalarList", "scalarSet"):
            spec = _spec_of(prop)
            items = []
            for idx, item in enumerate(value):
                item_path = child_path(field_path, idx)
                if item is None:
                    if not _allows_null(spec):
                        raise _invalid(item_path, f"Expected a JSON value of type '{spec.scalar_type}'")
                    items.append(None)
                else:
                    items.append(_write_scalar(item, spec, item_path))
            fields.append((name, "scalarList", items))
        elif kind == "scalarMap":
            key_spec = _ScalarSpec(scalar_type=prop.key_type, nullable=False)  # type: ignore[arg-type]
            val_spec = _spec_of(prop)
            entries: list[tuple[Any, Any]] = []
            iterable = value.items() if hasattr(value, "items") else value
            for idx, (k, entry) in enumerate(iterable):
                entry_path = child_path(field_path, idx)
                enc_key = _require_scalar(k, key_spec, child_path(entry_path, "key"))
                enc_val = (
                    None
                    if entry is None
                    else _require_scalar(entry, val_spec, child_path(entry_path, "value"))
                )
                entries.append((enc_key, enc_val))
            fields.append((name, "scalarMap", (prop.key_type == "string", entries)))
        elif kind == "referenceList":
            model_type = prop.model_type()  # type: ignore[misc]
            members = [
                _require_model(item, model_type, child_path(field_path, idx))
                for idx, item in enumerate(value)
            ]
            has_mutable = any(not _is_immutable(m, registry, field_path) for m in members)
            if has_mutable and not omit:
                _require_references(references, field_path)
            if references or (not has_mutable and (len(members) > 0 or prop.has_default)):
                encoded_members: list[Any] = []
                for idx, member in enumerate(members):
                    member_path = child_path(field_path, idx)
                    if _is_immutable(member, registry, member_path):
                        encoded_members.append(
                            _ImmutableValue(
                                _capture(
                                    member, model_type, member_path, registry, references, state, omit
                                )
                            )
                        )
                    else:
                        uses.append(_ReferenceUse(target=member, path=member_path))
                        encoded_members.append(member)
                fields.append((name, "referenceList", encoded_members))
        elif kind == "scalar":
            spec = _spec_of(prop)
            if value is None:
                if not _allows_null(spec):
                    raise _invalid(field_path, f"Expected a JSON value of type '{spec.scalar_type}'")
                if prop.write_null:
                    fields.append((name, "scalar", None))
            else:
                fields.append((name, "scalar", _write_scalar(value, spec, field_path)))
        elif kind == "containment":
            if value is not None:
                model_type = prop.model_type()  # type: ignore[misc]
                fields.append(
                    (
                        name,
                        "containment",
                        _capture(
                            _require_model(value, model_type, field_path),
                            model_type,
                            field_path,
                            registry,
                            references,
                            state,
                            omit,
                        ),
                    )
                )
        elif kind in ("containmentList", "containmentSet"):
            model_type = prop.model_type()  # type: ignore[misc]
            children = [
                _capture(member, model_type, child_path(field_path, idx), registry, references, state, omit)
                for idx, member in enumerate(_read_members(value, model_type, field_path))
            ]
            fields.append((name, "containmentList", children))
        elif kind == "reference":
            if value is not None:
                model_type = prop.model_type()  # type: ignore[misc]
                target = _require_model(value, model_type, field_path)
                if _is_immutable(target, registry, field_path):
                    fields.append(
                        (
                            name,
                            "value",
                            _capture(target, model_type, field_path, registry, references, state, omit),
                        )
                    )
                elif not (not references and omit):
                    _require_references(references, field_path)
                    uses.append(_ReferenceUse(target=target, path=field_path))
                    fields.append((name, "reference", target))
        elif kind == "referenceSet":
            model_type = prop.model_type()  # type: ignore[misc]
            members = _read_members(value, model_type, field_path)
            has_mutable = any(not _is_immutable(m, registry, field_path) for m in members)
            if has_mutable and not omit:
                _require_references(references, field_path)
            if references or (not has_mutable and (len(members) > 0 or prop.has_default)):
                encoded_members = []
                for idx, member in enumerate(members):
                    member_path = child_path(field_path, idx)
                    if _is_immutable(member, registry, member_path):
                        encoded_members.append(
                            _ImmutableValue(
                                _capture(
                                    member, model_type, member_path, registry, references, state, omit, in_set=True
                                )
                            )
                        )
                    else:
                        uses.append(_ReferenceUse(target=member, path=member_path))
                        encoded_members.append(member)
                fields.append((name, "referenceSet", encoded_members))

    state.depth -= 1
    definition = _Definition(instance=instance, type=snap_type, expected_type=expected_type, fields=fields)
    if snap_type.immutable:
        state.immutable[instance] = definition
        if in_set:
            state.identified.add(instance)
    return definition


def _read_members(value: Any, expected_type: type, path: str) -> list[object]:
    if value is None or not isinstance(value, Iterable) or isinstance(value, (str, bytes)):
        raise _invalid(path, "Expected a model collection")
    result: list[object] = []
    seen: IdentitySet[object] = IdentitySet()
    for item in value:
        item_path = child_path(path, len(result))
        member = _require_model(item, expected_type, item_path)
        if member in seen:
            raise _invalid(item_path, "Duplicate identity in model collection")
        seen.add(member)
        result.append(member)
    return result


def _encode(
    node: _Definition,
    registry: SnapshotRegistry,
    references: bool,
    ids: IdentityDict[object, str],
    synthetic_ids: IdentitySet[object],
    order_index: IdentityDict[object, int],
) -> _EncodedFields | str:
    if node.alias:
        return ids[node.instance]
    out: list[tuple[str, Any]] = []
    if references and (node.type.write_type or node.expected_type is not node.type.runtime_type):
        out.append((TYPE_FIELD, registry.output_name(node.type)))
    if node.instance in synthetic_ids:
        out.append((ID_FIELD, ids[node.instance]))

    for name, kind, value in node.fields:
        if kind == "scalar":
            out.append((name, value))
        elif kind in ("containment", "value"):
            out.append((name, _encode(value, registry, references, ids, synthetic_ids, order_index)))
        elif kind == "containmentList":
            out.append(
                (name, [_encode(child, registry, references, ids, synthetic_ids, order_index) for child in value])
            )
        elif kind == "reference":
            out.append((name, ids[value]))
        elif kind == "referenceSet":
            if any(isinstance(m, _ImmutableValue) for m in value):
                out.append(
                    (
                        name,
                        [
                            _encode(m.definition, registry, references, ids, synthetic_ids, order_index)
                            if isinstance(m, _ImmutableValue)
                            else ids[m]
                            for m in value
                        ],
                    )
                )
            else:
                ordered = sorted(value, key=lambda m: order_index[m])
                out.append((name, [ids[m] for m in ordered]))
        elif kind == "scalarList":
            out.append((name, value))
        elif kind == "scalarMap":
            text_keys, entries = value
            if text_keys:
                out.append((name, _EncodedFields([(k, entry) for k, entry in entries])))
            else:
                out.append((name, [_EncodedFields([("key", k), ("value", entry)]) for k, entry in entries]))
        elif kind == "referenceList":
            out.append(
                (
                    name,
                    [
                        _encode(m.definition, registry, references, ids, synthetic_ids, order_index)
                        if isinstance(m, _ImmutableValue)
                        else ids[m]
                        for m in value
                    ],
                )
            )
    return _EncodedFields(out)


class _DocumentIds(dict[str, object]):
    def __init__(self, root: JsonValue, root_type: type) -> None:
        super().__init__()
        self.root = root
        self.root_type = root_type
        self.origins: dict[str, dict[str, JsonValue]] = {}
        self.forward: dict[str, tuple[dict[str, JsonValue], SnapshotType, str]] | None = None

    def definition(
        self, key: str, registry: SnapshotRegistry
    ) -> tuple[dict[str, JsonValue], SnapshotType, str] | None:
        # Only immutable constructors need forward references before pending references are assigned.
        # Index model fields only. Application maps and external values may contain arbitrary keys.
        if self.forward is None:
            index: dict[str, tuple[dict[str, JsonValue], SnapshotType, str]] = {}

            def visit(node: JsonValue, expected: type, path: str) -> None:
                if not isinstance(node, dict):
                    return
                name = node.get(TYPE_FIELD)
                snap_type = (
                    registry.type_for_name(name, expected, path)
                    if isinstance(name, str)
                    else registry.type_for_class(expected, path)
                )
                if snap_type.immutable and ID_FIELD in node:
                    rid = _read_id(node[ID_FIELD], child_path(path, ID_FIELD))
                    if rid in index:
                        raise _invalid(path, f"Duplicate {ID_FIELD} '{rid}'")
                    index[rid] = (node, snap_type, path)
                for prop in snap_type.properties:
                    if prop.model_type is None:
                        continue
                    value = node.get(prop.wire_name)
                    field_path = child_path(path, prop.wire_name)
                    if isinstance(value, list):
                        for i, member in enumerate(value):
                            visit(member, prop.model_type(), child_path(field_path, i))
                    elif isinstance(value, dict):
                        visit(value, prop.model_type(), field_path)

            visit(self.root, self.root_type, "$")
            self.forward = index
        return self.forward.get(key)


def _read(json_text: str, root_type: type[T], registry: SnapshotRegistry, *, references: bool) -> T:
    if not isinstance(json_text, str):
        raise TypeError("Expected a JSON string.")
    parsed = parse_json(json_text, None if references else _SNAPSHOT_FIELDS)
    return _restore_snapshot(parsed, root_type, registry, references)


def _restore_snapshot(parsed: JsonValue, root_type: type[T], registry: SnapshotRegistry, references: bool) -> T:
    pending: list[_PendingReference] = []
    ids = _DocumentIds(parsed, root_type)
    root = _decode(parsed, root_type, "$", registry, references, ids, pending)
    resolved = [_resolve_reference(ref, ids) for ref in pending]
    keyed = [ref for ref in pending if ref.attach]
    for ref, target in zip(pending, resolved):
        if not ref.attach:
            ref.assign(target)
    for ref in keyed:
        ref.assign(ref.value)  # type: ignore[arg-type]
    return root  # type: ignore[return-value]


def _decode(
    node: JsonValue,
    expected_type: type,
    path: str,
    registry: SnapshotRegistry,
    references: bool,
    ids: _DocumentIds,
    pending: list[_PendingReference],
) -> object:
    if not isinstance(node, dict):
        raise _invalid(path, "Expected a VMF model object")
    discriminator = node.get(TYPE_FIELD)
    if discriminator is not None:
        if not isinstance(discriminator, str) or discriminator.strip() == "":
            raise _invalid(child_path(path, TYPE_FIELD), "Expected a non-empty VMF type name")
        snap_type = registry.type_for_name(discriminator, expected_type, path)
    else:
        snap_type = registry.type_for_class(expected_type, path)

    if snap_type.immutable:
        return _decode_immutable(node, snap_type, path, registry, references, ids, pending)

    result = snap_type.create()
    if _native_type(result, path) is not snap_type.runtime_type:
        raise _invalid(path, f"Factory for '{snap_type.wire_name}' did not create the registered concrete type")
    explicit_id = _read_id(node[ID_FIELD], child_path(path, ID_FIELD)) if ID_FIELD in node else None

    for prop in snap_type.properties:
        if isinstance(node, _NativeRecord) and prop.wire_name in node.scalars:
            native = node.scalars[prop.wire_name]
            if prop.has_default:
                prop.get(result).clear()
            if prop.kind == "scalarMap":
                for key, entry in native:
                    prop.put(result, key, entry)  # type: ignore[misc]
            elif prop.kind == "scalar":
                prop.set(result, native)  # type: ignore[misc]
            else:
                for item in native:
                    prop.add(result, item)  # type: ignore[misc]
            continue
        if prop.wire_name not in node:
            continue
        value = node[prop.wire_name]
        field_path = child_path(path, prop.wire_name)
        if prop.has_default:
            prop.get(result).clear()
        kind = prop.kind
        if kind == "scalarList":
            spec = _spec_of(prop)
            for idx, item in enumerate(_array(value, field_path)):
                prop.add(result, _read_value(item, spec, child_path(field_path, idx)))  # type: ignore[misc]
        elif kind == "scalarSet":
            spec = _spec_of(prop)
            for member in _read_set(value, spec, field_path):
                prop.add(result, member)  # type: ignore[misc]
        elif kind == "scalarMap":
            for k, entry in _read_map(value, prop, field_path):
                prop.put(result, k, entry)  # type: ignore[misc]
        elif kind == "referenceList":
            model_type = prop.model_type()  # type: ignore[misc]
            add_fn = prop.add  # type: ignore[misc]
            for idx, member in enumerate(_array(value, field_path)):
                member_path = child_path(field_path, idx)
                assign = lambda target, _add=add_fn, _owner=result: _add(_owner, target)  # noqa: E731
                if isinstance(member, dict):
                    imm = _read_immutable(member, model_type, member_path, registry, references, ids, pending)
                    pending.append(_PendingReference(path=member_path, expected_type=model_type, assign=assign, value=imm))
                else:
                    _require_references(references, field_path)
                    pending.append(
                        _PendingReference(
                            path=member_path,
                            expected_type=model_type,
                            assign=assign,
                            ref_id=_read_id(member, member_path),
                        )
                    )
        elif kind == "scalar":
            prop.set(result, _read_value(value, _spec_of(prop), field_path))  # type: ignore[misc]
        elif kind == "containment":
            prop.set(  # type: ignore[misc]
                result,
                None
                if value is None
                else _decode(value, prop.model_type(), field_path, registry, references, ids, pending),  # type: ignore[misc]
            )
        elif kind in ("containmentList", "containmentSet"):
            model_type = prop.model_type()  # type: ignore[misc]
            add_fn = prop.add  # type: ignore[misc]
            for idx, member in enumerate(_array(value, field_path)):
                member_path = child_path(field_path, idx)
                child = _decode(member, model_type, member_path, registry, references, ids, pending)
                if prop.keyed_by_reference:
                    assign = lambda target, _add=add_fn, _owner=result: _add(_owner, target)  # noqa: E731
                    pending.append(
                        _PendingReference(
                            path=member_path, expected_type=model_type, assign=assign, value=child, attach=True
                        )
                    )
                else:
                    add_fn(result, child)  # type: ignore[misc]
        elif kind == "reference":
            model_type = prop.model_type()  # type: ignore[misc]
            set_fn = prop.set  # type: ignore[misc]
            if value is None:
                set_fn(result, None)  # type: ignore[misc]
            elif isinstance(value, dict):
                set_fn(result, _read_immutable(value, model_type, field_path, registry, references, ids, pending))  # type: ignore[misc]
            else:
                _require_references(references, field_path)
                assign = lambda target, _set=set_fn, _owner=result: _set(_owner, target)  # noqa: E731
                pending.append(
                    _PendingReference(
                        path=field_path,
                        expected_type=model_type,
                        assign=assign,
                        ref_id=_read_id(value, field_path),
                    )
                )
        elif kind == "referenceSet":
            seen_ids: set[str] = set()
            model_type = prop.model_type()  # type: ignore[misc]
            add_fn = prop.add  # type: ignore[misc]
            for idx, member in enumerate(_array(value, field_path)):
                member_path = child_path(field_path, idx)
                assign = lambda target, _add=add_fn, _owner=result: _add(_owner, target)  # noqa: E731
                if isinstance(member, dict):
                    if ID_FIELD in member:
                        rid = _read_id(member[ID_FIELD], child_path(member_path, ID_FIELD))
                        if rid in seen_ids:
                            raise _invalid(member_path, f"Duplicate reference identity '{rid}'")
                        seen_ids.add(rid)
                    imm = _read_immutable(member, model_type, member_path, registry, references, ids, pending)
                    pending.append(_PendingReference(path=member_path, expected_type=model_type, assign=assign, value=imm))
                else:
                    _require_references(references, field_path)
                    rid = _read_id(member, member_path)
                    if rid in seen_ids:
                        raise _invalid(member_path, f"Duplicate reference identity '{rid}'")
                    seen_ids.add(rid)
                    pending.append(
                        _PendingReference(path=member_path, expected_type=model_type, assign=assign, ref_id=rid)
                    )

    if references:
        if snap_type.id_property is not None:
            raw_id = snap_type.id_property.get(result)
            if raw_id is not None:
                declared_id = str(raw_id)
                if len(declared_id) == 0:
                    raise _invalid(child_path(path, snap_type.id_property.wire_name), "An @Id property cannot be empty")
                if explicit_id is not None and explicit_id != declared_id:
                    raise _invalid(path, f"Conflicting {ID_FIELD} '{explicit_id}' and @Id '{declared_id}'")
                if declared_id in ids:
                    raise _invalid(path, f"Duplicate @Id '{declared_id}'")
                ids[declared_id] = result
            elif explicit_id is not None:
                if explicit_id in ids:
                    raise _invalid(path, f"Duplicate {ID_FIELD} '{explicit_id}'")
                ids[explicit_id] = result
        elif explicit_id is not None:
            if explicit_id in ids:
                raise _invalid(path, f"Duplicate {ID_FIELD} '{explicit_id}'")
            ids[explicit_id] = result

    return result


def _decode_immutable(
    node: dict[str, JsonValue],
    snap_type: SnapshotType,
    path: str,
    registry: SnapshotRegistry,
    references: bool,
    ids: _DocumentIds,
    pending: list[_PendingReference],
) -> object:
    rid = _read_id(node[ID_FIELD], child_path(path, ID_FIELD)) if ID_FIELD in node else None
    if rid is not None:
        if ids.origins.get(rid) is node:
            if rid not in ids:
                raise _invalid(path, "Cyclic immutable definition")
            return ids[rid]
        if rid in ids or rid in ids.origins:
            raise _invalid(path, f"Duplicate {ID_FIELD} '{rid}'")
        ids.origins[rid] = node
    if snap_type.create_with is None:
        raise _invalid(path, f"No factory for the immutable type '{snap_type.wire_name}'")
    values: dict[str, Any] = {}
    for prop in snap_type.properties:
        key_name = prop.member_name or prop.name or prop.wire_name
        if isinstance(node, _NativeRecord) and prop.wire_name in node.scalars:
            values[key_name] = node.scalars[prop.wire_name]
            continue
        if prop.wire_name not in node:
            continue
        value = node[prop.wire_name]
        field_path = child_path(path, prop.wire_name)
        kind = prop.kind
        if kind == "scalar":
            values[key_name] = _read_value(value, _spec_of(prop), field_path)
        elif kind == "scalarList":
            spec = _spec_of(prop)
            values[key_name] = [
                _read_value(item, spec, child_path(field_path, idx))
                for idx, item in enumerate(_array(value, field_path))
            ]
        elif kind == "scalarSet":
            values[key_name] = _read_set(value, _spec_of(prop), field_path)
        elif kind == "scalarMap":
            values[key_name] = _read_map(value, prop, field_path)
        elif kind == "reference":
            values[key_name] = (
                None
                if value is None
                else _read_immutable(value, prop.model_type(), field_path, registry, references, ids, pending)  # type: ignore[misc]
            )
        elif kind in ("referenceList", "referenceSet"):
            model_type = prop.model_type()  # type: ignore[misc]
            values[key_name] = [
                _read_immutable(item, model_type, child_path(field_path, idx), registry, references, ids, pending)
                for idx, item in enumerate(_array(value, field_path))
            ]
        else:
            raise _invalid(field_path, "An immutable value cannot hold containment")

    result = snap_type.create_with(values)
    if _native_type(result, path) is not snap_type.runtime_type:
        raise _invalid(path, f"Factory for '{snap_type.wire_name}' did not create the registered concrete type")
    if rid is not None:
        ids[rid] = result
    return result


def _read_immutable(
    node: JsonValue,
    expected_type: type,
    path: str,
    registry: SnapshotRegistry,
    references: bool,
    ids: _DocumentIds,
    pending: list[_PendingReference],
) -> object:
    if references and isinstance(node, str):
        rid = _read_id(node, path)
        if rid not in ids:
            definition = ids.definition(rid, registry)
            if definition is None:
                raise _invalid(path, f"Unresolved immutable reference '{rid}'")
            _decode_immutable(*definition, registry, references, ids, pending)
        value = _require_model(ids[rid], expected_type, path)
    else:
        value = _decode(node, expected_type, path, registry, references, ids, pending)
    if not _is_immutable(value, registry, path):
        raise _invalid(path, "Expected a reference id or an immutable value")
    return value


def _is_immutable(value: object, registry: SnapshotRegistry, path: str) -> bool:
    return registry.type_for_class(_native_type(value, path), path).immutable


def _resolve_reference(reference: _PendingReference, ids: dict[str, object]) -> object:
    if reference.value is not None:
        return reference.value
    target = ids.get(reference.ref_id)  # type: ignore[arg-type]
    if target is None:
        raise _invalid(reference.path, f"Unresolved reference '{reference.ref_id}'")
    if not is_instance(target, reference.expected_type):
        raise _invalid(
            reference.path,
            f"Wrong target type for reference '{reference.ref_id}'. Expected '{reference.expected_type.__name__}'",
        )
    return target


def _array(value: JsonValue, path: str) -> list[JsonValue]:
    if not isinstance(value, list):
        raise _invalid(path, "Expected an array of model relationships")
    return value


def _read_set(value: JsonValue, spec: _ScalarSpec, path: str) -> list[Any]:
    members: list[Any] = []
    elem_spec = _ScalarSpec(
        scalar_type=spec.scalar_type, nullable=False, literals=spec.literals, codec=spec.codec
    )
    for idx, item in enumerate(_array(value, path)):
        item_path = child_path(path, idx)
        member = _read_scalar(item, elem_spec, item_path)
        if any(same_value(other, member) for other in members):
            raise _invalid(item_path, "Duplicate value in scalar set")
        members.append(member)
    return members


def _read_map(value: JsonValue, prop: SnapshotProperty, path: str) -> list[tuple[Any, Any]]:
    key_spec = _ScalarSpec(scalar_type=prop.key_type, nullable=False)  # type: ignore[arg-type]
    val_spec = _ScalarSpec(scalar_type=prop.scalar_type, nullable=True)  # type: ignore[arg-type]
    entries: list[tuple[Any, Any]] = []
    if prop.key_type == "string":
        if not isinstance(value, dict):
            raise _invalid(path, "Expected a JSON object for a map with string keys")
        for k, entry in value.items():
            entries.append((k, _read_scalar(entry, val_spec, child_path(path, k))))
        return entries
    for idx, item in enumerate(_array(value, path)):
        entry_path = child_path(path, idx)
        if not isinstance(item, dict) or len(item) != 2 or "key" not in item or "value" not in item:
            raise _invalid(entry_path, "Expected a map entry with a key and a value")
        k = _read_scalar(item["key"], key_spec, child_path(entry_path, "key"))
        if any(same_value(other_k, k) for other_k, _ in entries):
            raise _invalid(child_path(entry_path, "key"), "Duplicate map key")
        entries.append((k, _read_scalar(item["value"], val_spec, child_path(entry_path, "value"))))
    return entries


def _read_id(value: JsonValue, path: str) -> str:
    if isinstance(value, str) and len(value) > 0:
        return value
    if isinstance(value, JsonNumber) and _INT_TOKEN.match(value.text) is not None:
        return "0" if value.text == "-0" else value.text
    raise _invalid(path, "Expected a non-empty string or integer VMF ID")


def _spec_of(prop: SnapshotProperty) -> _ScalarSpec:
    return _ScalarSpec(
        scalar_type=prop.scalar_type,  # type: ignore[arg-type]
        nullable=prop.nullable,
        literals=prop.literals,
        codec=prop.codec,
    )


def _read_value(value: JsonValue, spec: _ScalarSpec, path: str) -> Any:
    if value is None and _allows_null(spec):
        return None
    if spec.scalar_type == "object":
        return from_wire(value, path)
    if spec.scalar_type == "external":
        codec = spec.codec()  # type: ignore[misc]
        data = from_wire(value, path)
        read_fn = codec["read"] if isinstance(codec, dict) else codec.read
        try:
            return read_fn(data)
        except Exception as err:
            raise _invalid(path, f"Could not read the external value ({err})") from err
    return _read_scalar(value, spec, path)


def _read_scalar(value: JsonValue, spec: _ScalarSpec, path: str) -> Any:
    if value is None and _allows_null(spec):
        return None
    st = spec.scalar_type
    if st in _INTEGRAL_RANGES and isinstance(value, JsonNumber) and _INT_TOKEN.match(value.text) is not None:
        return _require_scalar(int(value.text), spec, path)
    if st in ("float32", "float64") and isinstance(value, JsonNumber):
        return _require_scalar(float(value.text), spec, path)
    return _require_scalar(value, spec, path)


def _write_scalar(value: Any, spec: _ScalarSpec, path: str) -> Any:
    if spec.scalar_type == "object":
        return to_wire(value, path)
    if spec.scalar_type == "external":
        codec = spec.codec()  # type: ignore[misc]
        write_fn = codec["write"] if isinstance(codec, dict) else codec.write
        try:
            data = write_fn(value)
        except Exception as err:
            raise _invalid(path, f"Could not write the external value ({err})") from err
        if data is None:
            raise _invalid(path, "An external codec must write a JSON value other than null")
        return to_wire(data, path)
    return _require_scalar(value, spec, path)


def _require_scalar(value: Any, spec: _ScalarSpec, path: str) -> Any:
    st = spec.scalar_type
    if st == "string" and isinstance(value, str):
        require_valid_text(value, path)
        if spec.literals is not None and value not in spec.literals:
            allowed = ", ".join(json.dumps(lit) for lit in spec.literals)
            raise _invalid(path, f"Expected one of {allowed}")
        return value
    if st == "uuid" and isinstance(value, str):
        try:
            return canonical_uuid(value, nullable=False)
        except TypeError as err:
            raise _invalid(path, "Expected a UUID of 8-4-4-4-12 hexadecimal digits") from err
    if st == "boolean" and type(value) is bool:
        return value
    if st in _INTEGRAL_RANGES and type(value) is not bool and isinstance(value, int):
        low, high = _INTEGRAL_RANGES[st]
        if low <= value <= high:
            return value
    if st == "float64" and type(value) is not bool and isinstance(value, (int, float)):
        num = float(value)
        if math.isfinite(num):
            return num
    if st == "float32" and type(value) is not bool and isinstance(value, (int, float)):
        num = float(value)
        if math.isfinite(num) and abs(num) <= _MAX_FLOAT32:
            return num
    if st == "char" and isinstance(value, str) and len(value) == 1 and ord(value) <= 0xFFFF:
        return value
    raise _invalid(path, f"Expected a JSON value of type '{st}'")


def _allows_null(spec: _ScalarSpec) -> bool:
    if spec.nullable is not None:
        return spec.nullable
    return spec.scalar_type == "string"


def _require_references(references: bool, path: str) -> None:
    if not references:
        raise _invalid(path, "Plain JSON cannot represent a non-owning reference")


def _require_model(value: Any, expected_type: type, path: str) -> object:
    if not is_instance(value, expected_type):
        raise _invalid(path, f"Expected an instance of '{expected_type.__name__}'")
    return value


def _native_type(value: object, path: str) -> type:
    if value is None or isinstance(value, (bool, int, float, str, bytes)):
        raise _invalid(path, "Expected a native VMF model object")
    return type(value)


def _stringify(value: Any) -> str:
    if value is None:
        return "null"
    if type(value) is bool:
        return "true" if value else "false"
    if isinstance(value, int):
        return str(value)
    if isinstance(value, float):
        return repr(value)
    if isinstance(value, str):
        return json.dumps(value, ensure_ascii=False)
    if isinstance(value, JsonNumber):
        return value.text
    if isinstance(value, _EncodedFields):
        parts = [json.dumps(k, ensure_ascii=False) + ":" + _stringify(v) for k, v in value.fields]
        return "{" + ",".join(parts) + "}"
    if isinstance(value, list):
        return "[" + ",".join(_stringify(item) for item in value) + "]"
    if isinstance(value, dict):
        parts = [json.dumps(k, ensure_ascii=False) + ":" + _stringify(v) for k, v in value.items()]
        return "{" + ",".join(parts) + "}"
    raise TypeError(f"Unsupported snapshot value of type {type(value).__name__}.")


def _invalid(path: str, message: str) -> TypeError:
    return TypeError(f"{message} at {path}.")
