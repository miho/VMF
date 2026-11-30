"""Content equality (Q1/Q2), native equality modes (N1/N2), and deep copy (Q3)."""

from __future__ import annotations

import math
from typing import Any, Callable, TypeVar

from ._identity import IdentityDict
from .json_values import hash_json_like, same_json_like
from .relationships import ReferenceList, ReferenceSet, _vmf_slot_of
from .scalars import same_value
from .snapshot_registry import SnapshotProperty, SnapshotRegistry, SnapshotType
from .views import is_read_only_view, unwrap_read_only

T = TypeVar("T")


def content_equals(left: object, right: object, registry: SnapshotRegistry) -> bool:
    """Content equality (Rules Q1, Q2): exact concrete type, scalars, and contained children only."""
    left_obj = unwrap_read_only(left)
    right_obj = unwrap_read_only(right)
    if left_obj is right_obj:
        return True
    if left_obj is None or right_obj is None or type(left_obj) is not type(right_obj):
        return False
    snap_type = _find_type(left_obj, registry)
    if snap_type is None:
        return False
    for prop in snap_type.properties:
        if prop.ignored_for_equals:
            continue
        kind = prop.kind
        if not snap_type.immutable and kind in ("reference", "referenceList", "referenceSet"):
            continue
        a = prop.get(left_obj)
        b = prop.get(right_obj)
        if not _same_content_field(prop, a, b, registry):
            return False
    return True


def content_hash_code(model: object, registry: SnapshotRegistry) -> int:
    """Hash code agreeing with `content_equals` (Rule Q1)."""
    obj = unwrap_read_only(model)
    snap_type = _type_of(obj, registry)
    h = _text_hash(snap_type.wire_name)
    for prop in snap_type.properties:
        if prop.ignored_for_equals:
            continue
        kind = prop.kind
        if not snap_type.immutable and kind in ("reference", "referenceList", "referenceSet"):
            continue
        val = prop.get(obj)
        h = _mix(h, _content_field_hash(prop, val, registry))
    return h


def model_equals(left: object, right: object, registry: SnapshotRegistry) -> bool:
    """Native language equality following `@VMFModel(equality=...)` / `@VMFEquals` (Rules N1, N2)."""
    if left is right:
        return True
    if left is None or right is None:
        return False
    if is_read_only_view(left) or is_read_only_view(right):
        # An identity-mode read-only view keeps its own object identity; structural views compare backing.
        left_raw = unwrap_read_only(left)
        right_raw = unwrap_read_only(right)
        if type(left_raw) is not type(right_raw):
            return False
        snap_type = _find_type(left_raw, registry)
        if snap_type is None or snap_type.equality == "instance":
            return False
        return _structural_equals(left_raw, right_raw, snap_type, registry)
    if type(left) is not type(right):
        return False
    snap_type = _find_type(left, registry)
    if snap_type is None or snap_type.equality == "instance":
        return False
    return _structural_equals(left, right, snap_type, registry)


def model_hash_code(model: object, registry: SnapshotRegistry) -> int:
    """Native language `__hash__` agreeing with `model_equals` (Rules N1, N2)."""
    obj = unwrap_read_only(model)
    snap_type = _find_type(obj, registry)
    if snap_type is None or snap_type.equality == "instance":
        return object.__hash__(model)
    if snap_type.equality == "containment_and_external":
        return content_hash_code(obj, registry)
    # ALL mode: cycle-safe partition refinement hash.
    graph = _EqualityGraph(registry)
    root_idx = graph.add(obj, snap_type)
    graph.capture()
    _, hashes = graph.classify(include_hashes=True)
    return hashes[root_idx]  # type: ignore[index]


def _structural_equals(left: object, right: object, snap_type: SnapshotType, registry: SnapshotRegistry) -> bool:
    if snap_type.equality == "containment_and_external":
        return content_equals(left, right, registry)
    graph = _EqualityGraph(registry)
    first_idx = graph.add(left, snap_type)
    second_idx = graph.add(right, snap_type)
    graph.capture()
    colors, _ = graph.classify(include_hashes=False)
    return colors[first_idx] == colors[second_idx]


