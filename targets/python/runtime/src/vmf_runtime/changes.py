"""Change observation, atomic blocks, edit completion and undo/redo (E1-E9, U1-U10, H1-H7)."""

from __future__ import annotations

import inspect
import weakref
from contextlib import contextmanager
from dataclasses import dataclass, replace
from typing import Any, Callable, ContextManager, Iterator, Literal, Protocol, TypeVar, overload

from ._identity import WeakIdentityDict
from .replay import ReplayPlan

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
    is_replay: bool = False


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


@dataclass(frozen=True, slots=True)
class _Effect:
    change: ModelChange
    undo: Callable[[], None]
    redo: Callable[[], None]
    mutation: object
    place: Any = None
    index: int | None = None
    inverse: bool = False
    clear: bool = False
    insertion_size: int | None = None
    journal_opposite: bool = False
    group: object | None = None


@dataclass(slots=True)
class _Capture:
    """Each occurrence has its own recipients. A saved mutation can replay under different parents."""
    first: int
    sessions: set[UndoHistory | ChangeRecorder]


class _JournalSink(Protocol):
    def _capture_change(self, change: ModelChange) -> None: ...
    def _savepoint(self) -> Callable[[], None]: ...


@dataclass(slots=True)
class _Rule:
    run: ModelChangeListener
    running: bool = False


class Frame:
    """Internal state changes of an edit in progress, in the order they were applied."""

    __slots__ = ("origin", "effects", "mutation", "captures", "rollback", "paths", "journal_opposite",
                 "pending_rules", "rule_failure", "group")

    def __init__(self, origin: object, *, atomic: bool = False) -> None:
        self.origin = origin
        self.effects: list[_Effect] = []
        self.pending_rules: list[tuple[_Rule, ModelChange]] | None = None
        self.rule_failure: BaseException | None = None
        self.group: object | None = None
        self.mutation = object()
        self.journal_opposite = False
        self.captures: list[_Capture] | None = [] if atomic else None
        self.paths: list[list[object]] | None = None
        self.rollback: dict[_JournalSink, Callable[[], None]] | None = {} if atomic else None


class _Registration:
    __slots__ = ("listener", "recursive")

    def __init__(self, listener: ModelChangeListener, recursive: bool) -> None:
        self.listener = listener
        self.recursive = recursive


class _WatchCounts:
    __slots__ = ("listeners", "recording", "managed", "journals", "collected", "finalizer")

    def __init__(self) -> None:
        self.listeners = 0
        self.recording = 0
        self.managed = 0
        self.journals = 0
        self.collected = False
        self.finalizer: weakref.finalize[[_WatchCounts], object] | None = None


class Watch:
    """Internal listener and recording state attached to a model object's containment link."""

    __slots__ = ("rules", "listeners", "recorder", "handle", "undo_history", "captures", "journal", "counts", "completions", "editing", "pending", "ready")

    def __init__(self) -> None:
        self.listeners: tuple[_Registration, ...] = ()
        self.rules: dict[str, _Rule] | None = None
        self.completions: tuple[_Completion, ...] = ()
        self.editing = False
        self.ready: tuple[Callable[[], None], ...] | None = None
        self.pending: list[tuple[int, ModelChange]] | None = None
        self.recorder: ModelChanges | None = None
        self.handle: ModelChanges | None = None
        self.undo_history: UndoHistory | None = None
        self.captures: set[ChangeRecorder] | None = None
        self.journal: _JournalSink | None = None
        self.counts = _WatchCounts()


_active: Frame | None = None
_atomic_root: object | None = None
_query_depth = 0
_maintenance: tuple[Frame, object] | None = None
_created: set[object] = set()
_replaying = False
# Only observed scopes need a clock. Overlapping roots share the delivery order.
_delivery_order: int | None = None
_listening = 0
_recording = 0
_journals = 0
_link_of: Callable[[object], Any] = lambda _model: None
_unlinked: WeakIdentityDict[object, Watch] = WeakIdentityDict()


