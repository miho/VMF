import {
    idField,
    type ModelConstructor,
    type ScalarType,
    SnapshotRegistry,
    type SnapshotProperty,
    type SnapshotType,
    typeField,
} from "./snapshot-registry.js";
import { canonicalUuid, type ExternalCodec, fromWire, toWire, type WireValue } from "./json-values.js";
import { childPath, JsonNumber, type JsonValue, parseJson, requireValidText } from "./wire-json.js";

/** The type of a scalar value: a scalar property, the elements of a scalar list or set, or a map's keys or values. */
interface ScalarSpec {
    readonly scalarType: ScalarType;
    readonly nullable?: boolean;
    /** The allowed values of an enum-like string type. */
    readonly literals?: readonly string[];
    /** The codec of an "external" scalar type. */
    readonly codec?: () => ExternalCodec<unknown>;
}

type Scalar = string | number | boolean | bigint;
type Encoded = Scalar | null | WireValue | Encoded[] | { [key: string]: Encoded } | EncodedFields;
const snapshotFields = new Set([typeField, idField]);

/** A JSON object whose fields keep their order, also for names that look like array indices (map keys). */
class EncodedFields {
    constructor(readonly fields: readonly (readonly [string, Encoded])[]) {
    }
}

export interface Definition {
    readonly instance: object;
    readonly type: SnapshotType;
    readonly expectedType: ModelConstructor<object>;
    readonly fields: readonly Field[];
    readonly alias?: true;
}

/** An immutable definition or a repeated use of that definition. */
export class ImmutableValue {
    constructor(readonly definition: Definition) {
    }
}

type Field =
    | { name: string; kind: "scalar"; value: Encoded }
    | { name: string; kind: "containment"; value: Definition }
    | { name: string; kind: "containmentList"; value: Definition[] }
    | { name: string; kind: "reference"; value: object }
    | { name: string; kind: "value"; value: Definition }
    | { name: string; kind: "referenceSet"; value: (object | ImmutableValue)[] }
    | { name: string; kind: "scalarList"; value: Encoded[] }
    | { name: string; kind: "scalarMap"; value: { textKeys: boolean; entries: [Scalar, Scalar | null][] } }
    | { name: string; kind: "referenceList"; value: (object | ImmutableValue)[] };

const minInt64 = -(2n ** 63n);
const maxInt64 = 2n ** 63n - 1n;

interface ReferenceUse {
    readonly target: object;
    readonly path: string;
}

/** Model fields with typed scalar values for the same factories used by document reads. */
export class NativeRecord extends Map<string, JsonValue> {
    readonly scalars = new Map<string, unknown>();
}

class Capture {
    constructor(readonly nativeDepth?: number) {}
    depth = 0;
    readonly contained = new Set<object>();
    readonly uses: ReferenceUse[] = [];
    // A placeholder keeps traversal order and detects cycles while building a definition.
    readonly immutable = new Map<object, Definition | null>();
    readonly identified = new Set<object>();
}

interface PendingReference {
    /** The id of the target, or undefined for an immutable value read in place. */
    readonly id?: string;
    readonly value?: object;
    readonly path: string;
    readonly type: ModelConstructor<object>;
    readonly assign: (target: object) => void;
    /** Marks a deferred attachment of a keyed entry (`value`) after all references are resolved. */
    readonly attach?: true;
}

/**
 * How a document treats non-containment references to model objects: "ids" writes them as `@vmf-id` strings,
 * "reject" fails to write a model that has one, and "omit" leaves them out.
 */
export type ReferenceMode = "ids" | "reject" | "omit";

/** Reads and writes VMF snapshots using only the explicitly registered model types. */
export class SnapshotJson {
    static write(root: object, registry: SnapshotRegistry): string {
        return write(root, nativeType(root, "$"), registry, true);
    }

    static read<T extends object>(json: string, rootType: ModelConstructor<T>, registry: SnapshotRegistry): T {
        return read(json, rootType, registry, true);
    }

    /**
     * Writes a typed document with no VMF metadata. Ambiguous types are rejected; references are rejected unless
     * `references` is "omit", which leaves them out.
     */
    static writePlain<T extends object>(root: T, rootType: ModelConstructor<T>, registry: SnapshotRegistry,
                                        references: Exclude<ReferenceMode, "ids"> = "reject"): string {
        if (references !== "reject" && references !== "omit") {
            throw new TypeError(`Plain JSON rejects or omits references, not '${String(references)}'.`);
        }
        return write(root, rootType, registry, false, references === "omit");
    }

    static readPlain<T extends object>(json: string, rootType: ModelConstructor<T>, registry: SnapshotRegistry): T {
        return read(json, rootType, registry, false);
    }
}

