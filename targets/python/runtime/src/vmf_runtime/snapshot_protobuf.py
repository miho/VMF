"""Direct Protobuf snapshots for generated VMF models with a committed wire lock."""

from __future__ import annotations

from dataclasses import dataclass
import math
from typing import Any, TypeVar

from .scalars import canonical_uuid
from .model_types import is_subtype
from .snapshot_json import (
    ReferenceMode, _Definition, _ImmutableValue, _NativeRecord, _capture_snapshot, _restore_snapshot,
)
from .snapshot_registry import ID_FIELD, TYPE_FIELD, SnapshotProperty, SnapshotRegistry, SnapshotType
from .wire_protobuf import BLOCK, CLEARED, ID, REF, VARINT, WIDE, Input, Output, encoding, require

T = TypeVar("T")
_DEFAULT_BYTES = 16 * 1024 * 1024


@dataclass(frozen=True)
class _Field:
    prop: SnapshotProperty
    number: int
    shape: str
    kind: str
    key: str | None
    clear: bool
    codes: dict[str, int]


def _plan(model: SnapshotType) -> dict[int, _Field]:
    fields = {}
    for prop in model.properties:
        meta = prop.protobuf
        if meta is None:
            raise ValueError(f"No locked field number for {model.wire_name}.{prop.wire_name}")
        shape, *parts = meta.signature.split("/")
        key = parts.pop(0) if shape == "map" else None
        codes = dict(meta.enum_numbers)
        if codes and prop.literals is not None:
            require(set(prop.literals) == codes.keys(), f"Enum table mismatch for {prop.wire_name}")
        fields[meta.number] = _Field(prop, meta.number, shape, parts[0], key, "clear" in parts, codes)
    return fields


def _layout(model: SnapshotType) -> str:
    if model.protobuf is None:
        raise ValueError(f"Regenerate {model.wire_name} with vmf-wire.lock")
    return model.protobuf.signature


def _external(prop: SnapshotProperty, action: str, value: Any) -> Any:
    if prop.codec is None:
        raise ValueError(f"Missing external codec for {prop.wire_name}")
    codec = prop.codec()
    result = (codec[action] if isinstance(codec, dict) else getattr(codec, action))(value)
    require(result is not None, f"Null external value for {prop.wire_name}")
    return result


def _write_tree(out: Output, value: Any) -> None:
    if value is None:
        return
    if isinstance(value, bool):
        out.tag(1, VARINT)
        out.uint(int(value))
    elif isinstance(value, int):
        out.tag(2, VARINT)
        out.signed(value, True)
    elif isinstance(value, float):
        out.tag(3, WIDE)
        out.real(value, 8)
    elif isinstance(value, str):
        out.tag(4, BLOCK)
        out.text(value)
    elif isinstance(value, list):
        items = out.child()
        for item in value:
            child = items.child()
            _write_tree(child, item)
            items.message(1, child)
        out.message(5, items)
    elif isinstance(value, dict):
        entries = out.child()
        for key, item in value.items():
            entry = entries.child()
            entry.tag(1, BLOCK)
            entry.text(key)
            child = entry.child()
            _write_tree(child, item)
            entry.message(2, child)
            entries.message(1, entry)
        out.message(6, entries)
    else:
        raise ValueError("Expected a vmf.Value scalar, list or string-keyed dictionary")


def _read_tree(src: Input) -> Any:
    if not src:
        return None
    tag = src.tag()
    result: Any
    if tag == (1, VARINT):
        result = bool(src.uint())
    elif tag == (2, VARINT):
        result = src.signed(True)
    elif tag == (3, WIDE):
        result = src.real(8)
    elif tag == (4, BLOCK):
        result = src.text()
    elif tag in ((5, BLOCK), (6, BLOCK)):
        sequence = src.child()
        result = [] if tag[0] == 5 else {}
        while sequence:
            number, wire = sequence.tag()
            if number != 1:
                sequence.skip(wire)
                continue
            require(wire == BLOCK, "Invalid vmf.Value item")
            child = sequence.child()
            if tag[0] == 5:
                result.append(_read_tree(child))
                continue
            key, value, present = None, None, False
            while child:
                part, kind = child.tag()
                if part == 1 and kind == BLOCK and key is None:
                    key = child.text()
                elif part == 2 and kind == BLOCK and not present:
                    value = _read_tree(child.child())
                    present = True
                else:
                    require(part > 2, "Invalid vmf.Value map entry")
                    child.skip(kind)
            require(key is not None and key not in result, "Missing or duplicate map key")
            result[key] = value
    else:
        raise ValueError("Invalid vmf.Value alternative")
    require(not src, "Multiple vmf.Value alternatives")
    return result


