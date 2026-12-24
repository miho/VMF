"""V1 JSON and Protobuf journals for mutable, ID-addressed graphs. No transport dependencies."""

from __future__ import annotations

import copy
import inspect
import json
from dataclasses import replace
from typing import Any, Callable, Generic, TypeVar

from .changes import ModelChange, _journal_boundary, _require_atomic_idle, _watch_journal
from .collections import _scalar_key
from .content import deep_copy
from .journal_protobuf import read_journal, write_journal
from .journal_values import _hex
from .model_types import is_instance
from .reflection import model_type_of
from .relationships import containment_link_of
from .snapshot_registry import SnapshotProperty, SnapshotRegistry, SnapshotType

T = TypeVar("T")
_MAX = 2**53 - 1  # sequence numbers must also round-trip through JSON in JavaScript
_KINDS = {"string": "STRING", "boolean": "BOOLEAN", "char": "CHAR", "int8": "BYTE", "int16": "SHORT",
          "int32": "INT", "int64": "LONG", "float32": "FLOAT", "float64": "DOUBLE"}
_LISTS = {"scalarList", "containmentList", "referenceList"}
_SINGLE = {"scalar", "containment", "reference"}
_SETS = {"scalarSet", "referenceSet", "containmentSet"}
_MANY = _LISTS | _SETS


class JournalConflict(ValueError):
    """The document does not apply to this checkpoint."""


def _require(ok: bool, message: str) -> None:
    if not ok:
        raise ValueError(message)


def _name(value: object) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValueError("Expected a nonempty journal name")
    value.encode("utf-8")
    return value


def _number(value: object) -> int:
    if type(value) is not int or not 0 <= value <= _MAX:
        raise ValueError("Invalid journal sequence or index")
    return value


def _unsigned(token: str) -> int:
    # V1 uses JSON numbers only for nonnegative integers. Reject -0, exponent notation and NaN.
    _require(token.isdecimal() and len(token) <= 16, "Expected unsigned integer token")
    return _number(int(token))


def _model_version(value: object) -> int:
    version = _number(value)
    _require(0 < version <= 2**31 - 1, "Invalid model version")
    return version


def _check_property(prop: SnapshotProperty) -> None:
    _require((prop.scalar_type is None or prop.scalar_type in _KINDS) and
             (prop.kind != "scalarMap" or (prop.key_type in _KINDS and not str(prop.key_type).startswith("float"))) and
             (prop.kind != "scalarSet" or not str(prop.scalar_type).startswith("float")),
             f"Unsupported journal property {prop.wire_name}")


def _section(prop: SnapshotProperty) -> str:
    if prop.kind == "scalarMap":
        return "mapProperties" if prop.key_type == "string" else "typedMapProperties"
    return "setProperties" if prop.kind == "scalarSet" else "properties"


def _check_attachment(prop: SnapshotProperty, value: object, previous: object = None) -> None:
    # Native containment setters can detach an object implicitly. A journal must record that removal.
    if prop.kind.startswith("containment") and value is not None and value is not previous:
        _require(containment_link_of(value).owner is None, "Journal child already has a container")


def _match(field: str, actual: Any, expected: Any) -> None:
    if type(actual) is not type(expected) or actual != expected:
        raise JournalConflict(f"{field} in journal {actual!r} differs from checkpoint {expected!r}")


def _object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result = dict(pairs)
    _require(len(result) == len(pairs), "Duplicate journal field")
    return result


def _fields(value: Any, names: str) -> None:
    _require(isinstance(value, dict) and value.keys() == set(names.split()), f"Expected fields {names}")


def _array(value: object) -> list[Any]:
    if not isinstance(value, list):
        raise ValueError("Expected journal array")
    return value


def _scalar(prop: SnapshotProperty, value: Any) -> dict[str, Any]:
    _require(prop.scalar_type in _KINDS, "Unsupported journal scalar")
    kind = _KINDS[str(prop.scalar_type)]
    if kind == "STRING":
        _require(isinstance(value, str) and (prop.literals is None or value in prop.literals), "Invalid string")
        value.encode("utf-8")
        text = value
    elif kind == "BOOLEAN":
        _require(type(value) is bool, "Invalid boolean")
        text = str(value).lower()
    elif kind == "CHAR":
        _require(isinstance(value, str) and len(value) == 1 and ord(value) <= 65535, "Invalid UTF-16 unit")
        text = str(ord(value))
    elif kind in ("DOUBLE", "FLOAT"):
        _require(type(value) in (float, int), "Invalid float")
        text = _hex(value, kind == "FLOAT")
    else:
        bits = int(str(prop.scalar_type)[3:])
        _require(type(value) is int and -(2**(bits-1)) <= value < 2**(bits-1), "Integer out of range")
        text = str(value)
    return {"kind": kind, "text": text}