function write(root: object, rootType: ModelConstructor<object>, registry: SnapshotRegistry, references: boolean,
               omit = false): string {
    const { definition, ids, syntheticIds, orderIndex } = captureSnapshot(root, rootType, registry, references, omit);
    return stringify(encode(definition, registry, references, ids, syntheticIds, orderIndex));
}

/** Capture relationships and allocate IDs. Native writers handle their own scalar fields. */
export function captureSnapshot(root: object, rootType: ModelConstructor<object>, registry: SnapshotRegistry,
                                references: boolean, omit: boolean, nativeDepth?: number) {
    const state = new Capture(nativeDepth);
    const definition = capture(root, rootType, "$", registry, references, state, omit);
    const { contained, uses } = state;
    const targets = new Set<object>();
    for (const use of uses) {
        if (!contained.has(use.target)) {
            throw invalid(use.path, "Reference target is outside the root containment tree");
        }
        targets.add(use.target);
    }

    const ids = new Map<object, string>();
    const syntheticIds = new Set<object>();
    const orderIndex = new Map<object, number>();
    if (references) {
        const usedIds = new Set<string>();
        let position = 0;
        // Pass 1: collect and validate declared @Id values on mutable objects (Option B).
        for (const node of contained) {
            orderIndex.set(node, position++);
            const type = registry.typeForClass(nativeType(node, "$"), "$");
            if (type.idProperty === undefined) {
                continue;
            }
            const raw = type.idProperty.get(node);
            if (raw === null || raw === undefined) {
                if (targets.has(node)) {
                    throw invalid("$",
                        `Cannot write reference to '${type.wireName}': its @Id property '${type.idProperty.name ?? type.idProperty.wireName}' is null`);
                }
                continue;
            }
            const idText = String(raw);
            if (idText.length === 0) {
                throw invalid("$",
                    `Empty @Id value on '${type.wireName}.${type.idProperty.name ?? type.idProperty.wireName}'`);
            }
            if (usedIds.has(idText)) {
                throw invalid("$", `Duplicate @Id '${idText}' in snapshot`);
            }
            usedIds.add(idText);
            ids.set(node, idText);
        }

        // Pass 2: assign synthetic @vmf-id counters for referenced objects without @Id (skipping collisions).
        let nextId = 1;
        // Allocate immutable ids last so existing mutable reference numbers stay stable.
        const allocate = (node: object): void => {
            if (!ids.has(node)) {
                let synthetic = String(nextId++);
                while (usedIds.has(synthetic)) {
                    synthetic = String(nextId++);
                }
                usedIds.add(synthetic);
                ids.set(node, synthetic);
                syntheticIds.add(node);
            }
        };
        for (const node of contained) {
            if (targets.has(node)) allocate(node);
        }
        for (const node of state.immutable.keys()) {
            if (state.identified.has(node)) allocate(node);
        }
    }
    return { definition, ids, syntheticIds, orderIndex };
}