def _bounded(value: int, kind: str) -> int:
    bits = {"int8": 8, "int16": 16, "int32": 32, "int64": 64}[kind]
    require(type(value) is int and -(1 << (bits - 1)) <= value < 1 << (bits - 1), f"Invalid {kind}")
    return value


class _Codec:
    def __init__(self, registry: SnapshotRegistry, references: ReferenceMode, size: int, depth: int) -> None:
        require(references in ("ids", "reject", "omit"), "Invalid Protobuf reference mode")
        require(type(size) is int and size > 0 and type(depth) is int and 1 <= depth <= 256,
                "Expected positive size and depth in 1..256")
        self.registry = registry
        self.mode = references
        self.plans: dict[str, dict[int, _Field]] = {}

    def fields(self, model: SnapshotType) -> dict[int, _Field]:
        if model.wire_name not in self.plans:
            self.plans[model.wire_name] = _plan(model)
        return self.plans[model.wire_name]

    def variant(self, declared: type) -> bool:
        model = next((t for t in self.registry.types if t.runtime_type is declared), None)
        if model is not None:
            return _layout(model).startswith("variant")
        require(any(is_subtype(t.runtime_type, declared) for t in self.registry.types),
                f"Unregistered root type {declared}")
        return True


class _Writer(_Codec):
    def write(self, root: object, declared: type, size: int, depth: int) -> bytes:
        self.emitted: set[str] = set()
        definition, self.ids, self.synthetic, _ = _capture_snapshot(
            root, declared, self.registry, self.mode == "ids", self.mode == "omit", depth
        )
        output = Output(size, depth)
        self.model(output, definition, self.variant(declared))
        return bytes(output.data)

    def model(self, out: Output, node: _Definition, variant: bool) -> None:
        layout = _layout(node.type)
        if variant:
            child = out.child()
            self.model(child, node, False)
            assert node.type.protobuf is not None
            out.message(node.type.protobuf.number, child)
            return
        if node.type.immutable and node.instance in self.synthetic:
            identity = self.ids[node.instance]
            if identity in self.emitted:
                out.tag(REF, BLOCK)
                out.text(identity)
                return
            self.emitted.add(identity)

        relationships = {name: data for name, _, data in node.fields}
        values = {}
        clears = out.child(False)
        plan = self.fields(node.type)
        for tag in sorted(plan):
            field = plan[tag]
            prop = field.prop
            if prop.scalar_type is not None:
                value = prop.get(node.instance)
            elif prop.wire_name in relationships:
                value = relationships[prop.wire_name]
            else:
                continue
            if value is None or (field.shape != "single" and not len(value)):
                if field.clear:
                    clears.uint(tag)
                continue
            values[tag] = value

        for tag in sorted([*values, ID, CLEARED]):
            if tag == ID:
                if node.instance in self.synthetic:
                    require(layout.endswith("/synthetic"), "No synthetic ID slot")
                    out.tag(ID, BLOCK)
                    out.text(self.ids.get(node.instance))
            elif tag == CLEARED:
                if clears.data:
                    out.message(CLEARED, clears)
            else:
                self.field(out, plan[tag], values[tag])

    def field(self, out: Output, field: _Field, value: Any) -> None:
        tag, kind = field.number, field.kind
        if field.key is not None:
            for key, item in value.items():
                entry = out.child()
                self.element(entry, 1, field, field.key, key)
                if item is not None:
                    self.element(entry, 2, field, kind, item)
                out.message(tag, entry)
        elif field.shape == "single":
            self.element(out, tag, field, kind, value)
        else:
            pack = field.shape != "nullable" and encoding(kind) != BLOCK
            dest = out.child(False) if pack else out
            for item in value:
                if field.shape == "nullable":
                    wrapper = out.child()
                    if item is not None:
                        self.element(wrapper, 1, field, kind, item)
                    out.message(tag, wrapper)
                else:
                    require(item is not None or kind == "value", f"Null element in {field.prop.wire_name}")
                    self.element(dest, 0 if pack else tag, field, kind, item)
            if pack:
                out.message(tag, dest)

    def element(self, out: Output, tag: int, field: _Field, kind: str, value: Any) -> None:
        if kind.startswith(("msg:", "var:")):
            child = out.child()
            self.model(child, value.definition if isinstance(value, _ImmutableValue) else value, kind.startswith("var:"))
            out.message(tag, child)
            return
        if kind == "value" or kind.startswith("external:"):
            child = out.child()
            _write_tree(child, value if kind == "value" else _external(field.prop, "write", value))
            out.message(tag, child)
            return
        if tag:
            out.tag(tag, encoding(kind))
        if kind == "boolean":
            require(isinstance(value, bool), "Expected boolean")
            out.uint(int(value))
        elif kind == "char":
            require(isinstance(value, str) and len(value) == 1 and ord(value) <= 65535, "Expected char")
            out.uint(ord(value))
        elif kind in ("int8", "int16", "int32", "int64"):
            out.signed(_bounded(value, kind), kind in ("int8", "int16"))
        elif kind in ("float32", "float64"):
            require(type(value) in (float, int), "Expected float")
            out.real(value, 4 if kind == "float32" else 8)
        elif kind.startswith("enum:"):
            require(value in field.codes, f"Unknown enum value {value}")
            out.uint(field.codes[value])
        elif kind.startswith("ref:"):
            out.text(self.ids.get(value))
        elif kind == "uuid":
            out.text(canonical_uuid(value, nullable=False))
        elif kind == "string":
            out.text(value)
        else:
            raise ValueError(f"Unsupported Protobuf kind {kind}")