def _on_watch_collected(counts: _WatchCounts) -> None:
    global _listening, _recording, _managed, _journals
    if not counts.collected:
        counts.collected = True
        _listening -= counts.listeners
        _recording -= counts.recording
        _managed -= counts.managed
        _journals -= counts.journals
        counts.journals = 0
        counts.managed = 0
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
    if counts.finalizer is not None and counts.listeners == 0 and counts.recording == 0 and counts.managed == 0 and not counts.journals:
        counts.finalizer.detach()
        counts.finalizer = None


def _vmf_use_containers(lookup: Callable[[object], Any]) -> None:
    """Internal: registers the containment-link lookup function."""
    global _link_of
    _link_of = lookup


def _run_synchronous(body: Callable[[], T]) -> T:
    if inspect.iscoroutinefunction(body):
        raise TypeError("Model edits must be synchronous.")
    result = body()
    if inspect.isawaitable(result):
        if inspect.iscoroutine(result):
            result.close()
        raise TypeError("Model edits must be synchronous.")
    return result


def delegated_query(body: Callable[[], T]) -> T:
    """Internal guard for lazy binding and execution, including nested queries."""
    global _query_depth
    _query_depth += 1
    try:
        return _run_synchronous(body)
    finally:
        _query_depth -= 1


def _require_atomic_idle() -> None:
    if _maintenance:
        raise RuntimeError("Cannot change a binding or recording session during maintenance.")
    if _query_depth:
        raise RuntimeError("Cannot change a binding or recording session from a query.")
    if _atomic_root is not None:
        raise RuntimeError("Cannot change a recording session during an atomic edit.")


def _vmf_require_endpoints(*ends: object | None) -> None:
    """A reciprocal edit also owns the old targets and any displaced partner."""
    root = _maintenance[1] if _maintenance else _atomic_root
    if root is None:
        return
    for endpoint in ends:
        if endpoint is None:
            continue
        node: object | None = endpoint
        while node is not None and node is not root:
            link = _link_of(node)
            node = link.owner if link is not None else None
        if node is None or getattr(type(endpoint), "_vmf_atomic_edits", False) is not True:
            raise ValueError("All reciprocal endpoints must be contained in the atomic root.")


def _vmf_created(link: object) -> None:
    if _maintenance:
        _created.add(link)


def _vmf_begin(origin: object, watched: bool) -> Frame | None:
    _vmf_require_editable(origin)
    frame = _active if _active is not None else (_maintenance[0] if _maintenance else None)
    if frame is not None:
        frame.mutation = object()
        if _managed and frame.captures is not None:
            capture = _Capture(len(frame.effects), set())
            _collect_sessions(capture.sessions, origin)
            frame.captures.append(capture)
        return frame
    return Frame(origin) if watched else None


def _parents(source: object) -> list[object]:
    path: list[object] = []
    link = _link_of(source)
    while link is not None and link.owner is not None:
        path.append(link.owner)
        link = _link_of(link.owner)
    return path


def _vmf_end(frame: Frame | None) -> None:
    global _maintenance
    if frame is None:
        return
    if frame.pending_rules:
        pending, frame.pending_rules = frame.pending_rules, None
        previous = _maintenance
        # A rule extends an ordinary mutation. Keep recipients at each write, as in an atomic edit.
        if previous is None and frame is not _active:
            if _managed:
                capture = _Capture(0, set())
                _collect_sessions(capture.sessions, frame.origin)
                for effect in frame.effects:
                    if not effect.inverse:
                        _collect_sessions(capture.sessions, effect.change.source)
                frame.captures = [capture]
            frame.paths = [_parents(e.change.source) for e in frame.effects]
        try:
            for rule, change in pending:
                if rule.running:
                    raise RuntimeError(f"Cyclic maintenance of {change.property}")
                _maintenance = (frame, change.source)
                rule.running = True
                try:
                    _run_synchronous(lambda: rule.run(change))
                finally:
                    rule.running = False
        except BaseException as error:
            if frame.rule_failure is None:
                frame.rule_failure = error
            raise
        finally:
            _maintenance = previous
            if previous is None:
                _created.clear()
                frame.group = None
            if previous is None and frame is not _active:
                _complete(frame)
    elif frame is not _active and _maintenance is None:
        _complete(frame)


