import { canonicalUuid, type JsonLike } from "./json-values.js";
import { isSubtype } from "./model-types.js";
import {
    captureSnapshot, type Definition, ImmutableValue, NativeRecord, type ReferenceMode, restoreSnapshot,
} from "./snapshot-json.js";
import {
    idField, type ModelConstructor, type SnapshotProperty, type SnapshotRegistry, type SnapshotType, typeField,
} from "./snapshot-registry.js";
import { BLOCK, CLEARED, encoding, ID, Input, Output, REF, requireWire, VARINT, WIDE } from "./wire-protobuf.js";

type Model = ModelConstructor<object>;

export interface ProtobufOptions {
    readonly references?: ReferenceMode;
    readonly maxBytes?: number;
    readonly maxDepth?: number;
}

export interface ProtobufWriteOptions extends ProtobufOptions {
    /** Use a base type here when the receiver expects a variant message. */
    readonly declaredType?: Model;
}

interface Field {
    readonly prop: SnapshotProperty;
    readonly number: number;
    readonly shape: string;
    readonly kind: string;
    readonly key?: string;
    readonly clear: boolean;
    readonly codes?: Readonly<Record<string, number>>;
}

function layout(model: SnapshotType): string {
    requireWire(model.protobuf, `Regenerate ${model.wireName} with vmf-wire.lock`);
    return model.protobuf.signature;
}

function plan(model: SnapshotType): Map<number, Field> {
    const fields = new Map<number, Field>();
    for (const prop of model.properties) {
        const meta = prop.protobuf;
        requireWire(meta, `No locked tag for ${model.wireName}.${prop.wireName}`);
        const [shape, ...parts] = meta.signature.split("/");
        const key = shape === "map" ? parts.shift() : undefined;
        const codes = meta.enumNumbers;
        if (codes && "literals" in prop && prop.literals) {
            requireWire(Object.keys(codes).length === prop.literals.length
                && prop.literals.every(name => Object.hasOwn(codes, name)), `Enum mismatch at ${prop.wireName}`);
        }
        fields.set(meta.number, { prop, number: meta.number, kind: parts[0], shape, key, codes,
            clear: parts.includes("clear") });
    }
    return fields;
}

function external(prop: SnapshotProperty) {
    requireWire("codec" in prop && prop.codec, `Missing external codec for ${prop.wireName}`);
    return prop.codec();
}

function writeTree(out: Output, value: unknown): void {
    if (value === null) return;
    if (typeof value === "boolean") {
        out.tag(1, VARINT);
        out.uint(Number(value));
    } else if (typeof value === "bigint" || typeof value === "number" && Number.isSafeInteger(value)
               && !Object.is(value, -0)) {
        out.tag(2, VARINT);
        out.signed(BigInt(value), true);
    } else if (typeof value === "number") {
        out.tag(3, WIDE);
        out.real(value, 8);
    } else if (typeof value === "string") {
        out.tag(4, BLOCK);
        out.text(value);
    } else if (Array.isArray(value)) {
        const items = out.child();
        for (const item of value) {
            const child = items.child();
            writeTree(child, item);
            items.message(1, child);
        }
        out.message(5, items);
    } else {
        requireWire(typeof value === "object" && (Object.getPrototypeOf(value) === Object.prototype
            || Object.getPrototypeOf(value) === null), "Expected vmf.Value scalar, array or string-keyed object");
        const entries = out.child();
        for (const [key, item] of Object.entries(value)) {
            const entry = entries.child();
            entry.tag(1, BLOCK);
            entry.text(key);
            const child = entry.child();
            writeTree(child, item);
            entry.message(2, child);
            entries.message(1, entry);
        }
        out.message(6, entries);
    }
}