class Journal(Generic[T]):
    """Record a synchronous edit on a private copy and replay edits against a named checkpoint."""

    def __init__(self, registry: SnapshotRegistry, model: str, version: int, checkpoint: str, *,
                 wire_names: bool = False, id_of: Callable[[object], str] | None = None):
        self.registry = registry
        self.model = _name(model)
        self.checkpoint = _name(checkpoint)
        self.version = _model_version(version)
        self.id_of = id_of
        self.types: dict[str, SnapshotType] = {}
        self.names: dict[type, str] = {}
        self.properties: dict[type, dict[str, SnapshotProperty]] = {}
        for entry in registry.types:
            cls = entry.runtime_type
            meta = model_type_of(cls)
            names = meta.annotation_values("vmf:wire:type:journal") or meta.annotation_values("vmf:wire:type")
            name = _name(names[0] if names else meta.name)
            _require(name not in self.types, "Ambiguous journal type")
            self.types[name] = entry
            self.names[cls] = name
            props: dict[str, SnapshotProperty] = {}
            for prop in entry.properties:
                key = prop.name or prop.wire_name
                field = meta.property(key)
                if wire_names and field:
                    aliases = (field.annotation_values("vmf:wire:name:journal") or
                               field.annotation_values("vmf:wire:name") or field.annotation_values("vmf:jackson:rename"))
                    if aliases:
                        key = aliases[0]
                _require(key not in props, f"Ambiguous journal property {key}")
                props[_name(key)] = prop
            self.properties[cls] = props

    def _id(self, obj: object) -> str:
        entry = self.registry.type_for_class(type(obj))
        if self.id_of is not None:
            return _name(self.id_of(obj))
        if entry.id_property is None or entry.id_property.scalar_type != "string":
            raise ValueError(f"{entry.wire_name} needs a string @Id or id_of")
        return _name(entry.id_property.get(obj))

    def _graph(self, root: T) -> dict[str, object]:
        objects: dict[str, object] = {}
        references: list[object] = []
        todo: list[object] = [root]
        while todo:
            obj = todo.pop()
            key = self._id(obj)
            _require(key not in objects, f"Duplicate object ID {key}")
            objects[key] = obj
            _require(not self.types[self.names[type(obj)]].immutable, "Immutable journal objects are unsupported")
            for prop in self.properties[type(obj)].values():
                _check_property(prop)
                if prop.model_type:
                    targets = todo if prop.kind.startswith("containment") else references
                    value = prop.get(obj)
                    if value is not None:
                        targets.extend(value if prop.kind in _MANY else [value])
        for obj in references:
            _require(objects.get(self._id(obj)) is obj, "Reference outside checkpoint")
        return objects

    def _value(self, prop: SnapshotProperty, value: Any) -> dict[str, Any]:
        if value is None:
            _require(bool(prop.nullable or prop.kind in ("reference", "containment")), "Unexpected null")
            return {"kind": "NULL", "text": None}
        if prop.model_type:
            _require(is_instance(value, prop.model_type()), "Wrong reference type")
            return {"kind": "REFERENCE", "text": self._id(value)}
        return _scalar(prop, value)

    def _decode(self, prop: SnapshotProperty, data: Any, objects: dict[str, object]) -> Any:
        _fields(data, "kind text")
        kind, text = data["kind"], data["text"]
        value: Any
        if kind == "NULL":
            value = None
        else:
            _require(isinstance(text, str), "Missing journal text")
            if prop.model_type:
                # The ID may belong to a forward declaration whose properties are still pending.
                value = objects[text]
                _require(kind == "REFERENCE" and is_instance(value, prop.model_type()), "Wrong reference type")
                return value
            elif kind in ("FLOAT", "DOUBLE"):
                value = float.fromhex(text)
            elif kind == "STRING":
                value = text
            elif kind == "BOOLEAN":
                value = text == "true"
            elif kind == "CHAR":
                value = chr(int(text))
            else:
                _require(kind in ("BYTE", "SHORT", "INT", "LONG") and len(text) <= 20, "Invalid value kind")
                value = int(text)
        _require(self._value(prop, value) == data, "Wrong kind or noncanonical value")
        return value

    def _entry(self, prop: SnapshotProperty, key: Any, item: Any) -> dict[str, Any]:
        encoded = _scalar(replace(prop, scalar_type=prop.key_type, nullable=False), key)
        value = self._value(prop, item)
        return dict(key=encoded["text"], value=value) if encoded["kind"] == "STRING" else dict(typedKey=encoded, value=value)

    def _entries(self, prop: SnapshotProperty, entries: Any, objects: dict[str, object]) -> dict[Any, Any]:
        key_prop = replace(prop, scalar_type=prop.key_type, nullable=False)
        result = {}
        for entry in _array(entries):
            string = prop.key_type == "string"
            _fields(entry, "key value" if string else "typedKey value")
            encoded = dict(kind="STRING", text=entry["key"]) if string else entry["typedKey"]
            key = self._decode(key_prop, encoded, objects)
            _require(key not in result, "Duplicate map key")
            result[key] = self._decode(prop, entry["value"], objects)
        return result

    def _definition(self, obj: object) -> dict[str, Any]:
        props: dict[str, Any] = {}
        result: dict[str, Any] = dict(id=self._id(obj), type=self.names[type(obj)], properties=props)
        for key, prop in self.properties[type(obj)].items():
            value = prop.get(obj)
            if prop.kind == "scalarMap":
                entries = [self._entry(prop, k, v) for k, v in value.items()]
                result.setdefault(_section(prop), []).append(dict(name=key, entries=entries))
                continue
            values = [self._value(prop, x) for x in (value if prop.kind in _MANY else [value])]
            if prop.kind in _SETS:
                values.sort(key=lambda member: member["text"])
            if prop.kind == "scalarSet":
                result.setdefault("setProperties", []).append(dict(name=key, values=values))
            else:
                props[key] = values
        return result

    def _state(self, root: T) -> dict[str, Any]:
        return self._definitions(self._graph(root))

    def _definitions(self, graph: dict[str, object]) -> dict[str, Any]:
        return {key: self._definition(obj) for key, obj in graph.items()}

    def root_id(self, root: T) -> str:
        """Resolve the root with the same ID binding used in journal headers."""
        return self._id(root)

    def same_state(self, left: T, right: T) -> bool:
        """Compare complete journal graphs, including IDs, ordered properties and references."""
        return self._state(left) == self._state(right)

    def copy_checkpoint(self, checkpoint: T, sequence: int) -> T:
        """Validate a replica's initial sequence, IDs, relationships and scalar values before copying it."""
        _number(sequence)
        for obj in self._graph(checkpoint).values():
            self._definition(obj)
        return deep_copy(checkpoint, self.registry)

    def record_frame(self, checkpoint: T, sequence: int, edit: Callable[[T], object]) -> str:
        """Return a verified V1 document. A no-op produces an empty transaction array."""
        return self.record_frame_with_result(checkpoint, sequence, edit)[0]

    def record_frame_with_result(self, checkpoint: T, sequence: int,
                                 edit: Callable[[T], object]) -> tuple[str, T, int]:
        """Return the document, verified replay and sequence, isolated from the edit callback."""
        data, working = self._capture(checkpoint, sequence, edit)
        text = json.dumps(data, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        replayed, end = self.replay(checkpoint, sequence, text)
        _require(self._state(working) == self._state(replayed), "Uncaptured journal edit")
        return text, replayed, end

    def record_frame_protobuf(self, checkpoint: T, sequence: int, edit: Callable[[T], object]) -> bytes:
        """Return a verified, typed journal-v1.proto message."""
        data, working = self._capture(checkpoint, sequence, edit)
        encoded = write_journal(data)
        replayed, _ = self.replay_protobuf(checkpoint, sequence, encoded)
        _require(self._state(working) == self._state(replayed), "Uncaptured journal edit")
        return encoded

    def _capture(self, checkpoint: T, sequence: int,
                 edit: Callable[[T], object]) -> tuple[dict[str, Any], T]:
        _number(sequence)
        working = deep_copy(checkpoint, self.registry)
        recorder = JournalRecorder.open(working, self, sequence)
        try:
            result = edit(working)
            if inspect.isawaitable(result):
                if inspect.iscoroutine(result):
                    result.close()
                raise TypeError("A journal edit must be synchronous")
            return recorder._finish(), working
        finally:
            recorder.close()

    def _encoder(self, known: dict[str, object], operations: list[dict[str, Any]]) -> Callable[[ModelChange], None]:
        def capture(change: ModelChange) -> None:
            # A generated @Container change is the inverse of the owning containment edit.
            field = model_type_of(change.source).property(change.property)
            if field and any(v == "container" or v.startswith("container:")
                             for v in field.annotation_values("vmf:property:containment-info")):
                return
            target = self._id(change.source)
            _require(known.get(target) is change.source, "Unknown object or changed ID")
            found = next(((k, p) for k, p in self.properties[type(change.source)].items()
                          if (p.name or p.wire_name) == change.property), None)
            if found is None:
                raise ValueError(f"Unknown changed property {change.property}")
            name, prop = found
            created: list[dict[str, Any]] = []

            def encode(value: Any) -> dict[str, Any]:
                data = self._value(prop, value)
                if data["kind"] == "REFERENCE":
                    self._introduce(value, known, created)
                return data

            old = change.values if change.kind == "remove" else change.replaced
            new = () if change.kind == "remove" else change.values
            if change.kind == "set":
                old, new = (change.old_value,), (change.new_value,)
            subject = dict(target=target, property=name)
            if prop.kind == "scalarMap":
                def entries(items: Any) -> list[dict[str, Any]]:
                    if not items:
                        return []
                    return [self._entry(prop, k, v) for k, v in zip(change.keys or (), items, strict=True)]
                kind = "MAP_EDIT" if prop.key_type == "string" else "TYPED_MAP_EDIT"
                added = entries(new)
                # Undo can insert at the old position. Portable map additions append.
                # Move the following entries as well, keeping both edits in the same frame.
                if change.is_replay and change.kind == "add" and len(added) == 1:
                    current = list(prop.get(change.source).items())
                    position = next(i for i, (key, _) in enumerate(current) if key == change.keys[0])
                    tail = [self._entry(prop, k, v) for k, v in current[position + 1:]]
                    if tail:
                        operations.append(dict(**subject, kind=kind, beforeEntries=tail, afterEntries=[]))
                        added.extend(tail)
                operations.append(dict(**subject, kind=kind, beforeEntries=entries(old), afterEntries=added))
                return
            sides = dict(before=[self._value(prop, v) for v in old or ()], after=[encode(v) for v in new or ()])
            if prop.kind == "scalarSet":
                operations.append(dict(**subject, kind="SET_EDIT", **sides))
            else:
                kind = "REF_SET_EDIT" if prop.kind in _SETS else {
                    "set": "SET", "add": "LIST_ADD", "remove": "LIST_REMOVE", "replace": "LIST_SET"}[change.kind]
                indices = [] if prop.kind in _SETS else list(change.indices or ())
                operations.append(dict(**subject, kind=kind, indices=indices, created=created, **sides))

        return capture

    def _introduce(self, obj: object, known: dict[str, object], created: list[dict[str, Any]]) -> None:
        key = self._id(obj)
        if key in known:
            _require(known[key] is obj, "Duplicate object ID")
            return
        known[key] = obj
        created.append(self._definition(obj))
        for prop in self.properties[type(obj)].values():
            if prop.model_type:
                value = prop.get(obj)
                if value is not None:
                    for child in value if prop.kind in _MANY else [value]:
                        self._introduce(child, known, created)

    def replay(self, checkpoint: T, sequence: int, text: str) -> tuple[T, int]:
        """Validate all frames on a copy. Never mutate the caller's checkpoint."""
        try:
            doc = json.loads(text, object_pairs_hook=_object, parse_int=_unsigned,
                             parse_float=_unsigned, parse_constant=_unsigned)
        except (TypeError, OverflowError, RecursionError) as exc:
            raise ValueError("Invalid journal record") from exc
        return self._replay(checkpoint, sequence, doc)

    def replay_protobuf(self, checkpoint: T, sequence: int, data: bytes) -> tuple[T, int]:
        """Apply typed journal bytes using the same binding and preconditions as JSON."""
        return self._replay(checkpoint, sequence, read_journal(data))

    def _replay(self, checkpoint: T, sequence: int, doc: Any) -> tuple[T, int]:
        try:
            _fields(doc, "format version model root base transactions")
            _require(doc["format"] == "vmf-journal" and _number(doc["version"]) == 1, "Unsupported journal")
            _fields(doc["model"], "id version")
            _fields(doc["base"], "checkpoint sequence")
            model = _name(doc["model"]["id"])
            version = _model_version(doc["model"]["version"])
            root = _name(doc["root"])
            base = _name(doc["base"]["checkpoint"])
            start = _number(doc["base"]["sequence"])
            frames = _array(doc["transactions"])
            for position, frame in enumerate(frames, start + 1):
                _fields(frame, "sequence operations")
                _require(_number(frame["sequence"]) == _number(position), "Journal sequence gap")
                _require(bool(_array(frame["operations"])), "Empty journal transaction")
            _match("model ID", model, self.model)
            _match("model version", version, self.version)
            _match("checkpoint ID", base, self.checkpoint)
            _match("base sequence", start, _number(sequence))
            # Resolving a root may call application code. Check the entire position first.
            _match("root ID", root, self._id(checkpoint))
            result = deep_copy(checkpoint, self.registry)
            objects = self._graph(result)
            for frame in frames:
                for op in frame["operations"]:
                    self._apply(objects, op)
                self._graph(result)
            return result, start + len(frames)
        except (KeyError, TypeError, IndexError, OverflowError, RecursionError) as exc:
            raise ValueError("Invalid journal record") from exc

    def _apply(self, objects: dict[str, object], op: Any) -> None:
        kind = op["kind"]
        mapping = kind in ("MAP_EDIT", "TYPED_MAP_EDIT")
        _fields(op, "kind target property " + ("beforeEntries afterEntries" if mapping else
                "before after" if kind == "SET_EDIT" else "indices before after created"))
        owner = objects[_name(op["target"])]
        prop = self.properties[type(owner)][_name(op["property"])]
        if mapping:
            _require(prop.kind == "scalarMap" and (prop.key_type == "string") == (kind == "MAP_EDIT"),
                     "Wrong map edit kind")
            previous = self._entries(prop, op["beforeEntries"], objects)
            updates = self._entries(prop, op["afterEntries"], objects)
            _require(bool(previous or updates), "Empty map edit")
            target = prop.get(owner)
            for key in previous.keys() | updates.keys():
                _match("map membership", key in target, key in previous)
                if key in previous:
                    _match("old map value", self._value(prop, previous[key]), self._value(prop, target[key]))
            for key in previous.keys() - updates.keys():
                target.remove(key)
            for key, value in updates.items():
                target.put(key, value)
            return
        if kind in ("SET_EDIT", "REF_SET_EDIT"):
            refs = kind == "REF_SET_EDIT"
            _require((prop.kind in ("referenceSet", "containmentSet") and not _array(op["indices"]))
                     if refs else prop.kind == "scalarSet", "Wrong membership edit kind")
            removed = [self._decode(prop, v, objects) for v in _array(op["before"])]
            records = _array(op["created"]) if refs else []
            incoming = _array(op["after"])
            complete = self._initialize(objects, records, incoming) if records else None
            added = [self._decode(prop, v, objects) for v in incoming]
            members = removed + added
            keys = {id(v) for v in members} if refs else {_scalar_key(v) for v in members}
            _require(bool(keys) and len(keys) == len(members) and all(v is not None for v in members),
                     "Invalid membership edit")
            target = prop.get(owner)
            if any(not target.contains(v) for v in removed) or any(target.contains(v) for v in added):
                raise JournalConflict("Membership differs at " + op["property"])
            for v in removed:
                _require(target.remove(v), "Membership removal failed")
            for v in added:
                _check_attachment(prop, v)
                _require(target.add(v), "Membership insertion failed")
            if complete:
                expected_members = tuple(target)
                complete()
                _require(len(target) == len(expected_members) and all(target.contains(v) for v in expected_members),
                         "Creation changed set membership")
            return
        indices = [_number(i) for i in _array(op["indices"])]
        _require(all(a < b for a, b in zip(indices, indices[1:])), "Unordered journal indices")
        single = kind == "SET"
        _require((single and prop.kind in _SINGLE and not indices and not prop.id_property) or
                 (kind in ("LIST_ADD", "LIST_REMOVE", "LIST_SET") and prop.kind in _LISTS and bool(indices)),
                 "Operation does not match property")
        n = 1 if single else len(indices)
        before, after = _array(op["before"]), _array(op["after"])
        _require(len(before) == (0 if kind == "LIST_ADD" else n) and
                 len(after) == (0 if kind == "LIST_REMOVE" else n), "Invalid operation arity")
        current = prop.get(owner)
        # Validate both sides of this operation before reporting an old-value conflict.
        for expected in before:
            self._decode(prop, expected, objects)
        created = _array(op["created"])
        finish = self._initialize(objects, created, after) if created else None
        values = [self._decode(prop, v, objects) for v in after]
        for i, expected in enumerate(before):
            value = current if single else current[indices[i]]
            _match("old value", expected, self._value(prop, value))
        if single:
            if not prop.set:
                raise ValueError("Unwritable property")
            _check_attachment(prop, values[0], current)
            prop.set(owner, values[0])
            _require(self._id(owner) == op["target"], "Changed object ID")
        elif kind == "LIST_SET" and n == 1:
            _check_attachment(prop, values[0], current[indices[0]])
            current.set(indices[0], values[0])
        else:
            # Vacate every replaced position on the private copy before inserting a permutation.
            if kind != "LIST_ADD":
                for index in reversed(indices):
                    current.remove_at(index)
            for index, value in zip(indices, values):
                _check_attachment(prop, value)
                current.insert(index, value)

        if finish:
            expected_value = prop.get(owner) if single else tuple(current)
            finish()
            _require(prop.get(owner) is expected_value if single else _same_members(current, expected_value),
                     "Creation changed the edited property")

    def _initialize(self, objects: dict[str, object], created: list[Any], after: list[Any]) -> Callable[[], None]:
        groups = ("mapProperties", "typedMapProperties", "setProperties")
        for entry in created:
            _fields(entry, " ".join(["id", "type", "properties", *(g for g in groups if g in entry)]))
            key = _name(entry["id"])
            _require(key not in objects, "Duplicate object ID")
            descriptor = self.types[_name(entry["type"])]
            _require(not descriptor.immutable, "Immutable journal objects are unsupported")
            objects[key] = descriptor.create()
        # Both scalar and reference keys must be populated before attaching any keyed entries.
        phases: list[list[tuple[object, SnapshotProperty, list[Any]]]] = [[], [], []]
        for entry in created:
            obj = objects[entry["id"]]
            props = self.properties[type(obj)]
            fields = entry["properties"]
            _require(isinstance(fields, dict) and fields.keys() ==
                     {k for k, p in props.items() if _section(p) == "properties"}, "Incomplete creation record")
            extra = {}
            for group in groups:
                label = "values" if group == "setProperties" else "entries"
                for record in _array(entry.get(group, [])):
                    _fields(record, "name " + label)
                    key = _name(record["name"])
                    _require(key not in extra and _section(props[key]) == group, "Invalid creation property")
                    extra[key] = record[label]
            for name, field in props.items():
                _check_property(field)
                if field.kind == "scalarMap":
                    target = field.get(obj)
                    pairs = self._entries(field, extra[name], objects)
                    target.clear()
                    for k, v in pairs.items():
                        target.put(k, v)
                    continue
                source = extra[name] if field.kind == "scalarSet" else fields[name]
                values = [self._decode(field, v, objects) for v in _array(source)]
                if field.kind in _SETS:
                    members = {_scalar_key(v) for v in values} if field.kind == "scalarSet" else {id(v) for v in values}
                    _require(len(members) == len(values) and all(v is not None for v in values), "Invalid set creation")
                phase = 0 if field.kind.startswith("scalar") else 1 if field.kind.startswith("reference") else 2
                phases[phase].append((obj, field, values))
        def apply(obj: object, field: SnapshotProperty, values: list[Any]) -> None:
            if field.kind in _LISTS:
                target = field.get(obj)
                if _same_members(target, tuple(values)):
                    return
                target.clear()
                for index, value in enumerate(values):
                    _check_attachment(field, value)
                    target.insert(index, value)
            elif field.kind in _SETS:
                target = field.get(obj)
                if len(target) == len(values) and all(target.contains(v) for v in values):
                    return
                target.clear()
                for value in values:
                    _check_attachment(field, value)
                    _require(target.add(value), "Duplicate set member")
            else:
                if field.kind not in _SINGLE or len(values) != 1 or field.set is None:
                    raise ValueError("Invalid initial value")
                _check_attachment(field, values[0])
                field.set(obj, values[0])

        opposites = []
        for writes in phases:
            for obj, field, values in writes:
                if field.opposite:
                    opposites.append((obj, field, values))
                else:
                    apply(obj, field, values)
        for entry in created:
            _require(self._id(objects[entry["id"]]) == entry["id"], "Creation ID differs")
        # No unreferenced definitions or side channels for later edits.
        unused = {entry["id"]: entry for entry in created}
        pending = list(after)
        while pending:
            item = pending.pop()
            _fields(item, "kind text")
            if item["kind"] == "REFERENCE" and item["text"] in unused:
                entry = unused.pop(item["text"])
                for members in entry["properties"].values():
                    pending.extend(members)
        _require(not unused, "Unreferenced creation record")

        def complete() -> None:
            for obj, field, values in opposites:
                apply(obj, field, values)
            # Another initializer may have overwritten an earlier reciprocal assignment.
            for obj, field, values in opposites:
                current = field.get(obj)
                if field.kind in _SETS:
                    valid = len(current) == len(values) and all(current.contains(v) for v in values)
                elif field.kind in _LISTS:
                    valid = _same_members(current, tuple(values))
                else:
                    valid = current is values[0]
                _require(valid, "Inconsistent reciprocal creation")

        return complete


def _scalar_write(op: dict[str, Any]) -> bool:
    return (op["kind"] == "SET" and not op["created"]
            and op["before"][0]["kind"] != "REFERENCE" and op["after"][0]["kind"] != "REFERENCE")


def _same_members(current: Any, previous: tuple[Any, ...]) -> bool:
    # Compare by identity, including order and repetitions. Never use model equality.
    size = 0
    for item in current:
        if size == len(previous) or item is not previous[size]:
            return False
        size += 1
    return size == len(previous)


def _scalar_check(journal: Journal[Any], left: dict[str, object],
                  right: dict[str, object]) -> Callable[[], bool] | None:
    """Reuse a verified graph only while all IDs and edges are identical.

    Check actual storage on both sides, including writes bypassing generated
    setters. Identity is sufficient only for immutable built-in scalar values.
    """
    nodes = []
    for key, source in left.items():
        copy_obj = right[key]
        cls = type(source)
        if type(copy_obj) is not cls:
            return None
        fields = []
        for prop in journal.properties[cls].values():
            if prop.kind in _SETS or prop.kind in ("scalarList", "scalarMap") or prop.literals is not None:
                return None
            x, y = prop.get(source), prop.get(copy_obj)
            if prop.kind in _LISTS:
                x, y = tuple(x), tuple(y)
            elif prop.kind == "scalar" and not (_cacheable(x) and _cacheable(y)):
                return None
            fields.append((prop, x, y))
        nodes.append((source, copy_obj, cls, fields))

    def verify() -> bool:
        for source, copy_obj, cls, fields in nodes:
            if type(source) is not cls or type(copy_obj) is not cls:
                return False
            for i, (prop, a, b) in enumerate(fields):
                x, y = prop.get(source), prop.get(copy_obj)
                if x is a and y is b:
                    continue
                if prop.kind in _LISTS:
                    if not _same_members(x, a) or not _same_members(y, b):
                        return False
                elif prop.kind != "scalar" or prop.id_property or not (_cacheable(x) and _cacheable(y)):
                    return False
                else:
                    _require(journal._value(prop, x) == journal._value(prop, y), "Uncaptured journal edit")
                    fields[i] = (prop, x, y)
        return True

    return verify


def _cacheable(value: Any) -> bool:
    return value is None or type(value) in (str, int, float, bool)


class JournalRecorder(Generic[T]):
    """Record ordinary live writes, including undo and redo, as verified V1 frames."""

    def __init__(self, live: T, journal: Journal[T], base_sequence: int = 0) -> None:
        self._live = live
        self._journal = journal
        self._shadow = journal.copy_checkpoint(live, base_sequence)
        self._known = journal._graph(live)
        # Keep detached objects addressable across frames of the same journal.
        self._objects = journal._graph(self._shadow)
        self._verify = None
        if journal.id_of is None and journal._definitions(self._known) == journal._definitions(self._objects):
            self._verify = _scalar_check(journal, self._known, self._objects)
        self._pending: list[dict[str, Any]] = []
        self._encode = journal._encoder(self._known, self._pending)
        self._frames: list[dict[str, Any]] = []
        self._base_sequence = base_sequence
        self._document = dict(format="vmf-journal", version=1, model=dict(id=journal.model, version=journal.version),
                              root=journal.root_id(live), base=dict(checkpoint=journal.checkpoint, sequence=base_sequence),
                              transactions=self._frames)
        self._busy = False
        self._failure: Exception | None = None
        self._unsubscribe: Callable[[], None] | None = _watch_journal(live, self)

    @classmethod
    def open(cls, live: T, journal: Journal[T], base_sequence: int = 0) -> JournalRecorder[T]:
        return cls(live, journal, base_sequence)

    def __enter__(self) -> JournalRecorder[T]:
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def _savepoint(self) -> Callable[[], None]:
        before, length, previous = self._known.copy(), len(self._pending), self._failure

        def restore() -> None:
            del self._pending[length:]
            self._known.clear()
            self._known.update(before)
            self._failure = previous

        return restore

    def _capture_change(self, change: ModelChange) -> None:
        if self._failure is not None:
            return
        if self._busy:
            self._failure = RuntimeError("Write during journal capture or verification.")
            return
        self._busy = True
        try:
            self._encode(change)
        except Exception as error:
            self._failure = error
        finally:
            self._busy = False

    def _publish(self, *, finish: bool = False) -> dict[str, Any] | None:
        if self._unsubscribe is None:
            raise RuntimeError("Journal recorder is closed.")
        _journal_boundary()
        if self._busy:
            raise RuntimeError("Journal is busy.")
        self._busy = True
        try:
            if self._failure is not None:
                raise self._failure
            for op in self._pending:
                self._journal._apply(self._objects, op)
            journal = self._journal
            if finish or journal.id_of is not None:
                self._verify = None
                _require(journal.same_state(self._live, self._shadow), "Uncaptured journal edit")
            elif self._verify is None or not all(map(_scalar_write, self._pending)) or not self._verify():
                # Exclude detached objects retained in the session's replay tables.
                left, right = journal._graph(self._live), journal._graph(self._shadow)
                _require(journal._definitions(left) == journal._definitions(right), "Uncaptured journal edit")
                self._verify = _scalar_check(journal, left, right)
            if self._failure is not None:
                raise self._failure
            if not self._pending:
                return None
            frame = dict(sequence=_number(self._base_sequence + len(self._frames) + 1),
                         operations=self._pending.copy())
            self._pending.clear()
            self._frames.append(frame)
            return frame
        except BaseException:
            self._busy = False
            self.close()
            raise
        finally:
            self._busy = False

    def publish_frame(self) -> dict[str, Any] | None:
        """Verify the pending group. An empty group leaves the sequence unchanged."""
        return copy.deepcopy(self._publish())

    def publish_segment(self) -> str | None:
        """Return the journal since the last segment and continue from its final model and sequence."""
        self._publish()
        if not self._frames:
            return None
        text = json.dumps(self._document, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        self._advance()
        return text

    def publish_segment_protobuf(self) -> bytes | None:
        """Publish the same segment as typed Protobuf."""
        self._publish()
        if not self._frames:
            return None
        data = write_journal(self._document)
        self._advance()
        return data

    def _advance(self) -> None:
        self._busy = True
        try:
            if any(not _scalar_write(op) for frame in self._frames for op in frame["operations"]):
                for index, root in ((self._known, self._live), (self._objects, self._shadow)):
                    reachable = self._journal._graph(root)
                    _require(all(index.get(k) is v for k, v in reachable.items()), "Uncaptured journal object")
                    for key in index.keys() - reachable.keys():
                        del index[key]
                if self._failure is not None:
                    raise self._failure
            self._base_sequence = self._frames[-1]["sequence"]
            self._document["base"]["sequence"] = self._base_sequence
            self._frames.clear()
        except BaseException:
            self._busy = False
            self.close()
            raise
        finally:
            self._busy = False

    def _finish(self) -> dict[str, Any]:
        self._publish(finish=True)
        self.close()
        return self._document

    def finish(self) -> str:
        """Publish pending writes, close, and return a V1 journal for Journal.replay."""
        return json.dumps(self._finish(), ensure_ascii=False, separators=(",", ":"), allow_nan=False)

    def finish_protobuf(self) -> bytes:
        return write_journal(self._finish())

    def close(self) -> None:
        """Discard unpublished writes without undoing them."""
        _require_atomic_idle()
        if self._busy:
            raise RuntimeError("Journal is busy.")
        if self._unsubscribe is not None:
            self._unsubscribe()
            self._unsubscribe = None
            self._verify = None
