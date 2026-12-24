import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ChangeRecorder, Journal, JournalConflict, JournalRecorder, UndoHistory } from "@mihosoft/vmf-runtime";
import { Panel, Gauge, ModelSnapshot } from "./js/probe/plant/model.g.js";

const [action, mode, ...args] = process.argv.slice(2);
const journal = new Journal(ModelSnapshot.registry, "Panel", 1, "base", { wireNames: mode === "wire" });
const checkpoint = Object.assign(new Panel(), { id: "panel" });
const gauge = (id, levelMm) => Object.assign(new Gauge(), { id, levelMm });
checkpoint.gauges.add(gauge("gauge-0", action === "conflict" ? 1.5 : 0.75));
const initial = ModelSnapshot.write(checkpoint);

if (action === "scalars") {
    const { ScalarSample, ModelSnapshot: Scalars } = await import("./js/eu/mihosoft/vmf/conformance/values/model.g.js");
    const scalar = new Journal(Scalars.registry, "conformance.scalar-journal", 1, "scalar-checkpoint-40",
        { wireNames: true, idOf: () => "scalar-sample" });
    let base = Scalars.read(readFileSync(args[0], "utf8"), ScalarSample);
    const { model, sequence } = scalar.replay(base, 40, readFileSync(0, "utf8"));
    assert.equal(sequence, 42);
    assert.equal(model.description, "ready");
    assert.equal(model.optionalLong, -(2n ** 63n));
    assert.equal(model.optionalFloat, 2 ** -149);
    for (const overflow of [1e40, -1e40]) {
        assert.throws(() => scalar.recordFrame(base, 40, s => { s.optionalFloat = overflow; }), /Float32 overflow/);
    }
    for (const infinity of [Infinity, -Infinity]) {
        const text = scalar.recordFrame(base, 40, s => { s.optionalFloat = infinity; });
        assert.equal(scalar.replay(base, 40, text).model.optionalFloat, infinity);
    }
    const edits = [sample => {
        sample.description = "inspection \u{1f527}";
        sample.optionalLong = -(2n ** 63n);
        sample.optionalDouble = -0;
        sample.surrogateUnit = String.fromCharCode(55296);
    }, sample => {
        sample.optionalDouble = 0x123 * 2 ** 37;
        sample.optionalFloat = 2 ** -149;
        sample.description = "ready";
    }];
    console.log(JSON.stringify(edits.map((edit, index) => {
        const document = scalar.recordFrame(base, 40 + index, edit);
        const bytes = scalar.recordFrameProtobuf(base, 40 + index, edit);
        const binary = scalar.replayProtobuf(base, 40 + index, bytes);
        base = scalar.replay(base, 40 + index, document).model;
        assert.equal(binary.sequence, 41 + index);
        assert.ok(scalar.sameState(base, binary.model));
        return JSON.parse(document);
    })));
} else if (action === "ticks") {
    const archived = readFileSync(0, "utf8");
    for (const [id, field] of [["other", "checkpoint ID"], ["base", "base sequence"]]) {
        const probe = new Journal(ModelSnapshot.registry, "Panel", 1, id, {
            wireNames: true, idOf: () => assert.fail("A stale position must fail before reading the model"),
        });
        assert.throws(() => probe.replay(checkpoint, 39, archived),
            error => error instanceof JournalConflict && error.message.includes(field));
    }
    const replayed = journal.replay(checkpoint, 40, archived);
    const ticks = [];
    let current = checkpoint, sequence = 40;
    for (const edit of [
        panel => {
            panel.gauges.add(gauge("gauge-1", 4.15));
            panel.gauges.at(0).levelMm = 3.45;
        },
        () => {},
        panel => {
            panel.gauges.at(0).levelMm = 9.5;
            panel.gauges.at(0).levelMm = 3.45;
        },
        panel => { panel.gauges.at(1).levelMm = 1.25; },
    ]) {
        const bytes = journal.recordFrameProtobuf(current, sequence, edit);
        const binary = journal.replayProtobuf(current, sequence, bytes);
        const result = journal.recordFrameWithResult(current, sequence, edit);
        assert.equal(binary.sequence, result.sequence);
        assert.ok(journal.sameState(binary.model, result.model));
        assert.throws(() => journal.replayProtobuf(current, sequence - 1, bytes), JournalConflict);
        ticks.push(JSON.parse(result.text));
        current = result.model;
        sequence = result.sequence;
    }
    assert.equal(sequence, 43);
    assert.equal(replayed.sequence, sequence);
    assert.equal(ModelSnapshot.write(current), ModelSnapshot.write(replayed.model));
    console.log(JSON.stringify({ ticks, replayed: JSON.parse(ModelSnapshot.write(replayed.model)) }));
} else if (action === "record") {
    const edit = panel => {
        panel.gauges.add(gauge("gauge-1", Number(args[1])));
        panel.gauges.at(0).levelMm = Number(args[0]);
    };
    const live = journal.copyCheckpoint(checkpoint, 0);
    const recorder = JournalRecorder.open(live, journal);
    edit(live);
    const text = recorder.finish();
    assert.equal(text, journal.recordFrame(checkpoint, 0, edit));
    console.log(text);
} else if (action === "live") {
    const live = journal.copyCheckpoint(checkpoint, 40);
    const history = UndoHistory.open(live);
    const changes = ChangeRecorder.open(live);
    const first = live.gauges.at(0);
    const child = gauge("second", 1);
    first.vmfChanges.addListener(() => {
        if (first.levelMm === 2) first.levelMm = 3;
    });
    const recorder = JournalRecorder.open(live, journal, 40);
    assert.throws(() => JournalRecorder.open(live, journal));
    assert.equal(recorder.publishFrame(), undefined);
    assert.throws(() => live.vmfChanges.atomicEdit(() => {
        live.gauges.add(gauge("second", 10));
        throw Error("rollback");
    }), /rollback/);
    assert.equal(recorder.publishFrame(), undefined);
    live.vmfChanges.edit(() => {
        live.vmfChanges.atomicEdit(() => { live.gauges.add(child); child.levelMm = 4; });
        first.levelMm = 2;
    });
    const frame = recorder.publishFrame();
    assert.equal(frame.sequence, 41);
    assert.equal(frame.operations.length, 4);
    frame.operations.length = 0;
    assert.equal(history.undo(), "applied");
    assert.equal(recorder.publishFrame().sequence, 42);
    assert.equal(history.redo(), "applied");
    const text = recorder.finish();
    assert.throws(() => recorder.finish());
    recorder.close();
    const replay = journal.replay(checkpoint, 40, text);
    assert.equal(replay.sequence, 43);
    assert.equal(replay.model.gauges.at(0).levelMm, 3);
    assert.equal(replay.model.gauges.at(1).levelMm, 4);
    assert.ok(journal.sameState(replay.model, live));
    assert.equal(changes.publishTransaction().changes.length, 12);
    changes.close();
    const binary = JournalRecorder.open(live, journal);
    const before = journal.copyCheckpoint(live, 0);
    first.levelMm = 5;
    assert.ok(journal.sameState(journal.replayProtobuf(before, 0, binary.finishProtobuf()).model, live));
    const failed = JournalRecorder.open(live, journal);
    first.id = "changed";
    assert.throws(() => failed.finish(), /changed ID/);
    const discard = JournalRecorder.open(live, journal);
    first.levelMm = 6;
    discard.close();
    assert.equal(first.levelMm, 6);
    assert.equal(history.undo(), "applied");
    history.close();
    console.log(text);
} else {
    const text = readFileSync(0, "utf8");
    const replay = () => journal.replay(checkpoint, 0, text);
    if (action === "invalid") {
        const { malformed, conflicts } = JSON.parse(text);
        for (const bad of malformed) {
            assert.throws(() => journal.replay(checkpoint, 0, bad),
                e => e instanceof TypeError || e instanceof SyntaxError || e instanceof RangeError, bad);
            assert.equal(ModelSnapshot.write(checkpoint), initial);
        }
        for (const stale of conflicts) {
            assert.throws(() => journal.replay(checkpoint, 0, stale), JournalConflict, stale);
            assert.equal(ModelSnapshot.write(checkpoint), initial);
        }
    } else if (action === "conflict") {
        assert.throws(replay, JournalConflict);
        console.log(initial);
    } else {
        const { model, sequence } = replay();
        assert.equal(sequence, 1);
        assert.notEqual(model.gauges.at(0), replay().model.gauges.at(0));
        console.log(ModelSnapshot.write(model));
    }
}
assert.equal(ModelSnapshot.write(checkpoint), initial);
