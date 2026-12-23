import { atomicEdit, UndoHistory, ChangeRecorder, type EditBatch, type ModelChange } from "@mihosoft/vmf-runtime";
import { ListChild, ListChildProperties, ListModel, Reference } from "./build/generated/eu/mihosoft/vmf/portable/equality/model.g.js";
import { Catalog } from "./build/generated/eu/mihosoft/vmf/portable/collections/model.g.js";
import { Box, Node } from "./build/generated/eu/mihosoft/vmf/portable/tree/model.g.js";

function check(ok: boolean, message: string): void {
    if (!ok) throw new Error(message);
}

function expectFailure(action: () => void, expected: unknown): void {
    try {
        action();
    } catch (error) {
        check(error === expected, "first failure must propagate");
        return;
    }
    throw new Error("Missing failure");
}

function values(batch: EditBatch): string {
    return batch.changes.map(change => change.newValue).join(",");
}

// U1-U2. A move can expose different inverse events to each recursive observer.
function move(): void {
    const left = new ListModel(), right = new ListModel(), child = new ListChild(), external = new Reference();
    child.parent = left;
    child.reference = external;
    const roots = [left, right, child];
    const live = roots.map((): ModelChange[] => []);
    const batches = roots.map((): EditBatch[] => []);
    for (const [i, root] of roots.entries()) {
        root.vmfChanges.addListener(event => live[i].push(event));
        root.vmfChanges.afterEdit(batch => {
            check(!root.vmfChanges.isEditing && child.parent === right && child.name === "Final", "settled state");
            batches[i].push(batch);
        });
    }
    left.vmfChanges.edit(() => right.vmfChanges.edit(() => {
        child.vmfChanges.edit(() => {
            child.parent = right;
            child.name = "Final";
            external.name = "Outside";
        });
        check(batches[2].length === 1 && !batches[0].length && !batches[1].length, "independent roots");
    }));
    for (const i of roots.keys()) {
        const events = batches[i][0].changes;
        check(batches[i].length === 1 && events.length === live[i].length, "one full batch");
        check(events.every((e, j) => e.source !== external && e.source === live[i][j].source
            && e.property === live[i][j].property && e.kind === live[i][j].kind), "recursive visibility");
        check(Object.isFrozen(batches[i][0]) && Object.isFrozen(events) && events.every(Object.isFrozen), "read-only");
    }
    const removal = batches[0][0].changes[0];
    check(removal.kind === "remove" && removal.values?.[0] === child && Object.isFrozen(removal.values), "old owner");
    check(batches[1][0].changes.some(e => e.kind === "add" && e.values?.[0] === child), "new owner");
    check(batches[2][0].changes.some(e => e.property === "parent" && e.newValue === right), "inverse");
}

// U1, U2, U5. Ancestor delivery can be nested even though the batch is causal.
function causal(record: boolean): void {
    const root = new ListModel(), child = new ListChild(), changes = root.vmfChanges;
    child.parent = root;
    child.name = "A";
    const live: unknown[] = [], batches: EditBatch[] = [];
    const stop = changes.afterEdit(batch => batches.push(batch));
    changes.addListener(event => live.push(event.newValue));
    const off = child.vmfChanges.addListener(event => {
        if (event.newValue === "B") child.name = "A";
    });
    if (record) changes.start();
    const result = changes.edit(() => changes.edit(() => {
        child.name = "B";
        check(changes.isEditing && !batches.length, "nested scope");
        return 42;
    }));
    off();
    check(result === 42 && live.join(",") === "A,B" && values(batches[0]) === "B,A", "causal order");
    const selected = ListChildProperties.name.select(batches[0].changes[0]);
    check(selected?.source === child && selected.newValue === "B", "typed selection from a batch");
    check(changes.isRecording === record && changes.history.length === (record ? 2 : 0), "independent recording");
    if (record) {
        changes.stop();
        const [first, second] = changes.history;
        changes.edit(() => { second.undo(); first.undo(); });
        changes.edit(() => { first.redo(); second.redo(); });
        check(batches.length === 3 && batches.every(b => values(b) === "B,A"), "undo/redo");
    }
    stop();
    changes.edit(() => { child.name = "Unobserved"; });
    check(batches.length === (record ? 3 : 1), "closed");
}