class _EqualityNode:
    __slots__ = ("value", "snap_type", "local_key", "local_hash", "relations")

    def __init__(self, value: object, snap_type: SnapshotType) -> None:
        self.value = value
        self.snap_type = snap_type
        self.local_key: Any = None
        self.local_hash: int = 0
        self.relations: list[tuple[tuple[int, ...], bool]] = []


class _EqualityGraph:
    """Cycle-safe partition-refinement graph comparison for ALL equality mode."""

    __slots__ = ("_registry", "_identities", "_nodes")

    def __init__(self, registry: SnapshotRegistry) -> None:
        self._registry = registry
        self._identities: IdentityDict[object, int] = IdentityDict()
        self._nodes: list[_EqualityNode] = []

    def add(self, value: object, snap_type: SnapshotType) -> int:
        existing = self._identities.get(value)
        if existing is not None:
            return existing
        index = len(self._nodes)
        self._identities.set(value, index)
        self._nodes.append(_EqualityNode(value, snap_type))
        return index

    def _add_target(self, value: object | None) -> int:
        if value is None:
            return -1
        obj = unwrap_read_only(value)
        existing = self._identities.get(obj)
        if existing is not None:
            return existing
        snap_type = _type_of(obj, self._registry)
        return self.add(obj, snap_type)

    def capture(self) -> None:
        idx = 0
        while idx < len(self._nodes):
            node = self._nodes[idx]
            idx += 1
            st = node.snap_type
            if st.equality == "instance":
                node.local_key = ("instance", id(node.value))
                node.local_hash = _int32(object.__hash__(node.value))
                continue
            include_refs = st.equality == "all" or st.immutable
            scalar_parts: list[Any] = [st.wire_name]
            scalar_hash = _text_hash(st.wire_name)
            for prop in st.properties:
                if prop.ignored_for_equals:
                    continue
                kind = prop.kind
                if kind in ("reference", "referenceList", "referenceSet") and not include_refs:
                    continue
                val = prop.get(node.value)
                if kind in ("containment", "reference"):
                    node.relations.append(((self._add_target(val),), False))
                elif kind in ("containmentList", "referenceList"):
                    targets = tuple(self._add_target(item) for item in val)
                    node.relations.append((targets, False))
                elif kind in ("containmentSet", "referenceSet"):
                    targets = tuple(self._add_target(item) for item in val)
                    node.relations.append((targets, True))
                else:
                    scalar_parts.append((prop.wire_name, _canonical_scalar_field(prop, val)))
                    scalar_hash = _mix(scalar_hash, _content_field_hash(prop, val, self._registry))
            node.local_key = tuple(scalar_parts)
            node.local_hash = scalar_hash

    def classify(self, *, include_hashes: bool) -> tuple[list[int], list[int] | None]:
        n = len(self._nodes)
        # Group nodes with equal local_key using value-safe comparison (for custom codecs).
        local_reps: list[_EqualityNode] = []
        local_colors = [0] * n
        for i, node in enumerate(self._nodes):
            assigned = -1
            for color, rep in enumerate(local_reps):
                if _local_equal(node, rep):
                    assigned = color
                    break
            if assigned < 0:
                assigned = len(local_reps)
                local_reps.append(node)
            local_colors[i] = assigned
        local_hashes = [node.local_hash for node in self._nodes] if include_hashes else None

        colors = local_colors
        hashes = local_hashes
        class_count = len(local_reps)
        while True:
            classes: dict[tuple[int, tuple[tuple[int, ...], ...]], int] = {}
            next_colors = [0] * n
            next_hashes = [0] * n if include_hashes else None
            for i, node in enumerate(self._nodes):
                edges = tuple(
                    tuple(sorted(-1 if t < 0 else colors[t] for t in targets))
                    if unordered
                    else tuple(-1 if t < 0 else colors[t] for t in targets)
                    for targets, unordered in node.relations
                )
                sig = (colors[i], edges)
                c = classes.get(sig)
                if c is None:
                    c = len(classes)
                    classes[sig] = c
                next_colors[i] = c
                if next_hashes is not None and hashes is not None:
                    h = local_hashes[i]  # type: ignore[index]
                    for targets, unordered in node.relations:
                        if unordered:
                            h = _mix(h, _unordered_int_hash((-1 if t < 0 else hashes[t]) for t in targets))
                        else:
                            for t in targets:
                                h = _mix(h, -1 if t < 0 else hashes[t])
                    next_hashes[i] = h
            colors = next_colors
            hashes = next_hashes
            if len(classes) == class_count:
                return colors, hashes
            class_count = len(classes)


