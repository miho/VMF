import assert from "node:assert/strict";
import { ChangeRecorder, Journal, JournalRecorder, UndoHistory } from "@mihosoft/vmf-runtime";
import { Panel, Gauge, ModelSnapshot } from "./js/probe/plant/model.g.js";

function panel() {
    const root = Object.assign(new Panel(), { id: "panel" });
    for (let i = 0; i < 8; i++) root.gauges.add(Object.assign(new Gauge(), { id: "g" + i }));
    return root;
}

const [mode, targets] = process.argv.slice(2);
let collision = false;
const full = new Journal(ModelSnapshot.registry, "Panel", 1, "base", {
    idOf: o => collision && o.id === "g7" ? "g6" : o.id
});
const journal = mode === "auto" ? new Journal(ModelSnapshot.registry, "Panel", 1, "base") : full;

{
    const root = panel(), list = root.gauges, first = list.at(0);
    const child = Object.assign(new Gauge(), { id: "added" });
    root.vmfChanges.maintain("gauges", () => { if (list.at(1) === child) child.levelMm = 7; });
    const history = UndoHistory.open(root), rec = JournalRecorder.open(root, journal);
    const action = () => { list.removeAt(0); list.insert(1, child); assert.equal(child.levelMm, 7); };
    assert.throws(() => root.vmfChanges.atomicEdit(() => { action(); throw Error("cancel"); }), /cancel/);
    assert.equal(list.at(0), first);
    assert.equal(child.levelMm, 0);
    assert.ok(!history.canUndo && !rec.publishFrame());
    root.vmfChanges.atomicEdit(action);
    assert.equal(rec.publishFrame().operations.length, 3);
    assert.equal(history.undo(), "applied");
    assert.ok(!history.canUndo && list.at(0) === first && child.levelMm === 0);
    assert.ok(rec.publishFrame());
    assert.equal(history.redo(), "applied");
    assert.equal(list.at(1), child);
    assert.equal(journal.replay(panel(), 0, rec.finish()).model.gauges.at(1).levelMm, 7);
    history.close();
}

{
    const model = panel(), list = model.gauges, a = list.at(0), b = list.at(1);
    const history = UndoHistory.open(model);
    a.levelMm = 9;
    history.undo();
    const changes = model.vmfChanges, seen = [], batches = [];
    changes.addListener(c => seen.push(c));
    changes.afterEdit(batch => batches.push(batch));
    const log = ChangeRecorder.open(model), rec = JournalRecorder.open(model, journal);
    const error = Error("cancel");
    assert.throws(() => changes.atomicEdit(() => {
        a.levelMm = 1;
        changes.atomicEdit(() => { a.levelMm = 2; b.levelMm = 3; });
        assert.equal(seen.length, 0);
        assert.equal(a.levelMm, 2);
        throw error;
    }), e => e === error);
    for (const invalid of [() => history.clear(), () => rec.publishFrame()]) {
        assert.throws(() => changes.atomicEdit(() => { a.levelMm = 5; invalid(); }), /edit/);
    }
    assert.equal(list.at(0), a);
    assert.deepEqual([list.count, a.levelMm, b.levelMm, seen.length, batches.length, log.changes.length],
        [8, 0, 0, 0, 0, 0]);
    assert.ok(history.canRedo && !history.canUndo);
    assert.equal(rec.publishFrame(), undefined);
    changes.atomicEdit(() => {
        a.levelMm = 4;
        changes.edit(() => { b.levelMm = 5; });
        a.levelMm = 6;
    });
    assert.deepEqual([seen.length, batches.length, log.changes.length, rec.publishFrame().operations.length],
        [3, 1, 3, 3]);
    assert.ok(!history.canRedo);
    history.undo();
    assert.deepEqual([a.levelMm, b.levelMm, history.canUndo], [0, 0, false]);
    history.redo();
    assert.equal(journal.replay(panel(), 0, rec.finish()).model.gauges.at(0).levelMm, 6);
    assert.equal(b.levelMm, 5);
    history.close();
    log.close();
}

