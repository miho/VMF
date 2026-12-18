"""Exercise the durable Python client against independent loopback server processes."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
from unittest import TestCase

import grpc

from recovery import restarted
from server import ROOT, journal_for
from vmf_runtime import JournalConflict
from vmf_sync import JournalClientState, JournalSession
from workflow_client import ClientStore, WorkflowClient


TRANSPORT = Path(__file__).resolve().parents[2] / "examples/sync/transport"


def crash_client(address, database, action):
    env = {**os.environ, "PYTHONPATH": os.pathsep.join([str(TRANSPORT), os.environ["PYTHONPATH"]])}
    with subprocess.Popen([sys.executable, "-B", __file__, address, database, action],
                          env=env, text=True, stdout=subprocess.PIPE) as process:
        with ThreadPoolExecutor(max_workers=1) as pool:
            try:
                assert pool.submit(process.stdout.readline).result(timeout=15).strip() == "ready"
            finally:
                process.kill()
                process.wait(timeout=10)


@contextmanager
def failed_write(database):
    with closing(sqlite3.connect(database)) as db:
        db.execute("""CREATE TRIGGER fail_client BEFORE UPDATE ON client
                      BEGIN SELECT RAISE(ABORT, 'storage failure'); END""")
        try:
            yield
        except sqlite3.IntegrityError as error:
            assert "storage failure" in str(error)
        else:
            raise AssertionError("Expected failed client write")
        finally:
            db.execute("DROP TRIGGER fail_client")


def command(address, database, *actions, success=True):
    result = subprocess.run([sys.executable, "-B", TRANSPORT / "workflow_client.py", address,
                             database, *map(str, actions)], text=True, capture_output=True, timeout=30)
    assert result.returncode == (0 if success else 1), result
    assert "Traceback" not in result.stderr, result.stderr
    return result.stdout if success else result.stderr


def verify_client_store(address, database):
    # Inspection of a missing database must not create even an empty file.
    assert "No local client record" in command(address, database, "inspect")
    assert not database.exists()
    with grpc.insecure_channel(address) as channel:
        racing = ClientStore(database)
        assert racing.load() is None
        client = WorkflowClient(channel, database)
        initial = client.session.checkpoint()
        TestCase().assertRaises(JournalConflict, racing.save, JournalClientState(initial, None), None)
        assert client.store.revision == 1
        before = database.read_bytes()
        assert "Local revision 1" in command(address, database, "inspect")
        # Neither inspection nor a writer reopening the same record takes a new revision.
        assert WorkflowClient(channel, database).store.revision == 1
        assert database.read_bytes() == before

        # Removing A is a valid model edit but the example diagram requires both A and B.
        pending = client.session.prepare(lambda w: w.steps.remove_at(0))
        with TestCase().assertRaises(grpc.RpcError) as refused:
            client.retry()
        assert refused.exception.code() == grpc.StatusCode.FAILED_PRECONDITION
        assert client.fetch().sequence == initial.sequence
        revision = client.store.revision
        assert pending in command(address, database, "inspect")
        assert "inspected revision" in command(address, database, "reject", revision - 1, success=False)
        assert client.store.load().pending == pending
        command(address, database, "reject", revision)
        assert client.store.load().pending is None
        assert not client.store.archived()
        # A stale writer cannot resurrect that proposal after someone discarded it.
        TestCase().assertRaises(JournalConflict, client.session.reject)
        assert client.session.pending == pending
        # A live writer must not recreate a removed database, even as an empty file.
        writer = WorkflowClient(channel, database)
        database.rename(database.with_suffix(".offline"))
        with TestCase().assertRaises(sqlite3.OperationalError):
            writer.session.prepare(lambda w: setattr(w.steps[0], "title", "Offline"))
        assert not database.exists() and writer.session.pending is None
    print("Verified read-only inspection, competing initial saves and explicit refusal at the same sequence.")


def verify_client_recovery():
    with tempfile.TemporaryDirectory(dir=TRANSPORT.parent / "build/bridge") as work:
        server = Path(work) / "server.sqlite"
        database = Path(work) / "client.sqlite"
        competing = Path(work) / "competing.sqlite"
        disk = ClientStore(database)
        with restarted(server) as (address, fetch, _):
            verify_client_store(address, Path(work) / "inspect #1.sqlite")
            crash_client(address, database, "prepare")
            saved = disk.load()
            assert saved.pending and saved.checkpoint.sequence == fetch().sequence == 0
        with restarted(server) as (address, fetch, _):
            assert fetch().checkpoint == saved.checkpoint.checkpoint
            crash_client(address, database, "submit")
            assert disk.load().pending == saved.pending and fetch().sequence == 2

        # A fresh authority has the same initial graph and position but a different history.
        with restarted(Path(work) / "replacement.sqlite") as (address, fetch, send), grpc.insecure_channel(address) as channel:
            client = WorkflowClient(channel, database)
            fresh = fetch()
            assert fresh.checkpoint != saved.checkpoint.checkpoint and fresh.sequence == 0
            assert "Different history" in command(address, database, "inspect")
            with TestCase().assertRaises(grpc.RpcError) as rejected:
                client.retry()
            assert rejected.exception.code() == grpc.StatusCode.FAILED_PRECONDITION
            TestCase().assertRaises(JournalConflict, client.reject, client.store.revision)
            assert fetch().sequence == 0
            other = JournalSession.from_checkpoint(journal_for(fresh.checkpoint), ROOT, fresh)
            other.confirm(send(other.prepare(lambda w: setattr(w.steps[0], "title", "Separate"))))
            TestCase().assertRaises(JournalConflict, client.accept_remote, other.sequence, revision=client.store.revision)
            assert client.session.pending == disk.load().pending == saved.pending and not disk.archived()
            assert fetch().state.steps[0].title == "Separate"
        print("Verified history pinning through an idle restart and refusal of a replacement database.")

        with restarted(server) as (address, fetch, _), grpc.insecure_channel(address) as channel:
            client = WorkflowClient(channel, database)
            assert client.session.pending == saved.pending and client.session.sequence == 0
            with failed_write(database):
                client.retry()
            assert client.session.pending == disk.load().pending == saved.pending
            assert client.session.sequence == 0 and fetch().sequence == 2
            # A new client process can retry after both endpoints restarted.
            command(address, database, "retry")
            assert disk.load().pending is None and disk.load().checkpoint.sequence == 2
            assert client.store.load().pending is None  # Reading must not let this stale writer commit.
            try:
                client.retry()
            except JournalConflict:
                pass
            else:
                raise AssertionError("A stale process overwrote the active client")
            assert client.session.pending == saved.pending
            client = WorkflowClient(channel, database)
            assert client.session.snapshot().steps[0].title == "Wrap"
            writer = WorkflowClient(channel, competing)
            unsent = writer.session.prepare(lambda w: setattr(w.steps[0], "title", "Unsent"))
            unknown = client.session.prepare(lambda w: setattr(w.steps[0], "title", "Seal"))
            client.submit()  # Simulate another lost reply.
            assert fetch().sequence == 3

        with restarted(server) as (address, fetch, send), grpc.insecure_channel(address) as channel:
            # A later edit evicts the one-entry retry window. A refusal cannot prove non-delivery.
            current = fetch()
            other = JournalSession.from_checkpoint(journal_for(current.checkpoint), ROOT, current)
            other.confirm(send(other.prepare(lambda w: setattr(w.steps[0], "title", "Label"))))
            client = WorkflowClient(channel, database)
            try:
                client.retry()
            except grpc.RpcError as error:
                assert error.code() == grpc.StatusCode.FAILED_PRECONDITION
            else:
                raise AssertionError("Expected an expired retry")
            assert client.session.pending == disk.load().pending == unknown
            assert client.session.sequence == 2 and fetch().sequence == 4
            # The authority stays at 4 while a second process replaces the inspected edit.
            inspected = command(address, competing, "inspect")
            assert unsent in inspected and "Remote 4" in inspected
            writer = WorkflowClient(channel, competing)
            revision = writer.store.revision
            writer.session.reject()  # This proposal never left the client.
            replacement = writer.session.prepare(lambda w: setattr(w.steps[0], "title", "Uninspected"))
            error = command(address, competing, "accept-remote", 4, "--revision", revision, success=False)
            assert "inspected revision" in error
            assert writer.store.load().pending == replacement and not writer.store.archived()
            print("A changed local revision prevented archival of an uninspected request.")
            assert "authority has advanced" in command(address, database, "reject", client.store.revision, success=False)
            with closing(sqlite3.connect(database)) as db:
                original = db.execute("SELECT revision, snapshot, pending, digest FROM client").fetchone()
            try:
                client.accept_remote(3, revision=client.store.revision)
            except JournalConflict:
                pass
            else:
                raise AssertionError("Accepted a different checkpoint than the one inspected")
            with failed_write(database):
                client.accept_remote(4, revision=client.store.revision)
            assert not disk.archived() and client.session.pending == disk.load().pending == unknown
            command(address, database, "accept-remote", 4, "--revision", client.store.revision)
            with closing(sqlite3.connect(database)) as db:
                assert db.execute("SELECT revision, snapshot, pending, digest FROM unresolved").fetchone() == original
            assert unknown in command(address, database, "inspect")
            archive, = disk.archived()
            assert archive.pending == unknown and archive.checkpoint.sequence == 2
            assert archive.checkpoint.state.steps[0].title == "Wrap"
            client = WorkflowClient(channel, database)
            assert client.session.pending is None and client.session.snapshot().steps[0].title == "Label"
            client.rename("Deliver")
            assert client.session.sequence == disk.load().checkpoint.sequence == fetch().sequence == 5
            assert len(disk.archived()) == 1

            client.session.prepare(lambda w: setattr(w.steps[0], "title", "Keep"))
            for assignment in ("snapshot = 123", "pending = x'00'", "digest = 23", "revision = 'bad'"):
                with closing(sqlite3.connect(database)) as db, db:
                    old = db.execute("SELECT * FROM client").fetchone()
                    db.execute("UPDATE client SET " + assignment)
                assert "Damaged client record" in command(address, database, "inspect", success=False)
                with closing(sqlite3.connect(database)) as db, db:
                    db.execute("INSERT OR REPLACE INTO client VALUES (?, ?, ?, ?, ?)", old)
            with closing(sqlite3.connect(database)) as db, db:
                db.execute("UPDATE client SET pending = NULL")
            try:
                WorkflowClient(channel, database)
            except ValueError as error:
                assert "Damaged client record" in str(error)
            else:
                raise AssertionError("Corruption silently erased a pending proposal")
    print("Durable client survived two client kills, server restarts, failed writes and expired retry resolution.")


if __name__ == "__main__":
    from threading import Event

    with grpc.insecure_channel(sys.argv[1]) as connection:
        worker = WorkflowClient(connection, Path(sys.argv[2]))
        if sys.argv[3] == "prepare":
            worker.session.prepare(lambda w: setattr(w.steps[0], "title", "Wrap"))
        else:
            worker.submit()
        print("ready", flush=True)
        Event().wait(30)