def _vmf_effect(
    frame: Frame, change: ModelChange, undo: Callable[[], None], redo: Callable[[], None],
    *, place: Any = None, index: int | None = None, inverse: bool = False, clear: bool = False,
    insertion_size: int | None = None,
) -> None:
    if _managed and frame.captures and not inverse:
        _collect_sessions(frame.captures[-1].sessions, change.source)
    if _listening:
        watch = _watch_at(change.source, _link_of(change.source))
        if watch and watch.rules and (rule := watch.rules.get(change.property)):
            if frame.group is None:
                frame.group = object()
                # A transfer may release the child before reaching a maintained destination.
                for i in range(len(frame.effects) - 1, -1, -1):
                    if frame.effects[i].mutation is not frame.mutation:
                        break
                    frame.effects[i] = replace(frame.effects[i], group=frame.group)
            if frame.pending_rules is None:
                frame.pending_rules = []
            frame.pending_rules.append((rule, change))
    frame.effects.append(_Effect(change, undo, redo, frame.mutation, place, index, inverse, clear, insertion_size,
                                 frame.journal_opposite, frame.group))
    if (_atomic_root is not None or _maintenance) and _listening:
        # A later write may move the source. Retain the parents for delivery only.
        if frame.paths is None:
            frame.paths = []
        frame.paths.append(_parents(change.source))
    if _journals and not inverse and not frame.journal_opposite:
        _capture_journal(change)


def _vmf_in_atomic_edit() -> bool:
    """An atomic edit defers notifications and may roll back silently."""
    return _active is not None


def _vmf_require_editable(origin: object | None = None) -> None:
    if origin is not None and (_atomic_root is not None or _maintenance is not None):
        if getattr(type(origin), "_vmf_atomic_edits", False) is not True:
            raise RuntimeError("Unsupported model declaration in atomic edit.")
        if _maintenance:
            node: object | None = origin
            while node is not None and node is not _maintenance[1]:
                link = _link_of(node)
                node = link.owner if link is not None else None
            if node is None and _link_of(origin) not in _created:
                raise RuntimeError("Maintenance may only write the local subtree.")
    if _query_depth:
        raise RuntimeError("Cannot write from a delegated query.")
    if _atomic_root is not None and _active is None:
        raise RuntimeError("Cannot write during atomic delivery.")
    if _replaying and _active is None:
        raise RuntimeError("A model cannot be edited while an edit is undone or redone.")


def _vmf_watched(model: object) -> bool:
    if _active is not None:
        return True
    if _listening == 0 and _recording == 0 and _managed == 0 and _journals == 0:
        return False
    current: object | None = model
    while current is not None:
        link = _link_of(current)
        watch = _watch_at(current, link)
        if watch is not None and (watch.rules or watch.listeners or watch.recorder is not None or watch.pending is not None
                                  or watch.undo_history is not None or watch.captures or watch.journal is not None):
            return True
        current = link.owner if link is not None else None
    return False


def _vmf_watching() -> bool:
    return _active is not None or _listening > 0 or _recording > 0 or _managed > 0 or _journals > 0


UndoResult = Literal["applied", "empty", "stale"]
_managed = 0
_deliveries = 0
_touched: set[UndoHistory] = set()


def _mutable_stream(root: object) -> ModelChanges:
    stream = getattr(root, "vmf_changes", None)
    if stream is not None and not isinstance(stream, ModelChanges):
        raise TypeError("Expected a mutable root.")
    return changes_of(root)


def _attach(stream: ModelChanges) -> None:
    global _managed
    counts = stream._watch.counts
    _managed += 1
    counts.managed += 1
    _track_watch(stream.model, counts)


def _detach(stream: ModelChanges) -> None:
    global _managed
    counts = stream._watch.counts
    if not counts.collected:
        _managed -= 1
        counts.managed -= 1
        _untrack_watch_if_idle(counts)


def _journal_boundary() -> None:
    if _active is not None or _replaying or _deliveries or _query_depth or _maintenance:
        raise RuntimeError("Wait for the edit or notification to complete.")


def _watch_journal(root: object, sink: _JournalSink) -> Callable[[], None]:
    global _journals
    _journal_boundary()
    stream = _mutable_stream(root)
    if stream._watch.journal is not None:
        raise RuntimeError("A journal is already open for this root.")
    stream._watch.journal = sink
    counts = stream._watch.counts
    _journals += 1
    counts.journals += 1
    _track_watch(root, counts)

    def close() -> None:
        global _journals
        if stream._watch.journal is sink:
            stream._watch.journal = None
            if not counts.collected:
                _journals -= 1
                counts.journals -= 1
                _untrack_watch_if_idle(counts)

    return close


