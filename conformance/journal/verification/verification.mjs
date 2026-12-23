import assert from "node:assert/strict";
import { atomicEdit, Journal, JournalRecorder, UndoHistory } from "@mihosoft/vmf-runtime";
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
    root.vmfChanges.edit(() => { gauge.levelMm = -value; gauge.levelMm = value; });
    assert.ok(recorder.publishFrame());
    assert.throws(() => atomicEdit(root, () => { gauge.levelMm = 1000; throw Error("rollback"); }), /rollback/);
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