class _Reader(_Codec):
    def read(self, src: Input, declared: type[T]) -> T:
        self.definitions: dict[str, SnapshotType] = {}
        self.aliases: list[tuple[str, SnapshotType]] = []
        root = self.model(src, declared, self.variant(declared))
        if not isinstance(root, _NativeRecord):
            raise ValueError("A root cannot be an alias")
        for identity, expected in self.aliases:
            require(self.definitions.get(identity) is expected, "Unresolved or mistyped immutable alias")
        return _restore_snapshot(root, declared, self.registry, True)

    def model(self, src: Input, declared: type, variant: bool) -> _NativeRecord | str:
        if variant:
            tag, wire = src.tag()
            require(wire == BLOCK, "Invalid variant")
            child = src.child()
            require(not src, "Multiple variant alternatives")
            matches = [t for t in self.registry.types if t.protobuf and t.protobuf.number == tag
                       and is_subtype(t.runtime_type, declared)]
            require(len(matches) == 1, f"Unknown or ambiguous variant {tag}")
            model = matches[0]
            src = child
        else:
            model = self.registry.type_for_class(declared)
        layout = _layout(model)
        plan = self.fields(model)
        node = _NativeRecord()
        node[TYPE_FIELD] = model.wire_name
        values: dict[int, Any] = {}
        clears: set[int] = set()
        while src:
            first = src.pos == 0
            tag, wire = src.tag()
            if tag == REF and model.immutable:
                require(first and wire == BLOCK, "Invalid immutable alias")
                alias = src.text()
                require(bool(alias) and not src, "An immutable alias must be the only field")
                self.aliases.append((alias, model))
                return alias
            if tag == ID and layout.endswith("/synthetic"):
                require(wire == BLOCK and ID_FIELD not in node, "Invalid synthetic ID")
                identity = src.text()
                require(bool(identity) and identity not in self.definitions, "Duplicate or empty synthetic ID")
                node[ID_FIELD] = identity
                self.definitions[identity] = model
            elif tag == CLEARED:
                require(wire in (VARINT, BLOCK), "Invalid clear encoding")
                packed = src if wire == VARINT else src.child(False)
                while packed:
                    number = packed.uint()
                    require(1 <= number <= 536870911, "Invalid clear number")
                    clears.add(number)
                    if wire == VARINT:
                        break
            elif tag not in plan:
                src.skip(wire)
            else:
                field = plan[tag]
                if field.shape == "single":
                    require(tag not in values, f"Duplicate field {tag}")
                    values[tag] = self.element(src, wire, field, field.kind)
                elif field.key is not None:
                    require(wire == BLOCK, "Invalid map entry")
                    self.entry(src.child(), values.setdefault(tag, {}), field)
                else:
                    self.items(src, wire, values.setdefault(tag, []), field)

        for tag, field in plan.items():
            present = tag in values
            require(not (present and tag in clears), f"Field {tag} both present and cleared")
            if field.kind.startswith("ref:") and self.mode != "ids":
                require(not present or self.mode == "omit", "Reference in snapshot")
                continue
            if not present and not (tag in clears and field.clear):
                continue
            value = values.get(tag)
            if field.key is not None:
                value = list(value.items()) if present else []
            elif field.shape != "single":
                value = value if present else []
                if field.shape in ("set", "ordered") and field.prop.scalar_type is not None:
                    seen = set()
                    for item in value:
                        key = _scalar_key(item)
                        require(item is not None and key not in seen, "Duplicate or null set member")
                        seen.add(key)
            target = node.scalars if field.prop.scalar_type is not None else node
            target[field.prop.wire_name] = value
        return node

    def entry(self, src: Input, entries: dict[Any, Any], field: _Field) -> None:
        key, value, present = None, None, False
        while src:
            part, wire = src.tag()
            if part == 1 and key is None:
                assert field.key is not None
                key = self.element(src, wire, field, field.key)
            elif part == 2 and not present:
                value = self.element(src, wire, field, field.kind)
                present = True
            else:
                require(part > 2, "Duplicate map entry field")
                src.skip(wire)
        require(key is not None and key not in entries, "Missing or duplicate map key")
        entries[key] = value

    def items(self, src: Input, wire: int, items: list[Any], field: _Field) -> None:
        kind = field.kind
        if field.shape == "nullable":
            require(wire == BLOCK, "Invalid nullable wrapper")
            child = src.child()
            value, present = None, False
            while child:
                part, inner = child.tag()
                if part != 1:
                    child.skip(inner)
                else:
                    require(not present, "Duplicate wrapped value")
                    value = self.element(child, inner, field, kind)
                    present = True
            items.append(value)
        elif wire == BLOCK and encoding(kind) != BLOCK:
            packed = src.child(False)
            while packed:
                items.append(self.element(packed, encoding(kind), field, kind))
        else:
            items.append(self.element(src, wire, field, kind))

    def element(self, src: Input, wire: int, field: _Field, kind: str) -> Any:
        require(wire == encoding(kind), f"Wrong wire type for {field.prop.wire_name}")
        if kind == "boolean":
            return bool(src.uint())
        if kind == "char":
            code = src.uint()
            require(code <= 65535, "Invalid char")
            return chr(code)
        if kind in ("int8", "int16", "int32", "int64"):
            return _bounded(src.signed(kind in ("int8", "int16")), kind)
        if kind in ("float32", "float64"):
            return src.real(4 if kind == "float32" else 8)
        if kind == "uuid":
            return canonical_uuid(src.text(), nullable=False)
        if kind == "string" or kind.startswith("ref:"):
            return src.text()
        if kind.startswith("enum:"):
            number = src.uint()
            for name, code in field.codes.items():
                if number == code:
                    return name
            raise ValueError(f"Unknown enum value {number}")
        if kind == "value":
            return _read_tree(src.child())
        if kind.startswith("external:"):
            return _external(field.prop, "read", _read_tree(src.child()))
        if kind.startswith(("msg:", "var:")) and field.prop.model_type is not None:
            return self.model(src.child(), field.prop.model_type(), kind.startswith("var:"))
        raise ValueError(f"Unsupported Protobuf kind {kind}")


