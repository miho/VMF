import assert from "node:assert/strict";
import { once } from "node:events";
import * as grpc from "@grpc/grpc-js";
import { marshaller } from "@mihosoft/vmf-grpc";
import { Journal, JournalConflict } from "@mihosoft/vmf-runtime";
import { JournalSession } from "@mihosoft/vmf-sync";
import { JournalPacket, ModelSnapshot as Transport } from "./probe/transport/model.g.js";
import { Workflow, Activity, ModelSnapshot } from "./workflow/probe/workflow/model.g.js";
import { Diagram, Vertex } from "./diagram/probe/diagram/model.g.js";
import { mapping } from "./workflow-demo.js";

const journal = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, "plan-1");
const workflow = Object.assign(new Workflow(), { id: "workflow" });
const ship = Object.assign(new Activity(), { code: "B", title: "Ship" });
workflow.steps.add(Object.assign(new Activity(), { code: "A", title: "Pack", next: ship }));
workflow.steps.add(ship);
const replica = new JournalSession(journal, workflow);
const diagram = new Diagram();
const selection = Object.assign(new Vertex(), { key: "A", x: 42 });
diagram.vertices.add(selection);

const client = new grpc.Client(process.argv[2], grpc.credentials.createInsecure());
const wire = marshaller(JournalPacket, Transport.registry, { maxBytes: 4 * 1024 * 1024 });
function open() {
    return client.makeBidiStreamRequest("/vmf.sync.JournalSync/Exchange", wire.serialize, wire.deserialize,
        new grpc.Metadata(), { deadline: Date.now() + 15000 });
}

async function exchange(stream: ReturnType<typeof open>, document: string): Promise<string> {
    const received = once(stream, "data");
    stream.write(Object.assign(new JournalPacket(), { document }));
    const [reply] = await received;
    assert.equal(typeof reply.document, "string");
    return reply.document;
}

async function refused(document: string, code: grpc.status): Promise<void> {
    const stream = open();
    await assert.rejects(exchange(stream, document), { code });
    stream.end();
}

try {
    const proposal = replica.prepare(model => {
        const inspect = Object.assign(new Activity(), { code: "C", title: "Inspect", next: model.steps.at(1) });
        model.steps.add(inspect);
        model.steps.at(0).title = "Wrap";
        model.steps.at(0).next = inspect;
    });
    assert.equal(replica.snapshot().steps.count, 2);
    assert.throws(() => replica.prepare(() => {}));

    // The conflict is after the insert. It must leave the receiver ready for the original request.
    const conflict = JSON.parse(proposal);
    conflict.transactions[0].operations[1].before[0].text = "Already edited";
    await refused(JSON.stringify(conflict), grpc.status.FAILED_PRECONDITION);
    await refused("{}", grpc.status.INVALID_ARGUMENT);
    const malformed = JSON.parse(proposal);
    malformed.base.sequence = "zero";
    await refused(JSON.stringify(malformed), grpc.status.INVALID_ARGUMENT);
    malformed.base.sequence = 0;
    malformed.transactions[0].operations[1].before[0].kind = "BOGUS";
    await refused(JSON.stringify(malformed), grpc.status.INVALID_ARGUMENT);

    const interrupted = open();
    const dropped = await exchange(interrupted, proposal);
    interrupted.end();
    // Discard the first reply. Retrying the identical request must not repeat the editor's work.
    const stream = open();
    const reply = await exchange(stream, replica.pending!);
    assert.equal(reply, dropped);
    assert.throws(() => replica.confirm(proposal), JournalConflict);
    assert.equal(replica.sequence, 0);
    replica.confirm(reply);
    assert.equal(replica.sequence, 2);
    const committed = replica.snapshot();
    assert.equal(committed.steps.at(1).title, "Dispatch");
    assert.equal(committed.steps.at(1).next, committed.steps.at(0));
    assert.equal(committed.steps.at(0).next, committed.steps.at(2));
    assert(mapping(committed, diagram).reconcile("left-to-right", "propagate").ok);
    assert.equal(selection.caption, "Wrap");
    assert.equal(diagram.arrows.count, 3);

    const next = replica.prepare(model => {
        model.steps.at(0).next = model.steps.at(1);
        model.steps.removeAt(2);
    });
    replica.confirm(await exchange(stream, next));
    stream.end();
    assert.equal(replica.sequence, 3);
    await refused(proposal, grpc.status.FAILED_PRECONDITION);
    assert(mapping(replica.snapshot(), diagram).reconcile("left-to-right", "propagate").ok);
    assert.equal(diagram.vertices.count, 2);
    assert.equal(diagram.vertices.at(0), selection);
    assert.equal(selection.x, 42);
    assert.equal(diagram.arrows.count, 2);
    console.log("Node and Python synchronized a cyclic workflow through sequence 3 and retained local layout.");
} finally {
    client.close();
}
