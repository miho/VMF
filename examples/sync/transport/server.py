"""One authoritative workflow, with a private diagram and one retry per authenticated writer."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
import re
import sqlite3
from threading import Lock
from uuid import uuid4

import grpc

from probe.diagram.model import Arrow, Diagram, Vertex, ModelSnapshot as Drawing
from probe.transport.model import JournalPacket, ModelSnapshot as Transport
from probe.workflow.model import Activity, CheckpointRequest, Workflow, WorkflowCheckpoint, ModelSnapshot
from vmf_grpc import Marshaller
from vmf_runtime import Journal, JournalConflict
from vmf_sync import JournalCheckpoint, JournalSession
from workflow_demo import mapping

LIMIT = 4 * 1024 * 1024
PACKET = Marshaller(JournalPacket, Transport.registry, max_bytes=LIMIT)
REQUEST = Marshaller(CheckpointRequest, ModelSnapshot.registry, max_bytes=LIMIT)
CHECKPOINT = Marshaller(WorkflowCheckpoint, ModelSnapshot.registry, max_bytes=LIMIT)
ROOT = "workflow"


class WriterTLS:
    """Authorize one exact, CA-issued subject alternative name per editor."""

    def __init__(self, directory: Path, writers: list[str]):
        if not writers or any(not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", name) for name in writers):
            raise ValueError("Supply at least one valid writer name")
        self._writers = {f"urn:vmf:writer:{name}".encode("ascii"): name for name in writers}
        self.credentials = grpc.ssl_server_credentials(
            [((directory / "server.key").read_bytes(), (directory / "server.pem").read_bytes())],
            root_certificates=(directory / "ca.pem").read_bytes(), require_client_auth=True)

    def authorize(self, context) -> str:
        # Never take the writer identity from request metadata or a journal field.
        names = context.auth_context().get("x509_subject_alternative_name", ())
        if len(names) != 1 or names[0] not in self._writers:
            context.abort(grpc.StatusCode.PERMISSION_DENIED, "Writer not authorized")
        return self._writers[names[0]]


def journal_for(history: str) -> Journal[Workflow]:
    return Journal[Workflow](ModelSnapshot.registry, "Workflow", 1, history)


def to_wire(value: JournalCheckpoint[Workflow]) -> WorkflowCheckpoint:
    return WorkflowCheckpoint(model=value.model, version=value.version, root=value.root,
                              checkpoint=value.checkpoint, sequence=value.sequence, state=value.state)


def from_wire(value: WorkflowCheckpoint) -> JournalCheckpoint[Workflow]:
    if (value.model is None or value.root is None or value.checkpoint is None
            or value.sequence is None or value.state is None):
        raise ValueError("Incomplete workflow checkpoint")
    return JournalCheckpoint(value.model, value.version, value.root, value.checkpoint, value.sequence, value.state)


class CheckpointStore:
    """Keep the history ID stable even across restarts before the first edit."""

    def __init__(self, path: Path):
        self._uri = path.resolve().as_uri()
        with closing(sqlite3.connect(path)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("""CREATE TABLE IF NOT EXISTS replica (
                slot INTEGER PRIMARY KEY CHECK (slot = 1), snapshot BLOB NOT NULL,
                diagram TEXT NOT NULL, edits INTEGER NOT NULL, request TEXT NOT NULL, reply TEXT NOT NULL)""")
            db.execute("""CREATE TABLE IF NOT EXISTS history (
                slot INTEGER PRIMARY KEY CHECK (slot = 1), id TEXT NOT NULL,
                authenticated INTEGER NOT NULL DEFAULT 0)""")
            if "authenticated" not in {row[1] for row in db.execute("PRAGMA table_info(history)")}:
                db.execute("ALTER TABLE history ADD COLUMN authenticated INTEGER NOT NULL DEFAULT 0")
            db.execute("""CREATE TABLE IF NOT EXISTS writer_replies (
                writer TEXT PRIMARY KEY, request TEXT NOT NULL, reply TEXT NOT NULL)""")
            row = db.execute("SELECT id FROM history WHERE slot = 1").fetchone()
            if row is None:
                legacy = db.execute("SELECT snapshot FROM replica WHERE slot = 1").fetchone()
                if legacy is None:
                    self.history = str(uuid4())
                else:
                    # Validate a legacy checkpoint before committing the schema migration.
                    if not isinstance(legacy[0], bytes):
                        raise ValueError("Damaged replica snapshot")
                    value = from_wire(CHECKPOINT.deserialize(legacy[0]))
                    JournalSession.from_checkpoint(journal_for(value.checkpoint), ROOT, value)
                    self.history = value.checkpoint
                db.execute("INSERT INTO history(slot, id) VALUES (1, ?)", (self.history,))
            else:
                self.history = row[0]

    def load(self, *, authenticated: bool):
        with closing(sqlite3.connect(self._uri + "?mode=rw", uri=True)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            mode = db.execute("SELECT authenticated FROM history WHERE slot = 1 AND id = ?", (self.history,)).fetchone()
            if mode is None:
                raise JournalConflict("The server history was replaced")
            if mode[0] and not authenticated:
                raise ValueError("This workflow requires authenticated writers")
            if authenticated and not mode[0]:
                db.execute("UPDATE history SET authenticated = 1 WHERE slot = 1")
            saved = db.execute("SELECT snapshot, diagram, edits, request, reply FROM replica WHERE slot = 1").fetchone()
            replies = {}
            if authenticated:
                replies = {name: (request, reply) for name, request, reply in
                           db.execute("SELECT writer, request, reply FROM writer_replies")}
            elif saved:
                # The original loopback format has one anonymous retry slot.
                replies[""] = saved[3], saved[4]
            return saved, replies

    def save(self, snapshot: bytes, diagram: Diagram, edits: int, writer: str, request: str, reply: str) -> None:
        drawing = Drawing.write(diagram)
        with closing(sqlite3.connect(self._uri + "?mode=rw", uri=True)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            changed = db.execute("""INSERT OR REPLACE INTO replica
                SELECT 1, ?, ?, ?, ?, ? FROM history WHERE slot = 1 AND id = ? AND authenticated = ?
                AND COALESCE((SELECT edits FROM replica WHERE slot = 1), 0) = ?""",
                                 (snapshot, drawing, edits, "" if writer else request, "" if writer else reply,
                                  self.history, bool(writer), edits - 1))
            if changed.rowcount != 1:
                raise JournalConflict("The server history changed")
            if writer:
                db.execute("INSERT OR REPLACE INTO writer_replies VALUES (?, ?, ?)", (writer, request, reply))


class DiagramEditor:
    def __init__(self, store: CheckpointStore | None = None, *, initial_sequence: int = 0,
                 tls: WriterTLS | None = None):
        self.lock = Lock()
        self.store = store
        self.tls = tls
        self._last_request: str | None = None
        journal = journal_for(store.history if store else str(uuid4()))
        saved, self._replies = store.load(authenticated=tls is not None) if store else (None, {})
        if saved is not None:
            snapshot, diagram, self.edits = saved[:3]
            value = from_wire(CHECKPOINT.deserialize(snapshot))
            self.replica = JournalSession.from_checkpoint(journal, ROOT, value)
            self.diagram = Drawing.read(diagram, Diagram)
        else:
            ship = Activity(code="B", title="Ship")
            workflow = Workflow(id=ROOT, steps=[Activity(code="A", title="Pack", next=ship), ship])
            self.replica = JournalSession(journal, workflow, initial_sequence)
            self.diagram = Diagram(vertices=[Vertex(key="A", x=125, y=64)])
            self.edits = 0

    def get_checkpoint(self, request: CheckpointRequest, context) -> WorkflowCheckpoint:
        if self.tls:
            self.tls.authorize(context)
        if not request.root:
            context.abort(grpc.StatusCode.INVALID_ARGUMENT, "Missing root")
        if request.root != ROOT:
            context.abort(grpc.StatusCode.NOT_FOUND, "Unknown workflow")
        with self.lock:
            return to_wire(self.replica.checkpoint())

    def _respond(self, model: Workflow, candidate: Diagram) -> None:
        rules = mapping(model, candidate)
        if not rules.reconcile("left-to-right", "propagate").ok:
            raise JournalConflict("The diagram cannot represent this workflow")
        by_key = {v.key: v for v in candidate.vertices}
        if "A" not in by_key or "B" not in by_key:
            raise JournalConflict("The editor requires steps A and B")
        with rules.open("both", "propagate") as session:
            if self.edits == 0:
                by_key["B"].caption = "Dispatch"
                candidate.arrows.add(Arrow(source=by_key["B"], target=by_key["A"]))
            if not session.flush().ok:
                raise JournalConflict("Conflicting connections")

    def _accept(self, document: str, writer: str = "") -> str:
        cached = self._replies.get(writer)
        if cached and document == cached[0]:
            return cached[1]
        # JournalSession's in-memory retry slot knows only the document, not its author.
        if self._last_request is not None and document == self._last_request:
            raise JournalConflict("Another writer committed this request")
        candidate = self.diagram.deep_copy()

        def persist(value: JournalCheckpoint[Workflow], reply: str) -> None:
            # Refuse an edit if the resulting snapshot or response cannot travel over this RPC.
            snapshot = CHECKPOINT.serialize(to_wire(value))
            PACKET.serialize(JournalPacket(document=reply))
            if self.store:
                self.store.save(snapshot, candidate, self.edits + 1, writer, document, reply)

        reply = self.replica.receive(document, lambda model: self._respond(model, candidate), persist=persist)
        self._last_request = document
        self._replies[writer] = document, reply
        self.diagram = candidate
        self.edits += 1
        return reply

    def exchange(self, packets, context):
        writer = self.tls.authorize(context) if self.tls else ""
        for packet in packets:
            try:
                with self.lock:
                    reply = self._accept(packet.document, writer)
            except JournalConflict:
                context.abort(grpc.StatusCode.FAILED_PRECONDITION, "Workflow checkpoint conflict")
            except (TypeError, ValueError):
                context.abort(grpc.StatusCode.INVALID_ARGUMENT, "Invalid journal")
            except sqlite3.Error:
                context.abort(grpc.StatusCode.UNAVAILABLE, "Checkpoint storage unavailable")
            yield JournalPacket(document=reply)


def serve(editor: DiagramEditor, executor: ThreadPoolExecutor):
    methods = {
        "GetCheckpoint": grpc.unary_unary_rpc_method_handler(
            editor.get_checkpoint, request_deserializer=REQUEST.deserialize, response_serializer=CHECKPOINT.serialize),
        "Exchange": grpc.stream_stream_rpc_method_handler(
            editor.exchange, request_deserializer=PACKET.deserialize, response_serializer=PACKET.serialize),
    }
    server = grpc.server(executor, options=(("grpc.max_receive_message_length", LIMIT),))
    server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler("vmf.sync.JournalSync", methods),))
    if editor.tls:
        port = server.add_secure_port("127.0.0.1:0", editor.tls.credentials)
        address = f"https://localhost:{port}"
    else:
        port = server.add_insecure_port("127.0.0.1:0")
        address = f"127.0.0.1:{port}"
    server.start()
    return server, address


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Run the authoritative VMF diagram editor on loopback.")
    parser.add_argument("database", type=Path, help="Local SQLite checkpoint file")
    parser.add_argument("--tls-dir", type=Path, help="Directory containing ca.pem, server.pem and server.key")
    parser.add_argument("--writer", action="append", help="Allowed writer name. Repeat for each client identity")
    args = parser.parse_args()
    if bool(args.tls_dir) != bool(args.writer):
        parser.error("--tls-dir and --writer must be provided together")
    security = WriterTLS(args.tls_dir, args.writer) if args.tls_dir else None
    with ThreadPoolExecutor(max_workers=8) as pool:
        service, address = serve(DiagramEditor(CheckpointStore(args.database), tls=security), pool)
        print(address, flush=True)
        service.wait_for_termination()
