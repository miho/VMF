"""Runs the portable VMF contract scenarios against generated Python models.

Usage:
    python runner.py <scenarios-dir> <unsupported-models> <expected-failures> <results.json> [filter]
"""

from __future__ import annotations

import importlib
import json
import keyword
import math
import os
import sys
from pathlib import Path
from typing import Any

import vmf_runtime as vmf

TARGET = "python"
CAPABILITIES = frozenset(
    {
        "core",
        "views",
        "events",
        "history",
        "reflection",
        "equality-modes",
        "json",
        "validation",
        "collections",
        "externals",
        "behavior",
        "traversal",
        "protobuf",
    }
)
NOT_APPLICABLE = {
    "identity-equality": "Python's __eq__ and __hash__ follow the declared mode (N2)",
}
OPERATIONS = (
    "new",
    "set",
    "add",
    "insert",
    "remove",
    "clear",
    "check",
    "let",
    "equal",
    "notEqual",
    "nativeEqual",
    "nativeNotEqual",
    "same",
    "notSame",
    "copy",
    "readOnly",
    "instanceOf",
    "notInstanceOf",
    "listen",
    "unlisten",
    "events",
    "record",
    "recorded",
    "group", "nativeGroup", "nativeReplay", "manage", "undoAll",
    "redoAll",
    "properties",
    "methods",
    "annotations",
    "vmfAnnotation",
    "writeProto", "readProto", "protoBytes",
    "write",
    "read",
    "document",
    "calls",
    "validate",
    "put",
    "putAll",
    "removeKey",
    "find",
    "call",
    "replaceBehavior",
    "traverse",
    "visit",
    "openCursor",
    "cursorNext",
    "cursorReplace",
    "cursorInsert",
    "cursorRejectReadOnly",
)


class ScenarioFailure(Exception):
    """A scenario expectation that did not hold (as opposed to a rejected model edit)."""


def to_snake_case(name: str) -> str:
    if not name:
        return name
    out: list[str] = []
    for i, ch in enumerate(name):
        if ch.isupper():
            prev_lower_or_digit = i > 0 and (name[i - 1].islower() or name[i - 1].isdigit())
            prev_upper_next_lower = i > 0 and name[i - 1].isupper() and i + 1 < len(name) and name[i + 1].islower()
            if (prev_lower_or_digit or prev_upper_next_lower) and out and out[-1] != "_":
                out.append("_")
            out.append(ch.lower())
        else:
            out.append(ch)
    return "".join(out)


def py_member(model_name: str) -> str:
    snake = to_snake_case(model_name)
    return snake + "_" if keyword.iskeyword(snake) else snake


_modules: dict[str, Any] = {}
_hosts: dict[str, Any] = {}


def load_model(model: str) -> tuple[Any, Any]:
    if model not in _modules:
        mod = importlib.import_module(f"eu.mihosoft.vmf.portable.{model}.model")
        host: Any = None
        host_file = Path(__file__).resolve().parent / "hosts" / f"{model}.py"
        if host_file.is_file():
            host = importlib.import_module(f"hosts.{model}")
            if hasattr(host, "bindings"):
                mod.install_model_bindings(host.bindings)
        _modules[model] = mod
        _hosts[model] = host
    return _modules[model], _hosts[model]


def is_model(value: Any) -> bool:
    if value is None or isinstance(value, (bool, int, float, str, bytes)) or vmf.is_read_only_view(value):
        return False
    return vmf.find_model_type(value) is not None


def is_map(value: Any) -> bool:
    return isinstance(value, (vmf.ScalarMap, vmf.ReadOnlyMap))


def is_read_only_collection(value: Any) -> bool:
    return isinstance(value, (vmf.ReadOnlyList, vmf.ReadOnlySet, vmf.ReadOnlyMap))


def is_collection(value: Any) -> bool:
    return isinstance(
        value,
        (
            vmf.ContainmentList,
            vmf.ContainmentSet,
            vmf.ScalarList,
            vmf.ScalarSet,
            vmf.ReferenceList,
            vmf.ReferenceSet,
            vmf.ScalarMap,
            vmf.ReadOnlyList,
            vmf.ReadOnlySet,
            vmf.ReadOnlyMap,
        ),
    )


def require_editable(col: Any, path: str) -> None:
    if is_read_only_collection(col):
        raise TypeError(f"{path} is read-only")


def natively_equal(left: Any, right: Any) -> bool:
    eq = bool(left == right)
    rev = bool(right == left)
    if eq != rev:
        raise ScenarioFailure("__eq__ is not symmetric")
    if eq:
        if hash(left) != hash(right):
            raise ScenarioFailure("__eq__ is True but __hash__ disagrees")
        if len({left, right}) != 1:
            raise ScenarioFailure("__eq__ is True but set treats elements as distinct")
    else:
        if len({left, right}) != 2:
            raise ScenarioFailure("__eq__ is False but set collapsed elements")
    return eq


def same_json(actual: Any, expected: Any) -> bool:
    if expected is None or actual is None:
        return actual is None and expected is None
    if type(expected) is bool or type(actual) is bool:
        return type(expected) is bool and type(actual) is bool and actual == expected
    if isinstance(expected, (int, float)) or isinstance(actual, (int, float)):
        if not (isinstance(expected, (int, float)) and isinstance(actual, (int, float))):
            return False
        if isinstance(expected, int) and isinstance(actual, int):
            return actual == expected
        if isinstance(expected, float) and math.isnan(expected):
            return isinstance(actual, float) and math.isnan(actual)
        return float(actual) == float(expected) and (
            not (isinstance(actual, int) and isinstance(expected, float) and abs(actual) > (1 << 53))
        )
    if isinstance(expected, list):
        return isinstance(actual, list) and len(actual) == len(expected) and all(
            same_json(a, b) for a, b in zip(actual, expected)
        )
    if isinstance(expected, dict):
        if not isinstance(actual, dict) or len(actual) != len(expected):
            return False
        return all(k in actual and same_json(actual[k], v) for k, v in expected.items())
    return bool(actual == expected)


def same_scalar(actual: Any, expected: Any) -> bool:
    if expected is None:
        return actual is None
    if type(expected) is bool or type(actual) is bool:
        return type(expected) is bool and type(actual) is bool and actual == expected
    if isinstance(expected, (int, float)):
        if type(actual) is bool or not isinstance(actual, (int, float)):
            return False
        if isinstance(actual, int) and isinstance(expected, int):
            return actual == expected
        return actual == expected
    if isinstance(expected, str):
        return isinstance(actual, str) and actual == expected
    if isinstance(expected, list):
        items = list(actual) if is_collection(actual) else actual if isinstance(actual, list) else None
        return items is not None and len(items) == len(expected) and all(
            same_scalar(a, b) for a, b in zip(items, expected)
        )
    if isinstance(expected, dict):
        return isinstance(actual, dict) and same_json(actual, expected)
    return bool(actual == expected)