function capture(instance: object, expectedType: ModelConstructor<object>, path: string, registry: SnapshotRegistry,
                 references: boolean, state: Capture, omit: boolean, inSet = false): Definition {
    const { contained, uses } = state;
    const actualType = nativeType(instance, path);
    const type = registry.typeForClass(actualType, path);
    requireModel(instance, expectedType, path);
    if (state.nativeDepth !== undefined && state.depth >= state.nativeDepth) {
        throw invalid(path, "Protobuf depth limit exceeded");
    }
    if (state.nativeDepth === undefined && !references && actualType !== expectedType) {
        throw invalid(path, `Plain JSON requires a discriminator to restore '${type.wireName}' as '${expectedType.name}'`);
    }
    // Immutable values are written where they are used; they are not part of the containment tree.
    if (type.immutable !== true) {
        if (contained.has(instance)) {
            throw invalid(path, "Object occurs more than once in the containment tree");
        }
        contained.add(instance);
    } else {
        const previous = state.immutable.get(instance);
        if (previous === null) throw invalid(path, "Cyclic immutable definition");
        if (references && previous !== undefined) {
            state.identified.add(instance);
            // The binary writer chooses the first use in tag order.
            if (state.nativeDepth !== undefined) return previous;
            return { instance, type, expectedType, fields: [], alias: true };
        }
        state.immutable.set(instance, null);
    }

    state.depth++;
    const fields: Field[] = [];
    for (const property of type.properties) {
        if (state.nativeDepth !== undefined && "scalarType" in property) continue;
        const name = property.wireName;
        const fieldPath = childPath(path, name);
        const value = property.get(instance);
        switch (property.kind) {
            case "scalarList":
            case "scalarSet": {
                const items = [...(value as Iterable<unknown>)].map((item, index) => {
                    const itemPath = childPath(fieldPath, index);
                    if (item === null || item === undefined) {
                        if (!allowsNull(property)) {
                            throw invalid(itemPath, `Expected a JSON value of type '${property.scalarType}'`);
                        }
                        return null;
                    }
                    return writeScalar(item, property, itemPath);
                });
                fields.push({ name, kind: "scalarList", value: items });
                break;
            }
            case "scalarMap": {
                const keySpec = { scalarType: property.keyType, nullable: false };
                const entries = [...(value as Iterable<[unknown, unknown]>)].map(([key, entry], index): [Scalar, Scalar | null] => {
                    const entryPath = childPath(fieldPath, index);
                    return [requireScalar(key, keySpec, childPath(entryPath, "key")),
                        entry === null || entry === undefined ? null
                            : requireScalar(entry, property, childPath(entryPath, "value"))];
                });
                fields.push({ name, kind: "scalarMap", value: { textKeys: property.keyType === "string", entries } });
                break;
            }
            case "referenceList": {
                const modelType = property.modelType();
                const members = [...(value as Iterable<unknown>)].map((item, index) =>
                    requireModel(item, modelType, childPath(fieldPath, index)));
                const mutable = members.some(member => !isImmutable(member, registry, fieldPath));
                if (mutable && !omit) {
                    requireReferences(references, fieldPath);
                }
                // An empty collection with a declared default is written, so that readers do not restore the default.
                if (references || (!mutable && (members.length > 0 || property.hasDefault === true))) {
                    fields.push({ name, kind: property.kind, value: members.map((member, index) => {
                        const memberPath = childPath(fieldPath, index);
                        if (isImmutable(member, registry, memberPath)) {
                            return new ImmutableValue(capture(member, modelType, memberPath, registry, references,
                                state, omit));
                        }
                        uses.push({ target: member, path: memberPath });
                        return member;
                    }) });
                }
                break;
            }
            case "scalar":
                if (value === null || value === undefined) {
                    if (!allowsNull(property)) {
                        throw invalid(fieldPath, `Expected a JSON value of type '${property.scalarType}'`);
                    }
                    if (property.writeNull === true) {
                        fields.push({ name, kind: property.kind, value: null });
                    }
                } else {
                    fields.push({ name, kind: property.kind, value: writeScalar(value, property, fieldPath) });
                }
                break;
            case "containment":
                if (value !== null && value !== undefined) {
                    const modelType = property.modelType();
                    fields.push({ name, kind: property.kind, value: capture(requireModel(value, modelType, fieldPath),
                        modelType, fieldPath, registry, references, state, omit) });
                }
                break;
            case "containmentList":
            case "containmentSet": {
                const modelType = property.modelType();
                const children = readMembers(value, modelType, fieldPath).map((member, index) =>
                    capture(member, modelType, childPath(fieldPath, index), registry, references, state, omit));
                fields.push({ name, kind: "containmentList", value: children });
                break;
            }
            case "reference":
                if (value !== null && value !== undefined) {
                    const target = requireModel(value, property.modelType(), fieldPath);
                    if (isImmutable(target, registry, fieldPath)) {
                        fields.push({ name, kind: "value", value: capture(target, property.modelType(), fieldPath,
                            registry, references, state, omit) });
                        break;
                    }
                    if (!references && omit) {
                        break;
                    }
                    requireReferences(references, fieldPath);
                    uses.push({ target, path: fieldPath });
                    fields.push({ name, kind: property.kind, value: target });
                }
                break;
            case "referenceSet": {
                // Reference sets identify their members even when an immutable occurs only once.
                const modelType = property.modelType();
                const members = readMembers(value, modelType, fieldPath);
                const mutable = members.some(member => !isImmutable(member, registry, fieldPath));
                if (mutable && !omit) {
                    requireReferences(references, fieldPath);
                }
                // An empty collection with a declared default is written, so that readers do not restore the default.
                if (references || (!mutable && (members.length > 0 || property.hasDefault === true))) {
                    fields.push({ name, kind: property.kind, value: members.map((member, index) => {
                        const memberPath = childPath(fieldPath, index);
                        if (isImmutable(member, registry, memberPath)) {
                            return new ImmutableValue(capture(member, modelType, memberPath, registry, references,
                                state, omit, true));
                        }
                        uses.push({ target: member, path: memberPath });
                        return member;
                    }) });
                }
                break;
            }
        }
    }
    state.depth--;
    const definition = { instance, type, expectedType, fields };
    if (type.immutable === true) {
        state.immutable.set(instance, definition);
        if (inSet) state.identified.add(instance);
    }
    return definition;
}

function readMembers(value: unknown, type: ModelConstructor<object>, path: string): object[] {
    if (typeof value !== "object" || value === null || !(Symbol.iterator in value)) {
        throw invalid(path, "Expected a model collection");
    }
    const result: object[] = [];
    const seen = new Set<object>();
    for (const item of value as Iterable<unknown>) {
        const itemPath = childPath(path, result.length);
        const member = requireModel(item, type, itemPath);
        if (seen.has(member)) {
            throw invalid(itemPath, "Duplicate identity in model collection");
        }
        seen.add(member);
        result.push(member);
    }
    return result;
}

