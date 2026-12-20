"""Internal undo/redo effect helpers shared by collections and relationships."""

from __future__ import annotations

from typing import Any, TypeVar

from .changes import Frame, ModelChange, _vmf_effect

T = TypeVar("T")


def inserted(frame: Frame, owner: object, prop: str, items: list[T], index: int, value: T) -> None:
    def _undo() -> None:
        items.pop(index)

    def _redo() -> None:
        items.insert(index, value)

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="add", values=(value,), indices=(index,)),
        _undo,
        _redo,
        insertion_size=len(items) - 1,
    )


def removed(frame: Frame, owner: object, prop: str, items: list[T], index: int, value: T) -> None:
    def _undo() -> None:
        items.insert(index, value)

    def _redo() -> None:
        items.pop(index)

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="remove", values=(value,), indices=(index,)),
        _undo,
        _redo,
        insertion_size=len(items),
    )


def replaced(
    frame: Frame, owner: object, prop: str, items: list[T], index: int, previous: T, value: T
) -> None:
    def _undo() -> None:
        items[index] = previous

    def _redo() -> None:
        items[index] = value

    _vmf_effect(
        frame,
        ModelChange(
            source=owner,
            property=prop,
            kind="replace",
            values=(value,),
            replaced=(previous,),
            indices=(index,),
        ),
        _undo,
        _redo,
    )


def dict_member_added(frame: Frame, owner: object, prop: str, items: dict[Any, Any], key: Any, value: Any) -> None:
    def _undo() -> None:
        items.pop(key, None)

    def _redo() -> None:
        items[key] = value

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="add", values=(value,)),
        _undo,
        _redo,
    )


def dict_member_removed(
    frame: Frame, owner: object, prop: str, items: dict[Any, Any], key: Any, value: Any
) -> None:
    def _undo() -> None:
        items[key] = value

    def _redo() -> None:
        items.pop(key, None)

    _vmf_effect(
        frame,
        ModelChange(source=owner, property=prop, kind="remove", values=(value,)),
        _undo,
        _redo,
    )