function readTree(src: Input): JsonLike {
    if (!src.more) return null;
    const [tag, wire] = src.tag();
    let result: JsonLike;
    if (tag === 1 && wire === VARINT) result = src.flag();
    else if (tag === 2 && wire === VARINT) {
        const value = src.signed(true);
        result = Number.isSafeInteger(Number(value)) ? Number(value) : value;
    } else if (tag === 3 && wire === WIDE) result = src.real(8);
    else if (tag === 4 && wire === BLOCK) result = src.text();
    else if ((tag === 5 || tag === 6) && wire === BLOCK) {
        const sequence = src.child();
        const items: JsonLike[] = [];
        const entries = new Map<string, JsonLike>();
        while (sequence.more) {
            const [number, kind] = sequence.tag();
            if (number !== 1) {
                sequence.skip(kind);
                continue;
            }
            requireWire(kind === BLOCK, "Invalid vmf.Value item");
            const child = sequence.child();
            if (tag === 5) {
                items.push(readTree(child));
                continue;
            }
            let key: string | undefined, value: JsonLike | undefined;
            while (child.more) {
                const [part, inner] = child.tag();
                if (part === 1 && inner === BLOCK && key === undefined) key = child.text();
                else if (part === 2 && inner === BLOCK && value === undefined) value = readTree(child.child());
                else {
                    requireWire(part > 2, "Invalid vmf.Value map entry");
                    child.skip(inner);
                }
            }
            requireWire(key !== undefined && !entries.has(key), "Missing or duplicate map key");
            entries.set(key, value ?? null);
        }
        result = tag === 5 ? items : Object.fromEntries(entries);
    } else throw new TypeError("Invalid vmf.Value alternative");
    requireWire(!src.more, "Multiple vmf.Value alternatives");
    return result;
}

function bounded(value: unknown, bits: 8 | 16 | 32): number {
    const bound = 2 ** (bits - 1);
    requireWire(typeof value === "number" && Number.isInteger(value) && value >= -bound && value < bound,
        `Expected int${bits}`);
    return value;
}

class Codec {
    private readonly plans = new Map<SnapshotType, Map<number, Field>>();
    readonly mode: ReferenceMode;
    readonly size: number;
    readonly depth: number;

    constructor(readonly registry: SnapshotRegistry, options: ProtobufOptions) {
        this.mode = options.references ?? "ids";
        this.size = options.maxBytes ?? 16 * 1024 * 1024;
        this.depth = options.maxDepth ?? 100;
        requireWire(["ids", "reject", "omit"].includes(this.mode), "Invalid Protobuf reference mode");
        requireWire(Number.isSafeInteger(this.size) && this.size > 0 && Number.isInteger(this.depth)
            && this.depth > 0 && this.depth <= 256, "Expected positive size and depth in 1..256");
    }

    protected fields(model: SnapshotType): Map<number, Field> {
        if (!this.plans.has(model)) this.plans.set(model, plan(model));
        return this.plans.get(model)!;
    }

    protected variant(declared: Model): boolean {
        const types = this.registry.types;
        const model = types.find(t => t.runtimeType === declared);
        if (model) return layout(model).startsWith("variant");
        requireWire(types.some(t => isSubtype(t.runtimeType, declared)), "Unregistered root type");
        return true;
    }
}

class Writer extends Codec {
    private graph!: ReturnType<typeof captureSnapshot>;
    private readonly emitted = new Set<object>();

    write(root: object, declared: Model): Uint8Array {
        this.graph = captureSnapshot(root, declared, this.registry, this.mode === "ids", this.mode === "omit", this.depth);
        const out = new Output(this.size, this.depth);
        this.model(out, this.graph.definition, this.variant(declared));
        return out.result();
    }