function encode(node: Definition, registry: SnapshotRegistry, references: boolean,
                ids: Map<object, string>, syntheticIds: Set<object>, orderIndex: Map<object, number>): Encoded {
    if (node.alias) return ids.get(node.instance)!;
    const result: Record<string, Encoded> = Object.create(null);
    if (references && (node.type.writeType === true || node.expectedType !== node.type.runtimeType)) {
        result[typeField] = registry.outputName(node.type);
    }
    if (syntheticIds.has(node.instance)) {
        result[idField] = ids.get(node.instance)!;
    }
    for (const { name, kind, value } of node.fields) {
        switch (kind) {
            case "scalar":
                result[name] = value;
                break;
            case "containment":
                result[name] = encode(value, registry, references, ids, syntheticIds, orderIndex);
                break;
            case "containmentList":
                result[name] = value.map(child => encode(child, registry, references, ids, syntheticIds, orderIndex));
                break;
            case "reference":
                result[name] = ids.get(value)!;
                break;
            case "value":
                result[name] = encode(value, registry, references, ids, syntheticIds, orderIndex);
                break;
            case "referenceSet":
                // Members in containment pre-order; a set of immutable values keeps its iteration order.
                result[name] = value.some(member => member instanceof ImmutableValue)
                    ? value.map(member => member instanceof ImmutableValue
                        ? encode(member.definition, registry, references, ids, syntheticIds, orderIndex)
                        : ids.get(member)!)
                    : [...value].sort((left, right) => orderIndex.get(left)! - orderIndex.get(right)!)
                        .map(member => ids.get(member)!);
                break;
            case "scalarList":
                result[name] = value as Encoded[];
                break;
            case "scalarMap":
                result[name] = value.textKeys
                    ? new EncodedFields(value.entries.map(([key, entry]) => [key as string, entry] as const))
                    : value.entries.map(([key, entry]) => new EncodedFields([["key", key], ["value", entry]]));
                break;
            case "referenceList":
                result[name] = value.map(member => member instanceof ImmutableValue
                    ? encode(member.definition, registry, references, ids, syntheticIds, orderIndex)
                    : ids.get(member)!);
                break;
        }
    }
    return result;
}

class DocumentIds extends Map<string, object> {
    readonly origins = new Map<string, Map<string, JsonValue>>();
    private forward?: Map<string, { node: Map<string, JsonValue>; type: SnapshotType; path: string }>;

    constructor(private readonly root: JsonValue, private readonly rootType: ModelConstructor<object>) {
        super();
    }

    // Only an immutable constructor needs a forward reference before the normal pending-reference pass.
    // Index model fields, never strings or objects inside application maps and external values.
    definition(id: string, registry: SnapshotRegistry) {
        if (!this.forward) {
            const index = this.forward = new Map<string, { node: Map<string, JsonValue>; type: SnapshotType; path: string }>();
            const visit = (node: JsonValue, expected: ModelConstructor<object>, path: string): void => {
                if (!(node instanceof Map)) return;
                const name = node.get(typeField);
                const type = typeof name === "string" ? registry.typeForName(name, expected, path)
                    : registry.typeForClass(expected, path);
                if (type.immutable && node.has(idField)) {
                    const key = readId(node.get(idField)!, childPath(path, idField));
                    if (index.has(key)) throw invalid(path, `Duplicate ${idField} '${key}'`);
                    index.set(key, { node, type, path });
                }
                for (const property of type.properties) {
                    if (!("modelType" in property)) continue;
                    const value = node.get(property.wireName);
                    const fieldPath = childPath(path, property.wireName);
                    if (Array.isArray(value)) {
                        value.forEach((v, i) => visit(v, property.modelType(), childPath(fieldPath, i)));
                    } else if (value instanceof Map) {
                        visit(value, property.modelType(), fieldPath);
                    }
                }
            };
            visit(this.root, this.rootType, "$");
        }
        return this.forward.get(id);
    }
}

function read<T extends object>(json: string, rootType: ModelConstructor<T>, registry: SnapshotRegistry,
                                references: boolean): T {
    if (typeof json !== "string") {
        throw new TypeError("Expected a JSON string.");
    }
    const parsed = parseJson(json, references ? undefined : snapshotFields);
    return restoreSnapshot(parsed, rootType, registry, references);
}

