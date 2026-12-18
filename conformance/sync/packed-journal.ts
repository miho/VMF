import { Journal, JournalConflict } from "@mihosoft/vmf-runtime";
import { JournalSession, type JournalCheckpoint, type JournalClientState } from "@mihosoft/vmf-sync";
import { Workflow, Activity, ModelSnapshot } from "./workflow/probe/workflow/model.g.js";

const base = Object.assign(new Workflow(), { id: "workflow" });
const journal = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, "cycle");
for (const [invalid, sequence] of [[base, -1], [base, NaN], [base, 1.5], [base, 2 ** 53], [new Workflow(), 0]] as const) {
    try {
        new JournalSession(journal, invalid, sequence);
        throw new Error("Accepted invalid initial checkpoint or sequence");
    } catch (error) {
        if (!(error instanceof TypeError)) throw error;
    }
}
const receiver = new JournalSession(journal, base, 40);
const initial = receiver.checkpoint();

export function verifyClient(request: string, batch: string, preconditions: string): void {
    function check(ok: boolean): void {
        if (!ok) throw new Error("Unexpected durable client state");
    }
    function expect(type: new (message?: string) => Error, action: () => void): void {
        try { action(); } catch (error) {
            if (error instanceof type) return;
            throw error;
        }
        throw new Error("Expected " + type.name);
    }
    type State = JournalClientState<Workflow>;
    const disk: { active?: State; archive?: State } = {};
    let reenter: (() => void) | undefined;
    let fail = false;
    const plan = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, "plan");
    function save(next: State, unresolved: State | null): boolean {
        if (reenter) {
            const action = reenter;
            reenter = undefined;
            next.checkpoint.state.steps.at(0).title = "external";
            unresolved!.checkpoint.state.steps.at(0).title = "external";
            action();
        }
        if (fail) return false;
        disk.active = next;
        if (unresolved) disk.archive = unresolved;
        return true;
    }
    const openClient = (value: State) => JournalSession.openClient(plan, "workflow", value, save);
    const resume = () => JournalSession.resumeClient(plan, "workflow", disk.active!, save);
    const original = Object.assign(new Workflow(), { id: "workflow" });
    original.steps.add(Object.assign(new Activity(), { code: "A", title: "Pack" }));
    original.steps.add(Object.assign(new Activity(), { code: "B", title: "Ship" }));
    const authority = new JournalSession(plan, original, 40);
    const saved = { checkpoint: authority.checkpoint(), pending: request };
    const reply = authority.receive(request);
    const latest = authority.checkpoint();
    const ordinary = JournalSession.fromCheckpoint(plan, "workflow", saved.checkpoint);
    async function failedSave(): Promise<void> {
        await Promise.resolve();
        throw new Error("disk full");
    }
    const document = JSON.parse(request);
    for (const test of JSON.parse(preconditions)) {
        document.transactions[0].operations[0] = test.operation;
        expect(test.conflict ? JournalConflict : TypeError, () => ordinary.receive(JSON.stringify(document)));
        check(ordinary.sequence === 40 && !ordinary.recover(saved.checkpoint));
    }
    expect(TypeError, () => ordinary.prepare(failedSave));
    check(!ordinary.pending);
    expect(Error, () => ordinary.receive(request, undefined, () => false));
    // @ts-expect-error Also exercise runtime protection for JavaScript callers.
    expect(TypeError, () => ordinary.receive(request, undefined, async () => {}));
    // @ts-expect-error Reject the callback immediately and handle its eventual rejection.
    expect(TypeError, () => ordinary.receive(request, undefined, failedSave));
    let started = false;
    // @ts-expect-error A lazy thenable must be rejected without starting its write.
    expect(TypeError, () => ordinary.receive(request, undefined, () => ({ then() { started = true; } })));
    check(!started);
    check(ordinary.sequence === 40 && ordinary.snapshot().steps.at(0).title === "Pack");
    ordinary.receive(batch);
    check(ordinary.sequence === 42);
    ordinary.prepare(w => { w.steps.at(0).title = "Next"; });
    expect(Error, () => ordinary.resolvePending({ ...latest, sequence: 43 }));
    expect(TypeError, () => openClient({ ...saved, pending: batch }));
    expect(TypeError, () => openClient({ checkpoint: latest, pending: reply }));
    expect(JournalConflict, () => openClient({ checkpoint: latest, pending: request }));
    // @ts-expect-error An async callback cannot confirm a synchronous commit.
    expect(TypeError, () => JournalSession.openClient(plan, "workflow", saved, async () => {}));
    // @ts-expect-error An already rejected promise must not crash the caller either.
    expect(TypeError, () => JournalSession.openClient(plan, "workflow", saved, async () => { throw new Error("disk full"); }));
    fail = true;
    expect(Error, () => openClient(saved));
    check(!disk.active);

    fail = false;
    const idle = openClient({ ...saved, pending: null });
    fail = true;
    expect(Error, () => idle.recover(latest));
    check(idle.sequence === 40 && disk.active!.checkpoint.sequence === 40);
    fail = false;
    check(idle.recover(latest) && disk.active!.checkpoint.sequence === 41);
    disk.active!.checkpoint.state.steps.at(0).title = "external";
    check(!idle.recover(latest));

    const client = openClient(saved);
    check(client.pending === request && client.snapshot().steps.at(0).title === "Pack");
    expect(Error, () => client.recover(latest));
    expect(JournalConflict, () => client.resolvePending(saved.checkpoint));
    reenter = () => client.reject();
    expect(Error, () => client.resolvePending(latest));
    check(!reenter && client.snapshot().steps.at(0).title === "Pack" && latest.state.steps.at(0).title === "Wrap λ");
    fail = true;
    expect(Error, () => client.confirm(reply));
    expect(Error, () => client.reject());
    expect(Error, () => client.resolvePending(latest));
    check(client.sequence === 40 && client.pending === request && disk.active!.pending === request && !disk.archive);
    const resumed = resume(); // Must work even while writes are failing.
    fail = false;
    resumed.confirm(authority.receive(resumed.pending!));
    check(disk.active!.checkpoint.sequence === 41 && disk.active!.pending === null);
    check(resumed.snapshot().steps.at(0).title === "Wrap λ");
    expect(Error, () => resumed.receive(request));
    fail = true;
    expect(Error, () => resumed.prepare(w => { w.steps.at(0).title = "Seal"; }));
    check(resumed.pending === undefined && disk.active!.pending === null);
    fail = false;
    const next = resumed.prepare(w => { w.steps.at(0).title = "Seal"; });
    check(disk.active!.pending === next);
    resume().reject();
    check(disk.active!.pending === null && !disk.archive);
    openClient(saved).resolvePending(latest);
    check(disk.archive!.pending === request && disk.archive!.checkpoint.sequence === 40);
    check(disk.archive!.checkpoint.state.steps.at(0).title === "Pack");
    check(disk.active!.pending === null && disk.active!.checkpoint.sequence === 41);
}

