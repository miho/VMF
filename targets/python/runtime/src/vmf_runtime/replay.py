"""Dry run native effects against the affected slots only, preserving model identity."""

from __future__ import annotations

from typing import Any

from .scalars import same_stored_value, same_value


def _member(owner: Any, prop: str) -> Any:
    from .reflection import find_model_type

    model = find_model_type(owner)
    field = model.property(prop) if model else None
    return getattr(owner, field.member_name if field else prop, None)


class ReplayPlan:
    def __init__(self) -> None:
        self.owners: dict[int, Any] = {}
        self.slots: dict[tuple[int, str], Any] = {}
        self.members: dict[int, list[Any]] = {}
        self.maps: dict[int, dict[Any, Any]] = {}

    def _parent(self, child: Any) -> Any:
        if id(child) in self.owners:
            return self.owners[id(child)]
        return getattr(getattr(child, "_vmf_container_link", None), "_vmf_attachment", None)

    def _items(self, group: Any) -> list[Any]:
        if id(group) not in self.members:
            self.members[id(group)] = list(group)
        return self.members[id(group)]

    def _keys(self, place: Any) -> bool:
        rule = getattr(place, "_key", None)
        if rule is None:
            return True
        keys: list[Any] = []
        for child in self._items(place):
            slot = (id(child), rule.property)
            key = self.slots[slot] if slot in self.slots else rule.of(child)
            if key is None or any((key is k if rule.identity else same_value(key, k)) for k in keys):
                return False
            keys.append(key)
        return True

    def _transfer(self, place: Any, removed: tuple[Any, ...], added: tuple[Any, ...]) -> bool:
        for child in removed:
            if self._parent(child) is not place:
                return False
            self.owners[id(child)] = None
        for child in added:
            if self._parent(child) is not None:
                return False
            owner = place.owner
            while owner is not None:
                if owner is child:
                    return False
                owner = getattr(self._parent(owner), "owner", None)
            self.owners[id(child)] = place
        return self._keys(place)

    def accept(self, change: Any, effect: Any) -> bool:
        if effect.inverse:
            return True  # A container notification has no independent write.
        owner, prop, kind, place = change.source, change.property, change.kind, effect.place
        if kind == "set":
            slot = (id(owner), prop)
            before = self.slots[slot] if slot in self.slots else (
                place.value if place is not None else _member(owner, prop))
            if not same_stored_value(before, change.old_value):
                return False
            after = self.slots[slot] = change.new_value
            if place is not None:
                return self._transfer(place, () if before is None else (before,), () if after is None else (after,))
            parent = self._parent(owner)
            if getattr(getattr(parent, "_key", None), "property", None) == prop:
                return self._keys(parent)
            return True

        group = place if place is not None else _member(owner, prop)
        if group is None:
            return place is None  # Unbound runtime collection.
        upper = getattr(group, "_upper_bound", -1)
        remove = () if kind == "add" else (change.values if kind == "remove" else change.replaced)
        insert = () if kind == "remove" else change.values
        if change.keys is not None:
            from .collections import _scalar_key

            if id(group) not in self.maps:
                self.maps[id(group)] = {_scalar_key(k): v for k, v in group.items()}
            entries = self.maps[id(group)]
            if effect.clear and len(entries) != len(remove):
                return False
            for i, key in enumerate(change.keys):
                k = _scalar_key(key)
                if (k in entries) != (kind != "add") or (kind != "add" and not same_stored_value(entries[k], remove[i])):
                    return False
                if kind == "remove":
                    del entries[k]
                else:
                    entries[k] = insert[i]
            return upper < 0 or len(entries) <= upper

        items = self._items(group)
        if effect.clear and len(items) != len(remove):
            return False
        if kind == "add" and effect.insertion_size is not None and len(items) != effect.insertion_size:
            return False
        for i in reversed(range(len(remove))):
            at = change.indices[i] if change.indices is not None else effect.index
            if at is None:
                at = next((j for j, v in enumerate(items) if same_stored_value(v, remove[i])), -1)
            if not 0 <= at < len(items) or not same_stored_value(items[at], remove[i]):
                return False
            items.pop(at)
        for i, value in enumerate(insert):
            at = change.indices[i] if change.indices is not None else effect.index
            if at is None:
                at = len(items)
            unique = change.indices is None or getattr(group, "_unique", False)
            if not 0 <= at <= len(items) or (unique and any(same_stored_value(v, value) for v in items)):
                return False
            items.insert(at, value)
        if upper >= 0 and len(items) > upper:
            return False
        return place is None or self._transfer(place, remove, insert)
