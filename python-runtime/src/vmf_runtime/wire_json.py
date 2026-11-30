"""Strict RFC 8259 JSON parser preserving exact numeric tokens and rejecting duplicate fields."""

from __future__ import annotations

import json
import re
from typing import AbstractSet, Any


class JsonNumber:
    """Keeps numeric tokens lossless until the model supplies their declared type."""

    __slots__ = ("text",)

    def __init__(self, text: str) -> None:
        self.text = text

    def __repr__(self) -> str:
        return f"JsonNumber({self.text!r})"


JsonValue = None | bool | str | JsonNumber | list["JsonValue"] | dict[str, "JsonValue"]

_TOKEN = re.compile(
    r'[\t\n\r ]*("(?:[^"\\\x00-\x1F]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"'
    r"|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"
    r"|true|false|null|[{}\[\],:])"
)
_SPACE_ONLY = re.compile(r"[\t\n\r ]*\Z")
_NUM_START = re.compile(r"^-?[0-9]")


def parse_json(text: str, reserved_fields: AbstractSet[str] | None = None) -> JsonValue:
    if not isinstance(text, str):
        raise TypeError("Expected a JSON string.")
    offset = 0
    length = len(text)

    def next_token() -> str | None:
        nonlocal offset
        match = _TOKEN.match(text, offset)
        if match is not None:
            offset = match.end()
            return match.group(1)
        if _SPACE_ONLY.match(text, offset) is not None:
            offset = length
            return None
        raise ValueError(f"Invalid JSON token at offset {offset}.")

    current = next_token()

    def take(expected: str | None = None) -> str:
        nonlocal current
        val = current
        if val is None or (expected is not None and val != expected):
            raise ValueError(f"Expected {expected or 'a JSON token'} at offset {offset}.")
        current = next_token()
        return val

    def string_value(raw: str, path: str) -> str:
        if not raw.startswith('"'):
            raise ValueError(f"Expected a JSON string at {path}.")
        decoded: str = json.loads(raw)
        require_valid_text(decoded, path)
        return decoded

    def read_value(path: str, depth: int) -> JsonValue:
        if depth > 1000:
            raise ValueError(f"Snapshot JSON nesting is too deep at {path}.")
        val = take()
        if val == "{":
            fields: dict[str, JsonValue] = {}
            if current != "}":
                while True:
                    if fields:
                        take(",")
                    key = string_value(take(), path)
                    child = child_path(path, key)
                    if reserved_fields is not None and key in reserved_fields:
                        raise ValueError(f"Plain JSON does not accept VMF metadata at {child}.")
                    if key in fields:
                        raise ValueError(f"Duplicate JSON field '{key}' at {child}.")
                    take(":")
                    fields[key] = read_value(child, depth + 1)
                    if current != ",":
                        break
            take("}")
            return fields
        if val == "[":
            members: list[JsonValue] = []
            if current != "]":
                while True:
                    if members:
                        take(",")
                    members.append(read_value(child_path(path, len(members)), depth + 1))
                    if current != ",":
                        break
            take("]")
            return members
        if val == "true":
            return True
        if val == "false":
            return False
        if val == "null":
            return None
        if val.startswith('"'):
            return string_value(val, path)
        if _NUM_START.match(val) is not None:
            return JsonNumber(val)
        raise ValueError(f"Expected a JSON value at {path}.")

    result = read_value("$", 0)
    if current is not None:
        raise ValueError(f"Unexpected token after the VMF JSON document at offset {offset}.")
    return result


def child_path(path: str, field: str | int) -> str:
    return path + "/" + str(field).replace("~", "~0").replace("/", "~1")


def require_valid_text(value: str, path: str) -> None:
    """Rejects unpaired UTF-16 surrogates in strings."""
    for ch in value:
        code = ord(ch)
        if 0xD800 <= code <= 0xDFFF:
            raise ValueError(f"Invalid Unicode surrogate in string at {path}.")