def _local_equal(a: _EqualityNode, b: _EqualityNode) -> bool:
    if a.snap_type is not b.snap_type:
        return False
    if a.snap_type.equality == "instance":
        return a.value is b.value
    for prop in a.snap_type.properties:
        if prop.ignored_for_equals:
            continue
        if prop.kind in ("scalar", "scalarList", "scalarSet", "scalarMap"):
            if not _same_scalar_field(prop, prop.get(a.value), prop.get(b.value)):
                return False
    return True


def _canonical_scalar_field(prop: SnapshotProperty, value: Any) -> Any:
    return prop.kind


def _same_content_field(prop: SnapshotProperty, a: Any, b: Any, registry: SnapshotRegistry) -> bool:
    kind = prop.kind
    if kind in ("scalar", "scalarList", "scalarSet", "scalarMap"):
        return _same_scalar_field(prop, a, b)
    if kind in ("containment", "reference"):
        return content_equals(a, b, registry)
    if kind in ("containmentList", "referenceList"):
        return _same_items(a, b, lambda x, y: content_equals(x, y, registry))
    if kind in ("containmentSet", "referenceSet"):
        return _same_members(a, b, lambda x, y: content_equals(x, y, registry))
    return True


def _same_scalar_field(prop: SnapshotProperty, a: Any, b: Any) -> bool:
    kind = prop.kind
    if kind == "scalar":
        return _same_scalar(prop, a, b)
    if kind == "scalarList":
        return _same_items(a, b, lambda x, y: _same_scalar(prop, x, y))
    if kind == "scalarSet":
        return _same_members(a, b, same_value)
    if kind == "scalarMap":
        return _same_entries(a, b)
    return True


def _content_field_hash(prop: SnapshotProperty, value: Any, registry: SnapshotRegistry) -> int:
    kind = prop.kind
    if kind == "scalar":
        return _value_hash(prop, value)
    if kind == "scalarList":
        h = 1
        for item in value:
            h = _mix(h, _value_hash(prop, item))
        return h
    if kind == "scalarSet":
        return _unordered_int_hash(_scalar_hash(item) for item in value)
    if kind == "scalarMap":
        items = value.items() if hasattr(value, "items") else value
        return _unordered_int_hash(_scalar_hash(k) ^ _scalar_hash(v) for k, v in items)
    if kind in ("containment", "reference"):
        return 0 if value is None else content_hash_code(value, registry)
    if kind in ("containmentList", "referenceList"):
        h = 1
        for child in value:
            h = _mix(h, content_hash_code(child, registry))
        return h
    if kind in ("containmentSet", "referenceSet"):
        return _unordered_int_hash(content_hash_code(child, registry) for child in value)
    return 0