def _capture_journal(change: ModelChange) -> None:
    # Freeze new objects before a later write or listener can change their initial values.
    current: object | None = change.source
    while current is not None:
        link = _link_of(current)
        watch = _watch_at(current, link)
        if watch is not None and watch.journal is not None:
            sink = watch.journal
            if _active is not None and _active.rollback is not None and sink not in _active.rollback:
                _active.rollback[sink] = sink._savepoint()
            sink._capture_change(change)
        current = link.owner if link is not None else None


def _recorded_changes(effects: list[_Effect] | tuple[_Effect, ...]) -> tuple[ModelChange, ...]:
    """One recorder item per maintained operation. Replay retains every write."""
    return tuple(e.change for i, e in enumerate(effects)
                 if e.group is None or i == 0 or e.group is not effects[i - 1].group)


class ChangeRecorder:
    """Capture native changes. Keep a published ModelEdit to replay it after close."""

    def __init__(self, root: object) -> None:
        _require_atomic_idle()
        self._stream: ModelChanges | None = _mutable_stream(root)
        self._effects: list[_Effect] = []
        self._transactions: list[ModelEdit] = []
        self._start = 0
        watch = self._stream._watch
        if watch.captures is None:
            watch.captures = set()
        watch.captures.add(self)
        _attach(self._stream)

    @classmethod
    def open(cls, root: object) -> ChangeRecorder:
        return cls(root)

    @classmethod
    def capture(cls, root: object, body: Callable[[], Any]) -> ModelEdit:
        """Return one detached transaction, even for an empty action."""
        if _active is not None:
            raise RuntimeError("Open the capture outside the atomic edit.")
        with cls.open(root) as recorder:
            body()
            return recorder.publish_transaction()

    def __enter__(self) -> ChangeRecorder:
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    @property
    def changes(self) -> tuple[ModelChange, ...]:
        return _recorded_changes(self._effects)

    @property
    def transactions(self) -> tuple[ModelEdit, ...]:
        return tuple(self._transactions)

    def publish_transaction(self) -> ModelEdit:
        _require_atomic_idle()
        if self._stream is None:
            raise RuntimeError("Recorder is closed.")
        transaction = ModelEdit(self._stream.model, tuple(self._effects[self._start:]))
        if self._start < len(self._effects):
            self._transactions.append(transaction)
        self._start = len(self._effects)
        return transaction

    def clear(self) -> None:
        _require_atomic_idle()
        self._effects.clear()
        self._transactions.clear()
        self._start = 0

    def close(self) -> None:
        if self._stream is None:
            return
        watch = self._stream._watch
        _require_atomic_idle()
        if watch.captures and self in watch.captures:
            watch.captures.remove(self)
            if not watch.captures:
                watch.captures = None
            _detach(self._stream)
            self._stream = None
            self.clear()

    def _capture(self, effects: tuple[_Effect, ...]) -> None:
        if self._stream is not None:
            self._effects.extend(effects)