    private model(out: Output, node: Definition, variant: boolean): void {
        const signature = layout(node.type);
        if (variant) {
            const body = out.child();
            this.model(body, node, false);
            out.message(node.type.protobuf!.number, body);
            return;
        }
        if (node.type.immutable && this.graph.syntheticIds.has(node.instance)) {
            if (this.emitted.has(node.instance)) {
                out.tag(REF, BLOCK);
                out.text(this.graph.ids.get(node.instance));
                return;
            }
            this.emitted.add(node.instance);
        }
        const relationships = new Map(node.fields.map(f => [f.name, f.value]));
        const fields = this.fields(node.type);
        const tags = [...fields.keys()].sort((a, b) => a - b);
        const values = new Map<number, unknown>();
        const clears = out.child(false);
        for (const tag of tags) {
            const field = fields.get(tag)!;
            const prop = field.prop;
            let value: unknown;
            if ("scalarType" in prop) value = prop.get(node.instance);
            else if (relationships.has(prop.wireName)) value = relationships.get(prop.wireName);
            else continue;
            if (field.shape !== "single") value = Array.from(value as Iterable<unknown>);
            if (value == null || (Array.isArray(value) && field.shape !== "single" && !value.length)) {
                if (field.clear) clears.uint(tag);
            } else values.set(tag, value);
        }
        for (const tag of [...values.keys(), ID, CLEARED].sort((a, b) => a - b)) {
            if (tag === ID) {
                if (this.graph.syntheticIds.has(node.instance)) {
                    requireWire(signature.endsWith("/synthetic"), "No synthetic ID slot");
                    out.tag(ID, BLOCK);
                    out.text(this.graph.ids.get(node.instance));
                }
            } else if (tag === CLEARED) {
                if (clears.result().length) out.message(CLEARED, clears);
            } else this.field(out, fields.get(tag)!, values.get(tag));
        }
    }

    private field(out: Output, field: Field, value: unknown): void {
        const { number: tag, kind, shape } = field;
        if (field.key) {
            for (const [key, item] of value as [unknown, unknown][]) {
                const entry = out.child();
                this.element(entry, 1, field, field.key, key);
                if (item != null) this.element(entry, 2, field, kind, item);
                out.message(tag, entry);
            }
        } else if (shape === "single") {
            this.element(out, tag, field, kind, value);
        } else {
            const pack = shape !== "nullable" && encoding(kind) !== BLOCK;
            const dest = pack ? out.child(false) : out;
            for (const item of value as unknown[]) {
                if (shape === "nullable") {
                    const wrapper = out.child();
                    if (item != null) this.element(wrapper, 1, field, kind, item);
                    out.message(tag, wrapper);
                } else {
                    requireWire(item != null || kind === "value", `Null element in ${field.prop.wireName}`);
                    this.element(dest, pack ? 0 : tag, field, kind, item);
                }
            }
            if (pack) out.message(tag, dest);
        }
    }

    private element(out: Output, tag: number, field: Field, kind: string, value: unknown): void {
        if (kind.startsWith("msg:") || kind.startsWith("var:")) {
            const child = out.child();
            this.model(child, value instanceof ImmutableValue ? value.definition : value as Definition,
                kind.startsWith("var:"));
            out.message(tag, child);
            return;
        }
        if (kind === "value" || kind.startsWith("external:")) {
            const tree = kind === "value" ? value : external(field.prop).write(value);
            requireWire(kind === "value" || tree != null, "External codec returned null");
            const child = out.child();
            writeTree(child, tree);
            out.message(tag, child);
            return;
        }
        if (tag) out.tag(tag, encoding(kind));
        switch (kind) {
            case "boolean":
                requireWire(typeof value === "boolean", "Expected boolean");
                out.uint(Number(value));
                return;
            case "char":
                requireWire(typeof value === "string" && value.length === 1, "Expected char");
                out.uint(value.charCodeAt(0));
                return;
            case "int8": case "int16": {
                const n = bounded(value, kind === "int8" ? 8 : 16);
                out.uint((n << 1) ^ (n >> 31));
                return;
            }
            case "int32": out.int32(bounded(value, 32)); return;
            case "int64":
                requireWire(typeof value === "bigint", "Expected int64");
                out.signed(value);
                return;
            case "float32": case "float64":
                requireWire(typeof value === "number", "Expected number");
                requireWire(kind !== "float32" || !Number.isFinite(value) || Number.isFinite(Math.fround(value)),
                    "Value out of float32 range");
                out.real(value, kind === "float32" ? 4 : 8);
                return;
            case "string": out.text(value); return;
            case "uuid": out.text(canonicalUuid(value as string)); return;
        }
        if (kind.startsWith("ref:")) out.text(this.graph.ids.get(value as object));
        else if (kind.startsWith("enum:")) {
            requireWire(typeof value === "string" && field.codes && Object.hasOwn(field.codes, value), "Unknown enum");
            out.uint(field.codes[value]);
        } else throw new TypeError(`Unsupported Protobuf kind ${kind}`);
    }
}