def same_values(actual: Any, expected: list[Any], unordered: bool) -> bool:
    if not unordered:
        return same_scalar(actual, expected)
    remaining = list(actual)
    if len(remaining) != len(expected):
        return False
    for wanted in expected:
        idx = next((i for i, item in enumerate(remaining) if same_scalar(item, wanted)), -1)
        if idx < 0:
            return False
        remaining.pop(idx)
    return True


def same_objects(actual: list[Any], expected: list[Any], unordered: bool) -> bool:
    if len(actual) != len(expected):
        return False
    if not unordered:
        return all(a is b for a, b in zip(actual, expected))
    remaining = list(expected)
    for item in actual:
        idx = next((i for i, cand in enumerate(remaining) if cand is item), -1)
        if idx < 0:
            return False
        remaining.pop(idx)
    return True


def merged_events(received: list[dict[str, Any]]) -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    for event in received:
        if result:
            last = result[-1]
            same_target = (
                last["step"] == event["step"]
                and last["source"] is event["source"]
                and last["property"] == event["property"]
                and last["kind"] == event["kind"]
            )
            if same_target and event["kind"] in ("add", "remove"):
                result[-1] = {
                    **last,
                    "elements": [*last["elements"], *event["elements"]],
                    "indices": [*last["indices"], *event["indices"]],
                    "keys": [*last["keys"], *event["keys"]],
                }
                continue
            if same_target and event["kind"] == "set" and vmf.same_stored_value(last["newValue"], event["oldValue"]):
                result[-1] = {**last, "newValue": event["newValue"]}
                continue
        result.append(event)
    return result


def parse_path(path: str) -> list[tuple[str, int | None]]:
    parts: list[tuple[str, int | None]] = []
    for part in path.split("."):
        bracket = part.find("[")
        if bracket < 0:
            parts.append((part, None))
        else:
            parts.append((part[:bracket], int(part[bracket + 1 : -1])))
    return parts


def operation_of(node: dict[str, Any]) -> str:
    for key in node:
        if key in OPERATIONS:
            return key
    raise ScenarioFailure(f"unknown step {json.dumps(node)}")


def describe(error: BaseException) -> str:
    msg = str(error) if isinstance(error, ScenarioFailure) else f"{type(error).__name__}: {error}"
    return " ".join(msg.split())