def _scalar_key(value: Any) -> Any:
    if isinstance(value, float):
        if math.isnan(value):
            return ("NaN",)
        if value == 0:
            return ("zero", math.copysign(1, value))
    return value


class SnapshotProtobuf:
    """One message per self-contained VMF graph. Both peers must agree on the declared type."""

    @staticmethod
    def write(root: object, registry: SnapshotRegistry, *, declared_type: type | None = None,
              references: ReferenceMode = "ids", max_bytes: int = _DEFAULT_BYTES, max_depth: int = 100) -> bytes:
        """Encode a root, optionally through its declared base type."""
        writer = _Writer(registry, references, max_bytes, max_depth)
        return writer.write(root, declared_type or type(root), max_bytes, max_depth)

    @staticmethod
    def read(data: bytes | bytearray | memoryview, root_type: type[T], registry: SnapshotRegistry, *,
             references: ReferenceMode = "ids", max_bytes: int = _DEFAULT_BYTES, max_depth: int = 100) -> T:
        """Decode a bounded snapshot using generated factories and resolve its internal references."""
        reader = _Reader(registry, references, max_bytes, max_depth)
        raw = memoryview(data).cast("B")
        require(len(raw) <= max_bytes, "Protobuf size limit exceeded")
        return reader.read(Input(raw, max_depth), root_type)