def deep_copy(root: T, registry: SnapshotRegistry) -> T:
    """Deep-copies `root` and every object reachable via containment and references (Rule Q3)."""
    copies: IdentityDict[object, object] = IdentityDict()
    originals: list[object] = []
    targets: list[object] = []
    plans: list[_CopyPlan] = []

    def _visit(model: object) -> None:
        if model not in copies:
            snap_type = _type_of(model, registry)
            if snap_type.immutable:
                copies.set(model, model)
                return
            copied = snap_type.create()
            copies.set(model, copied)
            originals.append(model)
            targets.append(copied)
            plans.append(_plan_of(snap_type))

    _visit(root)  # type: ignore[arg-type]
    index = 0
    while index < len(originals):
        orig = originals[index]
        for prop in plans[index].links:
            val = prop.get(orig)
            if prop.kind in ("containment", "reference"):
                if val is not None:
                    _visit(val)
            else:
                for item in val:
                    if item is not None:
                        _visit(item)
        index += 1

    def _copy_of(model: object | None) -> object | None:
        return None if model is None else copies[model]

    for orig, target, plan in zip(originals, targets, plans):
        for prop in plan.values:
            _copy_values(prop, prop.get(orig), target, _copy_of)
    for orig, target, plan in zip(originals, targets, plans):
        for prop in plan.containment:
            _copy_containment(prop, prop.get(orig), target, _copy_of)
    for orig, target, plan in zip(originals, targets, plans):
        for prop in plan.references:
            _copy_references(prop, prop.get(orig), target, _copy_of)

    return copies[root]  # type: ignore[index,return-value]


class _CopyPlan:
    __slots__ = ("links", "values", "containment", "references")

    def __init__(
        self,
        links: tuple[SnapshotProperty, ...],
        values: tuple[SnapshotProperty, ...],
        containment: tuple[SnapshotProperty, ...],
        references: tuple[SnapshotProperty, ...],
    ) -> None:
        self.links = links
        self.values = values
        self.containment = containment
        self.references = references


_copy_plans: dict[int, _CopyPlan] = {}


def _plan_of(snap_type: SnapshotType) -> _CopyPlan:
    plan = _copy_plans.get(id(snap_type))
    if plan is None:
        def _is_value(p: SnapshotProperty) -> bool:
            return p.kind.startswith("scalar") or (p.kind == "reference" and p.opposite is None)

        def _is_containment(p: SnapshotProperty) -> bool:
            return p.kind.startswith("containment")

        plan = _CopyPlan(
            links=tuple(p for p in snap_type.properties if not p.kind.startswith("scalar")),
            values=tuple(p for p in snap_type.properties if _is_value(p) or p.has_default),
            containment=tuple(p for p in snap_type.properties if _is_containment(p)),
            references=tuple(p for p in snap_type.properties if not _is_value(p) and not _is_containment(p)),
        )
        _copy_plans[id(snap_type)] = plan
    return plan


def _copy_values(
    prop: SnapshotProperty, value: Any, copy: object, copy_of: Callable[[object | None], object | None]
) -> None:
    if prop.has_default:
        prop.get(copy).clear()
    kind = prop.kind
    if kind == "scalar":
        prop.set(copy, value)  # type: ignore[misc]
    elif kind == "scalarList":
        target = prop.get(copy)
        for item in value:
            target.add(item)
    elif kind == "scalarSet":
        for item in value:
            prop.add(copy, item)  # type: ignore[misc]
    elif kind == "scalarMap":
        items = value.items() if hasattr(value, "items") else value
        for k, entry in items:
            prop.put(copy, k, entry)  # type: ignore[misc]
    elif kind == "reference" and prop.opposite is None:
        prop.set(copy, copy_of(value))  # type: ignore[misc]


def _copy_containment(
    prop: SnapshotProperty, value: Any, copy: object, copy_of: Callable[[object | None], object | None]
) -> None:
    if prop.kind == "containment":
        prop.set(copy, copy_of(value))  # type: ignore[misc]
    elif prop.kind in ("containmentList", "containmentSet"):
        for item in value:
            prop.add(copy, copy_of(item))  # type: ignore[misc]


