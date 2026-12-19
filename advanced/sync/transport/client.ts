import assert from "node:assert/strict";
import { once } from "node:events";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import * as grpc from "@grpc/grpc-js";
import { marshaller } from "@mihosoft/vmf-grpc";
import { Journal, JournalConflict } from "@mihosoft/vmf-runtime";
import { JournalSession, type JournalCheckpoint } from "@mihosoft/vmf-sync";
import { JournalPacket } from "./probe/transport/model.g.js";
import { WorkflowStore, fromWire, response, wire } from "./workflow-store.js";
import { Workflow, Activity, ModelSnapshot, CheckpointRequest, WorkflowCheckpoint } from "./workflow/probe/workflow/model.g.js";
import { Diagram, Vertex } from "./diagram/probe/diagram/model.g.js";
import { mapping } from "./workflow-demo.js";

const root = "workflow";
const diagram = new Diagram();
const selection = Object.assign(new Vertex(), { key: "A", x: 42 });
diagram.vertices.add(selection);

function connect(address: string, directory: string | undefined): grpc.Client {
    if (directory === undefined && /^127\.0\.0\.1:[0-9]+$/.test(address)) {
        return new grpc.Client(address, grpc.credentials.createInsecure());
    }
    if (!directory || !/^https:\/\/[A-Za-z0-9.-]+:[0-9]+$/.test(address)) {
        throw new Error("Provide an https://host:port address and VMF_SYNC_TLS_DIR together");
    }
    const pem = (name: string) => readFileSync(join(directory, name));
    const credentials = grpc.credentials.createSsl(pem("ca.pem"), pem("client.key"), pem("client.pem"));
    return new grpc.Client(address.slice("https://".length), credentials);
}

const client = connect(process.argv[2], process.env.VMF_SYNC_TLS_DIR);
const request = marshaller(CheckpointRequest, ModelSnapshot.registry);

async function fetchCheckpoint(id = root): Promise<JournalCheckpoint<Workflow>> {
    const packet = await new Promise<WorkflowCheckpoint>((resolve, reject) => {
        client.makeUnaryRequest("/vmf.sync.JournalSync/GetCheckpoint", request.serialize, response.deserialize,
            Object.assign(new CheckpointRequest(), { root: id }), new grpc.Metadata(), { deadline: Date.now() + 15000 },
            (error, value) => {
                if (error || !value) reject(error ?? new Error("Missing checkpoint"));
                else resolve(value);
            });
    });
    return fromWire(packet);
}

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

async function submit(session: JournalSession<Workflow>): Promise<void> {
    if (session.pending === undefined) throw new Error("No outstanding proposal");
    const stream = open();
    stream.end(Object.assign(new JournalPacket(), { document: session.pending }));
    let reply: string | undefined;
    for await (const packet of stream) {
        if (reply !== undefined || typeof packet.document !== "string") throw new Error("Invalid reply");
        reply = packet.document;
    }
    if (reply === undefined) throw new Error("Missing reply");
    session.confirm(reply);
}

async function durable([path, action, ...args]: string[]): Promise<void> {
    const store = new WorkflowStore(path);
    const saved = store.load();
    if (!saved && !(action === "rename" && args.length === 1 || action === "catch-up" && !args.length)) {
        throw new Error("No local client record");
    }
    const initial = saved?.checkpoint ?? await fetchCheckpoint();
    const journal = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, initial.checkpoint);
    const session = saved
        ? JournalSession.resumeClient(journal, root, saved, store.save)
        : JournalSession.openClient(journal, root, { checkpoint: initial, pending: null }, store.save);

    function requirePending(revision: string): void {
        if (!session.pending || String(store.revision) !== revision) {
            throw new JournalConflict("No pending request at the inspected revision");
        }
    }

    if (action === "rename" && args.length === 1) {
        session.prepare(model => { model.steps.at(0).title = args[0]; });
        await submit(session);
    } else if (action === "retry" && !args.length) {
        await submit(session);
    } else if (action === "catch-up" && !args.length) {
        if (saved) session.recover(await fetchCheckpoint());
    } else if (action === "accept-remote" && args.length === 3 && args[1] === "--revision") {
        requirePending(args[2]);
        const latest = await fetchCheckpoint();
        if (String(latest.sequence) !== args[0]) throw new JournalConflict("Authority changed");
        session.resolvePending(latest);
    } else if (action === "reject" && args.length === 1) {
        requirePending(args[0]);
        const base = JournalSession.fromCheckpoint(journal, root, session.checkpoint());
        if (base.recover(await fetchCheckpoint())) throw new JournalConflict("Authority advanced");
        session.reject();
    } else {
        throw new Error("Expected rename, retry, catch-up, accept-remote or reject");
    }
    console.log(`Committed ${session.sequence} at local revision ${store.revision}.`);
}

async function demonstrate(): Promise<void> {
    await assert.rejects(fetchCheckpoint("other"), { code: grpc.status.NOT_FOUND });
    const initial = await fetchCheckpoint();
    const journal = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, initial.checkpoint);
    const replica = JournalSession.fromCheckpoint(journal, root, initial);
    const offline = JournalSession.fromCheckpoint(journal, root, initial);
    assert.equal(replica.sequence, 0);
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

    // A disconnected editor missed both frames. A definite refusal allows it to drop the
    // stale proposal, load a complete checkpoint and make a fresh edit at the returned sequence.
    const stale = offline.prepare(model => { model.steps.at(0).title = "Offline"; });
    await refused(stale, grpc.status.FAILED_PRECONDITION);
    const latest = await fetchCheckpoint();
    assert.throws(() => offline.recover(latest));
    assert.equal(offline.pending, stale);
    offline.reject();
    assert(offline.recover(latest));
    assert.equal(offline.sequence, 2);
    assert(!offline.recover(latest));
    assert.throws(() => offline.recover(initial), JournalConflict);
    const recovered = offline.snapshot();
    assert.equal(recovered.steps.at(1).next, recovered.steps.at(0));
    assert.equal(recovered.steps.at(0).next, recovered.steps.at(2));
    assert(mapping(recovered, diagram).reconcile("left-to-right", "propagate").ok);
    assert.equal(diagram.vertices.at(0), selection);
    assert.equal(selection.x, 42);

    const next = offline.prepare(model => {
        model.steps.at(0).next = model.steps.at(1);
        model.steps.removeAt(2);
    });
    offline.confirm(await exchange(stream, next));
    stream.end();
    assert.equal(offline.sequence, 3);
    await refused(proposal, grpc.status.FAILED_PRECONDITION);
    assert(mapping(offline.snapshot(), diagram).reconcile("left-to-right", "propagate").ok);
    assert.equal(diagram.vertices.count, 2);
    assert.equal(diagram.vertices.at(0), selection);
    assert.equal(selection.x, 42);
    assert.equal(diagram.arrows.count, 2);
    console.log("Node fetched the initial graph, recovered two missed frames and continued at 3 with local layout.");
}

try {
    if (process.argv.length > 3) await durable(process.argv.slice(3));
    else await demonstrate();
} finally {
    client.close();
}
