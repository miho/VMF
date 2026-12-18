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


class JournalSession(Generic[T]):
    """A private replica with one outstanding proposal and a one-reply retry window."""

    def __init__(self, journal: Journal[T], checkpoint: T, sequence: int = 0):
        self._journal = journal
        self._model = journal.copy_checkpoint(checkpoint, sequence)
        self._sequence = sequence
        self._pending: tuple[str, T, int] | None = None
        self._last: tuple[str, str] | None = None
        self._busy = False

    @classmethod
    def from_checkpoint(cls, journal: Journal[T], root: str, value: JournalCheckpoint[T]) -> JournalSession[T]:
        """Bootstrap from a trusted source, pinning the expected history and root locally."""
        if (value.model != journal.model or type(value.version) is not int or value.version != journal.version
                or value.checkpoint != journal.checkpoint or value.root != root):
            raise JournalConflict("Checkpoint belongs to another journal or root")
        if value.state is None or journal.root_id(value.state) != root:
            raise ValueError("Invalid checkpoint root")
        return cls(journal, value.state, value.sequence)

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
        with self._guard():
            next_session = JournalSession.from_checkpoint(self._journal, self._journal.root_id(self._model), value)
            if type(next_session._model) is not type(self._model) or next_session.sequence < self._sequence:
                raise JournalConflict("Incompatible or older checkpoint")
            if next_session.sequence == self._sequence:
                if not self._journal.same_state(self._model, next_session._model):
                    raise JournalConflict("Divergent state at the same sequence")
                return False
            self._model, self._sequence = next_session._model, next_session.sequence
            self._last = None
            return True

    @contextmanager
    def _guard(self) -> Iterator[None]:
        if self._busy or self._pending:
            raise RuntimeError("Journal exchange in progress")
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
            self._pending = text, model, sequence
            return text

    def receive(self, text: str, respond: Callable[[T], None] = lambda _: None, *,
                persist: Callable[[JournalCheckpoint[T], str], object] | None = None) -> str:
        """Persist the detached result and reply synchronously before making either visible."""
        with self._guard():
            if self._last and text == self._last[0]:
                return self._last[1]
            model, sequence = self._journal.replay(self._model, self._sequence, text)
            if sequence == self._sequence:
                raise ValueError("An exchange needs a nonempty proposal")
            reply, updated, end = self._journal.record_frame_with_result(model, sequence, respond)
            if persist is not None:
                result = persist(self._detached(updated, end), reply)
                if inspect.isawaitable(result):
                    if inspect.iscoroutine(result):
                        result.close()
                    raise TypeError("Checkpoint persistence must be synchronous")
            self._model, self._sequence = updated, end
            self._last = text, reply
            return reply

    def confirm(self, reply: str) -> None:
        """Advance only when a reply validates against the staged checkpoint."""
        if not self._pending:
            raise RuntimeError("No outstanding proposal")
        _, model, sequence = self._pending
        self._model, self._sequence = self._journal.replay(model, sequence, reply)
        self._pending = self._last = None

    def reject(self) -> None:
        """Discard a proposal only after the receiver definitively refused it."""
        if not self._pending:
            raise RuntimeError("No outstanding proposal")
        self._pending = None