// U3. Distinguish duplicate registrations and snapshot recipients before dispatch.
function subscriptions(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    const collect = (batch: EditBatch) => batches.push(batch);
    let cancel = () => {};
    changes.edit(() => {
        changes.afterEdit(batch => { cancel(); collect(batch); });
        changes.edit(() => { root.name = "Too early"; });
    });
    root.name = "Unscoped";
    changes.edit(() => {});
    check(!batches.length, "no late, empty or unscoped batch");
    const off = changes.afterEdit(collect);
    cancel = changes.afterEdit(collect);
    changes.edit(() => {
        root.name = "First";
        off(); off();
        changes.afterEdit(collect);
    });
    check(batches.length === 2 && batches[0] === batches[1], "fixed recipients");
    changes.edit(() => { root.name = "Second"; });
    check(batches.length === 4 && batches[2] === batches[3], "late subscription");
}

// A successful atomic block contributes its committed events and one existing undo unit.
function atomic(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    changes.start();
    changes.afterEdit(batch => batches.push(batch));
    changes.edit(() => {
        atomicEdit(root, () => {
            root.name = "A";
            root.name = "B";
        });
        try {
            changes.edit(() => { root.name = "C"; throw new Error("handled"); });
        } catch {
            check(root.name === "C", "caught failure keeps the applied change");
        }
    });
    changes.stop();
    check(batches.length === 1 && !batches[0].failed && values(batches[0]) === "A,B,C", "handled failure");
    check(changes.history.length === 2 && changes.history[0].changes.length === 2, "atomic history grouping");
}

// U4. Live failures, completion failures, partial state, reentry and atomic rollback.
function failures(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    const live = Object.freeze(new Error("live")), completion = new Error("completion");
    const off = changes.addListener(() => { throw live; });
    const first = changes.afterEdit(() => { throw completion; });
    changes.afterEdit(batch => batches.push(batch));
    expectFailure(() => changes.edit(() => { root.name = "Partial"; }), live);
    check(root.name === "Partial" && batches[0].failure === live && batches[0].failed, "partial action");
    check(changes.suppressedErrors(live)[0] === completion, "later failure");
    off();
    expectFailure(() => changes.edit(() => { root.name = "Success"; }), completion);
    check(!batches[1].failed && !changes.isEditing, "completion failure does not revise status");
    first();
    expectFailure(() => changes.edit(() => atomicEdit(root, () => {
        root.name = "Rolled back";
        throw live;
    })), live);
    check(root.name === "Success" && batches.length === 2, "atomic rollback stays silent");
    changes.afterEdit(batch => {
        if (root.name === "Outer") {
            root.name = "Unscoped";
            changes.edit(() => { root.name = "Inner"; });
            check(values(batch) === "Outer", "immutable in-flight batch");
        }
    });
    changes.edit(() => { root.name = "Outer"; });
    check(batches.length === 4 && values(batches[3]) === "Inner", "fresh scope");
    const last = changes.afterEdit(() => { throw completion; });
    expectFailure(() => changes.edit(() => { root.name = "Applied"; throw undefined; }), undefined);
    check(changes.suppressedErrors(undefined)[0] === completion, "primitive throw retains later failures");
    last();
    check(batches[4].failed && root.name === "Applied", "primitive failure");
}