class Execution:
    def __init__(self, module: Any, host: Any = None) -> None:
        self.histories: dict[int, vmf.UndoHistory] = {}
        self.saved: dict[int, vmf.ModelEdit] = {}
        self.module = module
        self.host = host
        self.registry: vmf.SnapshotRegistry = module.ModelSnapshot.registry
        self.labels: dict[str, Any] = {}
        self.events: dict[str, list[dict[str, Any]]] = {}
        self.calls: dict[str, list[tuple[str, dict[str, Any]]]] = {}
        self.subscriptions: dict[str, Any] = {}
        self.undone: dict[str, tuple[vmf.ModelEdit, ...]] = {}
        self.documents: dict[str, str] = {}
        self.cursors: dict[str, vmf.ModelGraphCursor] = {}
        self.step = 0

    def run(self, steps: list[dict[str, Any]]) -> None:
        for node in steps:
            self.step += 1
            op = operation_of(node)
            try:
                if node.get("fails") is True:
                    self.expect_rejection(op, node)
                else:
                    self.execute(op, node)
            except ScenarioFailure as err:
                raise ScenarioFailure(f"step {self.step} ({op}): {err}") from err
            except Exception as err:
                raise ScenarioFailure(f"step {self.step} ({op}) threw {describe(err)}") from err

    def expect_rejection(self, op: str, node: dict[str, Any]) -> None:
        before = self.fingerprint()
        try:
            self.execute(op, node)
        except ScenarioFailure:
            raise
        except Exception:
            after = self.fingerprint()
            if before != after:
                raise ScenarioFailure(f"the rejected edit changed the model:\n before {before}\n after  {after}")
            return
        raise ScenarioFailure("expected the edit to be rejected, but it succeeded")

    def execute(self, op: str, node: dict[str, Any]) -> None:
        if op == "new":
            if node.get("reflect") or "typeOf" in node:
                source = self.labels[node["typeOf"]] if "typeOf" in node else getattr(self.module, node["type"])
                declaration = vmf.model_type_of(source)
                if "with" in node:
                    builder = declaration.new_builder()
                    for name, value in node["with"].items():
                        builder.with_value(name, self.convert_for(value, None))
                    self.labels[node["new"]] = builder.build()
                else:
                    self.labels[node["new"]] = declaration.new_instance()
            else:
                self.labels[node["new"]] = self.create(node["type"], node.get("with"))
        elif op == "set":
            self.do_set(node["set"], node)
        elif op == "add":
            self.do_add(node["add"], node, -1)
        elif op == "insert":
            self.do_add(node["insert"], node, node["at"])
        elif op == "remove":
            self.do_remove(node["remove"], node)
        elif op == "clear":
            col = self.resolve_collection(node["clear"])
            require_editable(col, node["clear"])
            col.clear()
        elif op == "check":
            self.do_check(node["check"], node)
        elif op == "put":
            mp, meta = self.resolve_map(node["put"])
            mp.put(
                self.convert(node.get("key"), meta.key_type if meta else None),
                self.convert(node.get("value"), meta.scalar_type if meta else None),
            )
        elif op == "putAll":
            mp, meta = self.resolve_map(node["putAll"])
            mp.put_all(self.entries(node["entries"], meta))
        elif op == "removeKey":
            mp, meta = self.resolve_map(node["removeKey"])
            mp.remove(self.convert(node.get("key"), meta.key_type if meta else None))
        elif op == "find":
            self.do_find(node["find"], node)
        elif op == "let":
            self.labels[node["let"]] = self.resolve(node["path"])
        elif op == "equal":
            self.pairs(node["equal"], self._assert_content_equal)
        elif op == "notEqual":
            self.pairs(node["notEqual"], self._assert_content_not_equal)
        elif op == "nativeEqual":
            self.pairs(node["nativeEqual"], self._assert_native_equal)
        elif op == "nativeNotEqual":
            self.pairs(node["nativeNotEqual"], self._assert_native_not_equal)
        elif op == "same":
            self.pairs(node["same"], self._assert_same)
        elif op == "notSame":
            self.pairs(node["notSame"], self._assert_not_same)
        elif op == "copy":
            self.labels[node["as"]] = self.content(self.resolve(node["copy"])).deep_copy()
        elif op == "readOnly":
            self.labels[node["as"]] = self.content(self.resolve(node["readOnly"])).as_read_only()
        elif op == "properties":
            names = [p.name for p in self.reflect(node["properties"]).properties]
            if names != node["are"]:
                raise ScenarioFailure(f"expected properties {json.dumps(node['are'])}, found {json.dumps(names)}")
        elif op == "annotations":
            self.check_annotations(node["annotations"], node["are"])
        elif op == "vmfAnnotation":
            self.check_vmf_annotation(node["vmfAnnotation"], node["key"], node)
        elif op in ("instanceOf", "notInstanceOf"):
            cls = getattr(self.module, node["type"], None)
            if not isinstance(cls, type):
                raise ScenarioFailure(f"unknown type {node['type']}")
            actual = isinstance(self.resolve(node[op]), cls)
            if actual != (op == "instanceOf"):
                raise ScenarioFailure(
                    f"expected {node[op]}{' not ' if actual else ' '}to be a {node['type']}"
                )
        elif op == "listen":
            self.do_listen(node["listen"], node["as"], node.get("scope", "recursive"), node)
        elif op == "calls":
            self.check_calls(node["calls"], node["are"])
        elif op == "unlisten":
            unsub = self.subscriptions.pop(node["unlisten"])
            unsub()
        elif op == "events":
            self.check_events(node["events"], node)
        elif op == "group":
            with self.changes(self.resolve(node[op])).edit():
                self.run(node["steps"])
        elif op == "nativeGroup":
            root = self.resolve(node[op])
            stream = self.changes(root)
            tx = vmf.ChangeRecorder.capture(root, lambda: self.run(node["steps"]))
            if not tx.changes:
                raise ScenarioFailure("expected a nonempty transaction")
            self.saved[id(stream)] = tx
        elif op in ("nativeReplay", "manage"):
            stream = self.changes(self.resolve(node[op]))
            action = node["action"]
            if action == "open":
                self.histories[id(stream)] = vmf.UndoHistory.open(self.resolve(node[op]), node.get("limit"))
                return
            command = self.saved[id(stream)] if op == "nativeReplay" else self.histories[id(stream)]
            if action == "clear":
                command.clear()
                return
            if action == "close":
                command.close()
                return
            available = command.can_undo if action == "undo" else command.can_redo
            try:
                result = command.undo() if action == "undo" else command.redo()
                if op == "nativeReplay":
                    result = "applied"
            except ValueError as error:
                if op != "nativeReplay" or str(error) != "Stale model edit.":
                    raise
                result = "stale"
            if result != node["expect"] or available != (result == "applied"):
                raise ScenarioFailure(f"{action} returned {result}, available={available}")
        elif op == "record":
            self.changes(self.resolve(node["record"])).start()
        elif op == "recorded":
            count = len(self.changes(self.resolve(node["recorded"])).history)
            if count != node["count"]:
                raise ScenarioFailure(f"expected {node['count']} recorded changes, found {count}")
        elif op == "undoAll":
            changes = self.changes(self.resolve(node["undoAll"]))
            changes.stop()
            edits = changes.history
            for edit in reversed(edits):
                edit.undo()
            self.undone[node["undoAll"]] = edits
        elif op == "redoAll":
            for edit in self.undone.pop(node["redoAll"], ()):
                edit.redo()
        elif op == "writeProto":
            root = self.resolve(node["writeProto"])
            self.documents[node["as"]] = vmf.SnapshotProtobuf.write(
                root, self.module.ModelSnapshot.registry, references=node.get("references", "ids")
            ).hex()
        elif op == "protoBytes":
            if self.documents[node["protoBytes"]] != node["hex"]:
                raise ScenarioFailure(f"Expected {node['hex']}, got {self.documents[node['protoBytes']]}")
        elif op == "readProto":
            source = node["readProto"]
            data = bytes.fromhex(self.documents.get(source, source))
            self.labels[node["as"]] = vmf.SnapshotProtobuf.read(
                data, getattr(self.module, node["type"]), self.module.ModelSnapshot.registry,
                references=node.get("references", "ids"),
            )
        elif op == "write":
            root = self.resolve(node["write"])
            snapshot = self.module.ModelSnapshot
            if node.get("plain") is True:
                refs = "omit" if node.get("references") == "omit" else "reject"
                self.documents[node["as"]] = snapshot.write_plain(root, type(root), refs)
            else:
                self.documents[node["as"]] = snapshot.write(root)
        elif op == "read":
            cls = getattr(self.module, node["type"], None)
            if not isinstance(cls, type):
                raise ScenarioFailure(f"unknown type {node['type']}")
            snapshot = self.module.ModelSnapshot
            text = self.document(node["read"])
            self.labels[node["as"]] = (
                snapshot.read_plain(text, cls) if node.get("plain") is True else snapshot.read(text, cls)
            )
        elif op == "document":
            actual = json.loads(self.document(node["document"]))
            if not same_json(actual, node["is"]):
                raise ScenarioFailure(
                    f"{node['document']}: expected {json.dumps(node['is'])}, written {json.dumps(actual)}"
                )
        elif op == "validate":
            self.check_issues(node["validate"], node["issues"])
        elif op == "methods":
            names = sorted(m.name for m in self.reflect(node["methods"]).methods)
            if names != node["are"]:
                raise ScenarioFailure(f"found methods {names}")
        elif op == "call":
            self.do_call(node["call"], node)
        elif op == "replaceBehavior":
            replacements = getattr(self.host, "replacements", None) if self.host is not None else None
            create = replacements.get(node["with"]) if isinstance(replacements, dict) else None
            if not callable(create):
                raise ScenarioFailure(f"no replacement behavior '{node['with']}'")
            self.content(self.resolve(node["replaceBehavior"])).replace_behavior(create())
        elif op == "traverse":
            self.check_traverse(node)
        elif op == "visit":
            self.check_visit(node)
        elif op == "openCursor":
            root = self.resolve(node["openCursor"])
            strategy = node.get("strategy", "uniqueNode")
            snapshot = self.module.ModelSnapshot
            self.cursors[node["as"]] = (
                snapshot.open_containment_cursor(root)
                if strategy == "containmentTree"
                else snapshot.open_graph_cursor(root, strategy)
            )
        elif op == "cursorNext":
            self.do_cursor_next(node)
        elif op == "cursorReplace":
            cursor = self.get_cursor(node["cursorReplace"])
            replacement = None if node.get("obj") is None else self.resolve(node["obj"])
            cursor.replace_current(replacement)
        elif op == "cursorInsert":
            cursor = self.get_cursor(node["cursorInsert"])
            inserted = None if node.get("obj") is None else self.resolve(node["obj"])
            cursor.insert_after_current(inserted)
        elif op == "cursorRejectReadOnly":
            root = self.resolve(node["cursorRejectReadOnly"])
            strategy = node.get("strategy", "containmentTree")
            snapshot = self.module.ModelSnapshot
            cursor = (
                snapshot.open_containment_cursor(root)
                if strategy == "containmentTree"
                else snapshot.open_graph_cursor(root, strategy)
            )
            advance = node.get("advance", 1)
            for idx in range(advance):
                if not cursor.move_next():
                    raise ScenarioFailure(f"cursor ended before step {idx + 1}")
            replacement = None if node.get("obj") is None else self.resolve(node["obj"])
            cursor.replace_current(replacement)
        else:
            raise ScenarioFailure(f"unsupported operation {op}")

    def _assert_content_equal(self, left: Any, right: Any) -> None:
        a = self.content(left)
        b = self.content(right)
        if not a.content_equals(right) or not b.content_equals(left):
            raise ScenarioFailure("expected content equality")
        if a.content_hash_code() != b.content_hash_code():
            raise ScenarioFailure("content-equal objects have different content hash codes")

    def _assert_content_not_equal(self, left: Any, right: Any) -> None:
        if self.content(left).content_equals(right) or self.content(right).content_equals(left):
            raise ScenarioFailure("expected content inequality")

    def _assert_native_equal(self, left: Any, right: Any) -> None:
        if not natively_equal(left, right):
            raise ScenarioFailure("expected native equality")

    def _assert_native_not_equal(self, left: Any, right: Any) -> None:
        if natively_equal(left, right):
            raise ScenarioFailure("expected native inequality")

    def _assert_same(self, left: Any, right: Any) -> None:
        if left is not right:
            raise ScenarioFailure("expected the same object")

    def _assert_not_same(self, left: Any, right: Any) -> None:
        if left is right:
            raise ScenarioFailure("expected different objects")

    def get_cursor(self, name: str) -> vmf.ModelGraphCursor:
        cursor = self.cursors.get(name)
        if cursor is None:
            raise ScenarioFailure(f"unknown cursor '{name}'")
        return cursor

    def check_traverse(self, node: dict[str, Any]) -> None:
        root = self.resolve(node["traverse"])
        strategy = node.get("strategy", "uniqueNode")
        require_ro = node.get("readOnly") is True
        actual = list(self.module.ModelSnapshot.traverse(root, strategy))
        expected = [self.resolve(label) for label in node["objs"]]
        if len(actual) != len(expected):
            raise ScenarioFailure(f"expected {len(expected)} traversed objects, found {len(actual)}")
        for idx, (found, want) in enumerate(zip(actual, expected)):
            if require_ro and not vmf.is_read_only_view(found) and not vmf.model_type_of(found).immutable:
                raise ScenarioFailure(f"traversed object at index {idx} is not read-only")
            if found is not want:
                raise ScenarioFailure(f"traversed object mismatch at index {idx}")

    def check_visit(self, node: dict[str, Any]) -> None:
        root = self.resolve(node["visit"])
        strategy = node.get("strategy", "uniqueNode")
        actual: list[tuple[str, Any]] = []
        self.module.ModelSnapshot.visit(
            root,
            lambda item: actual.append(("enter", item)),
            lambda item: actual.append(("exit", item)),
            strategy,
        )
        trace = node["trace"]
        if len(actual) != len(trace):
            raise ScenarioFailure(f"expected {len(trace)} visit callbacks, found {len(actual)}")
        for idx, entry in enumerate(trace):
            kind, label = entry.split(":", 1)
            wanted = self.resolve(label)
            if actual[idx][0] != kind or actual[idx][1] is not wanted:
                raise ScenarioFailure(f"visit trace mismatch at {idx}: expected {entry}, got {actual[idx][0]}")

    def do_cursor_next(self, node: dict[str, Any]) -> None:
        cursor = self.get_cursor(node["cursorNext"])
        if node.get("done") is True:
            if cursor.move_next():
                raise ScenarioFailure("expected cursor to be exhausted, but it had another element")
            return
        if not cursor.move_next():
            raise ScenarioFailure("expected cursor to yield an element, but it was exhausted")
        expected = self.resolve(node["obj"])
        if cursor.current is not expected:
            raise ScenarioFailure("cursor yielded unexpected object")
        if "canInsertAfter" in node:
            if cursor.can_insert_after != node["canInsertAfter"]:
                raise ScenarioFailure(
                    f"expected canInsertAfter={node['canInsertAfter']}, got {cursor.can_insert_after}"
                )

    def document(self, source: Any) -> str:
        if isinstance(source, str):
            if source not in self.documents:
                raise ScenarioFailure(f"unknown document '{source}'")
            return self.documents[source]
        if "text" in source:
            return source["text"]
        return json.dumps(source["json"], separators=(",", ":"), ensure_ascii=False)

    # --------------------------------------------------------------------------------------------- validation

    def check_issues(self, path: str, expected: list[dict[str, Any]]) -> None:
        model = self.resolve(path)
        if not is_model(model) or not callable(getattr(model, "validate", None)):
            raise ScenarioFailure(f"cannot validate {self.render(model)}")
        actual = [f"{issue.model_code} {issue.model_path}" for issue in model.validate()]
        wanted = [f"{issue['code']} {issue['path']}" for issue in expected]
        if actual != wanted:
            raise ScenarioFailure(f"{path}: expected issues {json.dumps(wanted)}, found {json.dumps(actual)}")

    # --------------------------------------------------------------------------------------------- events

    def changes(self, model: Any) -> vmf.ModelChanges:
        if not is_model(model) or not isinstance(getattr(model, "vmf_changes", None), vmf.ModelChanges):
            raise ScenarioFailure(f"not an observable model object: {self.render(model)}")
        return model.vmf_changes

    def observable(self, path: str) -> vmf.ModelChanges | vmf.ReadOnlyModelChanges:
        value = self.resolve(path)
        ch = getattr(value, "vmf_changes", None)
        if not isinstance(ch, (vmf.ModelChanges, vmf.ReadOnlyModelChanges)):
            raise ScenarioFailure(f"not an observable model object: {self.render(value)}")
        return ch

    def do_listen(self, path: str, name: str, scope: str, node: dict[str, Any]) -> None:
        received = self.events.setdefault(name, [])
        log = self.calls.setdefault(node["log"], []) if "log" in node else None

        def _on_change(change: vmf.ModelChange) -> None:
            event = {
                "step": self.step,
                "source": change.source,
                "property": change.property,
                "kind": change.kind,
                "oldValue": change.old_value,
                "newValue": change.new_value,
                "elements": list(change.values) if change.values is not None else [],
                "indices": list(change.indices) if change.indices is not None else [],
                "keys": list(change.keys) if change.keys is not None else [],
            }
            received.append(event)
            if log is not None:
                log.append((name, event))
            if "react" in node and self.matches(node["react"]["when"], event):
                edit = node["react"]["do"]
                self.execute(operation_of(edit), edit)

        unsub = self.observable(path).add_listener(_on_change, "local" if scope == "local" else "recursive")
        self.subscriptions[name] = unsub

    def check_calls(self, name: str, expected: list[dict[str, Any]]) -> None:
        log = self.calls.get(name, [])
        received = list(log)
        log.clear()
        rendered = "[" + ", ".join(
            f"{lst} {ev['property']} {self.render(ev['oldValue'])}->{self.render(ev['newValue'])}"
            for lst, ev in received
        ) + "]"
        ok = len(received) == len(expected) and all(
            wanted["listener"] == lst and self.matches(wanted, ev)
            for wanted, (lst, ev) in zip(expected, received)
        )
        if not ok:
            raise ScenarioFailure(f"{name}: expected {json.dumps(expected)}, received {rendered}")

    def check_events(self, name: str, node: dict[str, Any]) -> None:
        buf = self.events.get(name, [])
        received = merged_events(list(buf))
        buf.clear()
        if "ignore" in node:
            received = [
                ev for ev in received if not any(self.matches(pat, ev) for pat in node["ignore"])
            ]
        if "count" in node:
            if len(received) != node["count"]:
                raise ScenarioFailure(
                    f"{name}: expected {node['count']} events, received {self.render_events(received)}"
                )
            return
        expected = node["are"]
        if len(expected) != len(received):
            raise ScenarioFailure(
                f"{name}: expected {json.dumps(expected)}, received {self.render_events(received)}"
            )
        remaining = list(received)
        for wanted in expected:
            candidates = len(remaining) if node.get("anyOrder") is True else 1
            match = -1
            for idx in range(candidates):
                if self.matches(wanted, remaining[idx]):
                    match = idx
                    break
            if match < 0:
                raise ScenarioFailure(
                    f"{name}: expected {json.dumps(expected)}, received {self.render_events(received)}"
                )
            remaining.pop(match)

    def matches(self, wanted: dict[str, Any], event: dict[str, Any]) -> bool:
        if "on" in wanted and self.resolve(wanted["on"]) is not event["source"]:
            return False
        if "prop" in wanted and wanted["prop"] != event["property"]:
            return False
        if "kind" in wanted and wanted["kind"] != event["kind"]:
            return False
        if "old" in wanted and not same_scalar(event["oldValue"], wanted["old"]):
            return False
        if "new" in wanted and not same_scalar(event["newValue"], wanted["new"]):
            return False
        if "oldObj" in wanted and self.resolve_obj(wanted["oldObj"]) is not event["oldValue"]:
            return False
        if "newObj" in wanted and self.resolve_obj(wanted["newObj"]) is not event["newValue"]:
            return False
        if "values" in wanted and not same_scalar(event["elements"], wanted["values"]):
            return False
        if "keys" in wanted and not same_scalar(event["keys"], wanted["keys"]):
            return False
        if "objs" in wanted and not same_objects(
            event["elements"], [self.resolve_obj(lbl) for lbl in wanted["objs"]], False
        ):
            return False
        if "index" in wanted:
            return wanted["index"] == event["indices"]
        return True

    def render_events(self, events: list[dict[str, Any]]) -> str:
        parts: list[str] = []
        for ev in events:
            if ev["kind"] == "set":
                detail = f"{self.render(ev['oldValue'])}->{self.render(ev['newValue'])}"
            else:
                where = self.render(ev["keys"]) if ev["keys"] else f"[{','.join(str(i) for i in ev['indices'])}]"
                detail = f"{self.render(ev['elements'])}@{where}"
            parts.append(f"{{{self.render(ev['source'])}.{ev['property']} {ev['kind']} {detail}}}")
        return "[" + ", ".join(parts) + "]"

    # --------------------------------------------------------------------------------------------- objects

    def create(self, type_name: str, initial: dict[str, Any] | None) -> Any:
        cls = getattr(self.module, type_name, None)
        if not isinstance(cls, type):
            raise ScenarioFailure(f"unknown type {type_name}")
        registered = next((t for t in self.registry.types if t.runtime_type is cls), None)
        if registered is None:
            # Interface-only class: invoke constructor so its __new__ raises TypeError (Rule T1).
            return cls()
        kwargs: dict[str, Any] = {}
        for prop_name, value in (initial or {}).items():
            meta = next(
                (p for p in registered.properties if (p.name or p.wire_name) == prop_name),
                None,
            )
            member = meta.member_name if meta and meta.member_name else py_member(prop_name)
            if isinstance(value, dict) and "entries" in value:
                kwargs[member] = self.entries(value["entries"], meta)
            elif isinstance(value, list):
                kwargs[member] = [self.convert_for(item, meta) for item in value]
            else:
                kwargs[member] = self.convert_for(value, meta)
        return cls(**kwargs)

    def content(self, value: Any) -> Any:
        if not is_model(value) or not callable(getattr(value, "content_equals", None)):
            raise ScenarioFailure(f"not a model object: {self.render(value)}")
        return value

    def get_attr(self, owner: Any, model_prop: str) -> Any:
        if owner is None or isinstance(owner, (bool, int, float, str, bytes)):
            raise ScenarioFailure(f"not a model object: {self.render(owner)}")
        member = py_member(model_prop)
        if not hasattr(owner, member):
            raise ScenarioFailure(f"{type(owner).__name__} has no property '{model_prop}' ('{member}')")
        return getattr(owner, member)

    def property_of(self, owner: Any, model_prop: str) -> vmf.SnapshotProperty | None:
        model = vmf.unwrap_read_only(owner)
        if not is_model(model):
            return None
        snap_type = next((t for t in self.registry.types if t.runtime_type is type(model)), None)
        if snap_type is None:
            return None
        return next((p for p in snap_type.properties if (p.name or p.wire_name) == model_prop), None)

    def scalar_meta(self, owner: Any, model_prop: str) -> vmf.SnapshotProperty | None:
        meta = self.property_of(owner, model_prop)
        if meta is not None and meta.kind in ("scalar", "scalarList", "scalarSet"):
            return meta
        return None

    def resolve_map(self, path: str) -> tuple[Any, vmf.SnapshotProperty | None]:
        owner, name, _ = self.split_owner(path)
        mp = self.get_attr(owner, name)
        if not is_map(mp):
            raise ScenarioFailure(f"{path} is not a map")
        require_editable(mp, path)
        return mp, self.property_of(owner, name)

    def entries(self, pairs: list[list[Any]], meta: vmf.SnapshotProperty | None) -> list[tuple[Any, Any]]:
        key_type = meta.key_type if meta else None
        val_type = meta.scalar_type if meta else None
        return [(self.convert(k, key_type), self.convert(v, val_type)) for k, v in pairs]

    def do_find(self, path: str, node: dict[str, Any]) -> None:
        owner, name, _ = self.split_owner(path)
        lookup = f"find_{to_snake_case(name)}_by_{to_snake_case(node['by'])}"
        fn = getattr(owner, lookup, None)
        if not callable(fn):
            raise ScenarioFailure(f"no lookup {lookup}")
        found = fn(self.convert(node.get("key"), None))
        expected = self.resolve_obj(node.get("obj"))
        if found is not expected:
            raise ScenarioFailure(
                f"{lookup}({json.dumps(node.get('key'))}): expected {self.render(expected)}, found {self.render(found)}"
            )

    def convert_for(self, value: Any, meta: vmf.SnapshotProperty | None) -> Any:
        if (
            meta is not None
            and meta.scalar_type == "external"
            and value is not None
            and not (isinstance(value, dict) and "obj" in value)
        ):
            codec = meta.codec()  # type: ignore[misc]
            read_fn = codec["read"] if isinstance(codec, dict) else codec.read
            return read_fn(value)
        return self.convert(value, meta.scalar_type if meta else None)

    def document_form(self, value: Any, meta: vmf.SnapshotProperty | None) -> Any:
        if meta is not None and meta.scalar_type == "external" and value is not None:
            if is_collection(value) or isinstance(value, list):
                return [self.document_form(item, meta) for item in value]
            codec = meta.codec()  # type: ignore[misc]
            write_fn = codec["write"] if isinstance(codec, dict) else codec.write
            return write_fn(value)
        return value

    def do_call(self, path: str, node: dict[str, Any]) -> None:
        owner, name, _ = self.split_owner(path)
        args = [self.convert(v, None) for v in node.get("args", ())]
        if node.get("reflect"):
            method = vmf.model_type_of(owner).method(name, node.get("arity"))
            if method is None:
                raise ScenarioFailure(f"Missing method {path}")
            result = method.invoke(owner, *args)
        else:
            py_name = "__str__" if name == "toString" else py_member(name)
            fn = getattr(owner, py_name, None)
            if not callable(fn):
                raise ScenarioFailure(f"{path} is not a method")
            result = fn(*args)
        if "result" in node and not same_scalar(result, node["result"]):
            raise ScenarioFailure(f"{path}: expected {json.dumps(node['result'])}, returned {self.render(result)}")
        if "resultObj" in node and result is not self.resolve_obj(node["resultObj"]):
            raise ScenarioFailure(f"{path}: expected {node['resultObj']}, returned {self.render(result)}")

    def resolve(self, path: str) -> Any:
        segments = parse_path(path)
        label, label_idx = segments[0]
        if label not in self.labels:
            raise ScenarioFailure(f"unknown label '{label}'")
        current = self.index_at(self.labels[label], label_idx, path)
        for name, idx in segments[1:]:
            if current is None:
                raise ScenarioFailure(f"null before '{name}' in {path}")
            current = self.index_at(self.get_attr(current, name), idx, path)
        return current

    def index_at(self, value: Any, index: int | None, path: str) -> Any:
        if index is None:
            return value
        if not is_collection(value):
            raise ScenarioFailure(f"cannot index {path}")
        return list(value)[index]

    def split_owner(self, path: str) -> tuple[Any, str, int | None]:
        dot = path.rfind(".")
        if dot < 0:
            raise ScenarioFailure(f"expected owner.property in {path}")
        name, idx = parse_path(path[dot + 1 :])[0]
        return self.resolve(path[:dot]), name, idx

    def resolve_collection(self, path: str) -> Any:
        value = self.resolve(path)
        if not is_collection(value):
            raise ScenarioFailure(f"{path} is not a collection")
        return value

    def resolve_obj(self, label: str | None) -> Any:
        return None if label is None else self.resolve(label)

    def convert(self, value: Any, scalar_type: str | None) -> Any:
        if value is None:
            return None
        if isinstance(value, dict) and "obj" in value:
            return self.resolve_obj(value["obj"])
        if scalar_type in ("float32", "float64") and type(value) is not bool and isinstance(value, (int, float)):
            return float(value)
        return value

    def single(self, node: dict[str, Any], scalar_type: str | None) -> Any:
        if "obj" in node:
            return self.resolve_obj(node["obj"])
        if "value" in node:
            return self.convert(node["value"], scalar_type)
        raise ScenarioFailure("missing 'obj' or 'value'")

    def many(self, node: dict[str, Any], scalar_type: str | None) -> list[Any]:
        if "objs" in node:
            return [self.resolve_obj(lbl) for lbl in node["objs"]]
        return [self.convert(v, scalar_type) for v in node["values"]]

    # --------------------------------------------------------------------------------------------- edits

    def do_set(self, path: str, node: dict[str, Any]) -> None:
        owner, name, idx = self.split_owner(path)
        current = self.get_attr(owner, name)
        meta = self.scalar_meta(owner, name)
        value = (
            self.convert_for(node["value"], meta)
            if "value" in node
            else self.single(node, meta.scalar_type if meta else None)
        )
        if idx is not None:
            if is_collection(current):
                require_editable(current, path)
            if not is_collection(current) or not callable(getattr(current, "set", None)):
                raise ScenarioFailure(f"{path} is not an indexed list")
            current.set(idx, value)
            return
        if is_collection(current):
            raise ScenarioFailure(f"{path} is a collection")
        setattr(owner, py_member(name), value)

    def do_add(self, path: str, node: dict[str, Any], index: int) -> None:
        owner, name, _ = self.split_owner(path)
        current = self.get_attr(owner, name)
        if not is_collection(current):
            raise ScenarioFailure(f"{path} is not a collection")
        require_editable(current, path)
        meta = self.scalar_meta(owner, name)
        if "values" in node:
            values = [self.convert_for(v, meta) for v in node["values"]]
        elif "value" in node:
            values = [self.convert_for(node["value"], meta)]
        elif "objs" in node:
            values = self.many(node, meta.scalar_type if meta else None)
        else:
            values = [self.single(node, meta.scalar_type if meta else None)]
        if index < 0 and len(values) > 1 and callable(getattr(current, "add_all", None)):
            current.add_all(values)
            return
        for offset, val in enumerate(values):
            if index < 0:
                current.add(val)
            elif not callable(getattr(current, "insert", None)):
                raise ScenarioFailure(f"{path} is unordered")
            else:
                current.insert(index + offset, val)

    def do_remove(self, path: str, node: dict[str, Any]) -> None:
        col = self.resolve_collection(path)
        require_editable(col, path)
        items = list(col)
        if "at" in node:
            position = node["at"]
        else:
            identity = "obj" in node
            target = self.resolve_obj(node["obj"]) if identity else None
            position = next(
                (i for i, item in enumerate(items) if (item is target if identity else same_scalar(item, node["value"]))),
                -1,
            )
            if position < 0:
                raise ScenarioFailure(f"nothing to remove from {path}")
        if callable(getattr(col, "remove_at", None)):
            col.remove_at(position)
        else:
            col.remove(items[position])

    # --------------------------------------------------------------------------------------------- checks

    def do_check(self, path: str, node: dict[str, Any]) -> None:
        dot = path.rfind(".")
        meta = (
            None
            if dot < 0
            else self.scalar_meta(self.resolve(path[:dot]), parse_path(path[dot + 1 :])[0][0])
        )
        actual = self.resolve(path)
        if is_map(actual):
            self.check_map(path, actual, node)
            return
        if "obj" in node:
            expected = self.resolve_obj(node["obj"])
            if actual is not expected:
                raise ScenarioFailure(f"{path}: expected {self.render(expected)}, found {self.render(actual)}")
        if "value" in node and not same_scalar(self.document_form(actual, meta), node["value"]):
            raise ScenarioFailure(f"{path}: expected {json.dumps(node['value'])}, found {self.render(actual)}")
        if "objs" in node or "values" in node or "size" in node:
            if not is_collection(actual):
                raise ScenarioFailure(f"{path} is not a collection: {self.render(actual)}")
            raw_items = list(actual)
            items = self.document_form(raw_items, meta) if "values" in node else raw_items
            if "size" in node and len(items) != node["size"]:
                raise ScenarioFailure(f"{path}: expected size {node['size']}, found {len(items)} {self.render(items)}")
            if "objs" in node:
                expected_objs = [self.resolve_obj(lbl) for lbl in node["objs"]]
                if not same_objects(items, expected_objs, node.get("unordered") is True):
                    raise ScenarioFailure(f"{path}: expected {self.render(expected_objs)}, found {self.render(items)}")
            if "values" in node and not same_values(items, node["values"], node.get("unordered") is True):
                raise ScenarioFailure(f"{path}: expected {json.dumps(node['values'])}, found {self.render(items)}")

    def check_map(self, path: str, mp: Any, node: dict[str, Any]) -> None:
        entries = list(mp.items())
        if "size" in node and len(entries) != node["size"]:
            raise ScenarioFailure(f"{path}: expected size {node['size']}, found {len(entries)} {self.render(entries)}")
        if "entries" in node:
            remaining = list(entries)
            ok = len(remaining) == len(node["entries"])
            if ok:
                for k, v in node["entries"]:
                    candidates = len(remaining) if node.get("unordered") is True else min(1, len(remaining))
                    match = next(
                        (
                            idx
                            for idx in range(candidates)
                            if same_scalar(remaining[idx][0], k) and same_scalar(remaining[idx][1], v)
                        ),
                        -1,
                    )
                    if match < 0:
                        ok = False
                        break
                    remaining.pop(match)
            if not ok:
                raise ScenarioFailure(
                    f"{path}: expected {json.dumps(node['entries'])}, found {self.render(entries)}"
                )
        if any(k in node for k in ("obj", "value", "objs", "values")):
            raise ScenarioFailure(f"{path} is a map")

    def pairs(self, paths: list[str], fn: Any) -> None:
        left = self.resolve(paths[0])
        for p in paths[1:]:
            try:
                fn(left, self.resolve(p))
            except ScenarioFailure as err:
                raise ScenarioFailure(f"{paths[0]} vs {p}: {err}") from err

    def reflect(self, path: str) -> vmf.ModelType:
        value = self.resolve(path)
        mt = getattr(value, "vmf_type", None)
        if not isinstance(mt, vmf.ModelType):
            raise ScenarioFailure(f"no reflection for {self.render(value)}")
        return mt

    def check_annotations(self, path: str, expected: list[list[str]]) -> None:
        if "." in path:
            dot = path.rfind(".")
            prop = self.reflect(path[:dot]).property(path[dot + 1 :])
            if prop is None:
                raise ScenarioFailure(f"{path}: no such property")
            anns = prop.annotations
        else:
            anns = self.reflect(path).annotations
        actual = [f"{a.key}={a.value}" for a in anns if not a.key.startswith("vmf:")]
        wanted = [f"{k}={v}" for k, v in expected]
        if actual != wanted:
            raise ScenarioFailure(f"{path}: expected annotations {json.dumps(wanted)}, found {json.dumps(actual)}")

    def check_vmf_annotation(self, path: str, key: str, step: dict[str, Any]) -> None:
        if "." in path:
            dot = path.rfind(".")
            prop = self.reflect(path[:dot]).property(path[dot + 1 :])
            if prop is None:
                raise ScenarioFailure(f"{path}: no such property")
            anns = prop.annotations
        else:
            anns = self.reflect(path).annotations
        values = [a.value for a in anns if a.key == key]
        if step.get("absent") is True:
            if values:
                raise ScenarioFailure(f"{path}: expected no annotation '{key}', found {json.dumps(values)}")
            return
        expected = step["value"]
        if expected not in values:
            raise ScenarioFailure(
                f"{path}: expected annotation '{key}'='{expected}', found {json.dumps(values)}"
            )

    # --------------------------------------------------------------------------------------------- rendering

    def render(self, value: Any) -> str:
        if value is None:
            return "null"
        if isinstance(value, list) or is_collection(value):
            items = list(value.items()) if is_map(value) else list(value)
            return "[" + ", ".join(self.render(item) for item in items) + "]"
        if is_model(value):
            for label, labelled in self.labels.items():
                if labelled is value:
                    return label
            return f"<{type(value).__name__}>"
        if isinstance(value, dict):
            return json.dumps(value)
        if isinstance(value, str):
            return f'"{value}"'
        return str(value)

    def fingerprint(self) -> str:
        ids: dict[int, int] = {}
        pending: list[Any] = []

        def ref(val: Any) -> str:
            if not is_model(val):
                return f"{type(val).__name__}:{val!r}"
            oid = id(val)
            num = ids.get(oid)
            if num is None:
                num = len(ids)
                ids[oid] = num
                pending.append(val)
            return f"#{num}"

        parts: list[str] = [f"{label}={ref(val)}" for label, val in self.labels.items()]
        idx = 0
        while idx < len(pending):
            cur = pending[idx]
            idx += 1
            link = getattr(cur, "_vmf_container_link", None)
            owner_ref = ref(link.owner if link is not None else None)
            prop_name = (link.property or "") if link is not None else ""
            snap_type = next((t for t in self.registry.types if t.runtime_type is type(cur)), None)
            fields: list[str] = []
            if snap_type is not None:
                for prop in snap_type.properties:
                    val = prop.get(cur)
                    if is_map(val):
                        rep = "[" + ",".join(f"{ref(k)}:{ref(v)}" for k, v in val.items()) + "]"
                    elif is_collection(val):
                        rep = "[" + ",".join(ref(item) for item in val) + "]"
                    else:
                        rep = ref(val)
                    fields.append(f"{prop.name or prop.wire_name}={rep};")
            parts.append(f"#{ids[id(cur)]}^{owner_ref}.{prop_name}{{{''.join(fields)}}}")
        return " ".join(parts)


