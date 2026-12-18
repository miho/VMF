"""Durable single-writer client for the loopback workflow example."""

from __future__ import annotations

import argparse
from contextlib import closing
from hashlib import sha256
from pathlib import Path
import sqlite3

import grpc

from probe.transport.model import JournalPacket
from probe.workflow.model import CheckpointRequest, Workflow
from server import CHECKPOINT, JOURNAL, PACKET, REQUEST, ROOT, from_wire, to_wire
from vmf_runtime import JournalConflict
from vmf_sync import JournalCheckpoint, JournalClientState, JournalSession

State = JournalClientState[Workflow]


def checksum(snapshot: bytes, pending: str | None) -> bytes:
    # Detect accidental damage, including an outstanding request becoming NULL.
    payload = b"\x00" if pending is None else b"\x01" + pending.encode("utf-8")
    return sha256(len(snapshot).to_bytes(8, "big") + snapshot + payload).digest()


class ClientStore:
    """One active client and a separate archive for requests with an unknown outcome."""

    def __init__(self, path: Path):
        self.path = path
        self._revision: int | None = None
        with closing(sqlite3.connect(path)) as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS client (
                    slot INTEGER PRIMARY KEY CHECK (slot = 1), revision INTEGER NOT NULL,
                    snapshot BLOB NOT NULL, pending TEXT, digest BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS unresolved (
                    revision INTEGER PRIMARY KEY, snapshot BLOB NOT NULL,
                    pending TEXT NOT NULL, digest BLOB NOT NULL);
            """)

    @staticmethod
    def _decode(snapshot: bytes, pending: str | None, digest: bytes) -> State:
        if checksum(snapshot, pending) != digest:
            raise ValueError("Damaged client record")
        return State(from_wire(CHECKPOINT.deserialize(snapshot)), pending)

    def load(self) -> State | None:
        with closing(sqlite3.connect(self.path)) as db:
            row = db.execute("SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1").fetchone()
        saved = self._decode(*row[1:]) if row is not None else None
        # A later inspection must never refresh an old session's write permission.
        if self._revision is None:
            self._revision = row[0] if row is not None else 0
        return saved

    def archived(self) -> list[State]:
        with closing(sqlite3.connect(self.path)) as db:
            return [self._decode(*row) for row in db.execute(
                "SELECT snapshot, pending, digest FROM unresolved ORDER BY revision")]

    def save(self, value: State, unresolved: State | None) -> None:
        if self._revision is None:
            raise RuntimeError("Load the client record before saving")
        data = CHECKPOINT.serialize(to_wire(value.checkpoint))
        if value.pending is not None:
            PACKET.serialize(JournalPacket(document=value.pending))
        fields = (data, value.pending, checksum(data, value.pending))
        with closing(sqlite3.connect(self.path)) as db, db:
            if unresolved is not None:
                # Archive the exact stored bytes in the same transaction as the replacement.
                copied = db.execute("""INSERT INTO unresolved
                    SELECT revision, snapshot, pending, digest FROM client
                    WHERE slot = 1 AND revision = ? AND pending = ?""", (self._revision, unresolved.pending))
                if copied.rowcount != 1:
                    raise JournalConflict("The pending client record changed")
            if self._revision == 0:
                db.execute("INSERT INTO client VALUES (1, 1, ?, ?, ?)", fields)
            else:
                changed = db.execute("""UPDATE client SET revision = revision + 1,
                    snapshot = ?, pending = ?, digest = ? WHERE slot = 1 AND revision = ?""",
                                     (*fields, self._revision))
                if changed.rowcount != 1:
                    raise JournalConflict("Another client changed this database")
        self._revision += 1


class WorkflowClient:
    def __init__(self, channel: grpc.Channel, database: Path):
        self.store = ClientStore(database)
        self._get = channel.unary_unary("/vmf.sync.JournalSync/GetCheckpoint",
                                        REQUEST.serialize, CHECKPOINT.deserialize)
        self._exchange = channel.stream_stream("/vmf.sync.JournalSync/Exchange",
                                               PACKET.serialize, PACKET.deserialize)
        saved = self.store.load()
        if saved is None:
            saved = State(self.fetch(), None)
        self.session = JournalSession.open_client(JOURNAL, ROOT, saved, self.store.save)

    def fetch(self) -> JournalCheckpoint[Workflow]:
        return from_wire(self._get(CheckpointRequest(root=ROOT), timeout=10))

    def submit(self) -> str:
        """A lost connection or an expired retry leaves the original proposal on disk."""
        text = self.session.pending
        if text is None:
            raise RuntimeError("No outstanding proposal")
        reply, = self._exchange(iter([JournalPacket(document=text)]), timeout=10)
        if reply.document is None:
            raise ValueError("Missing reply document")
        return reply.document

    def retry(self) -> None:
        self.session.confirm(self.submit())

    def rename(self, title: str) -> None:
        self.session.prepare(lambda w: setattr(w.steps[0], "title", title))
        self.retry()

    def accept_remote(self, expected_sequence: int) -> None:
        """Use only after inspecting both states and deciding to archive the outstanding edit."""
        latest = self.fetch()
        if latest.sequence != expected_sequence:
            raise JournalConflict("The authority changed since inspection")
        self.session.resolve_pending(latest)


def main() -> None:
    parser = argparse.ArgumentParser(description="Resume a workflow editor with its own local database.")
    parser.add_argument("address")
    parser.add_argument("database", type=Path)
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("rename").add_argument("title")
    commands.add_parser("retry")
    commands.add_parser("catch-up")
    commands.add_parser("inspect")
    commands.add_parser("accept-remote").add_argument("sequence", type=int)
    args = parser.parse_args()
    with grpc.insecure_channel(args.address) as channel:
        try:
            client = WorkflowClient(channel, args.database)
            if args.action == "rename":
                client.rename(args.title)
            elif args.action == "retry":
                client.retry()
            elif args.action == "catch-up":
                client.session.recover(client.fetch())
            elif args.action == "accept-remote":
                client.accept_remote(args.sequence)
            else:
                print("Local pending request", client.session.pending)
                latest = client.fetch()
                print("Remote", latest.sequence, [(s.code, s.title) for s in latest.state.steps])
                for entry in client.store.archived():
                    print("Unresolved at", entry.checkpoint.sequence, entry.pending)
            print("Committed", client.session.sequence, [(s.code, s.title) for s in client.session.snapshot().steps])
        except grpc.RpcError as error:
            parser.exit(1, f"{error.code()} {error.details()}. Inspect client state before retrying.\n")
        except (ValueError, RuntimeError, sqlite3.Error) as error:
            parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
