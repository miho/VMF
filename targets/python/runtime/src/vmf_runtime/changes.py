"""Change observation, atomic blocks, edit completion and undo/redo (E1-E9, U1-U5, H1-H4)."""

from __future__ import annotations

import weakref
from contextlib import contextmanager
from dataclasses import dataclass
from typing import Any, Callable, ContextManager, Iterator, Literal, TypeVar, overload

from ._identity import WeakIdentityDict

T = TypeVar("T")

ChangeKind = Literal["set", "add", "remove", "replace"]
ListenerScope = Literal["local", "recursive"]


@dataclass(frozen=True)
class ModelChange:
    """A change of one property of one model object."""

    source: object
    property: str
    kind: ChangeKind
    old_value: Any = None
    new_value: Any = None
    values: tuple[Any, ...] | None = None
    replaced: tuple[Any, ...] | None = None
    indices: tuple[int, ...] | None = None
    keys: tuple[Any, ...] | None = None


ModelChangeListener = Callable[[ModelChange], None]


@dataclass(frozen=True, slots=True)
class EditBatch:
    """Recursive changes from one completed scope, including writes made before a failure."""

    changes: tuple[ModelChange, ...]
    failure: BaseException | None

    @property
    def failed(self) -> bool:
        return self.failure is not None


@dataclass(eq=False)
class _Completion:
    listener: Callable[[EditBatch], None]


class _Effect:
    __slots__ = ("change", "undo", "redo")

    def __init__(self, change: ModelChange, undo: Callable[[], None], redo: Callable[[], None]) -> None:
        self.change = change
        self.undo = undo
        self.redo = redo


class Frame:
    """Internal state changes of an edit in progress, in the order they were applied."""

    __slots__ = ("origin", "effects")

    def __init__(self, origin: object) -> None:
        self.origin = origin
        self.effects: list[_Effect] = []


class _Registration:
    __slots__ = ("listener", "recursive")

    def __init__(self, listener: ModelChangeListener, recursive: bool) -> None:
        self.listener = listener
        self.recursive = recursive


class _WatchCounts:
    __slots__ = ("listeners", "recording", "collected", "finalizer")

    def __init__(self) -> None:
        self.listeners = 0
        self.recording = 0
        self.collected = False
        self.finalizer: weakref.finalize[[_WatchCounts], object] | None = None


class Watch:
    """Internal listener and recording state attached to a model object's containment link."""

    __slots__ = ("listeners", "recorder", "handle", "counts", "completions", "editing", "pending", "ready")

    def __init__(self) -> None:
        self.listeners: tuple[_Registration, ...] = ()
        self.completions: tuple[_Completion, ...] = ()
        self.editing = False
        self.ready: tuple[Callable[[], None], ...] | None = None
        self.pending: list[tuple[int, ModelChange]] | None = None
        self.recorder: ModelChanges | None = None
        self.handle: ModelChanges | None = None
        self.counts = _WatchCounts()


_active: Frame | None = None
_replaying = False
# Only observed scopes need a clock. Overlapping roots share the delivery order.
_delivery_order: int | None = None
_listening = 0
_recording = 0
_link_of: Callable[[object], Any] = lambda _model: None
_unlinked: WeakIdentityDict[object, Watch] = WeakIdentityDict()


def _on_watch_collected(counts: _WatchCounts) -> None:
    global _listening, _recording
    if not counts.collected:
        counts.collected = True
        _listening -= counts.listeners
        _recording -= counts.recording
        counts.listeners = 0
        counts.recording = 0
        counts.finalizer = None


def _track_watch(model: object, counts: _WatchCounts) -> None:
    if counts.finalizer is None and not counts.collected:
        try:
            counts.finalizer = weakref.finalize(model, _on_watch_collected, counts)
        except TypeError:
            pass


def _untrack_watch_if_idle(counts: _WatchCounts) -> None:
    if counts.finalizer is not None and counts.listeners == 0 and counts.recording == 0:
        counts.finalizer.detach()
        counts.finalizer = None


def _vmf_use_containers(lookup: Callable[[object], Any]) -> None:
    """Internal: registers the containment-link lookup function."""
    global _link_of
    _link_of = lookup


