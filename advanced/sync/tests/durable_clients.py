"""Kill real clients at known RPC boundaries. No timing assumptions or test hooks in the clients."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
from time import monotonic
from threading import Event

import grpc

from server import CheckpointStore, DiagramEditor, serve
from workflow_client import ClientStore, WorkflowClient


class Authority(DiagramEditor):
    def __init__(self, path, tls=None):
        super().__init__(CheckpointStore(path), tls=tls)
        self.requests = []
        self.boundary = None
        self.arrived = Event()
        self.release = Event()

    def exchange(self, packets, context):
        for packet in packets:
            self.requests.append(packet.document)
            if self.boundary == "before":
                # Drop the request without ever letting it reach the journal.
                self.pause()
                return
            if self.boundary == "refuse":
                context.abort(grpc.StatusCode.FAILED_PRECONDITION, "Edit refused")
            for reply in super().exchange(iter([packet]), context):
                if self.boundary == "after":
                    self.pause()
                yield reply

    def pause(self):
        self.arrived.set()
        if not self.release.wait(30):
            raise TimeoutError("Client did not reach the crash boundary")


@contextmanager
def authority(path, *, tls=None):
    editor = Authority(path, tls)
    with ThreadPoolExecutor(max_workers=2) as pool:
        server, address = serve(editor, pool)
        try:
            yield editor, address
        finally:
            editor.release.set()
            server.stop(0).wait(5)


def client_env(tls_dir):
    return dict(os.environ, VMF_SYNC_TLS_DIR=str(tls_dir)) if tls_dir else None


def invoke(command, address, path, *args, tls_dir=None):
    result = subprocess.run([*command, address, path, *map(str, args)], capture_output=True, timeout=40,
                            env=client_env(tls_dir))
    # A missing Native Image registration must fail even an expected RPC refusal.
    if b"RegistrationError" in result.stdout + result.stderr:
        raise AssertionError((command[0], args, result.stdout, result.stderr))
    return result


def run(command, address, path, *args, success=True, tls_dir=None):
    result = invoke(command, address, path, *args, tls_dir=tls_dir)
    assert (result.returncode == 0) == success, (command[-1], args, result.returncode, result.stdout, result.stderr)


def record(path):
    with closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)) as db:
        return db.execute("SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1").fetchone()


def committed(path, sequence, title):
    revision, saved, _ = ClientStore(path).inspect()
    assert saved.pending is None and saved.checkpoint.sequence == sequence, saved
    first, second = saved.checkpoint.state.steps
    assert (first.title, second.title) == (title, "Dispatch"), (first.title, second.title)
    assert first.next is second and second.next is first
    return revision


@contextmanager
def paused_client(command, address, path, server, boundary, title, *, tls_dir=None):
    server.boundary = boundary
    with subprocess.Popen([*command, address, path, "rename", title],
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=client_env(tls_dir)) as process:
        try:
            deadline = monotonic() + 30
            while not server.arrived.wait(0.1):
                if process.poll() is not None:
                    raise AssertionError((command[-1], process.communicate()))
                if monotonic() > deadline:
                    raise TimeoutError("No exchange from client")
            assert process.poll() is None
            # At first receipt the exact sent document must already be visible in a committed row.
            saved = record(path)
            assert saved[2] == server.requests[-1] == ClientStore(path).load().pending
            yield process, saved
        finally:
            if process.poll() is None:
                process.kill()
            process.wait(timeout=10)
            server.release.set()


def interrupt(command, address, path, server, boundary, title, *, tls_dir=None):
    with paused_client(command, address, path, server, boundary, title, tls_dir=tls_dir) as (process, saved):
        process.kill()
    assert process.returncode != 0 and record(path) == saved
    return saved


@contextmanager
def failed_update(path):
    with closing(sqlite3.connect(path)) as db:
        db.execute("""CREATE TRIGGER fail_update BEFORE UPDATE ON client
                      BEGIN SELECT RAISE(ABORT, 'storage failure'); END""")
        try:
            yield
        finally:
            db.execute("DROP TRIGGER fail_update")


def qualify(writer, readers, directory, title):
    database, remote = directory / "client record.sqlite", directory / "authority.sqlite"
    with authority(remote) as (server, address):
        original = interrupt(writer, address, database, server, "before", title)
        assert original[0] == 2 and server.edits == 0

    # Every reader must also be able to resume every other writer's unmodified file.
    with authority(remote) as (server, address):
        for index, reader in enumerate(readers):
            copy = directory / f"reader-{index}.sqlite"
            shutil.copyfile(database, copy)
            run(reader, address, copy, "retry")
            assert committed(copy, 2, title) == 3
            assert server.requests[-1] == original[2] and server.edits == 1
        run(writer, address, database, "retry")
        assert committed(database, 2, title) == 3
        assert server.requests == [original[2]] * (len(readers) + 1)
        run(writer, address, database, "catch-up")
        assert committed(database, 2, title) == 3  # Resume and identical catch-up do not write.
        lost = interrupt(writer, address, database, server, "after", "Wrap")
        assert server.edits == 2 and lost[0] == 4

    with authority(remote) as (server, address):
        with failed_update(database):
            run(writer, address, database, "retry", success=False)
        assert record(database) == lost
        run(writer, address, database, "retry")
        assert server.requests == [lost[2], lost[2]] and server.edits == 2
        assert committed(database, 3, "Wrap") == 5

        server.boundary = "refuse"
        run(writer, address, database, "rename", "Refused", success=False)
        refused = record(database)
        assert server.requests[-1] == refused[2]
        run(writer, address, database, "reject", refused[0] - 1, success=False)
        assert record(database) == refused
        run(writer, address, database, "reject", refused[0])
        assert committed(database, 3, "Wrap") == 7

        expired = interrupt(writer, address, database, server, "after", "Lost")
        assert server.edits == 3

    with authority(remote) as (server, address), grpc.insecure_channel(address) as channel:
        peer = WorkflowClient(channel, directory / "peer.sqlite")
        peer.rename("Newer")
        assert server.replica.sequence == 5
        run(writer, address, database, "retry", success=False)
        assert server.requests[-1] == expired[2]
        run(writer, address, database, "reject", expired[0], success=False)
        run(writer, address, database, "accept-remote", 4, "--revision", expired[0], success=False)
        run(writer, address, database, "accept-remote", 5, "--revision", expired[0] - 1, success=False)
        with failed_update(database):
            run(writer, address, database, "accept-remote", 5, "--revision", expired[0], success=False)
        assert record(database) == expired and not ClientStore(database).archived()
        run(writer, address, database, "accept-remote", 5, "--revision", expired[0])
        assert committed(database, 5, "Newer") == expired[0] + 1
        with closing(sqlite3.connect(database)) as db:
            assert db.execute("SELECT revision, snapshot, pending, digest FROM unresolved").fetchall() == [expired]
        peer.rename("Latest π")
        run(writer, address, database, "catch-up")
        assert committed(database, 6, "Latest π") == expired[0] + 2

    with authority(directory / "replacement.sqlite") as (server, address):
        last = record(database)
        run(writer, address, database, "catch-up", success=False)
        assert record(database) == last
        with closing(sqlite3.connect(database)) as db, db:
            db.execute("UPDATE client SET digest = zeroblob(32)")
        damaged = record(database)
        run(writer, address, database, "rename", "Wrong", success=False)
        assert record(database) == damaged and not server.requests

    # Confirmations arriving after a second writer or file removal must not overwrite local state.
    for remove in (False, True):
        target = directory / f"race-{remove}.sqlite"
        with authority(remote) as (server, address):
            with paused_client(writer, address, target, server, "after", f"Race {remove}") as (process, pending):
                if remove:
                    target.unlink()
                else:
                    with closing(sqlite3.connect(target)) as db, db:
                        db.execute("UPDATE client SET revision = revision + 1")
                server.release.set()
                process.communicate(timeout=20)
                assert process.returncode != 0
            if remove:
                assert not target.exists()
            else:
                assert record(target) == (pending[0] + 1, *pending[1:])


def verify_durable_clients(clients):
    for name, writer in clients.items():
        with tempfile.TemporaryDirectory() as folder:
            # JDK 11 on Windows decodes command-line arguments using the legacy ANSI code page.
            title = "Box A" if name == "Java" and sys.platform == "win32" else "Box π"
            qualify(writer, list(clients.values()), Path(folder).resolve(), title)
        print(f"{name} passed termination, retries, rollback, refusal, archive, catch-up and stale writes.", flush=True)
    print("All 16 SQLite writer/reader combinations resumed a pending request and preserved the graph.", flush=True)
