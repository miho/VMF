"""Single-writer journal exchange, independent of the RPC library."""

from __future__ import annotations

from contextlib import contextmanager
from typing import Callable, Generic, Iterator, TypeVar

from vmf_runtime import Journal, deep_copy

T = TypeVar("T")


class JournalSession(Generic[T]):
    """A private replica with one outstanding proposal and a one-reply retry window."""

    def __init__(self, journal: Journal[T], checkpoint: T, sequence: int = 0):
        self._journal = journal
        self._model = journal.copy_checkpoint(checkpoint, sequence)
        self._sequence = sequence
        self._pending: tuple[str, T, int] | None = None
        self._last: tuple[str, str] | None = None
        self._busy = False

    @property
    def sequence(self) -> int:
        return self._sequence

    @property
    def pending(self) -> str | None:
        """Resend this exact document after an ambiguous transport failure."""
        return self._pending[0] if self._pending else None

    def snapshot(self) -> T:
        return deep_copy(self._model, self._journal.registry)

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

    def receive(self, text: str, respond: Callable[[T], None] = lambda _: None) -> str:
        """Validate a proposal, optionally record a reply edit, then commit both."""
        with self._guard():
            if self._last and text == self._last[0]:
                return self._last[1]
            model, sequence = self._journal.replay(self._model, self._sequence, text)
            if sequence == self._sequence:
                raise ValueError("An exchange needs a nonempty proposal")
            reply, self._model, self._sequence = self._journal.record_frame_with_result(model, sequence, respond)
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
