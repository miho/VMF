"""Exercise the durable Python client against independent loopback server processes."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile

import grpc

from recovery import restarted
from server import JOURNAL, ROOT
from vmf_runtime import JournalConflict
from vmf_sync import JournalSession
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


def verify_client_recovery():
    with tempfile.TemporaryDirectory(dir=TRANSPORT.parent / "build/bridge") as work:
        server = Path(work) / "server.sqlite"
        database = Path(work) / "client.sqlite"
        disk = ClientStore(database)
        with restarted(server) as (address, fetch, _):
            crash_client(address, database, "prepare")
            saved = disk.load()
            assert saved.pending and saved.checkpoint.sequence == fetch().sequence == 0
            crash_client(address, database, "submit")
            assert disk.load().pending == saved.pending and fetch().sequence == 2

        with restarted(server) as (address, fetch, _), grpc.insecure_channel(address) as channel:
            client = WorkflowClient(channel, database)
            assert client.session.pending == saved.pending and client.session.sequence == 0
            with failed_write(database):
                client.retry()
            assert client.session.pending == disk.load().pending == saved.pending
            assert client.session.sequence == 0 and fetch().sequence == 2
            # A new client process can retry after both endpoints restarted.
            subprocess.run([sys.executable, "-B", TRANSPORT / "workflow_client.py", address, database, "retry"],
                           check=True, timeout=30)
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
            unknown = client.session.prepare(lambda w: setattr(w.steps[0], "title", "Seal"))
            client.submit()  # Simulate another lost reply.
            assert fetch().sequence == 3

        with restarted(server) as (address, fetch, send), grpc.insecure_channel(address) as channel:
            # A later edit evicts the one-entry retry window. A refusal cannot prove non-delivery.
            other = JournalSession.from_checkpoint(JOURNAL, ROOT, fetch())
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
            try:
                client.accept_remote(3)
            except JournalConflict:
                pass
            else:
                raise AssertionError("Accepted a different checkpoint than the one inspected")
            with failed_write(database):
                client.accept_remote(4)
            assert not disk.archived() and client.session.pending == disk.load().pending == unknown
            client.accept_remote(4)
            archive, = disk.archived()
            assert archive.pending == unknown and archive.checkpoint.sequence == 2
            assert archive.checkpoint.state.steps[0].title == "Wrap"
            client = WorkflowClient(channel, database)
            assert client.session.pending is None and client.session.snapshot().steps[0].title == "Label"
            client.rename("Deliver")
            assert client.session.sequence == disk.load().checkpoint.sequence == fetch().sequence == 5
            assert len(disk.archived()) == 1

            client.session.prepare(lambda w: setattr(w.steps[0], "title", "Keep"))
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
