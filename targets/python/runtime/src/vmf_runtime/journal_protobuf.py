"""Portable journal-v1.proto. The journal binding validates the decoded records during replay."""

from collections.abc import Iterator
from typing import Any

from .journal_values import _hex
from .wire_protobuf import BLOCK, VARINT, WIDE, WORD, Input, Output, require

_LIMIT = 16 * 1024 * 1024
_EDITS = ("", "SET", "LIST_ADD", "LIST_REMOVE", "LIST_SET", "MAP_EDIT", "TYPED_MAP_EDIT", "SET_EDIT", "REF_SET_EDIT")
_INTEGERS = ("BYTE", "SHORT", "INT", "LONG")


def _text(out: Output, field: int, value: str) -> None:
    out.tag(field, BLOCK)
    out.text(value)


def _values(parent: Output, field: int, values: list[dict[str, Any]]) -> None:
    for value in values:
        out = parent.child()
        kind, text = value["kind"], value["text"]
        if kind == "NULL":
            out.message(1, out.child())
        elif kind == "BOOLEAN":
            out.tag(2, VARINT)
            out.uint(int(text == "true"))
        elif kind in _INTEGERS:
            out.tag(3 + _INTEGERS.index(kind), VARINT)
            out.signed(int(text), zigzag=True)
        elif kind in ("FLOAT", "DOUBLE"):
            single = kind == "FLOAT"
            out.tag(7 if single else 8, WORD if single else WIDE)
            out.real(float.fromhex(text), 4 if single else 8)
        elif kind == "CHAR":
            out.tag(9, VARINT)
            out.uint(int(text))
        elif kind in ("STRING", "REFERENCE"):
            _text(out, 10 if kind == "STRING" else 11, text)
        else:
            raise ValueError("Unsupported portable value " + kind)
        parent.message(field, out)


def _pairs(entries: list[dict[str, Any]]) -> list[dict[str, Any]]:
    result = []
    for entry in entries:
        key = entry["typedKey"] if "typedKey" in entry else dict(kind="STRING", text=entry["key"])
        result.extend((key, entry["value"]))
    return result


def _entries(values: list[dict[str, Any]], typed: bool) -> list[dict[str, Any]]:
    require(len(values) % 2 == 0, "Incomplete map entry")
    result = []
    for i in range(0, len(values), 2):
        key, value = values[i:i + 2]
        require(typed or key["kind"] == "STRING", "Expected string key")
        result.append(dict(typedKey=key, value=value) if typed else dict(key=key["text"], value=value))
    return result


def _write_edit(frame: Output, op: dict[str, Any]) -> None:
    edit = frame.child()
    edit.tag(1, VARINT)
    edit.uint(_EDITS.index(op["kind"]))
    _text(edit, 2, op["target"])
    _text(edit, 3, op["property"])
    if op.get("indices"):
        packed = edit.child(False)
        for i in op["indices"]:
            require(i <= 0x7fffffff, "Journal index out of range")
            packed.uint(i)
        edit.message(4, packed)
    for tag, side in ((5, "before"), (6, "after")):
        _values(edit, tag, op[side] if side in op else _pairs(op[side + "Entries"]))
    for item in op.get("created", ()):
        creation = edit.child()
        _text(creation, 1, item["id"])
        _text(creation, 2, item["type"])

        def field(number: int, key: str, values: list[dict[str, Any]]) -> None:
            prop = creation.child()
            _text(prop, 1, key)
            _values(prop, 2, values)
            creation.message(number, prop)

        for key, values in item["properties"].items():
            field(3, key, values)
        for tag, section in ((4, "mapProperties"), (5, "typedMapProperties")):
            for mapping in item.get(section, ()):
                field(tag, mapping["name"], _pairs(mapping["entries"]))
        for members in item.get("setProperties", ()):
            field(6, members["name"], members["values"])
        edit.message(7, creation)
    frame.message(2, edit)


def write_journal(doc: dict[str, Any]) -> bytes:
    out = Output(_LIMIT, 8)
    out.tag(1, VARINT)
    out.uint(doc["version"])
    _text(out, 2, doc["model"]["id"])
    out.tag(3, VARINT)
    out.uint(doc["model"]["version"])
    _text(out, 4, doc["root"])
    _text(out, 5, doc["base"]["checkpoint"])
    if doc["base"]["sequence"]:
        out.tag(6, VARINT)
        out.uint(doc["base"]["sequence"])
    for frame in doc["transactions"]:
        next_frame = out.child()
        next_frame.tag(1, VARINT)
        next_frame.uint(frame["sequence"])
        for op in frame["operations"]:
            _write_edit(next_frame, op)
        out.message(7, next_frame)
    return bytes(out.data)


def _fields(src: Input, last_singular: int) -> Iterator[tuple[int, int]]:
    seen = 0
    while src:
        field, wire = src.tag()
        if field <= last_singular:
            require(not (seen & (1 << field)), "Duplicate journal field")
            seen |= 1 << field
        yield field, wire


def _number(src: Input, maximum: int = 0x7fffffff) -> int:
    value = src.uint()
    require(value <= maximum, "Journal integer out of range")
    return value