class _EditContext:
    """Context manager for `with vmf.edit(origin): ...` atomic rollback blocks."""

    __slots__ = ("_origin", "_frame")

    def __init__(self, origin: object) -> None:
        self._origin = origin
        self._frame: Frame | None = None

    def __enter__(self) -> None:
        global _active
        if _active is not None:
            self._frame = None
            return
        _vmf_require_editable()
        self._frame = Frame(self._origin)
        _active = self._frame

    def __exit__(self, exc_type: Any, exc_val: Any, exc_tb: Any) -> Literal[False]:
        global _active
        frame = self._frame
        if frame is None:
            return False
        _active = None
        self._frame = None
        if exc_type is not None:
            for index in range(len(frame.effects) - 1, -1, -1):
                frame.effects[index].undo()
            return False
        _complete(frame)
        return False


@overload
def edit(origin: object, body: Callable[[], T]) -> T: ...


@overload
def edit(origin: object, body: None = None) -> _EditContext: ...


def edit(origin: object, body: Callable[[], T] | None = None) -> T | _EditContext:
    """Runs one atomic model edit as a callable or `with vmf.edit(origin):` context manager."""
    if body is None:
        return _EditContext(origin)
    with _EditContext(origin):
        return body()


def _vmf_begin(origin: object, watched: bool) -> Frame | None:
    if _active is not None:
        return _active
    _vmf_require_editable()
    return Frame(origin) if watched else None


def _vmf_end(frame: Frame | None) -> None:
    if frame is not None and frame is not _active:
        _complete(frame)


def _vmf_effect(
    frame: Frame, change: ModelChange, undo: Callable[[], None], redo: Callable[[], None]
) -> None:
    frame.effects.append(_Effect(change, undo, redo))


def _vmf_in_atomic_edit() -> bool:
    """An atomic edit defers notifications and may roll back silently."""
    return _active is not None


def _vmf_require_editable() -> None:
    if _replaying and _active is None:
        raise RuntimeError("A model cannot be edited while an edit is undone or redone.")


def _vmf_watched(model: object) -> bool:
    if _active is not None:
        return True
    if _listening == 0 and _recording == 0:
        return False
    current: object | None = model
    while current is not None:
        link = _link_of(current)
        watch = _watch_at(current, link)
        if watch is not None and (watch.listeners or watch.recorder is not None or watch.pending is not None):
            return True
        current = link.owner if link is not None else None
    return False


def _vmf_watching() -> bool:
    return _active is not None or _listening > 0 or _recording > 0


class ModelEdit:
    """Everything one edit changed. A recorded edit can be undone and redone."""

    __slots__ = ("origin", "_effects")

    def __init__(self, origin: object, effects: tuple[_Effect, ...]) -> None:
        self.origin = origin
        self._effects = effects

    @property
    def changes(self) -> tuple[ModelChange, ...]:
        return tuple(effect.change for effect in self._effects)

    def undo(self) -> None:
        """Restores the state before the edit. Assumes the model has not changed since."""
        _replay(self._effects, True)

    def redo(self) -> None:
        """Applies the edit again after it was undone."""
        _replay(self._effects, False)