class UndoHistory:
    """Open one live undo stack per mutable root."""

    def __init__(self, root: object, max_steps: int | None = None) -> None:
        if max_steps is not None and (type(max_steps) is not int or max_steps < 1):
            raise ValueError("max_steps must be a positive integer.")
        _require_atomic_idle()
        self._stream: ModelChanges | None = _mutable_stream(root)
        if self._stream._watch.undo_history is not None:
            raise RuntimeError("An undo history is already open for this root.")
        self._done: list[tuple[_Effect, ...]] = []
        self._undone: list[tuple[_Effect, ...]] = []
        self._pending: list[_Effect] = []
        self._moving = False
        self._limit = max_steps
        self._stream._watch.undo_history = self
        _attach(self._stream)

    @classmethod
    def open(cls, root: object, max_steps: int | None = None) -> UndoHistory:
        return cls(root, max_steps)

    def __enter__(self) -> UndoHistory:
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    @property
    def can_undo(self) -> bool:
        return bool(self._done) and not self._pending and not self._moving and _valid(self._done[-1], True)

    @property
    def can_redo(self) -> bool:
        return bool(self._undone) and not self._pending and not self._moving and _valid(self._undone[-1], False)

    def close(self) -> None:
        if self._stream is not None:
            self.clear()
            self._stream._watch.undo_history = None
            _detach(self._stream)
            self._stream = None

    def clear(self) -> None:
        _require_atomic_idle()
        if self._moving:
            raise RuntimeError("Cannot clear history during replay.")
        self._done.clear()
        self._undone.clear()
        self._pending.clear()
        _touched.discard(self)

    def _capture(self, effects: tuple[_Effect, ...]) -> None:
        if self._stream is not None and not self._moving:
            self._pending.extend(effects)
            _touched.add(self)

    def _finish(self) -> None:
        if self._stream is None or not self._pending or self._stream.is_editing or _deliveries:
            return
        self._done.append(tuple(self._pending))
        self._pending.clear()
        if self._limit and len(self._done) > self._limit:
            del self._done[0]
        self._undone.clear()
        _touched.discard(self)

    def undo(self) -> UndoResult:
        return self._move(self._done, self._undone, True)

    def redo(self) -> UndoResult:
        return self._move(self._undone, self._done, False)

    def _move(self, source: list[tuple[_Effect, ...]], destination: list[tuple[_Effect, ...]],
              undo: bool) -> UndoResult:
        stream = self._stream
        if stream is None:
            return "empty"
        if stream.is_editing or _active or _deliveries or self._moving:
            raise RuntimeError("Cannot replay during an edit or delivery.")
        if not source:
            return "empty"
        step = source[-1]
        if not _valid(step, undo):
            return "stale"
        def applied(sequence: tuple[_Effect, ...]) -> None:
            destination.append(source.pop())
            if _recording:
                _record(stream.model, sequence)

        with stream.edit():
            self._moving = True
            try:
                _replay(step, undo, applied)
            except BaseException as error:
                # Notifications follow the full sequence. An observer failure leaves the move intact.
                if not source or source[-1] is not step:
                    raise
                self._done.clear()
                self._undone.clear()
                raise RuntimeError("Replay interrupted. Some writes may have been applied. History cleared.") from error
            finally:
                self._moving = False
        return "applied"


def _collect_sessions(found: set[UndoHistory | ChangeRecorder], model: object) -> None:
    # A later write in this atomic edit or replay may move the source to another tree.
    current: object | None = model
    while current is not None:
        link = _link_of(current)
        watch = _watch_at(current, link)
        if watch is not None and watch.undo_history is not None:
            found.add(watch.undo_history)
        if watch is not None and watch.captures:
            found.update(watch.captures)
        current = link.owner if link is not None else None


def _deliver(effects: tuple[_Effect, ...], replayed: bool,
             captures: list[_Capture] | None, origin: object | None = None,
             paths: list[list[object]] | None = None) -> None:
    global _deliveries
    _deliveries += 1
    try:
        if _managed and captures is not None:
            # A mutator's effects stay together, even inside a multi-root edit or replay.
            for i, capture in enumerate(captures):
                end = captures[i + 1].first if i + 1 < len(captures) else len(effects)
                if capture.first == end:
                    continue
                mutation = effects[capture.first:end]
                for session in capture.sessions:
                    session._capture(mutation)
        elif _managed and origin is not None:
            # An ordinary write is a single mutation delivered immediately.
            found: set[UndoHistory | ChangeRecorder] = set()
            _collect_sessions(found, origin)
            for effect in effects:
                if not effect.inverse:
                    _collect_sessions(found, effect.change.source)
            for session in found:
                session._capture(effects)
        if _listening:
            _notify(effects, replayed, paths)
    finally:
        _deliveries -= 1
        if not _deliveries:
            for history in tuple(_touched):
                history._finish()


def _valid(effects: tuple[_Effect, ...], undo: bool) -> bool:
    plan = ReplayPlan()
    return all(plan.accept(_invert(e.change) if undo else e.change, e)
               for e in (reversed(effects) if undo else iter(effects)))


