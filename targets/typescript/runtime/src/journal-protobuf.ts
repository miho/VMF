// The portable V1 profile in resources/schema/journal-v1.proto. Capture and replay own model validation.
import { BLOCK, Input, Output, VARINT, WIDE, WORD, requireWire as check } from "./wire-protobuf.js";
import { hex, unhex, type Definition, type Document, type Edit, type ValueEdit, type Entry, type Value } from "./journal-values.js";

const limit = 16 * 1024 * 1024;
const edits = ["", "SET", "LIST_ADD", "LIST_REMOVE", "LIST_SET", "MAP_EDIT", "TYPED_MAP_EDIT", "SET_EDIT", "REF_SET_EDIT"];
const integers = ["BYTE", "SHORT", "INT", "LONG"];

function text(out: Output, field: number, value: string): void {
    out.tag(field, BLOCK);
    out.text(value);
}

function writeValue(parent: Output, field: number, value: Value): void {
    const out = parent.child(), raw = value.text!;
    switch (value.kind) {
        case "NULL": out.message(1, out.child()); break;
        case "BOOLEAN": out.tag(2, VARINT); out.uint(raw === "true" ? 1 : 0); break;
        case "FLOAT": out.tag(7, WORD); out.real(unhex(raw), 4); break;
        case "DOUBLE": out.tag(8, WIDE); out.real(unhex(raw), 8); break;
        case "CHAR": out.tag(9, VARINT); out.uint(Number(raw)); break;
        case "STRING": text(out, 10, raw); break;
        case "REFERENCE": text(out, 11, raw); break;
        default: {
            const index = integers.indexOf(value.kind);
            check(index >= 0, "Unsupported portable value " + value.kind);
            out.tag(3 + index, VARINT);
            out.signed(BigInt(raw), true);
        }
    }
    parent.message(field, out);
}

function pairs(entries: Entry[]): Value[] {
    return entries.flatMap(entry => ["typedKey" in entry ? entry.typedKey : { kind: "STRING", text: entry.key }, entry.value]);
}

function entries(values: Value[], typed: boolean): Entry[] {
    check(!(values.length % 2), "Incomplete map entry");
    const result: Entry[] = [];
    for (let i = 0; i < values.length; i += 2) {
        const key = values[i], value = values[i + 1];
        check(typed || key.kind === "STRING", "Expected string key");
        result.push(typed ? { typedKey: key, value } : { key: key.text!, value });
    }
    return result;
}

function writeEdit(frame: Output, op: Edit): void {
    const edit = frame.child(), kind = edits.indexOf(op.kind);
    check(kind > 0, "Unsupported portable edit");
    edit.tag(1, VARINT); edit.uint(kind);
    text(edit, 2, op.target);
    text(edit, 3, op.property);
    if ("indices" in op && op.indices.length) {
        const packed = edit.child(false);
        for (const index of op.indices) {
            check(index <= 0x7fffffff, "Journal index out of range");
            packed.uint(index);
        }
        edit.message(4, packed);
    }
    for (const value of "beforeEntries" in op ? pairs(op.beforeEntries) : op.before) writeValue(edit, 5, value);
    for (const value of "afterEntries" in op ? pairs(op.afterEntries) : op.after) writeValue(edit, 6, value);
    for (const entry of "created" in op ? op.created : []) {
        const creation = edit.child();
        text(creation, 1, entry.id);
        text(creation, 2, entry.type);
        const field = (tag: number, key: string, values: Value[]) => {
            const property = creation.child();
            text(property, 1, key);
            for (const value of values) writeValue(property, 2, value);
            creation.message(tag, property);
        };
        for (const [key, values] of Object.entries(entry.properties)) field(3, key, values);
        for (const map of entry.mapProperties ?? []) field(4, map.name, pairs(map.entries));
        for (const map of entry.typedMapProperties ?? []) field(5, map.name, pairs(map.entries));
        for (const set of entry.setProperties ?? []) field(6, set.name, set.values);
        edit.message(7, creation);
    }
    frame.message(2, edit);
}

export function writeJournal(doc: Document): Uint8Array {
    const out = new Output(limit, 8);
    out.tag(1, VARINT); out.uint(doc.version);
    text(out, 2, doc.model.id);
    out.tag(3, VARINT); out.uint(doc.model.version);
    text(out, 4, doc.root);
    text(out, 5, doc.base.checkpoint);
    if (doc.base.sequence) {
        out.tag(6, VARINT);
        out.signed(BigInt(doc.base.sequence));
    }
    for (const frame of doc.transactions) {
        const next = out.child();
        next.tag(1, VARINT); next.signed(BigInt(frame.sequence));
        for (const op of frame.operations) writeEdit(next, op);
        out.message(7, next);
    }
    return out.result();
}

function invalid(): never { throw new TypeError("Unknown journal field or incorrect wire type"); }

