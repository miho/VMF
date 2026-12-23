import { __vmfJournal, __vmfJournalBoundary, __vmfRequireAtomicIdle, changesOf, type ModelChange } from "./changes.js";
import { deepCopy } from "./content.js";
import { isInstance } from "./model-types.js";
import { modelTypeOf } from "./reflection.js";
import { containmentLinkOf } from "./relationships.js";
import type { ModelConstructor, SnapshotProperty, SnapshotRegistry, SnapshotType } from "./snapshot-registry.js";
import { JsonNumber, parseJson, requireValidText, type JsonValue } from "./wire-json.js";
import { hex, unhex, type Value, type Definition, type Edit, type Document } from "./journal-values.js";
import { readJournal, writeJournal } from "./journal-protobuf.js";

type List = Iterable<unknown> & {
    at(i: number): unknown; count: number; clear(): void; insert(i: number, x: unknown): void;
    set(i: number, x: unknown): void; removeAt(i: number): void;
};
const kinds = new Map(Object.entries({
    string: "STRING", boolean: "BOOLEAN", char: "CHAR", int8: "BYTE", int16: "SHORT",
    int32: "INT", int64: "LONG", float32: "FLOAT", float64: "DOUBLE",
}));

const begin = Symbol("begin");
export type JournalFrame = Document["transactions"][number];

export class JournalConflict extends Error {}

function check(ok: unknown, message: string): asserts ok {
    if (!ok) throw new TypeError(message);
}

function name(value: unknown): string {
    check(typeof value === "string" && value.trim(), "Expected a nonempty journal name");
    requireValidText(value, "journal name");
    return value;
}

function integer(value: unknown): number {
    check(typeof value === "number" && Number.isSafeInteger(value) && value >= 0, "Invalid sequence or index");
    return value;
}

function modelVersion(value: unknown): number {
    const version = integer(value);
    check(version > 0 && version <= 2147483647, "Invalid model version");
    return version;
}

function match(field: string, value: unknown, expected: unknown): void {
    if (value !== expected) {
        throw new JournalConflict(field + " in journal " + String(value) + " differs from checkpoint " + String(expected));
    }
}

// Use the snapshot tokenizer so duplicate keys and rounded sequence numbers cannot slip through.
function unpack(value: JsonValue): unknown {
    if (value instanceof JsonNumber) {
        check(/^(0|[1-9]\d*)$/.test(value.text), "Expected unsigned integer token");
        return integer(Number(value.text));
    }
    if (Array.isArray(value)) return value.map(unpack);
    if (value instanceof Map) return Object.fromEntries([...value].map(([key, v]) => [key, unpack(v)]));
    return value;
}

function fields(data: unknown, keys: string[]): asserts data is Record<string, unknown> {
    check(data && typeof data === "object" && !Array.isArray(data) && Object.keys(data).length === keys.length
        && keys.every(k => Object.hasOwn(data, k)), "Expected journal fields " + keys.join(", "));
}

function array(value: unknown): unknown[] {
    check(Array.isArray(value), "Expected journal array");
    return value;
}

function scalar(prop: SnapshotProperty, value: unknown): Value {
    check("scalarType" in prop, "Expected scalar");
    const kind = kinds.get(prop.scalarType);
    check(kind, "Unsupported journal scalar");
    let text: string;
    if (kind === "STRING") {
        check(typeof value === "string" && (!("literals" in prop) || !prop.literals
            || prop.literals.includes(value)), "Invalid string");
        requireValidText(value, "journal string");
        text = value;
    } else if (kind === "CHAR") {
        check(typeof value === "string" && value.length === 1, "Invalid UTF-16 unit");
        text = String(value.charCodeAt(0));
    } else if (kind === "BOOLEAN") {
        check(typeof value === "boolean", "Invalid boolean");
        text = String(value);
    } else if (kind === "DOUBLE" || kind === "FLOAT") {
        check(typeof value === "number", "Invalid float");
        text = hex(value, kind === "FLOAT");
    } else {
        const bits = Number(prop.scalarType.slice(3));
        check(bits === 64 ? typeof value === "bigint" : typeof value === "number" && Number.isInteger(value),
            "Invalid integer");
        const n = BigInt(value as bigint | number);
        check(BigInt.asIntN(bits, n) === n, "Integer out of range");
        text = String(n);
    }
    return { kind, text };
}