class ModelChanges:
    """Observation and recording handle of one model object."""

    __slots__ = ("model", "_history", "_watch", "__weakref__")

    def __init__(self, model: object) -> None:
        self.model = model
        self._history: list[ModelEdit] = []
        self._watch = _watch_of(model)

    def after_edit(self, listener: Callable[[EditBatch], None]) -> Callable[[], None]:
        """Observe nonempty explicit scopes on this root. Call the result to unsubscribe."""
        watch = self._watch
        registration = _Completion(listener)
        watch.completions += (registration,)

        def unsubscribe() -> None:
            watch.completions = tuple(c for c in watch.completions if c is not registration)

        return unsubscribe

    @property
    def is_in_atomic_edit(self) -> bool:
        """A rollback block currently defers immediate changes, even on other roots."""
        return _vmf_in_atomic_edit()

    def when_observation_ready(self, action: Callable[[], None]) -> None:
        """Run after the outermost listener delivery on this stream, or immediately if idle."""
        if self._watch.ready is None:
            action()
        else:
            self._watch.ready += (action,)

    @property
    def is_editing(self) -> bool:
        return self._watch.editing

    @overload
    def edit(self, body: Callable[[], T]) -> T: ...

    @overload
    def edit(self, body: None = None) -> ContextManager[None]: ...

    def edit(self, body: Callable[[], T] | None = None) -> T | ContextManager[None]:
        """Group recursive notifications for a synchronous action or with block.

        Live listeners and undo history stay independent. Use the top-level
        vmf.edit(origin) inside this scope for atomic rollback.
        """
        if body is None:
            return self._edit_scope()
        with self._edit_scope():
            return body()

    @contextmanager
    def _edit_scope(self) -> Iterator[None]:
        global _delivery_order, _listening
        watch = self._watch
        if watch.editing:
            yield
            return
        initial = watch.completions
        watch.editing = True
        if not initial:
            try:
                yield
            finally:
                watch.editing = False
            return

        entries: list[tuple[int, ModelChange]] = []
        watch.pending = entries
        outermost = _delivery_order is None
        if outermost:
            _delivery_order = 0
            _listening += 1  # Keep the ordinary event path active while scopes collect changes.
        failure: BaseException | None = None
        try:
            yield
        except BaseException as error:
            failure = error
        finally:
            watch.editing = False
            watch.pending = None
            if outermost:
                _delivery_order = None
                _listening -= 1

        if entries:
            recipients = initial
            if initial is not watch.completions:
                active = set(watch.completions)
                recipients = tuple(c for c in initial if c in active)
            entries.sort(key=lambda entry: entry[0])
            batch = EditBatch(tuple(change for _, change in entries), failure)
            for registration in recipients:
                try:
                    registration.listener(batch)
                except BaseException as error:
                    failure = _add_failure(failure, error)
        if failure is not None:
            raise failure

    @staticmethod
    def suppressed_errors(error: BaseException) -> tuple[BaseException, ...]:
        """Later errors when an action or another observer already failed."""
        return tuple(vars(error).get("_vmf_suppressed_errors", ()))

    def add_listener(
        self, listener: ModelChangeListener, scope: ListenerScope = "recursive"
    ) -> Callable[[], None]:
        """Adds a listener and returns a callable that removes it again."""
        global _listening
        if scope not in ("local", "recursive"):
            raise ValueError(f"Unknown listener scope '{scope}'. Expected 'local' or 'recursive'.")
        registration = _Registration(listener, scope == "recursive")
        watch = self._watch
        counts = watch.counts
        watch.listeners = watch.listeners + (registration,)
        _listening += 1
        counts.listeners += 1
        _track_watch(self.model, counts)
        removed = False

        def _unsubscribe() -> None:
            nonlocal removed
            global _listening
            if removed:
                return
            removed = True
            if not counts.collected:
                _listening -= 1
                counts.listeners -= 1
                _untrack_watch_if_idle(counts)
            watch.listeners = tuple(c for c in watch.listeners if c is not registration)

        return _unsubscribe

    def start(self) -> None:
        """Starts recording the edits of this object and everything it contains."""
        global _recording
        counts = self._watch.counts
        if self._watch.recorder is None:
            _recording += 1
            counts.recording += 1
            _track_watch(self.model, counts)
        self._watch.recorder = self

    def stop(self) -> None:
        """Stops recording edits."""
        global _recording
        counts = self._watch.counts
        if self._watch.recorder is not None:
            if not counts.collected:
                _recording -= 1
                counts.recording -= 1
                _untrack_watch_if_idle(counts)
            self._watch.recorder = None

    @property
    def is_recording(self) -> bool:
        return self._watch.recorder is self

    @property
    def history(self) -> tuple[ModelEdit, ...]:
        """The recorded edits, oldest first."""
        return tuple(self._history)

    def clear(self) -> None:
        self._history.clear()

    def _vmf_record(self, completed: ModelEdit) -> None:
        if not self._history or self._history[-1] is not completed:
            self._history.append(completed)


