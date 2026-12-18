"""Single-writer journal exchange, independent of the RPC library."""

from __future__ import annotations

from contextlib import contextmanager
from dataclasses import dataclass
import inspect
from typing import Callable, Generic, Iterator, TypeVar

from vmf_runtime import Journal, JournalConflict, deep_copy

T = TypeVar("T")


@dataclass(frozen=True)
class JournalCheckpoint(Generic[T]):
    """A detached committed graph and its position in one journal history."""

    model: str
    version: int
    root: str
    checkpoint: str
    sequence: int
    state: T


@dataclass(frozen=True)
class JournalClientState(Generic[T]):
    """The committed checkpoint and the exact outstanding document, if any."""

    checkpoint: JournalCheckpoint[T]
    pending: str | None


ClientStore = Callable[[JournalClientState[T], JournalClientState[T] | None], bool | None]


def _check_persistence(result: object) -> None:
    if result is False:
        raise RuntimeError("Checkpoint persistence failed")
    if inspect.isawaitable(result):
        if inspect.iscoroutine(result):
            result.close()
        raise TypeError("Checkpoint persistence must be synchronous")


class JournalSession(Generic[T]):
    """A private replica with one outstanding proposal and a one-reply retry window."""

    def __init__(self, journal: Journal[T], checkpoint: T, sequence: int = 0):
        self._journal = journal
        self._model = journal.copy_checkpoint(checkpoint, sequence)
        self._sequence = sequence
        self._pending: tuple[str, T, int] | None = None
        self._last: tuple[str, str] | None = None
        self._busy = False
        self._store: ClientStore[T] | None = None

    @classmethod
    def from_checkpoint(cls, journal: Journal[T], root: str, value: JournalCheckpoint[T]) -> JournalSession[T]:
        """Bootstrap from a trusted source, pinning the expected history and root locally."""
        if (value.model != journal.model or type(value.version) is not int or value.version != journal.version
                or value.checkpoint != journal.checkpoint or value.root != root):
            raise JournalConflict("Checkpoint belongs to another journal or root")
        if value.state is None or journal.root_id(value.state) != root:
            raise ValueError("Invalid checkpoint root")
        return cls(journal, value.state, value.sequence)

    @classmethod
    def open_client(cls, journal: Journal[T], root: str, saved: JournalClientState[T],
                    store: ClientStore[T]) -> JournalSession[T]:
        """Validate and persist the initial record. Use resume_client for an existing record."""
        session = cls.resume_client(journal, root, saved, store)
        session._save(session._model, session.sequence, saved.pending)
        return session

    @classmethod
    def resume_client(cls, journal: Journal[T], root: str, saved: JournalClientState[T],
                      store: ClientStore[T]) -> JournalSession[T]:
        """Resume the store's current record without writing it or sending a request."""
        if not callable(store):
            raise TypeError("A durable client needs a store")
        session = cls.from_checkpoint(journal, root, saved.checkpoint)
        if saved.pending is not None:
            if not isinstance(saved.pending, str):
                raise TypeError("Invalid pending document")
            model, end = journal.replay(session._model, session.sequence, saved.pending)
            if end != session.sequence + 1:
                raise ValueError("A pending proposal needs exactly one frame")
            session._pending = saved.pending, model, end
        session._store = store
        return session

    def _save(self, model: T, sequence: int, pending: str | None, *, archive: bool = False) -> None:
        if self._store is not None:
            next_state = JournalClientState(self._detached(model, sequence), pending)
            unresolved = JournalClientState(self.checkpoint(), self.pending) if archive else None
            _check_persistence(self._store(next_state, unresolved))

    @property
    def sequence(self) -> int:
        return self._sequence

    @property
    def pending(self) -> str | None:
        """Resend this exact document after an ambiguous transport failure."""
        return self._pending[0] if self._pending else None

    def snapshot(self) -> T:
        return deep_copy(self._model, self._journal.registry)

    def _detached(self, state: T, sequence: int) -> JournalCheckpoint[T]:
        journal = self._journal
        return JournalCheckpoint(journal.model, journal.version, journal.root_id(state), journal.checkpoint,
                                 sequence, deep_copy(state, journal.registry))

    def checkpoint(self) -> JournalCheckpoint[T]:
        """Export only committed state, even when a proposal is outstanding."""
        return self._detached(self._model, self._sequence)

    def recover(self, value: JournalCheckpoint[T]) -> bool:
        """Replace a lagging replica atomically. An identical checkpoint is a no-op."""
        return self._install(value, resolve=False)

    def resolve_pending(self, value: JournalCheckpoint[T]) -> None:
        """Explicitly accept a newer checkpoint and archive an unresolved proposal atomically."""
        if self._store is None:
            raise RuntimeError("Resolution requires a durable client")
        self._install(value, resolve=True)

    def _install(self, value: JournalCheckpoint[T], *, resolve: bool) -> bool:
        with self._guard(require_pending=resolve):
            next_session = JournalSession.from_checkpoint(self._journal, self._journal.root_id(self._model), value)
            if type(next_session._model) is not type(self._model) or next_session.sequence < self._sequence:
                raise JournalConflict("Incompatible or older checkpoint")
            if next_session.sequence == self._sequence:
                if resolve:
                    raise JournalConflict("Resolution requires a newer checkpoint")
                if not self._journal.same_state(self._model, next_session._model):
                    raise JournalConflict("Divergent state at the same sequence")
                return False
            self._save(next_session._model, next_session.sequence, None, archive=resolve)
            self._model, self._sequence = next_session._model, next_session.sequence
            self._pending = self._last = None
            return True

    @contextmanager
    def _guard(self, *, require_pending: bool = False) -> Iterator[None]:
        if self._busy or (self._pending is not None and not require_pending):
            raise RuntimeError("Journal exchange in progress")
        if require_pending and self._pending is None:
            raise RuntimeError("No outstanding proposal")
        self._busy = True
        try:
            yield
        finally:
            self._busy = False

    def prepare(self, edit: Callable[[T], None]) -> str:
        """Stage a change without advancing the committed model."""
        with self._guard():
            text, model, sequence = self._journal.record_frame_with_result(self._model, self._sequence, edit)
            if sequence == self._sequence:
                raise ValueError("An exchange needs a nonempty proposal")
            self._save(self._model, self._sequence, text)
            self._pending = text, model, sequence
            return text

    def receive(self, text: str, respond: Callable[[T], None] = lambda _: None, *,
                persist: Callable[[JournalCheckpoint[T], str], bool | None] | None = None) -> str:
        """Persist the detached result and reply synchronously. Raise or return False to abort."""
        with self._guard():
            if self._store is not None:
                raise RuntimeError("A durable client cannot receive proposals")
            if self._last and text == self._last[0]:
                return self._last[1]
            model, sequence = self._journal.replay(self._model, self._sequence, text)
            if sequence == self._sequence:
                raise ValueError("An exchange needs a nonempty proposal")
            reply, updated, end = self._journal.record_frame_with_result(model, sequence, respond)
            if persist is not None:
                _check_persistence(persist(self._detached(updated, end), reply))
            self._model, self._sequence = updated, end
            self._last = text, reply
            return reply

    def confirm(self, reply: str) -> None:
        """Advance only when a reply validates against the staged checkpoint."""
        with self._guard(require_pending=True):
            assert self._pending is not None
            _, model, sequence = self._pending
            updated, end = self._journal.replay(model, sequence, reply)
            self._save(updated, end, None)
            self._model, self._sequence = updated, end
            self._pending = self._last = None

    def reject(self) -> None:
        """Discard a proposal only after the receiver definitively refused it."""
        with self._guard(require_pending=True):
            self._save(self._model, self._sequence, None)
            self._pending = None