export function restoreSnapshot<T extends object>(parsed: JsonValue, rootType: ModelConstructor<T>,
                                                  registry: SnapshotRegistry, references: boolean): T {
    const ids = new DocumentIds(parsed, rootType);
    const pending: PendingReference[] = [];
    const root = decode(parsed, rootType, "$", registry, references, ids, pending) as T;
    const resolved = pending.map(reference => resolveReference(reference, ids));
    // Entries keyed by a model reference are attached once their keys are resolved.
    const keyed = pending.filter(reference => reference.attach !== undefined);
    pending.forEach((reference, index) => {
        if (reference.attach === undefined) {
            reference.assign(resolved[index]);
        }
    });
    keyed.forEach(reference => reference.assign(reference.value!));
    return root;
}

function decode(node: JsonValue, expectedType: ModelConstructor<object>, path: string, registry: SnapshotRegistry,
                references: boolean, ids: DocumentIds, pending: PendingReference[]): object {
    if (!(node instanceof Map)) {
        throw invalid(path, "Expected a VMF model object");
    }
    const discriminator = node.get(typeField);
    let type: SnapshotType;
    if (discriminator !== undefined) {
        if (typeof discriminator !== "string" || discriminator.trim() === "") {
            throw invalid(childPath(path, typeField), "Expected a non-empty VMF type name");
        }
        type = registry.typeForName(discriminator, expectedType, path);
    } else {
        type = registry.typeForClass(expectedType, path);
    }

    if (type.immutable === true) {
        return decodeImmutable(node, type, path, registry, references, ids, pending);
    }
    const result = type.create();
    if (nativeType(result, path) !== type.runtimeType) {
        throw invalid(path, `Factory for '${type.wireName}' did not create the registered concrete type`);
    }
    const idFieldValue = node.get(idField);
    const explicitId = idFieldValue !== undefined ? readId(idFieldValue, childPath(path, idField)) : undefined;

    for (const property of type.properties) {
        if (node instanceof NativeRecord && node.scalars.has(property.wireName)) {
            const native = node.scalars.get(property.wireName);
            if ("hasDefault" in property && property.hasDefault) clearDefault(property, result);
            if (property.kind === "scalarMap") {
                for (const [key, entry] of native as [unknown, unknown][]) property.put(result, key, entry);
            } else if (property.kind === "scalar") {
                property.set(result, native);
            } else if (property.kind === "scalarList" || property.kind === "scalarSet") {
                for (const item of native as unknown[]) property.add(result, item);
            }
            continue;
        }
        const value = node.get(property.wireName);
        if (value === undefined) {
            continue;
        }
        const fieldPath = childPath(path, property.wireName);
        if ("hasDefault" in property && property.hasDefault === true) {
            clearDefault(property, result);
        }
        switch (property.kind) {
            case "scalarList":
                array(value, fieldPath).forEach((item, index) =>
                    property.add(result, readValue(item, property, childPath(fieldPath, index))));
                break;
            case "scalarSet":
                readSet(value, property, fieldPath).forEach(member => property.add(result, member));
                break;
            case "scalarMap":
                readMap(value, property, fieldPath).forEach(([key, entry]) => property.put(result, key, entry));
                break;
            case "referenceList": {
                const modelType = property.modelType();
                array(value, fieldPath).forEach((member, index) => {
                    const memberPath = childPath(fieldPath, index);
                    const assign = (target: object): void => property.add(result, target);
                    if (member instanceof Map) {
                        pending.push({ value: readImmutable(member, modelType, memberPath, registry, references, ids,
                            pending), path: memberPath, type: modelType, assign });
                    } else {
                        requireReferences(references, fieldPath);
                        pending.push({ id: readId(member, memberPath), path: memberPath, type: modelType, assign });
                    }
                });
                break;
            }
            case "scalar":
                property.set(result, readValue(value, property, fieldPath));
                break;
            case "containment":
                property.set(result, value === null ? null
                    : decode(value, property.modelType(), fieldPath, registry, references, ids, pending));
                break;
            case "containmentList":
            case "containmentSet": {
                const modelType = property.modelType();
                array(value, fieldPath).forEach((member, index) => {
                    const memberPath = childPath(fieldPath, index);
                    const child = decode(member, modelType, memberPath, registry, references, ids, pending);
                    if (property.keyedByReference === true) {
                        pending.push({ value: child, path: memberPath, type: modelType, attach: true,
                            assign: target => property.add(result, target) });
                    } else {
                        property.add(result, child);
                    }
                });
                break;
            }
            case "reference":
                if (value === null) {
                    property.set(result, null);
                } else if (value instanceof Map) {
                    property.set(result, readImmutable(value, property.modelType(), fieldPath, registry, references, ids,
                        pending));
                } else {
                    requireReferences(references, fieldPath);
                    pending.push({ id: readId(value, fieldPath), path: fieldPath, type: property.modelType(),
                        assign: target => property.set(result, target) });
                }
                break;
            case "referenceSet": {
                const seen = new Set<string>();
                const modelType = property.modelType();
                array(value, fieldPath).forEach((member, index) => {
                    const memberPath = childPath(fieldPath, index);
                    const assign = (target: object): void => property.add(result, target);
                    if (member instanceof Map) {
                        if (member.has(idField)) {
                            const id = readId(member.get(idField)!, childPath(memberPath, idField));
                            if (seen.has(id)) throw invalid(memberPath, `Duplicate reference identity '${id}'`);
                            seen.add(id);
                        }
                        pending.push({ value: readImmutable(member, modelType, memberPath, registry, references, ids,
                            pending), path: memberPath, type: modelType, assign });
                        return;
                    }
                    requireReferences(references, fieldPath);
                    const id = readId(member, memberPath);
                    if (seen.has(id)) {
                        throw invalid(memberPath, `Duplicate reference identity '${id}'`);
                    }
                    seen.add(id);
                    pending.push({ id, path: memberPath, type: modelType, assign });
                });
                break;
            }
        }
    }
    if (references) {
        if (type.idProperty !== undefined) {
            const raw = type.idProperty.get(result);
            if (raw !== null && raw !== undefined) {
                const declaredId = String(raw);
                if (declaredId.length === 0) {
                    throw invalid(childPath(path, type.idProperty.wireName), "An @Id property cannot be empty");
                }
                if (explicitId !== undefined && explicitId !== declaredId) {
                    throw invalid(path, `Conflicting ${idField} '${explicitId}' and @Id '${declaredId}'`);
                }
                if (ids.has(declaredId)) {
                    throw invalid(path, `Duplicate @Id '${declaredId}'`);
                }
                ids.set(declaredId, result);
            } else if (explicitId !== undefined) {
                if (ids.has(explicitId)) {
                    throw invalid(path, `Duplicate ${idField} '${explicitId}'`);
                }
                ids.set(explicitId, result);
            }
        } else if (explicitId !== undefined) {
            if (ids.has(explicitId)) {
                throw invalid(path, `Duplicate ${idField} '${explicitId}'`);
            }
            ids.set(explicitId, result);
        }
    }
    return result;
}

