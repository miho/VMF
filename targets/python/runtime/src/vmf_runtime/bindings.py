"""Host bindings, delegated behaviors, and per-instance behavior replacement (Rules B1-B5)."""

from __future__ import annotations

from inspect import iscoroutinefunction
from typing import Any, Callable, Generic, Sequence, TypeVar

from ._identity import WeakIdentityDict
from .changes import _require_atomic_idle

B = TypeVar("B")
T = TypeVar("T")


class ModelBindingSlot(Generic[B]):
    """Holds installed host bindings (external codecs, bound defaults, behaviors) for a model module."""

    __slots__ = ("model", "required", "_installed")

    def __init__(self, model: str, required: Sequence[str]) -> None:
        self.model = model
        self.required = tuple(required)
        self._installed: B | None = None

    def install(self, bindings: B) -> None:
        """Checks that every required binding is present and installs the bindings."""
        _require_atomic_idle()
        if bindings is None or isinstance(bindings, (bool, int, float, str, bytes)):
            raise TypeError(f"install_model_bindings() of {self.model} expects a bindings object or dict.")
        missing = [path for path in self.required if not _is_binding(path, _member(bindings, path))]
        if missing:
            raise TypeError(f"install_model_bindings() of {self.model} is missing {', '.join(missing)}.")
        self._installed = bindings

    def use(self, path: str, select: Callable[[B], T]) -> T:
        if self._installed is None:
            raise RuntimeError(
                f"{self.model} needs the binding '{path}': call install_model_bindings() of its generated module first."
            )
        return select(self._installed)

    def get(self, path: str) -> Any:
        if self._installed is None:
            raise RuntimeError(
                f"{self.model} needs the binding '{path}': call install_model_bindings() of its generated module first."
            )
        return _member(self._installed, path)


def _member(bindings: Any, path: str) -> Any:
    current: Any = bindings
    for name in path.split("."):
        if current is None:
            return None
        if isinstance(current, dict):
            if name not in current:
                return None
            current = current[name]
        else:
            if not hasattr(current, name):
                return None
            current = getattr(current, name)
    return current


def _is_binding(path: str, value: Any) -> bool:
    if path.startswith("externals."):
        if value is None:
            return False
        write = value.get("write") if isinstance(value, dict) else getattr(value, "write", None)
        read = value.get("read") if isinstance(value, dict) else getattr(value, "read", None)
        return callable(write) and callable(read)
    return callable(value) and (not path.startswith("behaviors.") or not iscoroutinefunction(value))


_replacements: WeakIdentityDict[object, object] = WeakIdentityDict()
_defaults: WeakIdentityDict[object, dict[str, object]] = WeakIdentityDict()
_behavior_methods: dict[type, tuple[str, ...] | None] = {}


def declare_behavior(cls: type, methods: Sequence[str], fixed: bool = False) -> None:
    """Internal: records the delegated method names of a model class."""
    _behavior_methods[cls] = None if fixed else tuple(methods)


def behavior_of(model: object, declaring_type: str, create: Callable[[], T]) -> T:
    """Internal: returns the replacement behavior of `model`, or its per-object default behavior."""
    replacement = _replacements.get(model)
    if replacement is not None:
        return replacement  # type: ignore[return-value]
    return default_behavior_of(model, declaring_type, create)


def default_behavior_of(model: object, declaring_type: str, create: Callable[[], T]) -> T:
    """Internal: returns (creating on first use) the default behavior of `model` for `declaring_type`."""
    behaviors = _defaults.get(model)
    if behaviors is None:
        behaviors = {}
        _defaults.set(model, behaviors)
    behavior = behaviors.get(declaring_type)
    if behavior is None:
        behavior = create()
        if behavior is None:
            raise TypeError(f"The behavior binding of {declaring_type} returned None.")
        behaviors[declaring_type] = behavior
    return behavior  # type: ignore[return-value]


def replace_behavior(model: object, behavior: object) -> None:
    """Replaces the behavior of one object. The replacement must implement all delegated methods."""
    _require_atomic_idle()
    if behavior is None or isinstance(behavior, (bool, int, float, str, bytes)):
        raise TypeError("A replacement behavior must be an object.")
    missing = [name for name in _methods_of(model) if not callable(getattr(behavior, name, None))]
    if missing:
        raise TypeError(f"The replacement behavior lacks {', '.join(missing)}.")
    _replacements.set(model, behavior)


def unbound_behavior(method: str) -> Callable[[], Any]:
    """Internal: factory for an unbound interface-only method."""
    def _fail() -> Any:
        raise RuntimeError(f"No default Python behavior is bound for {method}.")

    return _fail


def _methods_of(model: object) -> tuple[str, ...]:
    for base in type(model).__mro__:
        if base in _behavior_methods and _behavior_methods[base] is None:
            raise RuntimeError("The behavior of a type with delegated queries is fixed.")
        methods = _behavior_methods.get(base)
        if methods is not None:
            return methods
    return ()
