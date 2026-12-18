"""Kill real loopback servers between requests, retaining only their committed SQLite file."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
from unittest import TestCase

import grpc

from probe.transport.model import JournalPacket
from probe.workflow.model import CheckpointRequest
from server import CHECKPOINT, PACKET, REQUEST, ROOT, CheckpointStore, DiagramEditor, from_wire, journal_for
from vmf_sync import JournalSession


@contextmanager
def restarted(database):
    script = Path(__file__).resolve().parents[2] / "examples/sync/transport/server.py"
    with subprocess.Popen([sys.executable, "-B", script, database], text=True, stdout=subprocess.PIPE) as process:
        with ThreadPoolExecutor(max_workers=1) as pool:
            try:
                address = pool.submit(process.stdout.readline).result(timeout=15).strip()
                assert address.startswith("127.0.0.1:"), address
                with grpc.insecure_channel(address) as channel:
                    get = channel.unary_unary("/vmf.sync.JournalSync/GetCheckpoint",
                                              REQUEST.serialize, CHECKPOINT.deserialize)
                    send = channel.stream_stream("/vmf.sync.JournalSync/Exchange",
                                                PACKET.serialize, PACKET.deserialize)

                    def fetch():
                        return from_wire(get(CheckpointRequest(root=ROOT), timeout=10))

                    def exchange(text):
                        packet, = send(iter([JournalPacket(document=text)]), timeout=10)
                        return packet.document

                    yield address, fetch, exchange
            finally:
                # Do not let a graceful shutdown flush any in-memory state.
                process.kill()
                process.wait(timeout=10)


def refused(send, request, status):
    try:
        send(request)
    except grpc.RpcError as exc:
        assert exc.code() == status, exc
    else:
        raise AssertionError(f"Expected {status}")


def verify_legacy_store(path, history):
    CheckpointStore(path)
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("UPDATE history SET id = ?", (history,))
    original = DiagramEditor(CheckpointStore(path))
    peer = JournalSession.from_checkpoint(journal_for(history), ROOT, original.replica.checkpoint())
    text = peer.prepare(lambda w: setattr(w.steps[0], "title", "Legacy"))
    answer = original._accept(text)
    # Reproduce a legacy file with only the replica table. A failed migration must roll back.
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("DROP TABLE history")
        snapshot, = db.execute("SELECT snapshot FROM replica").fetchone()
        db.execute("UPDATE replica SET snapshot = ?", (b"\x80",))
    TestCase().assertRaises(ValueError, CheckpointStore, path)
    with closing(sqlite3.connect(path)) as db, db:
        assert not db.execute("SELECT 1 FROM sqlite_master WHERE name = 'history'").fetchone()
        assert db.execute("SELECT snapshot FROM replica").fetchone() == (b"\x80",)
        db.execute("UPDATE replica SET snapshot = ?", (snapshot,))
    restored = DiagramEditor(CheckpointStore(path))
    assert restored.replica.checkpoint().checkpoint == history
    assert restored._accept(text) == answer and restored.edits == 1
    peer.confirm(answer)
    pending = peer.prepare(lambda w: setattr(w.steps[0], "title", "Offline"))
    path.rename(path.with_suffix(".offline"))
    TestCase().assertRaises(sqlite3.OperationalError, restored._accept, pending)
    assert not path.exists() and restored.edits == 1 and restored.replica.sequence == peer.sequence


def verify_recovery(java, dotnet):
    parent = Path(__file__).resolve().parents[2] / "examples/sync/build/bridge"
    with tempfile.TemporaryDirectory(dir=parent) as work:
        verify_legacy_store(Path(work) / "legacy.sqlite", "plan-1")
        verify_legacy_store(Path(work) / "other #1.sqlite", "another-plan")
        print("Recovered legacy history IDs and retries, rolled back bad migrations and refused missing databases.")

        database = Path(work) / "replica.sqlite"
        with restarted(database) as (_, fetch, send):
            start = fetch()
            assert start.sequence == 0
            journal = journal_for(start.checkpoint)
            client = JournalSession.from_checkpoint(journal, ROOT, start)
            offline = JournalSession.from_checkpoint(journal, ROOT, start)
            first = client.prepare(lambda w: setattr(w.steps[0], "title", "Wrap"))

            # Fail the actual database transaction after both private editor updates.
            with closing(sqlite3.connect(database)) as db:
                db.execute("""CREATE TRIGGER fail_write BEFORE INSERT ON replica
                              BEGIN SELECT RAISE(ABORT, 'storage failure'); END""")
                refused(send, first, grpc.StatusCode.UNAVAILABLE)
                assert fetch().sequence == 0 and fetch().state.steps[0].title == "Pack"
                assert db.execute("SELECT COUNT(*) FROM replica").fetchone() == (0,)
                db.execute("DROP TRIGGER fail_write")
            dropped = send(first)
            assert client.sequence == 0 and client.pending == first

        with restarted(database) as (address, fetch, send):
            restored = fetch()
            assert restored.sequence == 2 and restored.state.steps[1].next is restored.state.steps[0]
            reply = send(client.pending)
            assert reply == dropped and fetch().sequence == 2
            client.confirm(reply)
            assert not client.recover(restored)
            subprocess.run([*java, address, "Seal"], check=True, timeout=30)
            assert client.recover(fetch()) and client.sequence == 3

        with restarted(database) as (address, fetch, send):
            refused(send, first, grpc.StatusCode.FAILED_PRECONDITION)
            assert offline.recover(fetch()) and offline.sequence == 3
            a, b = offline.snapshot().steps
            assert a.title == "Seal" and a.next is b and b.next is a
            subprocess.run([*dotnet, address, "Label"], check=True, timeout=30)
            assert offline.recover(fetch()) and offline.sequence == 4
            assert offline.snapshot().steps[0].title == "Label"
            final = offline.prepare(lambda w: setattr(w.steps[1], "title", "Deliver"))
            offline.confirm(send(final))
            assert offline.sequence == 5 and not offline.recover(fetch())

        editor = DiagramEditor(CheckpointStore(database))
        a, b = editor.diagram.vertices
        assert editor.edits == 4 and editor.replica.sequence == 5
        assert (a.caption, a.x, a.y, b.caption) == ("Label", 125, 64, "Deliver")
        assert any(edge.source is b and edge.target is a for edge in editor.diagram.arrows)

        # An unreadable snapshot must never reset an existing history to sequence zero.
        with closing(sqlite3.connect(database)) as db, db:
            db.execute("UPDATE replica SET snapshot = ?", (b"\x80",))
        try:
            DiagramEditor(CheckpointStore(database))
        except ValueError:
            pass
        else:
            raise AssertionError("Corrupt checkpoint was silently replaced")
    print("Recovered across two server restarts, a failed SQLite commit, a lost reply and three missed frames.")
