import assert from "node:assert/strict";
import { Journal, JournalRecorder, UndoHistory } from "@mihosoft/vmf-runtime";
import { Panel, Gauge, ModelSnapshot } from "./js/probe/plant/model.g.js";

function run(operation, size, count) {
    const root = Object.assign(new Panel(), { id: "panel" });
    for (let i = 0; i < size; i++) root.gauges.add(Object.assign(new Gauge(), { id: "g" + i }));
    const x = root.gauges.at(0), y = root.gauges.at(size - 1);
    const single = operation === "write", cycle = operation === "undo-redo";
    const move = () => root.vmfChanges.edit(() => { x.levelMm++; y.levelMm++; });
    const history = UndoHistory.open(root, 100);
    const journal = operation === "edit-journal" ?
        JournalRecorder.open(root, new Journal(ModelSnapshot.registry, "Panel", 1, "start")) : null;
    try {
        if (cycle) move();
        const start = process.hrtime.bigint();
        for (let i = 0; i < count; i++) {
            if (cycle) {
                if (history.undo() !== "applied" || history.redo() !== "applied") throw Error("History refused a move");
            } else if (single) x.levelMm++;
            else {
                move();
                journal?.publishFrame();
            }
        }
        const elapsed = process.hrtime.bigint() - start;
        if (journal) assert.equal(JSON.parse(journal.finish()).transactions.length, count);
        const expected = cycle ? 1 : count;
        assert.equal(x.levelMm, expected);
        assert.equal(y.levelMm, single ? 0 : expected);
        assert.equal(history.undo(), "applied");
        assert.equal(x.levelMm, expected - 1);
        assert.equal(y.levelMm, single ? 0 : expected - 1);
        return elapsed;
    } finally { journal?.close(); history.close(); }
}

for (const spec of process.argv.slice(2)) {
    const [operation, size, count] = spec.split(":");
    run(operation, +size, Math.max(2, Math.floor(count / 4)));
    console.log(run(operation, +size, +count).toString());
}