# ------------------------------------------------------------------------------------------------- reporting


def read_unsupported(file_path: Path) -> dict[str, str]:
    models: dict[str, str] = {}
    if file_path.is_file():
        for line in file_path.read_text(encoding="utf-8").splitlines():
            tab = line.find("\t")
            if tab > 0:
                models[line[:tab]] = line[tab + 1 :]
    return models


def read_expected_failures(file_path: Path) -> dict[str, str]:
    failures: dict[str, str] = {}
    if file_path.is_file():
        for line in file_path.read_text(encoding="utf-8").splitlines():
            trimmed = line.strip()
            if not trimmed or trimmed.startswith("#"):
                continue
            comment = trimmed.find("#")
            key = (trimmed if comment < 0 else trimmed[:comment]).strip()
            note = "" if comment < 0 else trimmed[comment + 1 :].strip()
            failures[key] = note
    return failures


def report(results: list[dict[str, Any]], expected_failures: dict[str, str], out_file: Path) -> bool:
    unexpected_failures: list[str] = []
    unexpected_passes: list[str] = []
    by_module: dict[str, list[int]] = {}
    passed = failed = expected = skipped = 0

    for res in results:
        counts = by_module.setdefault(res["module"], [0, 0, 0])
        known = res["id"] in expected_failures
        if res["status"] == "passed":
            passed += 1
            counts[0] += 1
            if known:
                unexpected_passes.append(res["id"])
        elif res["status"] == "failed":
            failed += 1
            counts[1] += 1
            if known:
                expected += 1
            else:
                unexpected_failures.append(f"{res['id']}: {res['message']}")
        else:
            skipped += 1
            counts[2] += 1

    out_file.parent.mkdir(parents=True, exist_ok=True)
    out_file.write_text(
        json.dumps(
            [
                {
                    "id": r["id"],
                    "module": r["module"],
                    "status": r["status"],
                    "expectedFailure": r["id"] in expected_failures,
                    "message": r["message"],
                    **({"documents": r["documents"]} if "documents" in r else {}),
                }
                for r in results
            ],
            indent=2,
        ),
        encoding="utf-8",
    )

    for res in results:
        if res["status"] == "failed":
            tag = " (expected)" if res["id"] in expected_failures else ""
            print(f"  FAIL {res['id']}{tag}: {res['message']}")

    print()
    print(f"{TARGET} portable scenarios by module (passed/failed/skipped):")
    for mod in sorted(by_module):
        c = by_module[mod]
        print(f"  {mod}: {c[0]}/{c[1]}/{c[2]}")
    print(f"{TARGET}: {passed} of {passed + failed} passed, {failed} failed ({expected} expected), {skipped} skipped")
    for sid in unexpected_passes:
        print(f"UNEXPECTED PASS (remove from expected failures): {sid}")
    for failure in unexpected_failures:
        print(f"UNEXPECTED FAILURE: {failure}")
    return not unexpected_failures and not unexpected_passes