function list(prop: SnapshotProperty): boolean {
    return prop.kind.endsWith("List");
}

function checkProperty(prop: SnapshotProperty): void {
    check((list(prop) || ["scalar", "containment", "reference"].includes(prop.kind))
        && !("opposite" in prop && prop.opposite)
        && (!("scalarType" in prop) || kinds.has(prop.scalarType)),
        "Unsupported journal property " + prop.wireName);
}

// Native containment setters can detach an object implicitly. A journal must record that removal.
function checkAttachment(prop: SnapshotProperty, value: unknown, previous?: unknown): void {
    if (prop.kind.startsWith("containment") && value !== null && value !== previous) {
        check(containmentLinkOf(value as object).owner === undefined, "Journal child already has a container");
    }
}

function sameValue(data: unknown, expected: Value): boolean {
    fields(data, ["kind", "text"]);
    return data.kind === expected.kind && data.text === expected.text;
}

/** Record and replay the mutable, ID-addressed subset of V1 JSON and Protobuf journals. */
export class Journal<T extends object> {
    readonly #types = new Map<string, SnapshotType>();
    readonly #names = new Map<Function, string>();
    readonly #properties = new Map<Function, Map<string, SnapshotProperty>>();
    readonly #idOf?: (value: object) => string;

    constructor(readonly registry: SnapshotRegistry, readonly model: string, readonly version: number,
                readonly checkpoint: string, options: { wireNames?: boolean; idOf?: (value: object) => string } = {}) {
        name(model);
        name(checkpoint);
        modelVersion(version);
        this.#idOf = options.idOf;
        for (const entry of registry.types) {
            const meta = modelTypeOf(entry.runtimeType);
            const alias = name(meta.annotationValues("vmf:wire:type:journal")[0]
                ?? meta.annotationValues("vmf:wire:type")[0] ?? meta.name);
            check(!this.#types.has(alias), "Ambiguous journal type");
            this.#types.set(alias, entry);
            this.#names.set(entry.runtimeType, alias);
            const props = new Map<string, SnapshotProperty>();
            for (const prop of entry.properties) {
                let key = prop.name ?? prop.wireName;
                const field = meta.property(key);
                if (field && options.wireNames) {
                    key = field.annotationValues("vmf:wire:name:journal")[0] ?? field.annotationValues("vmf:wire:name")[0]
                        ?? field.annotationValues("vmf:jackson:rename")[0] ?? key;
                }
                check(!props.has(key), "Ambiguous journal property " + key);
                props.set(name(key), prop);
            }
            this.#properties.set(entry.runtimeType, props);
        }
    }

    #id(obj: object): string {
        const entry = this.registry.typeForClass(obj.constructor as ModelConstructor<object>, "journal");
        if (this.#idOf) return name(this.#idOf(obj));
        check(entry.idProperty?.scalarType === "string", entry.wireName + " needs a string @Id or idOf");
        return name(entry.idProperty.get(obj));
    }

    #graph(root: T): Map<string, object> {
        const objects = new Map<string, object>(), todo: object[] = [root], refs: object[] = [];
        while (todo.length) {
            const obj = todo.pop()!, key = this.#id(obj);
            check(!objects.has(key), "Duplicate object ID " + key);
            objects.set(key, obj);
            check(!this.#types.get(this.#names.get(obj.constructor)!)!.immutable, "Immutable journal object");
            for (const prop of this.#properties.get(obj.constructor)!.values()) {
                checkProperty(prop);
                if ("modelType" in prop) {
                    const value = prop.get(obj);
                    const targets = prop.kind.startsWith("containment") ? todo : refs;
                    if (value != null) {
                        if (list(prop)) for (const child of value as Iterable<object>) targets.push(child);
                        else targets.push(value);
                    }
                }
            }
        }
        for (const ref of refs) check(objects.get(this.#id(ref)) === ref, "Reference outside checkpoint");
        return objects;
    }

    #value(prop: SnapshotProperty, value: unknown): Value {
        if (value === null) {
            check(("nullable" in prop && prop.nullable) || prop.kind === "reference" || prop.kind === "containment",
                "Unexpected null");
            return { kind: "NULL", text: null };
        }
        if ("modelType" in prop) {
            check(isInstance(value, prop.modelType()), "Wrong reference type");
            return { kind: "REFERENCE", text: this.#id(value as object) };
        }
        return scalar(prop, value);
    }

    #decode(prop: SnapshotProperty, data: unknown, objects: Map<string, object>): unknown {
        fields(data, ["kind", "text"]);
        const { kind, text } = data;
        let value: unknown = null;
        if (kind !== "NULL") {
            check(typeof text === "string", "Missing journal text");
            if ("modelType" in prop) {
                value = objects.get(text);
                // The ID may belong to a forward declaration whose properties are still pending.
                check(kind === "REFERENCE" && isInstance(value, prop.modelType()), "Unknown ID or wrong reference type");
                return value;
            } else if (kind === "STRING") value = text;
            else if (kind === "BOOLEAN") value = text === "true";
            else if (kind === "DOUBLE" || kind === "FLOAT") value = unhex(text);
            else if (kind === "CHAR") value = String.fromCharCode(Number(text));
            else {
                check(text.length <= 20 && /^-?\d+$/.test(text), "Invalid integer");
                value = kind === "LONG" ? BigInt(text) : Number(text);
            }
        }
        check(sameValue(data, this.#value(prop, value)), "Wrong kind or noncanonical value");
        return value;
    }

    #definition(obj: object): Definition {
        const properties = Object.create(null) as Record<string, Value[]>;
        for (const [key, prop] of this.#properties.get(obj.constructor)!) {
            const value = prop.get(obj);
            properties[key] = (list(prop) ? Array.from(value as Iterable<unknown>) : [value])
                .map(item => this.#value(prop, item));
        }
        return { id: this.#id(obj), type: this.#names.get(obj.constructor)!, properties };
    }

    #state(root: T): string {
        return this.#definitions(this.#graph(root));
    }

    #definitions(graph: Map<string, object>): string {
        return JSON.stringify([...graph.values()].map(obj => this.#definition(obj)));
    }

    /** Stable root identity and exact graph comparison for journal checkpoint recovery. */
    rootId(root: T): string { return this.#id(root); }

    sameState(left: T, right: T): boolean { return this.#state(left) === this.#state(right); }

    /** Validate a replica's initial sequence, IDs, relationships and scalar values before copying it. */
    copyCheckpoint(checkpoint: T, sequence: number): T {
        integer(sequence);
        for (const obj of this.#graph(checkpoint).values()) this.#definition(obj);
        return deepCopy(checkpoint, this.registry);
    }

    /** Edit a private working copy. Return the document only after independent replay. */
    recordFrame(checkpoint: T, sequence: number, edit: (working: T) => void): string {
        return this.recordFrameWithResult(checkpoint, sequence, edit).text;
    }

    /** Return the verified replay, isolated from any references retained by the edit callback. */
    recordFrameWithResult(checkpoint: T, sequence: number, edit: (working: T) => void):
            { text: string; model: T; sequence: number } {
        const { document, working } = this.#capture(checkpoint, sequence, edit);
        const text = JSON.stringify(document);
        const replayed = this.replay(checkpoint, sequence, text);
        check(this.#state(working) === this.#state(replayed.model), "Uncaptured journal edit");
        return { text, ...replayed };
    }

    /** Record a verified, typed journal-v1.proto message. */
    recordFrameProtobuf(checkpoint: T, sequence: number, edit: (working: T) => void): Uint8Array {
        const { document, working } = this.#capture(checkpoint, sequence, edit);
        const bytes = writeJournal(document);
        const replayed = this.replayProtobuf(checkpoint, sequence, bytes);
        check(this.#state(working) === this.#state(replayed.model), "Uncaptured journal edit");
        return bytes;
    }

    #capture(checkpoint: T, sequence: number, edit: (working: T) => void): { document: Document; working: T } {
        integer(sequence);
        const working = deepCopy(checkpoint, this.registry), known = this.#graph(working);
        const operations: Edit[] = [];
        const capture = this.#encoder(known, operations);
        const unsubscribe = changesOf(working).addListener(capture);
        try {
            const outcome: unknown = edit(working);
            if (outcome instanceof Promise) {
                // The caller can catch the synchronous error, but cannot observe this promise.
                void outcome.catch(() => {});
                throw new TypeError("A journal edit must be synchronous");
            }
        } finally {
            unsubscribe();
        }
        const document = {
            format: "vmf-journal", version: 1, model: { id: this.model, version: this.version },
            root: this.#id(checkpoint), base: { checkpoint: this.checkpoint, sequence },
            transactions: operations.length ? [{ sequence: integer(sequence + 1), operations }] : [],
        };
        return { document, working };
    }

    #encoder(known: Map<string, object>, operations: Edit[]) {
        return (change: ModelChange) => {
            // A generated @Container change is the inverse of the owning containment edit.
            const field = modelTypeOf(change.source).property(change.property);
            if (field?.annotationValues("vmf:property:containment-info")
                .some(v => v === "container" || v.startsWith("container:"))) return;
            const target = this.#id(change.source);
            check(known.get(target) === change.source, "Unknown object or changed ID");
            const property = [...this.#properties.get(change.source.constructor)!]
                .find(([, p]) => (p.name ?? p.wireName) === change.property);
            check(property, "Unknown changed property");
            const [key, prop] = property;
            const created: Definition[] = [];
            const before = change.kind === "set" ? [change.oldValue]
                : change.kind === "remove" ? change.values : change.replaced;
            const after = change.kind === "set" ? [change.newValue]
                : change.kind === "remove" ? [] : change.values;
            operations.push({
                kind: { set: "SET", add: "LIST_ADD", remove: "LIST_REMOVE", replace: "LIST_SET" }[change.kind],
                target, property: key, indices: [...(change.indices ?? [])],
                before: (before ?? []).map(v => this.#value(prop, v)),
                after: (after ?? []).map(v => {
                    const value = this.#value(prop, v);
                    if (value.kind === "REFERENCE") this.#introduce(v as object, known, created);
                    return value;
                }), created,
            });
        };
    }

    // Only cache facts established by a complete comparison. The backing fields are
    // accessible to JS, so an absence of notifications is never proof of equality.
    #scalarCheck(left: Map<string, object>, right: Map<string, object>) {
        type Field = { prop: SnapshotProperty; a: unknown; b: unknown };
        const nodes: { source: object; copy: object; type: Function; fields: Field[] }[] = [];
        for (const [id, source] of left) {
            const copy = right.get(id)!;
            const type = source.constructor;
            if (copy.constructor !== type) return;
            const fields = [];
            for (const prop of this.#properties.get(type)!.values()) {
                if (prop.kind === "scalarList" || ("literals" in prop && prop.literals)) return;
                const read = (owner: object) => list(prop) ? Array.from(prop.get(owner) as Iterable<unknown>) : prop.get(owner);
                fields.push({ prop, a: read(source), b: read(copy) });
            }
            nodes.push({ source, copy, type, fields });
        }
        return () => {
            for (const { source, copy, type, fields } of nodes) {
                if (source.constructor !== type || copy.constructor !== type) return false;
                for (const field of fields) {
                    const { prop, a, b } = field;
                    const x = prop.get(source), y = prop.get(copy);
                    if (list(prop)) {
                        if (!sameMembers(x, a) || !sameMembers(y, b)) return false;
                    } else if (!Object.is(x, a) || !Object.is(y, b)) {
                        if (prop.kind !== "scalar" || prop.idProperty) return false;
                        check(sameValue(this.#value(prop, x), this.#value(prop, y)), "Uncaptured journal edit");
                        field.a = x;
                        field.b = y;
                    }
                }
            }
            return true;
        };
    }

    /** @internal Each live session owns a verifier, including objects detached in earlier frames. */
    [begin](live: T, sequence: number) {
        const shadow = this.copyCheckpoint(live, sequence);
        const known = this.#graph(live), objects = this.#graph(shadow);
        let verify = !this.#idOf && this.#definitions(known) === this.#definitions(objects)
            ? this.#scalarCheck(known, objects) : undefined;
        const pending: Edit[] = [];
        const capture = this.#encoder(known, pending);
        const document: Document = {
            format: "vmf-journal", version: 1, model: { id: this.model, version: this.version },
            root: this.#id(live), base: { checkpoint: this.checkpoint, sequence }, transactions: []
        };
        let failure: { cause: unknown } | undefined;
        let busy = false;
        const close = __vmfJournal(live, {
            capture(change) {
                if (failure) return;
                if (busy) {
                    failure = { cause: new Error("Write during journal capture or verification.") };
                    return;
                }
                busy = true;
                try { capture(change); }
                catch (cause) { failure = { cause }; }
                finally { busy = false; }
            },
            savepoint() {
                const before = new Map(known), length = pending.length, previous = failure;
                return () => {
                    pending.length = length;
                    known.clear();
                    before.forEach((value, key) => known.set(key, value));
                    failure = previous;
                };
            }
        });
        const checkCapture = () => { if (failure) throw failure.cause; };
        const publish = (finish: boolean) => {
            check(!busy, "Journal is busy");
            busy = true;
            try {
                checkCapture();
                for (const op of pending) this.#apply(objects, op);
                if (finish || this.#idOf) {
                    check(this.sameState(live, shadow), "Uncaptured journal edit");
                } else if (!verify || !pending.every(scalarWrite) || !verify()) {
                    // The ID tables used for replay also contain detached objects.
                    // Only the reachable graphs may seed the next comparison.
                    const left = this.#graph(live), right = this.#graph(shadow);
                    check(this.#definitions(left) === this.#definitions(right), "Uncaptured journal edit");
                    verify = this.#scalarCheck(left, right);
                }
                checkCapture();
                if (!pending.length) return undefined;
                const frame = {
                    sequence: integer(sequence + document.transactions.length + 1), operations: pending.splice(0)
                };
                document.transactions.push(frame);
                return frame;
            } finally { busy = false; }
        };
        return { document, publish, close, get busy() { return busy; } };
    }

    #introduce(obj: object, known: Map<string, object>, created: Definition[]): void {
        const id = this.#id(obj);
        if (known.has(id)) {
            check(known.get(id) === obj, "Duplicate object ID");
            return;
        }
        known.set(id, obj);
        created.push(this.#definition(obj));
        for (const prop of this.#properties.get(obj.constructor)!.values()) {
            if (!("modelType" in prop)) continue;
            const value = prop.get(obj);
            if (value != null) {
                if (list(prop)) for (const child of value as Iterable<object>) this.#introduce(child, known, created);
                else this.#introduce(value, known, created);
            }
        }
    }

    /** Validate all transactions against a copy, including old values and the caller's base sequence. */
    replay(checkpoint: T, sequence: number, text: string): { model: T; sequence: number } {
        return this.#replay(checkpoint, sequence, unpack(parseJson(text)));
    }

    /** Apply typed journal bytes using the same binding and preconditions as JSON. */
    replayProtobuf(checkpoint: T, sequence: number, bytes: Uint8Array): { model: T; sequence: number } {
        return this.#replay(checkpoint, sequence, readJournal(bytes));
    }

    #replay(checkpoint: T, sequence: number, doc: unknown): { model: T; sequence: number } {
        fields(doc, ["format", "version", "model", "root", "base", "transactions"]);
        check(doc.format === "vmf-journal" && doc.version === 1, "Unsupported journal");
        fields(doc.model, ["id", "version"]);
        fields(doc.base, ["checkpoint", "sequence"]);
        const id = name(doc.model.id), version = modelVersion(doc.model.version), root = name(doc.root);
        const base = name(doc.base.checkpoint), start = integer(doc.base.sequence);
        const frames = array(doc.transactions).map((frame, i) => {
            fields(frame, ["sequence", "operations"]);
            check(frame.sequence === integer(start + i + 1), "Journal sequence gap");
            const operations = array(frame.operations);
            check(operations.length, "Empty journal transaction");
            return operations;
        });
        match("model ID", id, this.model);
        match("model version", version, this.version);
        match("checkpoint ID", base, this.checkpoint);
        match("base sequence", start, integer(sequence));
        // Resolving a root may call application code. Check the entire position first.
        match("root ID", root, this.#id(checkpoint));
        const result = deepCopy(checkpoint, this.registry), objects = this.#graph(result);
        for (const operations of frames) {
            for (const op of operations) this.#apply(objects, op);
            this.#graph(result);
        }
        return { model: result, sequence: start + frames.length };
    }

    #apply(objects: Map<string, object>, op: unknown): void {
        fields(op, ["kind", "target", "property", "indices", "before", "after", "created"]);
        const owner = objects.get(name(op.target));
        check(owner, "Unknown target");
        const prop = this.#properties.get(owner.constructor)!.get(name(op.property));
        check(prop, "Unknown property");
        const kind = name(op.kind), single = kind === "SET", indices = array(op.indices).map(integer);
        check(indices.every((i, j) => !j || indices[j - 1] < i), "Unordered journal indices");
        check(single ? "set" in prop && !(prop.kind === "scalar" && prop.idProperty) && !indices.length
            : ["LIST_ADD", "LIST_REMOVE", "LIST_SET"].includes(kind) && list(prop) && indices.length,
            "Operation does not match property");
        const n = single ? 1 : indices.length, before = array(op.before), after = array(op.after);
        check(before.length === (kind === "LIST_ADD" ? 0 : n) && after.length === (kind === "LIST_REMOVE" ? 0 : n),
            "Invalid operation arity");
        const current = prop.get(owner) as List;
        // Validate both sides of this operation before reporting an old-value conflict.
        for (const v of before) this.#decode(prop, v, objects);
        const records = array(op.created);
        if (records.length) this.#initialize(objects, records, after);
        const values = after.map(v => this.#decode(prop, v, objects));
        before.forEach((v, i) => {
            const old = this.#value(prop, single ? current : current.at(indices[i]));
            if (!sameValue(v, old)) throw new JournalConflict("Old value differs at " + op.target + "." + op.property);
        });

        if ("set" in prop) {
            checkAttachment(prop, values[0], current);
            prop.set(owner, values[0]);
            check(this.#id(owner) === op.target, "Changed object ID");
        } else if (kind === "LIST_SET" && n === 1) {
            checkAttachment(prop, values[0], current.at(indices[0]));
            current.set(indices[0], values[0]);
        } else {
            // Replay is private. Vacate all replaced positions before inserting a permutation
            // so that no transient duplicate is visible to an ordered set or a keyed list.
            if (kind !== "LIST_ADD") {
                for (let i = n - 1; i >= 0; i--) current.removeAt(indices[i]);
            }
            values.forEach((value, i) => {
                checkAttachment(prop, value);
                current.insert(indices[i], value);
            });
        }
    }

    #initialize(objects: Map<string, object>, records: unknown[], after: unknown[]): void {
        const created = records.map(entry => {
            fields(entry, ["id", "type", "properties"]);
            const id = name(entry.id), type = this.#types.get(name(entry.type));
            check(type && !type.immutable && !objects.has(id), "Unknown type or duplicate ID");
            const obj = type.create();
            objects.set(id, obj);
            return { id, obj, data: entry.properties };
        });
        // Keyed lists may need a scalar or a reference on an entry declared later in the document.
        const phases: { obj: object; field: SnapshotProperty; values: unknown[] }[][] = [[], [], []];
        for (const { obj, data } of created) {
            const props = this.#properties.get(obj.constructor)!;
            fields(data, [...props.keys()]);
            for (const [key, field] of props) {
                checkProperty(field);
                const values = array(data[key]).map(v => this.#decode(field, v, objects));
                const phase = field.kind.startsWith("scalar") ? 0 : field.kind.startsWith("reference") ? 1 : 2;
                phases[phase].push({ obj, field, values });
            }
        }
        for (const phase of phases) {
            for (const { obj, field, values } of phase) {
                if (list(field)) {
                    const target = field.get(obj) as List;
                    target.clear();
                    values.forEach((v, i) => {
                        checkAttachment(field, v);
                        target.insert(i, v);
                    });
                } else {
                    check("set" in field && values.length === 1, "Invalid initial value");
                    checkAttachment(field, values[0]);
                    field.set(obj, values[0]);
                }
            }
        }
        for (const { id, obj } of created) check(this.#id(obj) === id, "Creation ID differs");
        const unused = new Map(created.map(entry => [entry.id, entry]));
        const pending = [...after];
        while (pending.length) {
            const item = pending.pop();
            fields(item, ["kind", "text"]);
            if (item.kind !== "REFERENCE") continue;
            const entry = unused.get(name(item.text));
            if (!entry) continue;
            unused.delete(entry.id);
            for (const members of Object.values(entry.data as Record<string, unknown[]>)) {
                for (const member of members) pending.push(member);
            }
        }
        check(!unused.size, "Unreferenced creation record");
    }
}

/** Record ordinary writes on a live model. Undo and redo are writes too. */
export class JournalRecorder<T extends object> {
    #session?: ReturnType<Journal<T>[typeof begin]>;

    private constructor(live: T, journal: Journal<T>, baseSequence: number) {
        this.#session = journal[begin](live, baseSequence);
    }

    static open<T extends object>(live: T, journal: Journal<T>, baseSequence = 0): JournalRecorder<T> {
        return new JournalRecorder(live, journal, baseSequence);
    }

    #publish(finish = false) {
        const session = this.#session;
        if (!session) throw new Error("Journal recorder is closed.");
        __vmfJournalBoundary();
        check(!session.busy, "Journal is busy");
        try { return session.publish(finish); }
        catch (cause) { this.close(); throw cause; }
    }

    /** Verify the pending group. An empty group leaves the sequence unchanged. */
    publishFrame(): JournalFrame | undefined {
        const frame = this.#publish();
        // Keep the verified journal private even if the caller edits the returned frame.
        return frame && JSON.parse(JSON.stringify(frame));
    }

    #finish(): Document {
        this.#publish(true);
        const document = this.#session!.document;
        this.close();
        return document;
    }

    /** Publish pending writes, close, and return a V1 journal for Journal.replay. */
    finish(): string { return JSON.stringify(this.#finish()); }
    finishProtobuf(): Uint8Array { return writeJournal(this.#finish()); }

    /** Discard unpublished writes without undoing them. */
    close(): void {
        __vmfRequireAtomicIdle();
        check(!this.#session?.busy, "Journal is busy");
        this.#session?.close();
        this.#session = undefined;
    }
}

function scalarWrite(op: Edit): boolean {
    return op.kind === "SET" && !op.created.length
        && op.before[0].kind !== "REFERENCE" && op.after[0].kind !== "REFERENCE";
}

function sameMembers(current: unknown, previous: unknown): boolean {
    const members = previous as unknown[];
    let index = 0;
    for (const value of current as Iterable<unknown>) {
        if (value !== members[index++]) return false;
    }
    return index === members.length;
}
