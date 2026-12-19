"""Use real mutual TLS channels and independent editor files against a single workflow."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from pathlib import Path
import sqlite3
import tempfile
from threading import Barrier
from unittest import TestCase

import grpc

from demo_certificates import create
from durable_clients import committed, record, run
from probe.transport.model import JournalPacket
from recovery import refused
from server import PACKET, CheckpointStore, DiagramEditor, WriterTLS, serve
from vmf_runtime import JournalConflict
from workflow_client import ClientStore, WorkflowClient, connect, fetch_checkpoint


@contextmanager
def authority(database, tls):
    editor = DiagramEditor(CheckpointStore(database), tls=tls)
    with ThreadPoolExecutor(max_workers=8) as pool:
        server, address = serve(editor, pool)
        try:
            yield editor, address
        finally:
            server.stop(0).wait(5)


def send(channel, document):
    exchange = channel.stream_stream("/vmf.sync.JournalSync/Exchange", PACKET.serialize, PACKET.deserialize)
    reply, = exchange(iter([JournalPacket(document=document)]), timeout=10,
                      metadata=(("writer", "alice"),))
    return reply.document


def check_access(address, certs, clients, folder):
    print("Checking rejected TLS handshakes. Missing certificates and invalid names are intentional.", flush=True)
    target = address.removeprefix("https://")
    root = (certs / "server/ca.pem").read_bytes()
    with grpc.secure_channel(target, grpc.ssl_channel_credentials(root)) as channel:
        refused(fetch_checkpoint, channel, grpc.StatusCode.UNAVAILABLE)
    # A different issuer cannot grant access by issuing the same writer name.
    create(folder / "other", ("alice",))
    foreign = folder / "other/alice"
    credentials = grpc.ssl_channel_credentials(root, (foreign / "client.key").read_bytes(),
                                                (foreign / "client.pem").read_bytes())
    with grpc.secure_channel(target, credentials) as channel:
        refused(fetch_checkpoint, channel, grpc.StatusCode.UNAVAILABLE)
    with connect(address, certs / "eve") as channel:
        refused(fetch_checkpoint, channel, grpc.StatusCode.PERMISSION_DENIED)
        refused(lambda text: send(channel, text), "{}", grpc.StatusCode.PERMISSION_DENIED)
    with authority(folder / "plaintext.sqlite", None) as (_, plaintext):
        for command in clients.values():
            # The certificate has a DNS SAN for localhost only. A trusted chain alone is insufficient.
            path = folder / "unauthorized.sqlite"
            run(command, address.replace("localhost", "127.0.0.1"), path, "catch-up",
                tls_dir=certs / "alice", success=False)
            run(command, address, path, "catch-up", success=False)
            run(command, plaintext, path, "catch-up", tls_dir=certs / "alice", success=False)
            assert not path.exists()


def upgrade_legacy(path, tls):
    # Recreate the two-column history from the previous snapshot, including a real retry.
    with authority(path, None) as (_, address), connect(address, None) as channel:
        client = WorkflowClient(channel, path.with_suffix(".client"))
        request = client.session.prepare(lambda model: setattr(model.steps[0], "title", "Legacy"))
        reply = client.submit()
        client.session.confirm(reply)
        pending = client.session.prepare(lambda model: setattr(model.steps[0], "title", "Next"))
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("DROP TABLE writer_replies")
        db.execute("ALTER TABLE history DROP COLUMN authenticated")
    old = DiagramEditor(CheckpointStore(path))
    assert old._accept(request) == reply and old.edits == 1
    upgraded = DiagramEditor(CheckpointStore(path), tls=tls)
    assert upgraded.replica.checkpoint().checkpoint == old.replica.checkpoint().checkpoint
    TestCase().assertRaises(JournalConflict, upgraded._accept, request, "alice")
    TestCase().assertRaises(JournalConflict, old._accept, pending)
    upgraded._accept(pending, "alice")
    assert upgraded.edits == 2 and upgraded.replica.sequence == 3


def compete(address, folder, certs):
    ready = Barrier(2, timeout=15)

    def propose(name):
        with connect(address, certs / name) as channel:
            client = WorkflowClient(channel, folder / name)
            assert client.session.sequence == 0
            client.session.prepare(lambda model: setattr(model.steps[0], "title", name))
            ready.wait()
            try:
                # Leave the winning request pending, as if its reply were lost in transit.
                return client.submit()
            except grpc.RpcError as error:
                assert error.code() == grpc.StatusCode.FAILED_PRECONDITION, error
                return None

    names = ("alice", "bob")
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = dict(zip(names, pool.map(propose, names)))
    winner, = [name for name in names if results[name] is not None]
    loser, = [name for name in names if results[name] is None]
    return winner, loser, results[winner]


def verify_secure_writers(clients):
    with tempfile.TemporaryDirectory() as work:
        folder = Path(work).resolve()
        certs, database = folder / "test keys", folder / "authority.sqlite"
        create(certs, ("alice", "bob", "eve"))
        tls = WriterTLS(certs / "server", ["alice", "bob"])
        upgrade_legacy(folder / "legacy.sqlite", tls)
        with authority(database, tls) as (editor, address):
            check_access(address, certs, clients, folder)
            assert editor.edits == 0
            stale = DiagramEditor(CheckpointStore(database), tls=tls)
            winner, loser, reply = compete(address, folder, certs)
            first = record(folder / winner)[2]
            rejected = record(folder / loser)[2]
            assert first and rejected and editor.edits == 1 and editor.replica.sequence == 2
            assert editor.replica.snapshot().steps[0].title == winner
            TestCase().assertRaises(JournalConflict, stale._accept, rejected, loser)
            assert stale.edits == 0

            with connect(address, certs / loser) as channel:
                # Identical bytes under another identity must bypass the session's shared retry slot.
                refused(lambda text: send(channel, text), first, grpc.StatusCode.FAILED_PRECONDITION)
                run(clients["C#"], address, folder / loser, "accept-remote", 2, "--revision", 2,
                    tls_dir=certs / loser)
                archived, = ClientStore(folder / loser).archived()
                assert archived.pending == rejected
                peer = WorkflowClient(channel, folder / loser)
                next_edit = peer.session.prepare(lambda model: setattr(model.steps[0], "title", "Bundle"))
                with closing(sqlite3.connect(database)) as db:
                    db.execute("""CREATE TRIGGER fail_reply BEFORE INSERT ON writer_replies
                                  BEGIN SELECT RAISE(ABORT, 'storage failure'); END""")
                    refused(lambda text: send(channel, text), next_edit, grpc.StatusCode.UNAVAILABLE)
                    assert editor.edits == 1 and editor.replica.sequence == 2
                    assert db.execute("SELECT edits FROM replica").fetchone() == (1,)
                    assert db.execute("SELECT writer FROM writer_replies").fetchall() == [(winner,)]
                    db.execute("DROP TRIGGER fail_reply")
                run(clients["Java"], address, folder / loser, "retry", tls_dir=certs / loser)
                assert committed(folder / loser, 3, "Bundle") == 5

        TestCase().assertRaises(ValueError, DiagramEditor, CheckpointStore(database))
        with authority(database, tls) as (editor, address):
            with connect(address, certs / winner) as channel:
                assert send(channel, first) == reply
            with connect(address, certs / loser) as channel:
                refused(lambda text: send(channel, text), first, grpc.StatusCode.FAILED_PRECONDITION)
            run(clients["TypeScript"], address, folder / winner, "retry", tls_dir=certs / winner)
            assert committed(folder / winner, 2, winner) == 3
            assert editor.edits == 2 and editor.replica.sequence == 3
            for index, (language, command) in enumerate(clients.items()):
                name = (winner, loser)[index % 2]
                run(command, address, folder / name, "catch-up", tls_dir=certs / name)
                run(command, address, folder / name, "rename", language, tls_dir=certs / name)
                committed(folder / name, 4 + index, language)
            with connect(address, certs / winner) as channel:
                refused(lambda text: send(channel, text), first, grpc.StatusCode.FAILED_PRECONDITION)
            assert editor.edits == 6 and editor.replica.sequence == 7
            with closing(sqlite3.connect(database)) as db:
                assert db.execute("SELECT count(*) FROM writer_replies").fetchone() == (2,)
        print("Four TLS clients verified competing writers, scoped retries, rollback and restart.", flush=True)