function recovery(latest: JournalCheckpoint<Workflow>) {
    const peer = JournalSession.fromCheckpoint(journal, "workflow", initial);
    if (!peer.recover(latest) || peer.recover(latest)) throw new Error("Non-idempotent recovery");
    const wrongRoot = Object.assign(new Workflow(), { id: "another" });
    for (const changes of [{ model: "other" }, { version: 2 }, { root: "other" }, { checkpoint: "other" },
        { sequence: 39 }, { sequence: NaN }, { sequence: 2 ** 53 }, { state: wrongRoot }, { state: base }]) {
        try {
            peer.recover({ ...latest, ...changes });
            throw new Error("Accepted stale, divergent or incompatible checkpoint");
        } catch (error) {
            if (!(error instanceof JournalConflict || error instanceof TypeError)) throw error;
        }
    }
    latest.state.steps.at(0).title = "outside";
    if (peer.sequence !== 42 || peer.snapshot().steps.at(0).title !== "Pack" ||
        receiver.snapshot().steps.at(0).title !== "Pack") throw new Error("Checkpoint leaked or partially applied");
    const pending = peer.prepare(w => { w.steps.at(0).title = "pending"; });
    try {
        peer.recover(initial);
        throw new Error("Lost pending proposal");
    } catch (error) {
        if (!(error instanceof Error) || !error.message.includes("in progress")) throw error;
    }
    if (peer.pending !== pending || peer.checkpoint().state.steps.at(0).title !== "Pack") {
        throw new Error("Checkpoint exposed or lost pending edits");
    }
}

export function receive(request: string): string {
    let calls = 0;
    let retained: Activity | undefined;
    const respond = (model: Workflow) => {
        calls++;
        const a = model.steps.at(0), b = model.steps.at(1);
        if (a.next !== b || b.next !== a) throw new Error("Broken forward reference");
        const c = Object.assign(new Activity(), { code: "C", title: "Check", next: a });
        retained = c;
        model.steps.set(1, c);
        a.next = c;
    };
    try {
        receiver.receive(request, () => {}, () => { throw new Error("disk full"); });
        throw new Error("Unexpected persistence success");
    } catch (error) {
        if (!(error instanceof Error) || error.message !== "disk full" || receiver.checkpoint().sequence !== 40) throw error;
    }
    const response = receiver.receive(request, respond, (saved, reply) => {
        if (saved.sequence !== 42 || !reply || receiver.sequence !== 40) throw new Error("Early publication");
        saved.state.steps.at(0).title = "detached";
    });
    recovery(receiver.checkpoint());
    receiver.recover(receiver.checkpoint());
    if (receiver.receive(request, respond) !== response || calls !== 1 || receiver.sequence !== 42) {
        throw new Error("Duplicate delivery changed the committed result");
    }
    retained!.title = "changed after reply";
    const snapshot = receiver.snapshot();
    if (snapshot.steps.at(1).title !== "Check") throw new Error("Reply callback retained the committed graph");
    snapshot.steps.at(0).title = "local";
    if (receiver.snapshot().steps.at(0).title === "local") throw new Error("Escaped snapshot");
    const proposal = receiver.prepare(w => { w.steps.at(0).title = "discard this"; });
    if (receiver.pending !== proposal) throw new Error("Lost pending request");
    receiver.reject();
    if (receiver.sequence !== 42 || receiver.pending || receiver.snapshot().steps.at(0).title === "discard this") {
        throw new Error("Rejected change was committed");
    }
    return response;
}
