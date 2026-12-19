"""Durable single-writer client for the loopback workflow example."""

from __future__ import annotations

import argparse
from contextlib import closing
from hashlib import sha256
import os
from pathlib import Path
import re
import sqlite3
import sys

import grpc

from probe.transport.model import JournalPacket
from probe.workflow.model import CheckpointRequest, Workflow
from server import CHECKPOINT, PACKET, REQUEST, ROOT, from_wire, journal_for, to_wire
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
        self.path = path.resolve()
        self._revision: int | None = None

    @staticmethod
    def _decode(revision: int, snapshot: bytes, pending: str | None, digest: bytes) -> State:
        if (type(revision) is not int or revision < 1 or not isinstance(snapshot, bytes)
                or not isinstance(digest, bytes) or (pending is not None and not isinstance(pending, str))
                or checksum(snapshot, pending) != digest):
            raise ValueError("Damaged client record")
        return State(from_wire(CHECKPOINT.deserialize(snapshot)), pending)

    def _read(self, *, archive: bool) -> tuple[int, State | None, list[State]]:
        if not self.path.exists():
            return 0, None, []
        with closing(sqlite3.connect(self.path.as_uri() + "?mode=ro", uri=True)) as db:
            db.execute("BEGIN")  # Read the active record and archive at the same revision.
            row = db.execute("SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1").fetchone()
            if row is None:
                raise ValueError("Missing client record")
            history = []
            if archive:
                for entry in db.execute("SELECT revision, snapshot, pending, digest FROM unresolved ORDER BY revision"):
                    if entry[2] is None:
                        raise ValueError("Damaged archived request")
                    history.append(self._decode(*entry))
        return row[0], self._decode(*row), history

    def inspect(self) -> tuple[int, State | None, list[State]]:
        """Read a consistent view without creating a database or acquiring a writer revision."""
        return self._read(archive=True)

    def load(self) -> State | None:
        revision, saved, _ = self._read(archive=False)
        # A later inspection must never refresh an old session's write permission.
        if self._revision is None:
            self._revision = revision
        return saved

    def archived(self) -> list[State]:
        return self.inspect()[2]

    @property
    def revision(self) -> int | None:
        return self._revision

    def save(self, value: State, unresolved: State | None) -> None:
        if self._revision is None:
            raise RuntimeError("Load the client record before saving")
        data = CHECKPOINT.serialize(to_wire(value.checkpoint))
        if value.pending is not None:
            PACKET.serialize(JournalPacket(document=value.pending))
        fields = (data, value.pending, checksum(data, value.pending))
        mode = "rwc" if self._revision == 0 else "rw"
        with closing(sqlite3.connect(self.path.as_uri() + "?mode=" + mode, uri=True)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            if self._revision == 0:
                db.execute("""CREATE TABLE IF NOT EXISTS client (
                    slot INTEGER PRIMARY KEY CHECK (slot = 1), revision INTEGER NOT NULL,
                    snapshot BLOB NOT NULL, pending TEXT, digest BLOB NOT NULL)""")
                db.execute("""CREATE TABLE IF NOT EXISTS unresolved (
                    revision INTEGER PRIMARY KEY, snapshot BLOB NOT NULL,
                    pending TEXT NOT NULL, digest BLOB NOT NULL)""")
            if unresolved is not None:
                # Archive the exact stored bytes in the same transaction as the replacement.
                copied = db.execute("""INSERT INTO unresolved
                    SELECT revision, snapshot, pending, digest FROM client
                    WHERE slot = 1 AND revision = ? AND pending = ?""", (self._revision, unresolved.pending))
                if copied.rowcount != 1:
                    raise JournalConflict("The pending client record changed")
            if self._revision == 0:
                changed = db.execute("INSERT INTO client VALUES (1, 1, ?, ?, ?) ON CONFLICT(slot) DO NOTHING", fields)
            else:
                changed = db.execute("""UPDATE client SET revision = revision + 1,
                    snapshot = ?, pending = ?, digest = ? WHERE slot = 1 AND revision = ?""",
                                     (*fields, self._revision))
            if changed.rowcount != 1:
                raise JournalConflict("Another client changed this database")
        self._revision += 1


def connect(address: str, directory: str | None) -> grpc.Channel:
    if directory is None and re.fullmatch(r"127\.0\.0\.1:[0-9]+", address):
        return grpc.insecure_channel(address)
    if not directory or not re.fullmatch(r"https://[A-Za-z0-9.-]+:[0-9]+", address):
        raise ValueError("Provide an https://host:port address and VMF_SYNC_TLS_DIR together")
    path = Path(directory)
    credentials = grpc.ssl_channel_credentials((path / "ca.pem").read_bytes(),
                                               (path / "client.key").read_bytes(),
                                               (path / "client.pem").read_bytes())
    return grpc.secure_channel(address.removeprefix("https://"), credentials)


def fetch_checkpoint(channel: grpc.Channel) -> JournalCheckpoint[Workflow]:
    get = channel.unary_unary("/vmf.sync.JournalSync/GetCheckpoint", REQUEST.serialize, CHECKPOINT.deserialize)
    return from_wire(get(CheckpointRequest(root=ROOT), timeout=10))


class WorkflowClient:
    def __init__(self, channel: grpc.Channel, database: Path, *, bootstrap: bool = True):
        self.store = ClientStore(database)
        self._channel = channel
        self._exchange = channel.stream_stream("/vmf.sync.JournalSync/Exchange",
                                               PACKET.serialize, PACKET.deserialize)
        saved = self.store.load()
        if saved is None:
            if not bootstrap:
                raise RuntimeError("No local client record")
            initial = self.fetch()
            self._journal = journal_for(initial.checkpoint)
            self.session = JournalSession.open_client(self._journal, ROOT, State(initial, None), self.store.save)
        else:
            # Only a fresh bootstrap may learn the authority's history ID.
            self._journal = journal_for(saved.checkpoint.checkpoint)
            self.session = JournalSession.resume_client(self._journal, ROOT, saved, self.store.save)

    def fetch(self) -> JournalCheckpoint[Workflow]:
        return fetch_checkpoint(self._channel)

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

    def _require_pending(self, revision: int) -> None:
        if self.store.revision != revision or self.session.pending is None:
            raise JournalConflict("No outstanding request at the inspected revision")

    def accept_remote(self, expected_sequence: int, *, revision: int) -> None:
        """Use only after inspecting both states and deciding to archive the outstanding edit."""
        self._require_pending(revision)
        latest = self.fetch()
        if latest.sequence != expected_sequence:
            raise JournalConflict("The authority changed since inspection")
        self.session.resolve_pending(latest)

    def reject(self, revision: int) -> None:
        """Discard only an inspected, definitively refused proposal at the unchanged base."""
        self._require_pending(revision)
        base = JournalSession.from_checkpoint(self._journal, ROOT, self.session.checkpoint())
        if base.recover(self.fetch()):
            raise JournalConflict("The authority has advanced. Inspect the unresolved request")
        self.session.reject()


def inspect_client(channel: grpc.Channel, database: Path) -> None:
    revision, saved, archive = ClientStore(database).inspect()
    if saved is None:
        print("No local client record")
        return
    print("Local revision", revision)
    print("Local history", saved.checkpoint.checkpoint)
    print("Committed", saved.checkpoint.sequence, [(s.code, s.title) for s in saved.checkpoint.state.steps])
    print("Local pending request", saved.pending)
    for entry in archive:
        print("Unresolved at", entry.checkpoint.sequence, entry.pending)
    latest = fetch_checkpoint(channel)
    print("Remote history", latest.checkpoint)
    if latest.checkpoint != saved.checkpoint.checkpoint:
        print("Different history. Keep this database and bootstrap a new client file.")
    print("Remote", latest.sequence, [(s.code, s.title) for s in latest.state.steps])


def main() -> None:
    parser = argparse.ArgumentParser(description="Resume a workflow editor with its own local database.")
    parser.add_argument("address")
    parser.add_argument("database", type=Path)
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("rename").add_argument("title")
    commands.add_parser("retry")
    commands.add_parser("catch-up")
    commands.add_parser("inspect")
    commands.add_parser("reject", help="Discard a definitively refused request").add_argument("revision", type=int)
    accept = commands.add_parser("accept-remote", help="Archive the inspected proposal and accept a newer checkpoint")
    accept.add_argument("sequence", type=int, help="Inspected server sequence")
    accept.add_argument("--revision", type=int, required=True, help="Inspected local revision")
    args = parser.parse_args()
    with connect(args.address, os.getenv("VMF_SYNC_TLS_DIR")) as channel:
        try:
            if args.action == "inspect":
                inspect_client(channel, args.database)
                return
            client = WorkflowClient(channel, args.database, bootstrap=args.action in ("rename", "catch-up"))
            if args.action == "rename":
                client.rename(args.title)
            elif args.action == "retry":
                client.retry()
            elif args.action == "catch-up":
                client.session.recover(client.fetch())
            elif args.action == "accept-remote":
                client.accept_remote(args.sequence, revision=args.revision)
            elif args.action == "reject":
                client.reject(args.revision)
            print("Committed", client.session.sequence, [(s.code, s.title) for s in client.session.snapshot().steps])
        except grpc.RpcError as error:
            parser.exit(1, f"{error.code()} {error.details()}. Inspect client state before retrying.\n")
        except (ValueError, RuntimeError, sqlite3.Error) as error:
            parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    # A legacy output code page must not report a failed edit after a successful commit.
    sys.stdout.reconfigure(errors="backslashreplace")
    main()