function liveHistory(): void {
    const root = new ListModel(), child = new ListChild(), external = new ListModel();
    const changes = root.vmfChanges, history = UndoHistory.open(root);
    const batches: EditBatch[] = [], cursors: boolean[] = [], inverse: boolean[] = [], fresh: boolean[] = [];
    child.vmfChanges.addListener(event => {
        if (event.property !== "parent") return;
        inverse.push(!!event.isReplay);
        if (event.isReplay) external.name = "derived" + inverse.length;
    });
    external.vmfChanges.addListener(event => fresh.push(!!event.isReplay));
    changes.afterEdit(batch => { batches.push(batch); cursors.push(history.canUndo); });
    changes.edit(() => { child.parent = root; child.name = "Inspect"; });
    check(history.undo() === "applied" && !child.parent, "undo");
    const error = new Error("failed");
    expectFailure(() => atomicEdit(root, () => { root.name = "discard"; throw error; }), error);
    check(history.canRedo && !history.canUndo && !root.name, "rollback preserves redo");
    check(history.redo() === "applied" && child.parent === root, "redo");
    check(cursors.join() === "true,false,true", "move before completion");
    check(batches[0].changes.every(c => !c.isReplay) &&
        batches.slice(1).every(batch => batch.changes.every(c => !!c.isReplay)), "replay batches");
    check(inverse.join() === "false,true,true" && fresh.join() === "false,false", "inverse and listener flags");
    expectFailure(() => changes.edit(() => { child.name = "Applied"; throw error; }), error);
    check(batches[3].failure === error && history.undo() === "applied" && child.name === "Inspect", "partial step");
    const off = changes.addListener(() => { throw error; });
    expectFailure(() => history.redo(), error);
    off();
    check(history.canUndo && !history.canRedo && child.name === "Applied", "delivery failed after full replay");
    history.close();
}

function atomicMoves(): void {
    try {
        new Catalog().vmfChanges.atomicEdit(() => { throw new Error("Unsupported root entered the body"); });
        throw new Error("Unsupported root accepted");
    } catch (failure) {
        check(String(failure).includes("supported generated"), "reject before the body runs");
    }
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    child.name = "Draft";
    child.parent = left;
    const history = UndoHistory.open(root), batches: EditBatch[] = [], observed: string[] = [];
    root.vmfChanges.afterEdit(batch => batches.push(batch));
    left.vmfChanges.addListener(e => { if (e.property === "name") observed.push("left:" + child.name); });
    right.vmfChanges.addListener(e => { if (e.property === "name") observed.push("right:" + child.name); });
    root.vmfChanges.atomicEdit(() => {
        child.name = "Moving";
        child.parent = right;
        root.vmfChanges.atomicEdit(() => { child.name = "Moved"; });
        check(!batches.length && !observed.length, "early delivery");
    });
    check(observed.join() === "left:Moved,right:Moved" && batches.length === 1, "late delivery to the original parent");
    check(history.undo() === "applied" && !history.canUndo && child.parent === left && child.name === "Draft", "undo move");
    check(history.redo() === "applied" && child.parent === right && String(child.name) === "Moved", "redo move");
    history.close();
    const last = new Box(), inner = new Box(), outer = new Box(), error = Error("cancel");
    inner.inner = last;
    outer.inner = inner;
    const slots = UndoHistory.open(outer);
    expectFailure(() => outer.vmfChanges.atomicEdit(() => { outer.inner = last; throw error; }), error);
    check(last.outer === inner && inner.outer === outer && !slots.canUndo, "restore links");
    outer.vmfChanges.atomicEdit(() => { outer.inner = last; });
    check(last.outer === outer && inner.outer === null, "promote");
    check(slots.undo() === "applied" && inner.inner === last && outer.inner === inner, "undo promotion");
    slots.close();
}

function failedMove(): void {
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    child.name = "Draft";
    const original = left.children;
    for (const item of [new Node(), child, new Node()]) original.add(item);
    const changes = root.vmfChanges, batches: EditBatch[] = [], moves: number[] = [];
    left.vmfChanges.addListener(() => moves.push(original.count), "local");
    changes.afterEdit(batch => batches.push(batch));
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    const error = Error("cancel");
    const move = () => {
        child.name = "Moved";
        child.parent = right;
        check(child.parent === right && right.children.at(0) === child && !batches.length, "inside move");
        throw error;
    };
    expectFailure(() => changes.atomicEdit(move), error);
    check(!moves.length && !batches.length && !history.canUndo && !recorder.changes.length
        && child.parent === left && original.at(1) === child && child.name === "Draft", "silent rollback");
    expectFailure(() => changes.edit(move), error);
    check(moves.join() === "2" && batches.length === 1 && batches[0].failure === error
        && child.parent === right && child.name === "Moved", "failed move stays live");
    check(history.undo() === "applied" && !history.canUndo && moves.join() === "2,3"
        && child.parent === left && original.at(1) === child && child.name === "Draft", "visible undo");
    check(history.redo() === "applied" && child.parent === right && child.name === "Moved"
        && batches.length === 3, "redo failed move");
    recorder.close();
    history.close();
}

