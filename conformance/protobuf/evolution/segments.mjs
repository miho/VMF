import assert from "node:assert/strict";
import { readFileSync, readdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { Journal, JournalRecorder, ModelValidationError, UndoHistory } from "@mihosoft/vmf-runtime";
import { Board, Card, ModelSnapshot } from "./probe/board/model.g.js";

export function run(dir, mode) {
    const root = Object.assign(new Board(), { id: "root", title: "Draft" });
    const journal = new Journal(ModelSnapshot.registry, "Board", 1, "start");
    if (mode === "reject") {
        for (const name of readdirSync(dir)) {
            const data = readFileSync(join(dir, name));
            assert.throws(() => name.endsWith(".pb") ? journal.replayProtobuf(root, 0, data)
                : journal.replay(root, 0, data.toString()), name);
            assert.equal(root.cards.count, 0);
        }
        return;
    }
    if (mode === "read") {
        for (const ext of ["json", "pb"]) {
            let current = root;
            for (let i = 0; i < 4; i++) {
                const path = join(dir, `${i}.${ext}`);
                current = (ext === "pb" ? journal.replayProtobuf(current, i, readFileSync(path))
                    : journal.replay(current, i, readFileSync(path, "utf8"))).model;
                const a = [...current.cards].find(c => c.id === "a");
                assert.equal(current.cards.count, i === 2 ? 1 : 2);
                assert.ok(a.tags.contains(i ? "ready" : "draft"));
                assert.equal(a.votes.get(""), i ? 3 : null);
                assert.equal(a.labels.get(-1), i ? "new" : "old");
                assert.ok(i ? a.next === null : a.next.previous === a);
            }
        }
        return;
    }
    const rec = JournalRecorder.open(root, journal), history = UndoHistory.open(root);
    const save = index => writeFileSync(join(dir, `${index}.${mode}`),
        mode === "pb" ? rec.publishSegmentProtobuf() : rec.publishSegment());
    const a = Object.assign(new Card(), { id: "a" }), b = Object.assign(new Card(), { id: "b" });
    a.votes.put("", null);
    a.votes.put("tail", 7);
    a.labels.put(-1, "old");
    a.tags.add("draft");
    assert.throws(() => root.vmfChanges.atomicEdit(() => {
        root.cards.add(a);
        root.title = "";
        root.requireValid();
    }), e => e instanceof ModelValidationError && e.issues.length > 0);
    assert.ok(!root.cards.count && root.title === "Draft" && !history.canUndo && !rec.publishSegment());
    root.vmfChanges.atomicEdit(() => {
        root.cards.add(a);
        root.cards.add(b);
        a.next = b;
        root.requireValid();
    });
    assert.ok(rec.publishFrame());
    save(0);
    root.vmfChanges.atomicEdit(() => {
        a.votes.put("", 3);
        a.labels.put(-1, "new");
        a.tags.add("ready");
        a.next = null;
    });
    a.votes.remove("");
    assert.equal(history.undo(), "applied");
    assert.deepEqual([...a.votes], [["", 3], ["tail", 7]]);
    save(1);
    root.cards.remove(b);
    save(2);
    assert.equal(history.undo(), "applied");
    save(3);
    assert.ok(!rec.publishSegment() && !JSON.parse(rec.finish()).transactions.length);
    history.close();
}