def main(argv: list[str]) -> int:
    scenario_dir = Path(argv[0])
    unsupported = read_unsupported(Path(argv[1]))
    expected_failures = read_expected_failures(Path(argv[2]))
    results_file = Path(argv[3])
    filter_text = argv[4] if len(argv) > 4 else ""

    results: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for file_path in sorted(scenario_dir.glob("*.json")):
        root = json.loads(file_path.read_text(encoding="utf-8"))
        stem = file_path.stem
        for scenario in root["scenarios"]:
            sid = f"{stem}/{scenario['id']}"
            if sid in seen_ids:
                raise RuntimeError(f"Duplicate scenario id {sid}")
            seen_ids.add(sid)
            if filter_text and filter_text not in sid:
                continue
            model = scenario.get("model", root["model"])
            requires = scenario.get("requires", [])
            module_name = "core" if not requires else "+".join(requires)
            res = {"id": sid, "module": module_name, "status": "", "message": ""}
            inapplicable = next((m for m in requires if m in NOT_APPLICABLE), None)
            if inapplicable is not None:
                res["status"] = "skipped"
                res["message"] = f"{inapplicable} does not apply: {NOT_APPLICABLE[inapplicable]}"
            elif not all(m in CAPABILITIES for m in requires):
                res["status"] = "skipped"
                res["message"] = f"target does not claim [{', '.join(requires)}]"
            elif model in unsupported:
                res["status"] = "failed"
                res["message"] = f"model '{model}' was not generated: {unsupported[model]}"
            else:
                try:
                    mod, host = load_model(model)
                    execution = Execution(mod, host)
                    execution.run(scenario["steps"])
                    if execution.documents:
                        res["documents"] = execution.documents
                    res["status"] = "passed"
                except Exception as err:
                    res["status"] = "failed"
                    res["message"] = describe(err)
            results.append(res)

    return 0 if report(results, expected_failures, results_file) else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