class ModelEdit:
    """Everything one edit changed. A recorded edit can be undone and redone."""

    __slots__ = ("origin", "_effects")

    def __init__(self, origin: object, effects: tuple[_Effect, ...]) -> None:
        self.origin = origin
        self._effects = effects

    @property
    def changes(self) -> tuple[ModelChange, ...]:
        return _recorded_changes(self._effects)

    @property
    def can_undo(self) -> bool:
        return _valid(self._effects, True)

    @property
    def can_redo(self) -> bool:
        return _valid(self._effects, False)

    def undo(self) -> None:
        """Reject a stale edit before changing the model."""
        _replay(self._effects, True)

    def redo(self) -> None:
        """Applies the edit again after it was undone."""
        _replay(self._effects, False)


class ModelChanges:
    """Observation and recording handle of one model object."""

    __slots__ = ("model", "_history", "_watch", "__weakref__")

    def __init__(self, model: object) -> None:
        self.model = model
        self._history: list[ModelEdit] | None = None
        self._watch = _watch_of(model)

    def maintain(self, property: str, rule: ModelChangeListener) -> Callable[[], None]:
        """Maintain dependent state after each local scalar, single contained child or ordinary positional list write."""
        global _listening
        _require_atomic_idle()
        owner = type(self.model)
        if not getattr(owner, "_vmf_atomic_edits", False) or property not in getattr(owner, "_vmf_maintenance_sources", ()):
            raise ValueError("Expected a writable scalar, single contained child or ordinary positional list.")
        if not callable(rule) or inspect.iscoroutinefunction(rule):
            raise TypeError("Maintenance rules must be synchronous.")
        watch = self._watch
        if watch.rules is None:
            watch.rules = {}
        rules = watch.rules
        if property in rules:
            raise RuntimeError("Duplicate maintenance rule.")
        item = _Rule(rule)
        rules[property] = item
        _listening += 1
        watch.counts.listeners += 1
        _track_watch(self.model, watch.counts)

        def _unsubscribe() -> None:
            global _listening
            _require_atomic_idle()
            if rules.get(property) is not item:
                return
            del rules[property]
            if not watch.counts.collected:
                _listening -= 1
                watch.counts.listeners -= 1
                _untrack_watch_if_idle(watch.counts)

        return _unsubscribe

    def after_edit(self, listener: Callable[[EditBatch], None]) -> Callable[[], None]:
        """Observe nonempty explicit scopes on this root. Call the result to unsubscribe."""
        watch = self._watch
        _require_atomic_idle()
        registration = _Completion(listener)
        watch.completions += (registration,)

        def unsubscribe() -> None:
            _require_atomic_idle()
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
    def atomic_edit(self, body: Callable[[], T]) -> T: ...

    @overload
    def atomic_edit(self, body: None = None) -> ContextManager[None]: ...

    def atomic_edit(self, body: Callable[[], T] | None = None) -> T | ContextManager[None]:
        """Group synchronous model changes. A body failure silently restores fields,
        lists, managed maps, sets, containment and reciprocal references. All reciprocal
        endpoints must belong to this root. Nested calls on the same root join the outer
        atomic body. Listeners run after commit.
        """
        if body is None:
            return self._atomic_scope()
        with self._atomic_scope():
            return _run_synchronous(body)

    @contextmanager
    def _atomic_scope(self) -> Iterator[None]:
        global _active, _atomic_root
        if _maintenance or _query_depth:
            raise RuntimeError("Cannot start an atomic edit inside a rule or query.")
        if getattr(type(self.model), "_vmf_atomic_edits", False) is not True:
            raise RuntimeError("Atomic edits require a supported generated mutable root.")
        if _atomic_root is not None:
            if _atomic_root is not self.model or _active is None:
                raise RuntimeError("Cannot start a different atomic edit.")
            yield
            return
        _vmf_require_editable()
        with self._edit_scope():
            frame = Frame(self.model, atomic=True)
            _active = frame
            _atomic_root = self.model
            try:
                try:
                    yield
                    if frame.rule_failure is not None:
                        raise frame.rule_failure
                except BaseException:
                    _active = None
                    for effect in reversed(frame.effects):
                        effect.undo()
                    if frame.rollback:
                        for restore in frame.rollback.values():
                            restore()
                    raise
                _active = None
                _complete(frame)
            finally:
                _atomic_root = None

    @overload
    def edit(self, body: Callable[[], T]) -> T: ...

    @overload
    def edit(self, body: None = None) -> ContextManager[None]: ...

    def edit(self, body: Callable[[], T] | None = None) -> T | ContextManager[None]:
        """Group recursive notifications for a synchronous action or with block.

        Enabled undo history uses the outer scope as one step. Live listeners
        and manual recording keep their own timing. Use self.atomic_edit for rollback.
        """
        if body is None:
            return self._edit_scope()
        with self._edit_scope():
            return _run_synchronous(body)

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
                if watch.undo_history is not None:
                    watch.undo_history._finish()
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
            if watch.undo_history is not None:
                watch.undo_history._finish()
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
        _require_atomic_idle()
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
            _require_atomic_idle()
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
        """Deprecated. Use ChangeRecorder.open or UndoHistory.open."""
        global _recording
        _require_atomic_idle()
        counts = self._watch.counts
        if self._watch.recorder is None:
            _recording += 1
            counts.recording += 1
            _track_watch(self.model, counts)
        self._watch.recorder = self

    def stop(self) -> None:
        """Deprecated. Close the recording session instead."""
        global _recording
        _require_atomic_idle()
        counts = self._watch.counts
        if self._watch.recorder is not None:
            if not counts.collected:
                _recording -= 1
                counts.recording -= 1
                _untrack_watch_if_idle(counts)
            self._watch.recorder = None

    @property
    def is_recording(self) -> bool:
        """Deprecated. Use an owned ChangeRecorder."""
        return self._watch.recorder is self

    @property
    def history(self) -> tuple[ModelEdit, ...]:
        """Deprecated. Use ChangeRecorder.transactions."""
        return tuple(self._history or ())

    def clear(self) -> None:
        _require_atomic_idle()
        """Deprecated. Use ChangeRecorder.clear."""
        self._history = None

    def _vmf_record(self, completed: ModelEdit) -> None:
        if self._history is None:
            self._history = []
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
        if _listening or _managed:
            _deliver(effects, False, frame.captures, frame.origin, frame.paths)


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


