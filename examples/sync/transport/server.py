"""A single in-memory workflow replica serving an independent diagram editor on loopback."""

from concurrent.futures import ThreadPoolExecutor
from threading import Lock

import grpc

from probe.diagram.model import Arrow, Diagram, Vertex
from probe.transport.model import JournalPacket, ModelSnapshot as Transport
from probe.workflow.model import Activity, Workflow, ModelSnapshot
from vmf_grpc import Marshaller
from vmf_runtime import Journal, JournalConflict
from vmf_sync import JournalSession
from workflow_demo import mapping


class DiagramEditor:
    def __init__(self):
        ship = Activity(code="B", title="Ship")
        workflow = Workflow(id="workflow", steps=[Activity(code="A", title="Pack", next=ship), ship])
        journal = Journal[Workflow](ModelSnapshot.registry, "Workflow", 1, "plan-1")
        self.replica = JournalSession(journal, workflow)
        self.diagram = Diagram(vertices=[Vertex(key="A", x=125, y=64)])
        self.lock = Lock()
        self.edits = 0

    def exchange(self, packets, context):
        for packet in packets:
            try:
                # The editor and its private replica advance together, even across a reconnect.
                with self.lock:
                    candidate = self.diagram.deep_copy()

                    def respond(model: Workflow) -> None:
                        rules = mapping(model, candidate)
                        if not rules.reconcile("left-to-right", "propagate").ok:
                            raise JournalConflict("The diagram cannot represent this workflow")
                        by_key = {v.key: v for v in candidate.vertices}
                        if "A" not in by_key or "B" not in by_key:
                            raise JournalConflict("The editor requires steps A and B")
                        with rules.open("both", "propagate") as session:
                            # Simulate the other editor responding to the first change.
                            if self.edits == 0:
                                by_key["B"].caption = "Dispatch"
                                candidate.arrows.add(Arrow(source=by_key["B"], target=by_key["A"]))
                            if not session.flush().ok:
                                raise JournalConflict("Conflicting connections")

                    previous = self.replica.sequence
                    reply = self.replica.receive(packet.document, respond)
                    if previous != self.replica.sequence:
                        self.diagram = candidate
                        self.edits += 1
            except JournalConflict:
                context.abort(grpc.StatusCode.FAILED_PRECONDITION, "Workflow checkpoint conflict")
            except (TypeError, ValueError):
                context.abort(grpc.StatusCode.INVALID_ARGUMENT, "Invalid journal")
            yield JournalPacket(document=reply)


def serve(editor: DiagramEditor, executor: ThreadPoolExecutor):
    wire = Marshaller(JournalPacket, Transport.registry, max_bytes=4 * 1024 * 1024)
    method = grpc.stream_stream_rpc_method_handler(editor.exchange, request_deserializer=wire.deserialize,
                                                 response_serializer=wire.serialize)
    server = grpc.server(executor, options=(("grpc.max_receive_message_length", 4 * 1024 * 1024),))
    server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler("vmf.sync.JournalSync",
                                                                         {"Exchange": method}),))
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    return server, f"127.0.0.1:{port}"
