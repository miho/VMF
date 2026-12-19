"""Model type hierarchy helpers supporting both native Python inheritance and virtual supertypes."""

from __future__ import annotations

from typing import Sequence

_declared: dict[type, tuple[type, ...]] = {}


def declare_supertypes(cls: type, supertypes: Sequence[type]) -> None:
    """Records additional model supertypes a class implements outside its MRO."""
    _declared[cls] = tuple(supertypes)
    for supertype in supertypes:
        if hasattr(supertype, "register") and callable(getattr(supertype, "register")):
            supertype.register(cls)


def is_instance(value: object, model_type: type) -> bool:
    """Checks whether `value` is an instance of `model_type` (including declared virtual supertypes)."""
    if value is None:
        return False
    if isinstance(value, model_type):
        return True
    for base in type(value).__mro__:
        supers = _declared.get(base)
        if supers is not None and model_type in supers:
            return True
    return False


def is_subtype(subtype: type, model_type: type) -> bool:
    """Checks whether `subtype` is `model_type` or inherits/implements it."""
    if issubclass(subtype, model_type):
        return True
    for base in subtype.__mro__:
        supers = _declared.get(base)
        if supers is not None and model_type in supers:
            return True
    return False