def _value(src: Input) -> dict[str, Any]:
    field, wire = src.tag()
    text: str | None
    if (field, wire) == (1, BLOCK):
        require(not src.child(), "Invalid null value")
        kind, text = "NULL", None
    elif (field, wire) == (2, VARINT):
        kind, text = "BOOLEAN", "true" if _number(src, 1) else "false"
    elif 3 <= field <= 6 and wire == VARINT:
        n = src.signed(zigzag=True)
        bound = 1 << ((8 << (field - 3)) - 1)
        require(-bound <= n < bound, "Journal integer out of range")
        kind, text = _INTEGERS[field - 3], str(n)
    elif (field, wire) == (7, WORD):
        kind, text = "FLOAT", _hex(src.real(4), True)
    elif (field, wire) == (8, WIDE):
        kind, text = "DOUBLE", _hex(src.real(8), False)
    elif (field, wire) == (9, VARINT):
        kind, text = "CHAR", str(_number(src, 65535))
    elif (field, wire) in ((10, BLOCK), (11, BLOCK)):
        kind, text = ("STRING" if field == 10 else "REFERENCE"), src.text()
    else:
        raise ValueError("Unknown journal value or incorrect wire type")
    require(not src, "Multiple alternatives in journal value")
    return dict(kind=kind, text=text)


def _creation(src: Input) -> dict[str, Any]:
    identity = name = ""
    properties: dict[str, list[dict[str, Any]]] = {}
    sections: dict[str, list[Any]] = {}
    for tag in _fields(src, 2):
        if tag == (1, BLOCK):
            identity = src.text()
        elif tag == (2, BLOCK):
            name = src.text()
        elif tag[1] == BLOCK and 3 <= tag[0] <= 6:
            prop, key = src.child(), ""
            values = []
            for part in _fields(prop, 1):
                if part == (1, BLOCK):
                    key = prop.text()
                elif part == (2, BLOCK):
                    values.append(_value(prop.child()))
                else:
                    raise ValueError("Unknown creation property field")
            require(key not in properties, "Duplicate creation property")
            if tag[0] == 3:
                properties[key] = values
            elif tag[0] == 6:
                sections.setdefault("setProperties", []).append(dict(name=key, values=values))
            else:
                section = "mapProperties" if tag[0] == 4 else "typedMapProperties"
                sections.setdefault(section, []).append(dict(name=key, entries=_entries(values, tag[0] == 5)))
        else:
            raise ValueError("Unknown creation field")
    return dict(id=identity, type=name, properties=properties, **sections)


def _edit(src: Input) -> dict[str, Any]:
    op: dict[str, Any] = dict(kind="", target="", property="", indices=[], before=[], after=[], created=[])
    for tag in _fields(src, 3):
        if tag == (1, VARINT):
            op["kind"] = _EDITS[_number(src, len(_EDITS) - 1)]
        elif tag == (2, BLOCK):
            op["target"] = src.text()
        elif tag == (3, BLOCK):
            op["property"] = src.text()
        elif tag == (4, VARINT):
            op["indices"].append(_number(src))
        elif tag == (4, BLOCK):
            packed = src.child(False)
            while packed:
                op["indices"].append(_number(packed))
        elif tag == (5, BLOCK):
            op["before"].append(_value(src.child()))
        elif tag == (6, BLOCK):
            op["after"].append(_value(src.child()))
        elif tag == (7, BLOCK):
            op["created"].append(_creation(src.child()))
        else:
            raise ValueError("Unknown journal edit field")
    if op["kind"] in ("MAP_EDIT", "TYPED_MAP_EDIT", "SET_EDIT"):
        require(not op.pop("indices") and not op.pop("created"), "Unexpected positions or creation")
        if op["kind"] != "SET_EDIT":
            for side in ("before", "after"):
                op[side + "Entries"] = _entries(op.pop(side), op["kind"] == "TYPED_MAP_EDIT")
    return op


def read_journal(data: bytes) -> dict[str, Any]:
    require(isinstance(data, bytes) and len(data) <= _LIMIT, "Expected bounded journal bytes")
    src = Input(memoryview(data), 8)
    doc: dict[str, Any] = dict(format="vmf-journal", version=0, model=dict(id="", version=0),
                               root="", base=dict(checkpoint="", sequence=0), transactions=[])
    for tag in _fields(src, 6):
        if tag == (1, VARINT):
            doc["version"] = src.uint()
        elif tag == (2, BLOCK):
            doc["model"]["id"] = src.text()
        elif tag == (3, VARINT):
            doc["model"]["version"] = _number(src)
        elif tag == (4, BLOCK):
            doc["root"] = src.text()
        elif tag == (5, BLOCK):
            doc["base"]["checkpoint"] = src.text()
        elif tag == (6, VARINT):
            doc["base"]["sequence"] = src.uint()
        elif tag == (7, BLOCK):
            frame, sequence = src.child(), 0
            operations = []
            for part in _fields(frame, 1):
                if part == (1, VARINT):
                    sequence = frame.uint()
                elif part == (2, BLOCK):
                    operations.append(_edit(frame.child()))
                else:
                    raise ValueError("Unknown journal frame field")
            doc["transactions"].append(dict(sequence=sequence, operations=operations))
        else:
            raise ValueError("Unknown journal field")
    return doc