/** Removes the declared default of a new object's collection, which a field in the document replaces. */
function clearDefault(property: SnapshotProperty, owner: object): void {
    (property.get(owner) as { clear(): void }).clear();
}

/** Construct an immutable definition once, including when a nested reference needs it ahead of its field. */
function decodeImmutable(node: Map<string, JsonValue>, type: SnapshotType, path: string, registry: SnapshotRegistry,
                         references: boolean, ids: DocumentIds, pending: PendingReference[]): object {
    const id = node.has(idField) ? readId(node.get(idField)!, childPath(path, idField)) : undefined;
    if (id !== undefined) {
        if (ids.origins.get(id) === node) {
            if (!ids.has(id)) throw invalid(path, "Cyclic immutable definition");
            return ids.get(id)!;
        }
        if (ids.has(id) || ids.origins.has(id)) throw invalid(path, `Duplicate ${idField} '${id}'`);
        ids.origins.set(id, node);
    }
    if (type.createWith === undefined) {
        throw invalid(path, `No factory for the immutable type '${type.wireName}'`);
    }
    const values: Record<string, unknown> = Object.create(null);
    for (const property of type.properties) {
        const name = property.name ?? property.wireName;
        if (node instanceof NativeRecord && node.scalars.has(property.wireName)) {
            values[name] = node.scalars.get(property.wireName);
            continue;
        }
        const value = node.get(property.wireName);
        if (value === undefined) {
            continue;
        }
        const fieldPath = childPath(path, property.wireName);
        switch (property.kind) {
            case "scalar":
                values[name] = readValue(value, property, fieldPath);
                break;
            case "scalarList":
                values[name] = array(value, fieldPath).map((item, index) =>
                    readValue(item, property, childPath(fieldPath, index)));
                break;
            case "scalarSet":
                values[name] = readSet(value, property, fieldPath);
                break;
            case "scalarMap":
                values[name] = readMap(value, property, fieldPath);
                break;
            case "reference":
                values[name] = value === null ? null
                    : readImmutable(value, property.modelType(), fieldPath, registry, references, ids, pending);
                break;
            case "referenceList":
            case "referenceSet":
                values[name] = array(value, fieldPath).map((item, index) => readImmutable(item, property.modelType(),
                    childPath(fieldPath, index), registry, references, ids, pending));
                break;
            default:
                throw invalid(fieldPath, "An immutable value cannot hold containment");
        }
    }
    const result = type.createWith(values);
    if (nativeType(result, path) !== type.runtimeType) {
        throw invalid(path, `Factory for '${type.wireName}' did not create the registered concrete type`);
    }
    if (id !== undefined) ids.set(id, result);
    return result;
}