def changes_of(model: object) -> ModelChanges:
    """Returns the observation and recording handle of a model object."""
    watch = _watch_of(model)
    if watch.handle is None:
        watch.handle = ModelChanges(model)
    return watch.handle


def _watch_at(model: object, link: Any) -> Watch | None:
    watch: Watch | None = _unlinked.get(model) if link is None else link._vmf_watch
    return watch


def _watch_of(model: object) -> Watch:
    link = _link_of(model)
    watch = _watch_at(model, link)
    if watch is None:
        watch = Watch()
        if link is None:
            _unlinked.set(model, watch)
        else:
            link._vmf_watch = watch
    return watch


def _complete(frame: Frame) -> None:
    if len(frame.effects) > 0:
        effects = tuple(frame.effects)
        if _recording > 0:
            _record(frame.origin, effects)
        if _listening > 0:
            _notify(effects, False)


def _record(origin: object, effects: tuple[_Effect, ...]) -> None:
    completed = ModelEdit(origin, effects)
    if not _record_for(origin, completed):
        for eff in effects:
            _record_for(eff.change.source, completed)


def _record_for(model: object, completed: ModelEdit) -> bool:
    recorded = False
    current: object | None = model
    while current is not None:
        link = _link_of(current)
        watch = _watch_at(current, link)
        recorder = watch.recorder if watch is not None else None
        if recorder is not None:
            recorder._vmf_record(completed)
            recorded = True
        current = link.owner if link is not None else None
    return recorded


def _add_failure(first: BaseException | None, later: BaseException) -> BaseException:
    if first is None:
        return later
    vars(first).setdefault("_vmf_suppressed_errors", []).append(later)
    return first


def _notify(effects: tuple[_Effect, ...], undone: bool) -> None:
    global _delivery_order
    failure: BaseException | None = None
    count = len(effects)
    for index in range(count):
        change = _invert(effects[count - 1 - index].change) if undone else effects[index].change
        # A listener on the child can trigger another notification before we reach its parent.
        order = _delivery_order
        if order is not None:
            _delivery_order = order + 1
        own = True
        current: object | None = change.source
        while current is not None:
            link = _link_of(current)
            watch = _watch_at(current, link)
            if watch is not None:
                if watch.pending is not None and order is not None:
                    watch.pending.append((order, change))
                outermost = watch.ready is None
                if outermost:
                    watch.ready = ()
                registrations = watch.listeners
                for registration in registrations:
                    if own or registration.recursive:
                        try:
                            registration.listener(change)
                        except BaseException as err:
                            if failure is None:
                                failure = err
                if outermost:
                    actions = watch.ready
                    watch.ready = None
                    if actions:
                        for action in actions:
                            try:
                                action()
                            except BaseException as err:
                                if failure is None:
                                    failure = err
            own = False
            # Read after listeners ran: a listener may have moved the object.
            current = link.owner if link is not None else None
    if failure is not None:
        raise failure


def _replay(effects: tuple[_Effect, ...], backwards: bool) -> None:
    global _replaying
    if _active is not None or _replaying:
        raise RuntimeError("An edit cannot be undone or redone inside another edit.")
    _replaying = True
    try:
        if backwards:
            for index in range(len(effects) - 1, -1, -1):
                effects[index].undo()
        else:
            for eff in effects:
                eff.redo()
    finally:
        _replaying = False
    if _listening > 0:
        _notify(effects, backwards)


def _invert(change: ModelChange) -> ModelChange:
    if change.kind == "set":
        return ModelChange(
            source=change.source,
            property=change.property,
            kind="set",
            old_value=change.new_value,
            new_value=change.old_value,
        )
    if change.kind == "add":
        return ModelChange(
            source=change.source,
            property=change.property,
            kind="remove",
            values=change.values,
            indices=change.indices,
            keys=change.keys,
        )
    if change.kind == "remove":
        return ModelChange(
            source=change.source,
            property=change.property,
            kind="add",
            values=change.values,
            indices=change.indices,
            keys=change.keys,
        )
    return ModelChange(
        source=change.source,
        property=change.property,
        kind="replace",
        values=change.replaced,
        replaced=change.values,
        indices=change.indices,
        keys=change.keys,
    )
