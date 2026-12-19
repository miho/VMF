import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { Journal, JournalConflict } from "@mihosoft/vmf-runtime";
import { Bin, Binding, Item, ModelSnapshot, Stock } from "./js/probe/stock/model.g.js";

const { valid, invalid } = JSON.parse(readFileSync(0, "utf8"));
const journal = new Journal(ModelSnapshot.registry, "Stock", 1, "base");
const base = Object.assign(new Stock(), { id: "root" });
const item = id => Object.assign(new Item(), { id, sku: id });
base.bins.add(Object.assign(new Bin(), { id: "b0" }));
base.bins.at(0).items.add(item("i0"));
for (const [label, document] of Object.entries(valid)) {
    const { model, sequence } = journal.replay(base, 0, document);
    const b = model.bins.at(1);
    assert.equal(sequence, 1);
    assert.equal(b.stock, model);
    assert.equal(b.featured.display, b);
    const order = Array.from(({ adjacent: "213", sparse: "321" })[label] ?? "123");
    assert.deepEqual(Array.from(b.items, x => x.id), order.map(i => "i" + i));
    assert.deepEqual(Array.from(b.picks, x => x.id), order.map(i => "i" + i));
    assert.deepEqual([...b.labels], order.map(i => "ABC"[Number(i) - 1]));
    for (const x of b.items) {
        assert.equal(x.bin, b);
        assert.equal(b.items.findByKey(x.sku), x);
    }
    assert.equal(b.bindings.findByKey(b.items.findByKey("i1")), b.bindings.at(0));
}
for (const [label, document] of Object.entries(invalid)) {
    assert.throws(() => journal.replay(base, 0, document),
        error => error instanceof Error && !(error instanceof JournalConflict), label);
}

const text = journal.recordFrame(base, 0, stock => {
    const b = Object.assign(new Bin(), { id: "b1" });
    b.items.add(item("i1"));
    b.bindings.add(Object.assign(new Binding(), { id: "bind", target: b.items.at(0) }));
    stock.bins.add(b);
    b.featured = item("f");
    b.featured = null;
    b.items.add(stock.bins.at(0).items.at(0));
    b.items.set(1, item("i2"));
    b.items.removeAt(1);
});
assert.equal(base.bins.count, 1);
assert.equal(base.bins.at(0).items.at(0).id, "i0");
console.log(text);
