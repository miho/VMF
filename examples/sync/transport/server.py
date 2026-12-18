"""One authoritative workflow, with a private diagram and an optional durable retry window."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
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
                slot INTEGER PRIMARY KEY CHECK (slot = 1), id TEXT NOT NULL)""")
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
                db.execute("INSERT INTO history VALUES (1, ?)", (self.history,))
            else:
                self.history = row[0]

    def load(self):
        with closing(sqlite3.connect(self._uri + "?mode=ro", uri=True)) as db:
            return db.execute("SELECT snapshot, diagram, edits, request, reply FROM replica WHERE slot = 1").fetchone()

    def save(self, snapshot: bytes, diagram: Diagram, edits: int, request: str, reply: str) -> None:
        drawing = Drawing.write(diagram)
        with closing(sqlite3.connect(self._uri + "?mode=rw", uri=True)) as db, db:
            db.execute("BEGIN IMMEDIATE")
            changed = db.execute("""INSERT OR REPLACE INTO replica
                SELECT 1, ?, ?, ?, ?, ? FROM history WHERE slot = 1 AND id = ?""",
                                 (snapshot, drawing, edits, request, reply, self.history))
            if changed.rowcount != 1:
                raise JournalConflict("The server history was replaced")


class DiagramEditor:
    def __init__(self, store: CheckpointStore | None = None, *, initial_sequence: int = 0):
        self.lock = Lock()
        self.store = store
        self._restored: tuple[str, str] | None = None
        journal = journal_for(store.history if store else str(uuid4()))
        saved = store.load() if store else None
        if saved is not None:
            snapshot, diagram, self.edits, request, reply = saved
            value = from_wire(CHECKPOINT.deserialize(snapshot))
            self.replica = JournalSession.from_checkpoint(journal, ROOT, value)
            self.diagram = Drawing.read(diagram, Diagram)
            self._restored = request, reply
        else:
            ship = Activity(code="B", title="Ship")
            workflow = Workflow(id=ROOT, steps=[Activity(code="A", title="Pack", next=ship), ship])
            self.replica = JournalSession(journal, workflow, initial_sequence)
            self.diagram = Diagram(vertices=[Vertex(key="A", x=125, y=64)])
            self.edits = 0

    def get_checkpoint(self, request: CheckpointRequest, context) -> WorkflowCheckpoint:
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

    def _accept(self, document: str) -> str:
        # A restart restores a single exact retry. New commits use the session's in-memory cache.
        if self._restored and document == self._restored[0]:
            return self._restored[1]
        candidate = self.diagram.deep_copy()

        def persist(value: JournalCheckpoint[Workflow], reply: str) -> None:
            # Refuse an edit if the resulting snapshot or response cannot travel over this RPC.
            snapshot = CHECKPOINT.serialize(to_wire(value))
            PACKET.serialize(JournalPacket(document=reply))
            if self.store:
                self.store.save(snapshot, candidate, self.edits + 1, document, reply)

        previous = self.replica.sequence
        reply = self.replica.receive(document, lambda model: self._respond(model, candidate), persist=persist)
        if previous != self.replica.sequence:
            self._restored = None
            self.diagram = candidate
            self.edits += 1
        return reply

    def exchange(self, packets, context):
        for packet in packets:
            try:
                with self.lock:
                    reply = self._accept(packet.document)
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
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    return server, f"127.0.0.1:{port}"


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Run the single-writer VMF diagram editor on loopback.")
    parser.add_argument("database", type=Path, help="Local SQLite checkpoint file")
    args = parser.parse_args()
    with ThreadPoolExecutor(max_workers=2) as pool:
        service, address = serve(DiagramEditor(CheckpointStore(args.database)), pool)
        print(address, flush=True)
        service.wait_for_termination()