def _copy_references(
    prop: SnapshotProperty, value: Any, copy: object, copy_of: Callable[[object | None], object | None]
) -> None:
    if prop.kind == "reference":
        if prop.opposite is not None:
            _vmf_slot_of(copy, prop.name or prop.wire_name)._vmf_initialize(copy_of(value))
    elif prop.kind == "referenceSet":
        target = prop.get(copy)
        for item in value:
            if prop.opposite is None:
                prop.add(copy, copy_of(item))  # type: ignore[misc]
            else:
                assert isinstance(target, ReferenceSet)
                target._vmf_append_raw(copy_of(item))  # type: ignore[arg-type]
    elif prop.kind == "referenceList":
        target = prop.get(copy)
        for item in value:
            copied_item = copy_of(item)
            if isinstance(target, ReferenceList):
                target._vmf_append_raw(copied_item)  # type: ignore[arg-type]
            else:
                prop.add(copy, copied_item)  # type: ignore[misc]


def _find_type(model: object, registry: SnapshotRegistry) -> SnapshotType | None:
    try:
        return registry.type_for_class(type(model), "$")
    except TypeError:
        return None


def _type_of(model: object, registry: SnapshotRegistry) -> SnapshotType:
    return registry.type_for_class(type(model), "$")


def _same_items(left: Any, right: Any, same: Callable[[Any, Any], bool]) -> bool:
    a = list(left)
    b = list(right)
    return len(a) == len(b) and all(same(x, y) for x, y in zip(a, b))


def _same_scalar(prop: SnapshotProperty, left: Any, right: Any) -> bool:
    if prop.scalar_type == "object":
        return same_json_like(left, right)
    if left is right:
        return True
    if left is None or right is None:
        return False
    if prop.scalar_type == "external":
        codec = prop.codec()  # type: ignore[misc]
        eq_fn = codec.get("equals") if isinstance(codec, dict) else codec.equals
        if eq_fn is not None:
            return bool(eq_fn(left, right))
        return bool(left == right)
    return same_value(left, right)


def _value_hash(prop: SnapshotProperty, value: Any) -> int:
    if prop.scalar_type == "object":
        return hash_json_like(value)
    if prop.scalar_type == "external" and value is not None:
        codec = prop.codec()  # type: ignore[misc]
        hash_fn = codec.get("hash_code") if isinstance(codec, dict) else codec.hash_code
        if hash_fn is not None:
            return _int32(int(hash_fn(value)))
        eq_fn = codec.get("equals") if isinstance(codec, dict) else codec.equals
        if eq_fn is not None:
            return 0
        try:
            return _int32(hash(value))
        except TypeError:
            return 0
    return _scalar_hash(value)


def _same_members(left: Any, right: Any, same: Callable[[Any, Any], bool]) -> bool:
    a = list(left)
    remaining = list(right)
    if len(a) != len(remaining):
        return False
    for item in a:
        matched = -1
        for i, candidate in enumerate(remaining):
            if same(item, candidate):
                matched = i
                break
        if matched < 0:
            return False
        remaining.pop(matched)
    return True


def _same_entries(left: Any, right: Any) -> bool:
    if left.count != right.count:
        return False
    items = left.items() if hasattr(left, "items") else left
    for k, v in items:
        if not right.has(k) or not same_value(right.get(k), v):
            return False
    return True


def _unordered_int_hash(values: Any) -> int:
    total = 0
    for v in values:
        total = _int32(total + v)
    return total


def _scalar_hash(value: Any) -> int:
    if value is None:
        return 0
    if type(value) is bool:
        return 1231 if value else 1237
    if isinstance(value, str):
        return _text_hash(value)
    if isinstance(value, int):
        return _int32(hash(value))
    if isinstance(value, float):
        if math.isfinite(value) and value.is_integer():
            return _int32(hash(int(value)))
        return _text_hash(repr(value))
    return 0


def _text_hash(text: str) -> int:
    h = 0
    for ch in text:
        h = _int32(h * 31 + ord(ch))
    return h


def _mix(h: int, value: int) -> int:
    return _int32(h * 31 + value)


def _int32(value: int) -> int:
    value &= 0xFFFFFFFF
    return value - 0x100000000 if value >= 0x80000000 else value