def _notify(effects: tuple[_Effect, ...], replayed: bool, paths: list[list[object]] | None = None) -> None:
    global _delivery_order
    failure: BaseException | None = None
    count = len(effects)
    for index in range(count):
        change = effects[index].change
        if replayed:
            change = replace(change, is_replay=True)
        # A listener on the child can trigger another notification before we reach its parent.
        order = _delivery_order
        if order is not None:
            _delivery_order = order + 1
        parents = iter(paths[index]) if paths is not None else None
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
            # Ordinary delivery follows moves made by a live listener.
            current = next(parents, None) if parents is not None else (link.owner if link is not None else None)
    if failure is not None:
        raise failure


def _replay(effects: tuple[_Effect, ...], backwards: bool,
            applied: Callable[[tuple[_Effect, ...]], None] | None = None) -> None:
    global _replaying
    if _query_depth or _maintenance or _atomic_root is not None or _active is not None or _replaying:
        raise RuntimeError("Cannot replay inside another edit.")
    sequence = tuple(replace(e, undo=e.redo, redo=e.undo, change=_invert(e.change))
                     for e in reversed(effects)) if backwards else effects
    # Undo and redo of the same step count as distinct operations in another recorder.
    if any(e.group is not None for e in sequence):
        groups: dict[object, object] = {}
        sequence = tuple(replace(e, group=groups.setdefault(e.group, object())) if e.group is not None else e
                         for e in sequence)
    if applied is None and not _valid(sequence, False):
        raise ValueError("Stale model edit.")
    captures: list[_Capture] | None = [] if _managed else None
    _replaying = True
    try:
        for i, eff in enumerate(sequence):
            if captures is not None:
                if i == 0 or eff.mutation is not sequence[i - 1].mutation:
                    captures.append(_Capture(i, set()))
                if not eff.inverse:
                    _collect_sessions(captures[-1].sessions, eff.change.source)
            eff.redo()
            if _journals and not eff.inverse and not eff.journal_opposite:
                _capture_journal(replace(eff.change, is_replay=True))
        if applied is not None:
            applied(sequence)
    finally:
        _replaying = False
    if sequence and (_listening or _managed):
        _deliver(sequence, True, captures)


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
