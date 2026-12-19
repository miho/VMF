"""Use real mutual TLS channels and independent editor files against a single workflow."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
import json
from pathlib import Path
import shutil
import sqlite3
import sys
import tempfile
from threading import Barrier
from unittest import TestCase

import grpc

from demo_certificates import create
from durable_clients import authority as pausing_authority, committed, interrupt, invoke, record, run
from probe.transport.model import JournalPacket
from recovery import refused
from server import PACKET, CheckpointStore, DiagramEditor, WriterTLS, serve
from vmf_runtime import JournalConflict
from workflow_client import ClientStore, WorkflowClient, connect, fetch_checkpoint


@contextmanager
def authority(database, tls, editor_type=DiagramEditor):
    editor = editor_type(CheckpointStore(database), tls=tls)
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


def race_clients(commands, folder, certs):
    """Keep all four first proposals at the RPC boundary until every process has sent its edit."""
    ready = Barrier(len(commands), timeout=10)

    class RaceEditor(DiagramEditor):
        def exchange(self, packets, context):
            self.tls.authorize(context)
            packet = next(packets)
            ready.wait()
            yield from super().exchange(iter([packet]), context)

    tls = WriterTLS(certs / "server", list(commands))
    with authority(folder / "race.sqlite", tls, RaceEditor) as (editor, address):
        def propose(name):
            return invoke(commands[name], address, folder / name, "rename", name, tls_dir=certs / name)

        with ThreadPoolExecutor(max_workers=len(commands)) as pool:
            results = dict(zip(commands, pool.map(propose, commands)))
        winners = [name for name, result in results.items() if result.returncode == 0]
        assert len(winners) == 1, {name: result.stderr for name, result in results.items()}
        winner, = winners
        assert editor.edits == 1 and editor.replica.sequence == 2
        assert editor.replica.snapshot().steps[0].title == winner
        assert committed(folder / winner, 2, winner) == 3
        for name, result in results.items():
            if name == winner:
                continue
            assert b"workflow checkpoint conflict" in result.stderr.lower(), (name, result.stderr)
            path = folder / name
            revision, saved, archive = ClientStore(path).inspect()
            assert revision == 2 and saved.pending and saved.checkpoint.sequence == 0 and not archive
            run(commands[name], address, path, "accept-remote", 2, "--revision", revision, tls_dir=certs / name)
            assert committed(path, 2, winner) == 3
            previous, = ClientStore(path).archived()
            assert previous.pending == saved.pending and previous.checkpoint.sequence == 0
        assert editor.edits == 1
    print("Four simultaneous writers converged after one commit and three explicit archives.", flush=True)


def recover_processes(commands, folder, certs):
    """Lose four acknowledgments, change all keys and recover each original position."""
    database = folder / "recovery.sqlite"
    tls = WriterTLS(certs / "server", list(commands))
    titles = {name: f"{name} π 東京" for name in commands}
    # Only the Windows JDK 11 launcher uses the system code page. The native CLI accepts UTF-8.
    if sys.platform == "win32" and "-cp" in commands["java"]:
        titles["java"] = "java"
    pending = {}
    for index, (name, command) in enumerate(commands.items(), 1):
        path = folder / f"{name}.sqlite"
        with pausing_authority(database, tls=tls) as (editor, address):
            pending[name] = interrupt(command, address, path, editor, "after", titles[name], tls_dir=certs / name)
            assert editor.edits == index and editor.replica.sequence == index + 1
            assert editor.replica.snapshot().steps[0].title == titles[name]

    renewed = folder / "replacement keys"
    create(renewed, tuple(commands))
    print("Checking that each client rejects the new server with its old trust root. TLS failures are expected.", flush=True)
    with authority(database, WriterTLS(renewed / "server", list(commands))) as (editor, address):
        latest = titles[next(reversed(commands))]
        assert editor.replica.snapshot().steps[0].title == latest
        for sequence, (name, command) in enumerate(commands.items(), 2):
            path = folder / f"{name}.sqlite"
            # Present a valid new client identity but keep trusting only the old server CA.
            wrong = folder / f"stale-{name}"
            shutil.copytree(renewed / name, wrong)
            shutil.copyfile(certs / name / "ca.pem", wrong / "ca.pem")
            run(command, address, path, "retry", tls_dir=wrong, success=False)
            assert record(path) == pending[name]
            run(command, address, path, "retry", tls_dir=renewed / name)
            assert committed(path, sequence, titles[name]) == 3
            run(command, address, path, "catch-up", tls_dir=renewed / name)
            committed(path, len(commands) + 1, latest)
        assert editor.edits == len(commands) and editor.replica.sequence == len(commands) + 1
    print("All four processes recovered lost acknowledgments after key rotation and caught up.", flush=True)


def rotate(database, folder, old, winner, loser, first):
    """Restart with a new issuer and keys. Temporarily remove the writer with a lost reply."""
    renewed = folder / "rotated keys"
    create(renewed)
    with authority(database, WriterTLS(renewed / "server", [loser])) as (editor, address):
        # Trust the new server but present the old client certificate with an otherwise valid identity.
        credentials = grpc.ssl_channel_credentials((renewed / "server/ca.pem").read_bytes(),
                                                    (old / loser / "client.key").read_bytes(),
                                                    (old / loser / "client.pem").read_bytes())
        with grpc.secure_channel(address.removeprefix("https://"), credentials) as channel:
            refused(fetch_checkpoint, channel, grpc.StatusCode.UNAVAILABLE)
        with connect(address, renewed / winner) as channel:
            refused(fetch_checkpoint, channel, grpc.StatusCode.PERMISSION_DENIED)
            refused(lambda text: send(channel, text), first, grpc.StatusCode.PERMISSION_DENIED)
        with connect(address, renewed / loser) as channel:
            assert fetch_checkpoint(channel).sequence == 3
        assert editor.edits == 2
    return renewed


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
        commands = {key: clients[language] for key, language in
                    (("java", "Java"), ("csharp", "C#"), ("node", "TypeScript"), ("python", "Python"))}
        keys = folder / "client keys"
        create(keys, tuple(commands))
        race_clients(commands, folder, keys)
        recover_processes(commands, folder, keys)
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
        certs = rotate(database, folder, certs, winner, loser, first)
        tls = WriterTLS(certs / "server", ["alice", "bob"])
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
        print("Four TLS clients verified writer-scoped retries, rollback, restart and certificate rotation.", flush=True)


if __name__ == "__main__":
    verify_secure_writers(json.loads(sys.argv[1]))
