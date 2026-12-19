"""Owner-independent typed access to generated model properties."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Callable, Generic, TypeVar, cast

from .changes import ListenerScope, ModelChange, changes_of
from .model_types import is_instance
from .references import ReferenceUsage
from .reflection import ModelProperty, model_type_of
from .views import _project_change, is_read_only_view, read_only, unwrap_read_only

O = TypeVar("O")
V = TypeVar("V")


@dataclass(frozen=True)
class PropertyDescriptor(Generic[O, V]):
    """Identify a logical declaration and access it through its effective Python member."""

    owner_type: type
    declaration_id: str
    name: str
    member: str
    kind: str
    projected: bool = False

    @property
    def declaring_type(self) -> str:
        return self.declaration_id.rpartition(".")[0]

    def _accepts(self, owner: object) -> bool:
        return (self.projected or not is_read_only_view(owner)) and is_instance(
            unwrap_read_only(owner), self.owner_type
        )

    def _receiver(self, owner: O) -> O:
        if not self._accepts(owner):
            raise TypeError(f"Invalid owner for {self.declaration_id}")
        return read_only(owner) if self.projected else owner

    def get(self, owner: O) -> V:
        return cast(V, getattr(self._receiver(owner), self.member))

    def bind(self, owner: O) -> ModelProperty:
        prop = model_type_of(self._receiver(owner)).property(self.name)
        if prop is None:
            raise TypeError(f"Missing VMF property {self.name}")
        return prop

    def matches(self, usage: ReferenceUsage) -> bool:
        """Filter by owner and logical declaration without changing the owner projection."""
        return usage.property.name == self.name and is_instance(unwrap_read_only(usage.owner), self.owner_type)

    def select(self, change: ModelChange) -> ModelChange | None:
        if change.property != self.name or not self._accepts(change.source):
            return None
        if self.projected and not is_read_only_view(change.source):
            return _project_change(change)
        return change

    def subscribe(self, owner: O, listener: Callable[[ModelChange], None]) -> Callable[[], None]:
        return self._listen(self._receiver(owner), listener, "local")

    def subscribe_recursive(self, root: object, listener: Callable[[ModelChange], None]) -> Callable[[], None]:
        return self._listen(root, listener, "recursive")

    def _listen(self, root: object, listener: Callable[[ModelChange], None], scope: ListenerScope) -> Callable[[], None]:
        if not self.projected and is_read_only_view(root):
            raise TypeError("Expected a writable model")

        def receive(change: ModelChange) -> None:
            event = self.select(change)
            if event is not None:
                listener(event)

        return changes_of(unwrap_read_only(root)).add_listener(receive, scope)


class WritableProperty(PropertyDescriptor[O, V]):
    """Only generated for writable single-valued properties."""

    def set(self, owner: O, value: V) -> None:
        setattr(self._receiver(owner), self.member, value)