/** A value written in a reference position, which must be an immutable object. */
function readImmutable(node: JsonValue, expectedType: ModelConstructor<object>, path: string, registry: SnapshotRegistry,
                       references: boolean, ids: DocumentIds, pending: PendingReference[]): object {
    let value: object;
    if (references && typeof node === "string") {
        const id = readId(node, path);
        if (!ids.has(id)) {
            const definition = ids.definition(id, registry);
            if (!definition) throw invalid(path, `Unresolved immutable reference '${id}'`);
            decodeImmutable(definition.node, definition.type, definition.path, registry, references, ids, pending);
        }
        value = requireModel(ids.get(id), expectedType, path);
    } else {
        value = decode(node, expectedType, path, registry, references, ids, pending);
    }
    if (!isImmutable(value, registry, path)) {
        throw invalid(path, "Expected a reference id or an immutable value");
    }
    return value;
}

function isImmutable(value: object, registry: SnapshotRegistry, path: string): boolean {
    return registry.typeForClass(nativeType(value, path), path).immutable === true;
}

function resolveReference(reference: PendingReference, ids: Map<string, object>): object {
    if (reference.value !== undefined) {
        return reference.value;
    }
    const target = ids.get(reference.id!);
    if (target === undefined) {
        throw invalid(reference.path, `Unresolved reference '${reference.id}'`);
    }
    if (!(target instanceof reference.type)) {
        throw invalid(reference.path,
            `Wrong target type for reference '${reference.id}'. Expected '${reference.type.name}'`);
    }
    return target;
}

function array(value: JsonValue, path: string): JsonValue[] {
    if (!Array.isArray(value)) {
        throw invalid(path, "Expected an array of model relationships");
    }
    return value;
}

/** The members of a scalar set; null and repeated members are rejected. */
function readSet(value: JsonValue, property: ScalarSpec, path: string): Scalar[] {
    const members: Scalar[] = [];
    array(value, path).forEach((item, index) => {
        const itemPath = childPath(path, index);
        const member = readScalar(item, { scalarType: property.scalarType, nullable: false }, itemPath)!;
        if (members.some(other => other === member)) {
            throw invalid(itemPath, "Duplicate value in scalar set");
        }
        members.push(member);
    });
    return members;
}

/**
 * The entries of a scalar map in document order: a JSON object for string keys, otherwise an array of
 * `{"key": ..., "value": ...}` objects. Null and repeated keys are rejected; values may be null.
 */
function readMap(value: JsonValue, property: Extract<SnapshotProperty, { kind: "scalarMap" }>,
                 path: string): [Scalar, Scalar | null][] {
    const keySpec = { scalarType: property.keyType, nullable: false };
    const valueSpec = { scalarType: property.scalarType, nullable: true };
    const entries: [Scalar, Scalar | null][] = [];
    if (property.keyType === "string") {
        if (!(value instanceof Map)) {
            throw invalid(path, "Expected a JSON object for a map with string keys");
        }
        value.forEach((entry, key) => entries.push([key, readScalar(entry, valueSpec, childPath(path, key))]));
        return entries;
    }
    array(value, path).forEach((item, index) => {
        const entryPath = childPath(path, index);
        if (!(item instanceof Map) || item.size !== 2 || !item.has("key") || !item.has("value")) {
            throw invalid(entryPath, "Expected a map entry with a key and a value");
        }
        const key = readScalar(item.get("key")!, keySpec, childPath(entryPath, "key"))!;
        if (entries.some(([other]) => other === key)) {
            throw invalid(childPath(entryPath, "key"), "Duplicate map key");
        }
        entries.push([key, readScalar(item.get("value")!, valueSpec, childPath(entryPath, "value"))]);
    });
    return entries;
}

function readId(value: JsonValue, path: string): string {
    if (typeof value === "string" && value.length > 0) {
        return value;
    }
    if (value instanceof JsonNumber && isIntegerToken(value.text)) {
        return value.text === "-0" ? "0" : value.text;
    }
    throw invalid(path, "Expected a non-empty string or integer VMF ID");
}

const integralRanges = { int8: [-128, 127], int16: [-32768, 32767], int32: [-2147483648, 2147483647] } as const;
const maxFloat32 = 3.4028234663852886e38;

function isIntegral(type: string): type is keyof typeof integralRanges {
    return type === "int8" || type === "int16" || type === "int32";
}

function isIntegerToken(text: string): boolean {
    return /^-?[0-9]+$/.test(text);
}

/** A value of a scalar property or list read from a document, including untyped and external values. */
function readValue(value: JsonValue, property: ScalarSpec, path: string): unknown {
    if (value === null && allowsNull(property)) {
        return null;
    }
    switch (property.scalarType) {
        case "object":
            return fromWire(value, path);
        case "external": {
            const codec = property.codec!();
            const json = fromWire(value, path);
            try {
                return codec.read(json);
            } catch (error) {
                throw invalid(path, `Could not read the external value (${describe(error)})`);
            }
        }
        default:
            return readScalar(value, property, path);
    }
}