class Reader extends Codec {
    private readonly definitions = new Map<string, SnapshotType>();
    private readonly aliases = new Map<string, SnapshotType>();

    read<T extends object>(data: Uint8Array, declared: ModelConstructor<T>): T {
        requireWire(data instanceof Uint8Array && data.length <= this.size, "Invalid or oversized Protobuf input");
        const root = this.model(new Input(data, this.depth), declared, this.variant(declared));
        requireWire(root instanceof NativeRecord, "A root cannot be an alias");
        for (const [id, type] of this.aliases) {
            requireWire(this.definitions.get(id) === type, "Unresolved or mistyped immutable alias");
        }
        return restoreSnapshot(root, declared, this.registry, true);
    }

    private model(src: Input, declared: Model, variant: boolean): NativeRecord | string {
        let model: SnapshotType;
        if (variant) {
            const [number, wire] = src.tag();
            requireWire(wire === BLOCK, "Invalid variant");
            const child = src.child();
            requireWire(!src.more, "Multiple variant alternatives");
            const matches = this.registry.types.filter(t => t.protobuf?.number === number
                && isSubtype(t.runtimeType, declared));
            requireWire(matches.length === 1, `Unknown or ambiguous variant ${number}`);
            model = matches[0];
            src = child;
        } else model = this.registry.typeForClass(declared, "$");
        const signature = layout(model);
        const plan = this.fields(model);
        const node = new NativeRecord();
        node.set(typeField, model.wireName);
        const values = new Map<number, unknown>();
        const clears = new Set<number>();
        while (src.more) {
            const first = src.first;
            const [tag, wire] = src.tag();
            if (tag === REF && model.immutable) {
                requireWire(first && wire === BLOCK, "Invalid immutable alias");
                const alias = src.text();
                requireWire(alias && !src.more, "An immutable alias must be the only field");
                requireWire(!this.aliases.has(alias) || this.aliases.get(alias) === model, "Mistyped immutable alias");
                this.aliases.set(alias, model);
                return alias;
            }
            if (tag === ID && signature.endsWith("/synthetic")) {
                requireWire(wire === BLOCK && !node.has(idField), "Invalid synthetic ID");
                const identity = src.text();
                requireWire(identity && !this.definitions.has(identity), "Duplicate or empty synthetic ID");
                node.set(idField, identity);
                this.definitions.set(identity, model);
            } else if (tag === CLEARED) {
                requireWire(wire === VARINT || wire === BLOCK, "Invalid clear encoding");
                const packed = wire === VARINT ? src : src.child(false);
                while (packed.more) {
                    const number = packed.uint();
                    requireWire(number > 0 && number <= 536870911, "Invalid clear number");
                    clears.add(number);
                    if (wire === VARINT) break;
                }
            } else {
                const field = plan.get(tag);
                if (!field) src.skip(wire);
                else if (field.shape === "single") {
                    requireWire(!values.has(tag), `Duplicate field ${tag}`);
                    values.set(tag, this.element(src, wire, field, field.kind));
                } else if (field.key) {
                    requireWire(wire === BLOCK, "Invalid map entry");
                    if (!values.has(tag)) values.set(tag, new Map());
                    this.entry(src.child(), values.get(tag) as Map<unknown, unknown>, field);
                } else {
                    if (!values.has(tag)) values.set(tag, []);
                    this.items(src, wire, values.get(tag) as unknown[], field);
                }
            }
        }
        for (const [tag, field] of plan) {
            const present = values.has(tag);
            requireWire(!present || !clears.has(tag), `Field ${tag} both present and cleared`);
            if (field.kind.startsWith("ref:") && this.mode !== "ids") {
                requireWire(!present || this.mode === "omit", "Reference in snapshot");
                continue;
            }
            if (!present && !(clears.has(tag) && field.clear)) continue;
            let value = values.get(tag) ?? null;
            if (field.key) value = present ? [...(value as Map<unknown, unknown>)] : [];
            else if (field.shape !== "single") {
                value ??= [];
                if ((field.shape === "set" || field.shape === "ordered") && "scalarType" in field.prop) {
                    const items = value as unknown[];
                    const unique = new Set(items);
                    requireWire(!unique.has(null) && unique.size === items.length, "Duplicate or null set member");
                }
            }
            const name = field.prop.wireName;
            if ("scalarType" in field.prop) node.scalars.set(name, value);
            else node.set(name, value as NativeRecord | string | (NativeRecord | string)[] | null);
        }
        return node;
    }