function deferredCapture(): void {
    const root = new ListModel(), other = new ListModel(), child = new ListChild();
    child.parent = root;
    child.name = "Draft";
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    const unrelated = ChangeRecorder.open(other);
    const detach = () => {
        child.name = "Published";
        root.children.removeAt(0);
    };
    const error = new Error("rollback");
    expectFailure(() => atomicEdit(other, () => { detach(); throw error; }), error);
    check(!history.canUndo && !recorder.changes.length && child.parent === root, "rollback drops pending captures");
    atomicEdit(other, detach);
    check(!unrelated.changes.length, "atomic origin does not own edits to another tree");
    check(recorder.changes.filter(c => c.property === "name").length === 1, "record before detachment once");
    recorder.clear();
    check(history.undo() === "applied" && child.parent === root && child.name === "Draft", "undo atomic detach");
    recorder.clear();
    check(history.redo() === "applied" && !child.parent, "redo atomic detach");
    const saved = recorder.publishTransaction();
    recorder.close();
    history.close();
    unrelated.close();
    saved.undo();
    check(root.children.at(0) === child && child.name === "Draft", "recorder retains replay before detachment");
    root.children.add(new ListChild());
    const move = ChangeRecorder.capture(root, () => root.children.move(0, 1));
    move.undo();
    move.redo();
    check(root.children.at(1) === child, "move projects removal before insertion");
}

function replayAcrossParents(): void {
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    left.children.add(child);
    child.name = "old";
    const rename = ChangeRecorder.capture(child, () => { child.name = "new"; });
    const sequence = ChangeRecorder.capture(root, () => {
        rename.undo();
        right.children.add(child);
        rename.redo();
    });
    const a = ChangeRecorder.open(left), b = ChangeRecorder.open(right);
    sequence.undo();
    const names = (r: ChangeRecorder) => r.changes.filter(c => c.property === "name").map(c => c.newValue);
    check(names(a).join() === "new" && names(b).join() === "old", "each owner records only its own rename");
    a.close();
    b.close();
}

function sessions(): void {
    const root = new ListModel();
    root.name = "start";
    const history = UndoHistory.open(root, 2);
    let rejected = false;
    try { UndoHistory.open(root); } catch { rejected = true; }
    check(rejected, "one undo owner");
    atomicEdit(root, () => {
        let blocked = false;
        try { ChangeRecorder.capture(root, () => { root.name = "missed"; }); }
        catch { blocked = true; }
        check(blocked && root.name === "start", "a capture cannot finish before atomic delivery");
    });
    const recorder = ChangeRecorder.open(root);
    const tx = ChangeRecorder.capture(root, () => {
        root.name = "one";
        root.name = "two";
    });
    check(history.undo() === "applied" && root.name === "one", "independent steps");
    check(recorder.changes.length === 3 && recorder.publishTransaction().changes.length === 3, "record undo");
    check(recorder.publishTransaction().changes.length === 0 && recorder.transactions.length === 1, "empty");
    recorder.close();
    check(history.redo() === "applied", "closing capture preserves redo");
    history.close();
    const next = UndoHistory.open(root);
    history.close();
    check(!next.canUndo, "fresh history");
    tx.undo();
    check(root.name === "start" && next.canUndo, "detached transaction");
    next.close();
    tx.redo();
    check(root.name === "two", "checked redo");
}

atomicMoves();
failedMove();
deferredCapture();
replayAcrossParents();
sessions();
liveHistory();
move();
causal(false);
causal(true);
subscriptions();
atomic();
failures();