// Return the complete key so a wrong wire type cannot be mistaken for a valid edit.
function* fields(input: Input, lastSingular: number): Generator<number> {
    let seen = 0;
    while (input.more) {
        const [field, wire] = input.tag();
        if (field <= lastSingular) {
            check(!(seen & (1 << field)), "Duplicate journal field");
            seen |= 1 << field;
        }
        yield field * 8 + wire;
    }
}

function number(input: Input, max = 0x7fffffff): number {
    const n = input.uint();
    check(n <= max, "Journal integer out of range");
    return n;
}

function readValue(input: Input): Value {
    const [field, wire] = input.tag();
    let value: Value;
    switch (field * 8 + wire) {
        case 10:
            check(!input.child().more, "Invalid null value");
            value = { kind: "NULL", text: null };
            break;
        case 16: value = { kind: "BOOLEAN", text: String(number(input, 1) !== 0) }; break;
        case 24: case 32: case 40: case 48: {
            const n = input.signed(true);
            check(BigInt.asIntN(8 << (field - 3), n) === n, "Journal integer out of range");
            value = { kind: integers[field - 3], text: String(n) };
            break;
        }
        case 61: value = { kind: "FLOAT", text: hex(input.real(4), true) }; break;
        case 65: value = { kind: "DOUBLE", text: hex(input.real(8), false) }; break;
        case 72: value = { kind: "CHAR", text: String(number(input, 65535)) }; break;
        case 82: value = { kind: "STRING", text: input.text() }; break;
        case 90: value = { kind: "REFERENCE", text: input.text() }; break;
        default: invalid();
    }
    check(!input.more, "Multiple alternatives in journal value");
    return value;
}

function creation(input: Input): Definition {
    const result: Definition = { id: "", type: "", properties: Object.create(null) };
    for (const key of fields(input, 2)) {
        switch (key) {
            case 10: result.id = input.text(); break;
            case 18: result.type = input.text(); break;
            case 26: case 34: case 42: case 50: {
                const prop = input.child(), values: Value[] = [];
                let name = "";
                for (const tag of fields(prop, 1)) {
                    if (tag === 10) name = prop.text();
                    else if (tag === 18) values.push(readValue(prop.child()));
                    else invalid();
                }
                check(!Object.hasOwn(result.properties, name), "Duplicate creation property");
                if (key === 26) result.properties[name] = values;
                else if (key === 50) (result.setProperties ??= []).push({ name, values });
                else {
                    const section = key === 34 ? "mapProperties" : "typedMapProperties";
                    (result[section] ??= []).push({ name, entries: entries(values, key === 42) });
                }
                break;
            }
            default: invalid();
        }
    }
    return result;
}

function edit(input: Input): Edit {
    const op: ValueEdit = { kind: "", target: "", property: "", indices: [], before: [], after: [], created: [] };
    for (const key of fields(input, 3)) {
        switch (key) {
            case 8: op.kind = edits[number(input, edits.length - 1)]; break;
            case 18: op.target = input.text(); break;
            case 26: op.property = input.text(); break;
            case 32: op.indices.push(number(input)); break;
            case 34: {
                const packed = input.child(false);
                while (packed.more) op.indices.push(number(packed));
                break;
            }
            case 42: op.before.push(readValue(input.child())); break;
            case 50: op.after.push(readValue(input.child())); break;
            case 58: op.created.push(creation(input.child())); break;
            default: invalid();
        }
    }
    const { kind, target, property, before, after } = op;
    if (kind === "MAP_EDIT" || kind === "TYPED_MAP_EDIT" || kind === "SET_EDIT") {
        check(!op.indices.length && !op.created.length, "Unexpected positions or creation");
        if (kind === "SET_EDIT") return { kind, target, property, before, after };
        return { kind, target, property, beforeEntries: entries(before, kind === "TYPED_MAP_EDIT"),
            afterEntries: entries(after, kind === "TYPED_MAP_EDIT") };
    }
    return op;
}

export function readJournal(data: Uint8Array): Document {
    check(data instanceof Uint8Array && data.length <= limit, "Expected bounded journal bytes");
    const input = new Input(data, 8);
    const doc: Document = { format: "vmf-journal", version: 0, model: { id: "", version: 0 }, root: "",
        base: { checkpoint: "", sequence: 0 }, transactions: [] };
    for (const key of fields(input, 6)) {
        switch (key) {
            case 8: doc.version = input.uint(); break;
            case 18: doc.model.id = input.text(); break;
            case 24: doc.model.version = number(input); break;
            case 34: doc.root = input.text(); break;
            case 42: doc.base.checkpoint = input.text(); break;
            case 48: doc.base.sequence = Number(input.signed()); break;
            case 58: {
                const frame = input.child(), operations: Edit[] = [];
                let sequence = 0;
                for (const tag of fields(frame, 1)) {
                    if (tag === 8) sequence = Number(frame.signed());
                    else if (tag === 18) operations.push(edit(frame.child()));
                    else invalid();
                }
                doc.transactions.push({ sequence, operations });
                break;
            }
            default: invalid();
        }
    }
    return doc;
}