    private entry(src: Input, entries: Map<unknown, unknown>, field: Field): void {
        let key: unknown, value: unknown;
        while (src.more) {
            const [part, wire] = src.tag();
            if (part === 1 && key === undefined) key = this.element(src, wire, field, field.key!);
            else if (part === 2 && value === undefined) value = this.element(src, wire, field, field.kind);
            else {
                requireWire(part > 2, "Duplicate map entry field");
                src.skip(wire);
            }
        }
        requireWire(key != null && !entries.has(key), "Missing or duplicate map key");
        entries.set(key, value ?? null);
    }

    private items(src: Input, wire: number, items: unknown[], field: Field): void {
        const { kind } = field;
        if (field.shape === "nullable") {
            requireWire(wire === BLOCK, "Invalid nullable wrapper");
            const child = src.child();
            let value: unknown;
            while (child.more) {
                const [part, inner] = child.tag();
                if (part !== 1) child.skip(inner);
                else {
                    requireWire(value === undefined, "Duplicate wrapped value");
                    value = this.element(child, inner, field, kind);
                }
            }
            items.push(value ?? null);
        } else if (wire === BLOCK && encoding(kind) !== BLOCK) {
            const packed = src.child(false);
            while (packed.more) items.push(this.element(packed, encoding(kind), field, kind));
        } else items.push(this.element(src, wire, field, kind));
    }

    private element(src: Input, wire: number, field: Field, kind: string): unknown {
        requireWire(wire === encoding(kind), `Wrong wire type for ${field.prop.wireName}`);
        switch (kind) {
            case "boolean": return src.flag();
            case "char": {
                const n = src.uint();
                requireWire(n <= 65535, "Invalid char");
                return String.fromCharCode(n);
            }
            case "int8": case "int16": {
                const n = src.uint();
                return bounded((n >>> 1) ^ -(n & 1), kind === "int8" ? 8 : 16);
            }
            case "int32": return src.int32();
            case "int64": return src.signed();
            case "float32": return src.real(4);
            case "float64": return src.real(8);
            case "string": return src.text();
            case "uuid": return canonicalUuid(src.text());
            case "value": return readTree(src.child());
        }
        if (kind.startsWith("ref:")) return src.text();
        if (kind.startsWith("enum:")) {
            const number = src.uint();
            const match = Object.entries(field.codes!).find(([, code]) => number === code);
            requireWire(match, `Unknown enum number ${number}`);
            return match[0];
        }
        if (kind.startsWith("external:")) {
            const value = external(field.prop).read(readTree(src.child()));
            requireWire(value != null, "External codec returned null");
            return value;
        }
        if ((kind.startsWith("msg:") || kind.startsWith("var:")) && "modelType" in field.prop) {
            return this.model(src.child(), field.prop.modelType(), kind.startsWith("var:"));
        }
        throw new TypeError(`Unsupported Protobuf kind ${kind}`);
    }
}

/** Direct VMF snapshots. Both peers agree on the declared root type outside the message. */
export class SnapshotProtobuf {
    static write(root: object, registry: SnapshotRegistry, options: ProtobufWriteOptions = {}): Uint8Array {
        const declared = options.declaredType ?? Object.getPrototypeOf(root).constructor;
        return new Writer(registry, options).write(root, declared);
    }

    static read<T extends object>(data: Uint8Array, rootType: ModelConstructor<T>, registry: SnapshotRegistry,
                                  options: ProtobufOptions = {}): T {
        return new Reader(registry, options).read(data, rootType);
    }
}