{
    const model = panel(), a = model.gauges.at(0), b = model.gauges.at(1);
    const history = UndoHistory.open(model);
    const seen = [], error = Error("observer");
    const stop = model.vmfChanges.addListener(() => {
        seen.push(b.levelMm);
        if (seen.length === 1) throw error;
    });
    assert.throws(() => model.vmfChanges.atomicEdit(() => { a.levelMm = 1; b.levelMm = 2; }), e => e === error);
    stop();
    assert.deepEqual(seen, [2, 2]);
    assert.deepEqual([a.levelMm, b.levelMm], [1, 2]);
    history.undo();
    assert.deepEqual([a.levelMm, b.levelMm], [0, 0]);
    history.close();
}

for (const fault of ["write", "idle", "finish", "id", "detached", "provider", "copy", "new"]) {
    const root = panel(), items = root.gauges, child = items.at(7);
    // Keep a test-only reference to the private copy made by the real runtime.
    const binding = fault === "provider" ? full : journal;
    let shadow;
    if (fault === "copy") binding.copyCheckpoint = (...args) =>
        shadow = Journal.prototype.copyCheckpoint.call(binding, ...args);
    const rec = JournalRecorder.open(root, binding);
    if (fault === "copy") delete binding.copyCheckpoint;
    items.at(0).levelMm = 1;
    assert.ok(rec.publishFrame());
    if (fault === "provider") collision = true;
    else if (fault === "detached") {
        items.removeAt(7);
        assert.ok(rec.publishFrame());
        child.levelMm = 2;
        items.add(child);
    } else if (fault === "new") {
        const added = Object.assign(new Gauge(), { id: "g8" });
        items.add(added);
        assert.ok(rec.publishFrame());
        added.__vmfValue_levelMm = -0;
    } else if (fault === "copy") shadow.gauges.at(7).__vmfValue_levelMm = -0;
    else if (fault === "id") child.__vmfValue_id = "g6";
    else child.__vmfValue_levelMm = -0;
    if (fault !== "idle") items.at(0).levelMm = 3;
    assert.throws(() => fault === "finish" ? rec.finish() : rec.publishFrame(), /Uncaptured|Duplicate/);
    collision = false;
    assert.throws(() => rec.publishFrame(), /closed/);
}

const root = panel(), gauges = root.gauges;
gauges.at(0).vmfChanges.addListener(() => {
    if (gauges.at(0).levelMm === -1) gauges.at(1).levelMm = 0.25;
});
const recorder = JournalRecorder.open(root, journal), history = UndoHistory.open(root);
gauges.at(0).levelMm = -1;
assert.ok(recorder.publishFrame());
for (let i = 1; i <= targets.length; i++) {
    const gauge = gauges.at(Number(targets[i - 1])), value = i + 0.125;
    const edit = () => { gauge.levelMm = -value; gauge.levelMm = value; };
    if (i % 2 === 0) root.vmfChanges.atomicEdit(edit);
    else root.vmfChanges.edit(edit);
    assert.ok(recorder.publishFrame());
    assert.throws(() => root.vmfChanges.atomicEdit(() => { gauge.levelMm = 1000; throw Error("rollback"); }), /rollback/);
    assert.equal(recorder.publishFrame(), undefined);
    if (i % 17 === 0) {
        history.undo();
        assert.ok(recorder.publishFrame());
        history.redo();
        assert.ok(recorder.publishFrame());
    }
    if (i % 31 === 0) {
        const child = gauges.at(7);
        gauges.removeAt(7);
        assert.ok(recorder.publishFrame());
        gauges.add(child);
        assert.ok(recorder.publishFrame());
    }
}
const text = recorder.finish();
assert.ok(journal.sameState(root, journal.replay(panel(), 0, text).model));
history.close();
console.log(text);