function readScalar(value: JsonValue, property: ScalarSpec, path: string): Scalar | null {
    if (value === null && allowsNull(property)) {
        return null;
    }
    if (isIntegral(property.scalarType) && value instanceof JsonNumber && isIntegerToken(value.text)) {
        return requireScalar(Number(value.text), property, path);
    }
    if ((property.scalarType === "float64" || property.scalarType === "float32") && value instanceof JsonNumber) {
        return requireScalar(Number(value.text), property, path);
    }
    if (property.scalarType === "int64" && value instanceof JsonNumber && isIntegerToken(value.text)) {
        return requireScalar(BigInt(value.text), property, path);
    }
    return requireScalar(value, property, path);
}

/** The document form of a non-null scalar value, including untyped and external values. */
function writeScalar(value: unknown, property: ScalarSpec, path: string): Encoded {
    switch (property.scalarType) {
        case "object":
            return toWire(value, path);
        case "external": {
            const codec = property.codec!();
            let json: unknown;
            try {
                json = codec.write(value);
            } catch (error) {
                throw invalid(path, `Could not write the external value (${describe(error)})`);
            }
            if (json === null || json === undefined) {
                throw invalid(path, "An external codec must write a JSON value other than null");
            }
            return toWire(json, path);
        }
        default:
            return requireScalar(value, property, path);
    }
}

function requireScalar(value: unknown, property: ScalarSpec, path: string): Scalar {
    if (property.scalarType === "string" && typeof value === "string") {
        requireValidText(value, path);
        if (property.literals !== undefined && !property.literals.includes(value)) {
            throw invalid(path, `Expected one of ${property.literals.map(literal => JSON.stringify(literal)).join(", ")}`);
        }
        return value;
    }
    if (property.scalarType === "uuid" && typeof value === "string") {
        try {
            return canonicalUuid(value)!;
        } catch {
            throw invalid(path, "Expected a UUID of 8-4-4-4-12 hexadecimal digits");
        }
    }
    if (property.scalarType === "boolean" && typeof value === "boolean") {
        return value;
    }
    if (isIntegral(property.scalarType) && typeof value === "number" && Number.isInteger(value)
        && value >= integralRanges[property.scalarType][0] && value <= integralRanges[property.scalarType][1]) {
        return value === 0 ? 0 : value;
    }
    if (property.scalarType === "float64" && typeof value === "number" && Number.isFinite(value)) {
        return value;
    }
    if (property.scalarType === "float32" && typeof value === "number" && Number.isFinite(value)
        && Math.abs(value) <= maxFloat32) {
        return value;
    }
    if (property.scalarType === "char" && typeof value === "string" && value.length === 1) {
        return value;
    }
    if (property.scalarType === "int64" && typeof value === "bigint" && value >= minInt64 && value <= maxInt64) {
        return value;
    }
    throw invalid(path, `Expected a JSON value of type '${property.scalarType}'`);
}

function allowsNull(property: ScalarSpec): boolean {
    return property.nullable ?? property.scalarType === "string";
}

function describe(error: unknown): string {
    return error instanceof Error ? error.message : String(error);
}

function requireReferences(references: boolean, path: string): void {
    if (!references) {
        throw invalid(path, "Plain JSON cannot represent a non-owning reference");
    }
}

function requireModel(value: unknown, type: ModelConstructor<object>, path: string): object {
    if (!(value instanceof type)) {
        throw invalid(path, `Expected an instance of '${type.name}'`);
    }
    return value;
}

function nativeType(value: object, path: string): ModelConstructor<object> {
    const constructor = typeof value === "object" && value !== null ? Object.getPrototypeOf(value)?.constructor : undefined;
    if (typeof constructor !== "function") {
        throw invalid(path, "Expected a native VMF model object");
    }
    return constructor as ModelConstructor<object>;
}

/** JSON text for an encoded snapshot; 64-bit integers are written exactly. */
function stringify(value: Encoded): string {
    if (typeof value === "bigint") {
        return value.toString();
    }
    if (value instanceof JsonNumber) {
        return value.text;
    }
    if (value instanceof EncodedFields) {
        return "{" + value.fields.map(([key, member]) => JSON.stringify(key) + ":" + stringify(member)).join(",") + "}";
    }
    if (Array.isArray(value)) {
        return "[" + value.map(stringify).join(",") + "]";
    }
    if (typeof value === "object" && value !== null) {
        return "{" + Object.entries(value).map(([key, member]) => JSON.stringify(key) + ":" + stringify(member)).join(",")
            + "}";
    }
    return JSON.stringify(value);
}

function invalid(path: string, message: string): TypeError {
    return new TypeError(`${message} at ${path}.`);
}
