import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { SnapshotProtobuf as codec, SnapshotRegistry } from "../../../targets/typescript/runtime/dist/index.js";
import * as documents from "../../portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/documents/model.g.js";
import * as generics from "../../portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/generics/model.g.js";
import * as scalars from "../../portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/scalars/model.g.js";
import * as collections from "../../portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/collections/model.g.js";
import * as tree from "../../portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/tree/model.g.js";
import { Input, Output } from "../../../targets/typescript/runtime/dist/wire-protobuf.js";

const rows = JSON.parse(readFileSync(new URL("../primitives.json", import.meta.url), "utf8"));
for (const [kind, text, hex] of rows) {
    const out = new Output(100, 1);
    const input = new Input(Uint8Array.from(Buffer.from(hex, "hex")), 1);
    switch (kind) {
        case "utf8":
            out.text(text);
            assert.equal(input.text(), text);
            break;
        case "fixed32":
            out.fixed32(Number(text));
            assert.equal(input.fixed32(), Number(text));
            break;
        case "fixed64":
            out.fixed64(BigInt(text));
            assert.equal(BigInt.asIntN(64, input.fixed64()), BigInt(text));
            break;
        case "varint":
        case "zigzag":
            out.signed(BigInt(text), kind === "zigzag");
            assert.equal(input.signed(kind === "zigzag"), BigInt(text));
            break;
        default: throw new Error(kind);
    }
    assert.equal(input.more, false);
    assert.equal(Buffer.from(out.result()).toString("hex"), hex);
}
assert.throws(() => new Output(10, 1).text("\ud800"));
assert.throws(() => new Input(Uint8Array.of(1, 0xff), 1).text());
assert.throws(() => new Input(Uint8Array.from(Array(10).fill(255)), 1).signed());
console.log(`TypeScript verified ${rows.length} shared primitive vectors.`);

const folder = process.argv[2];
const cpp = process.argv.includes("--cpp");
const { Catalog, Item, Tool, ModelSnapshot: { registry } } = documents;
const input = readFileSync(join(folder, cpp ? "cpp-reply.pb" : "catalog.pb"));
const catalog = codec.read(input, Catalog, registry);
const items = Array.from(catalog.main.items);
assert.equal(catalog.serial, 9007199254740993n);
assert.deepEqual([...catalog.serials], [-(1n << 63n), -1n, 0n, (1n << 63n) - 1n]);
assert.equal(catalog.ratio, -0);
assert.equal(catalog.active, cpp);
assert.equal(catalog.optional, cpp ? null : 0);
assert(items[0] instanceof Tool);
assert.equal(items[0].size, cpp ? 23 : 17);
assert.equal(catalog.favorite, items[cpp ? 1 : 0]);
assert.equal(catalog.highlights.count, 2);
for (const tool of catalog.highlights) assert.equal(tool, items[0]);
assert.deepEqual(Buffer.from(codec.write(catalog, registry)), input);
const variant = codec.write(items[0], registry, { declaredType: Item });
assert.equal(codec.read(variant, Item, registry).size, items[0].size);

const codes = readFileSync(join(folder, cpp ? "cpp-codes.pb" : "codes.pb"));
const slot = codec.read(codes, generics.CodeSlot, generics.ModelSnapshot.registry);
const history = [...slot.history];
assert.equal(slot.value, history[0]);
assert.equal(slot.value, history[2]);
assert.notEqual(slot.value, history[1]);
assert.equal(slot.value.name, cpp ? "ruby" : "red");
assert.equal(history[1].name, "red");

// Locked numbers outlive changes to declaration order. Define a shared value at its first wire occurrence.
const genericRegistry = generics.ModelSnapshot.registry;
const reordered = new SnapshotRegistry(genericRegistry.types.map(t => t.runtimeType === generics.CodeSlot
    ? { ...t, properties: [...t.properties].reverse() } : t));
assert.deepEqual(codec.write(slot, reordered), codec.write(slot, genericRegistry));

const alternate = codec.read(Buffer.from("5001520202035004a006011081000800", "hex"), Catalog, registry);
assert.equal(alternate.count, 1);
assert.deepEqual([...alternate.serials], [1n, 2n, 3n, 4n]);
function reject(model, type, hex, options = {}) {
    assert.throws(() => codec.read(Buffer.from(hex, "hex"), type, model.ModelSnapshot.registry, options), TypeError, hex);
}
for (const invalid of readFileSync(new URL("../invalid-catalog.txt", import.meta.url), "utf8").trim().split(/\r?\n/)) {
    reject(documents, Catalog, invalid);
}
for (const hex of ["508002", "40808004", "08808004"]) reject(scalars, scalars.Scalars, hex);
reject(documents, Item, "12001a00");
reject(collections, collections.Catalog, "2202080022020800");
reject(collections, collections.Catalog, "12020101");
reject(tree, tree.Box, "0a080a060a040a020a00", { maxDepth: 4 });
for (const limits of [{ maxBytes: input.length - 1 }, { maxDepth: 3 }]) {
    assert.throws(() => codec.read(input, Catalog, registry, limits), TypeError);
    assert.throws(() => codec.write(catalog, registry, limits), TypeError);
}

// Flip every bit. Valid mutations must still round-trip, including signed and non-finite numbers.
for (let bit = 0; bit < 8 * input.length; bit++) {
    const mutation = new Uint8Array(input);
    mutation[bit >>> 3] ^= 1 << (bit & 7);
    let copy;
    try {
        copy = codec.read(mutation, Catalog, registry);
    } catch (error) {
        if (error instanceof TypeError) continue;
        throw error;
    }
    codec.read(codec.write(copy, registry), Catalog, registry);
}
console.log("TypeScript checked the", cpp ? "C++" : "Java", "models, malformed messages and", input.length * 8, "mutations.");
