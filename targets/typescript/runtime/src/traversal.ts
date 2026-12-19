import { isInstance } from "./model-types.js";
import {
    __vmfContainmentSlotOf as containmentSlotOf, ContainmentList, ContainmentSet, ContainmentSlot, ReferenceList,
    ReferenceSet,
} from "./relationships.js";
import {
    type ModelConstructor, SnapshotRegistry, type SnapshotProperty, type SnapshotType,
} from "./snapshot-registry.js";
import { isReadOnlyView, readOnly, unwrapReadOnly } from "./views.js";

/** Selects which model edges and occurrences a traversal visits. */
export type ModelTraversalStrategy = "containmentTree" | "uniqueNode" | "uniqueProperty";

type ModelEdgeProperty = Extract<
    SnapshotProperty,
    { kind: "containment" | "containmentList" | "containmentSet" | "reference" | "referenceList" | "referenceSet" }
>;

type EditableList = ContainmentList<object, object> | ReferenceList<object>;

/**
 * Traverses the model graph depth first in VMF property order and collection order, starting with `root`.
 *
 * Read-only views are supported and yield read-only views for mutable objects. Immutable values are visited at
 * every occurrence. Inverse `@Container` properties and `null` slots are skipped.
 */
export function* traverse(root: object, registry: SnapshotRegistry,
                          strategy: ModelTraversalStrategy = "uniqueNode"): IterableIterator<object> {
    requireStrategy(strategy);
    const { identity, type, viewed } = bindRoot(root, registry);
    const expanded = new Set<object>();
    const project = (value: object): object => (viewed ? readOnly<object>(value) : value);

    const rootFirst = type.immutable === true || !expanded.has(identity);
    if (rootFirst && type.immutable !== true) {
        expanded.add(identity);
    }
    yield project(identity);

    const stack: TraversalFrame[] = [{ identity, type, propIndex: 0, iter: undefined }];
    while (stack.length > 0) {
        const frame = stack[stack.length - 1];
        let child: object | undefined;
        if (frame.iter !== undefined) {
            const step = frame.iter.next();
            if (step.done) {
                frame.iter = undefined;
                continue;
            }
            if (isObject(step.value)) {
                child = step.value;
            } else {
                continue;
            }
        } else {
            const properties = frame.type.properties;
            let found = false;
            while (frame.propIndex < properties.length) {
                const property = properties[frame.propIndex++];
                if (!followsEdge(property, strategy)) {
                    continue;
                }
                const value = property.get(frame.identity);
                if (value === null || value === undefined) {
                    continue;
                }
                if (property.kind === "containment" || property.kind === "reference") {
                    if (isObject(value)) {
                        child = value;
                        found = true;
                        break;
                    }
                } else {
                    frame.iter = (value as Iterable<unknown>)[Symbol.iterator]();
                    found = true;
                    break;
                }
            }
            if (!found) {
                stack.pop();
                continue;
            }
            if (child === undefined) {
                continue;
            }
        }

        const childIdentity = unwrapReadOnly(child);
        const childType = typeOf(childIdentity, registry);
        const first = childType.immutable === true || !expanded.has(childIdentity);
        if (first && childType.immutable !== true) {
            expanded.add(childIdentity);
        }
        if (first || strategy !== "uniqueNode") {
            yield project(childIdentity);
        }
        if (first) {
            stack.push({ identity: childIdentity, type: childType, propIndex: 0, iter: undefined });
        }
    }
}

/**
 * Visits expanded nodes with paired depth-first `onEnter` and `onExit` callbacks.
 *
 * Each mutable identity is entered and exited once; immutable values receive a pair for each occurrence.
 * When `root` is a read-only view, callbacks receive read-only views for mutable objects.
 */
export function visit(root: object, registry: SnapshotRegistry, onEnter: (node: object) => void,
                      onExit: (node: object) => void, strategy: ModelTraversalStrategy = "uniqueNode"): void {
    requireStrategy(strategy);
    if (typeof onEnter !== "function" || typeof onExit !== "function") {
        throw new TypeError("Traversal callbacks must be functions.");
    }
    const { identity, type, viewed } = bindRoot(root, registry);
    const expanded = new Set<object>();
    const project = (value: object): object => (viewed ? readOnly<object>(value) : value);

    if (type.immutable !== true) {
        expanded.add(identity);
    }
    const projectedRoot = project(identity);
    onEnter(projectedRoot);

    const stack: VisitFrame[] = [{ identity, type, projected: projectedRoot, propIndex: 0, iter: undefined }];
    while (stack.length > 0) {
        const frame = stack[stack.length - 1];
        let child: object | undefined;
        if (frame.iter !== undefined) {
            const step = frame.iter.next();
            if (step.done) {
                frame.iter = undefined;
                continue;
            }
            if (isObject(step.value)) {
                child = step.value;
            } else {
                continue;
            }
        } else {
            const properties = frame.type.properties;
            let found = false;
            while (frame.propIndex < properties.length) {
                const property = properties[frame.propIndex++];
                if (!followsEdge(property, strategy)) {
                    continue;
                }
                const value = property.get(frame.identity);
                if (value === null || value === undefined) {
                    continue;
                }
                if (property.kind === "containment" || property.kind === "reference") {
                    if (isObject(value)) {
                        child = value;
                        found = true;
                        break;
                    }
                } else {
                    frame.iter = (value as Iterable<unknown>)[Symbol.iterator]();
                    found = true;
                    break;
                }
            }
            if (!found) {
                stack.pop();
                onExit(frame.projected);
                continue;
            }
            if (child === undefined) {
                continue;
            }
        }

        const childIdentity = unwrapReadOnly(child);
        const childType = typeOf(childIdentity, registry);
        const first = childType.immutable === true || !expanded.has(childIdentity);
        if (first) {
            if (childType.immutable !== true) {
                expanded.add(childIdentity);
            }
            const projectedChild = project(childIdentity);
            onEnter(projectedChild);
            stack.push({ identity: childIdentity, type: childType, projected: projectedChild, propIndex: 0, iter: undefined });
        }
    }
}

/** Opens a writable depth-first cursor over the owning containment edges of `root`. */
export function openContainmentCursor(root: object, registry: SnapshotRegistry): ModelGraphCursor {
    return openGraphCursor(root, registry, "containmentTree");
}

/** Opens a writable depth-first cursor over `root` using the given strategy (default `"uniqueNode"`). */
export function openGraphCursor(root: object, registry: SnapshotRegistry,
                                strategy: ModelTraversalStrategy = "uniqueNode"): ModelGraphCursor {
    requireStrategy(strategy);
    const { identity, type, viewed } = bindRoot(root, registry);
    if (viewed || type.immutable === true) {
        throw new TypeError("A writable cursor requires a mutable model root.");
    }
    return new ModelGraphCursor(identity, type, registry, strategy);
}

/**
 * Traverses live model edges depth first and supports replacing the current non-root slot or inserting after the
 * current ordered-list element.
 */
export class ModelGraphCursor {
    readonly #registry: SnapshotRegistry;
    readonly #strategy: ModelTraversalStrategy;
    readonly #expanded = new Set<object>();
    readonly #root: CursorEdge;
    #remaining: CursorFrame | undefined;
    #current: CursorEdge | undefined;
    #pending: CursorStep | undefined;
    #expandingCurrent = false;
    #ended = false;
    #closed = false;
    #editing = false;

    /** @internal */
    constructor(root: object, type: SnapshotType, registry: SnapshotRegistry, strategy: ModelTraversalStrategy) {
        this.#registry = registry;
        this.#strategy = strategy;
        this.#root = new CursorEdge(root, type, undefined, undefined, undefined, 0);
    }

    /** The last returned object, even if its slot has just been edited. */
    get current(): object {
        this.#requireOpen();
        if (this.#current === undefined) {
            throw new Error("The cursor is not positioned on an object.");
        }
        return this.#current.model;
    }

    /** True if the current slot can be replaced with {@link replaceCurrent}. */
    get canReplace(): boolean {
        return this.#current !== undefined && this.#current.canReplace && this.#selectionIsLive();
    }

    /** True if an element can be inserted after the current element with {@link insertAfterCurrent}. */
    get canInsertAfter(): boolean {
        return this.#current !== undefined && this.#current.canInsertAfter && this.#selectionIsLive();
    }

    /** Returns the next object without advancing, or `undefined` when traversal is exhausted. */
    peek(): object | undefined {
        return this.#peekStep()?.edge.model;
    }

    /** Advances to the next object. Returns `false` once traversal is exhausted. */
    moveNext(): boolean {
        const step = this.#peekStep();
        if (step === undefined) {
            this.#current = undefined;
            this.#expandingCurrent = false;
            this.#ended = true;
            return false;
        }
        this.#current = step.edge;
        const first = step.edge.type.immutable === true || !this.#expanded.has(step.edge.model);
        if (first && step.edge.type.immutable !== true) {
            this.#expanded.add(step.edge.model);
        }
        this.#expandingCurrent = first;
        this.#remaining = first
            ? { owner: step.edge, field: 0, sequence: undefined, index: 0, parent: step.rest }
            : step.rest;
        this.#pending = undefined;
        return true;
    }

    /**
     * Replaces the current singular or ordered-list slot with `replacement`.
     *
     * On a containment cursor, replacing a non-leaf skips both the detached child's remaining descendants and the
     * replacement's descendants. On a graph cursor, the original node's remaining descendants stay scheduled.
     */
    replaceCurrent(replacement: object | null): void {
        const edge = this.#editableEdge(false);
        this.#checkChild(edge, replacement);
        if (edge.property!.kind !== "referenceList" && edge.expected === replacement) {
            return;
        }
        const list = edge.sequence?.editable;
        const count = list?.count ?? 0;
        const listVersion = list?.__vmfVersion ?? 0;
        const slotVersion = edge.slot?.__vmfVersion;
        this.#runEdit(() => {
            if (list !== undefined) {
                list.set(edge.index, replacement!);
            } else if (edge.property!.kind === "containment" || edge.property!.kind === "reference") {
                edge.property!.set(edge.owner!.model, replacement);
            }
        }, () => {
            if (list !== undefined && (list.count !== count || list.__vmfVersion === listVersion)) {
                return false;
            }
            if (slotVersion !== undefined && edge.slot!.__vmfVersion === slotVersion) {
                return false;
            }
            if (edge.read() !== replacement) {
                return false;
            }
            edge.expected = replacement;
            edge.refresh();
            if (this.#isContainmentTraversal) {
                this.#pruneReplacedContainment(edge, replacement);
            }
            return true;
        });
    }

    /** Inserts `child` immediately after the current ordered-list element and skips it during traversal. */
    insertAfterCurrent(child: object): void {
        const edge = this.#editableEdge(true);
        this.#checkChild(edge, child);
        const list = edge.sequence!.editable!;
        if (isContainmentProperty(edge.property!) && list.contains(child)) {
            throw new Error("Inserting here would reposition a child already owned by this list.");
        }
        const insertIndex = edge.insertionIndex;
        const count = list.count;
        const listVersion = list.__vmfVersion;
        this.#runEdit(() => {
            list.insert(insertIndex, child);
        }, () => {
            if (list.count !== count + 1 || list.__vmfVersion === listVersion
                || list.at(insertIndex) !== child || edge.read() !== edge.expected) {
                return false;
            }
            this.#advanceAfterInsertion(edge);
            return true;
        });
    }

    /** Closes the cursor and releases its traversal state. */
    close(): void {
        if (this.#closed) {
            return;
        }
        if (this.#editing) {
            throw new Error("The cursor cannot be closed while an edit is in progress.");
        }
        this.#closed = true;
        this.#current = undefined;
        this.#remaining = undefined;
        this.#pending = undefined;
        this.#expanded.clear();
    }

    get #isContainmentTraversal(): boolean {
        return this.#strategy === "containmentTree";
    }

    #selectionIsLive(): boolean {
        if (this.#closed || this.#editing || this.#current === undefined) {
            return false;
        }
        if (!this.#current.isLive(this.#isContainmentTraversal)) {
            return false;
        }
        return !this.#isContainmentTraversal || this.#pending === undefined || this.#pending.edge.isLive(true);
    }

    #editableEdge(insert: boolean): CursorEdge {
        this.#requireIdle();
        const edge = this.#current;
        if (edge === undefined) {
            throw new Error("The cursor is not positioned on a model slot.");
        }
        edge.requireLive(this.#isContainmentTraversal);
        if (this.#isContainmentTraversal) {
            this.#pending?.edge.requireLive(true);
        }
        if (!(insert ? edge.canInsertAfter : edge.canReplace)) {
            throw new Error("This traversal edge does not support the requested edit.");
        }
        return edge;
    }

    #checkChild(edge: CursorEdge, child: object | null): void {
        const property = edge.property!;
        if (child === null) {
            if (edge.sequence !== undefined) {
                throw new TypeError("Ordered model lists do not accept null elements.");
            }
            return;
        }
        if (!isObject(child)) {
            throw new TypeError("Expected a model object.");
        }
        if (isReadOnlyView(child)) {
            throw new TypeError("Expected a writable model object.");
        }
        const targetType = typeOf(child, this.#registry);
        if (isContainmentProperty(property) && targetType.immutable === true) {
            throw new TypeError("Immutable objects cannot be placed in a containment property.");
        }
        if (!isInstance(child, property.modelType())) {
            throw new TypeError(`Expected a model object compatible with '${property.modelType().name}'.`);
        }
    }

    #runEdit(operation: () => void, update: () => boolean): void {
        this.#editing = true;
        let completed = false;
        try {
            operation();
            completed = true;
        } finally {
            this.#editing = false;
            this.#pending = undefined;
            if (completed && !update()) {
                throw staleError();
            }
        }
    }

    #pruneReplacedContainment(selected: CursorEdge, replacement: object | null): void {
        if (!this.#expandingCurrent || this.#remaining === undefined || this.#remaining.owner !== selected
            || replacement === selected.model) {
            return;
        }
        this.#remaining = this.#remaining.parent;
        this.#expandingCurrent = false;
    }

    #advanceAfterInsertion(edge: CursorEdge): void {
        edge.sequence!.refresh();
        edge.completeInsertion();
        const frame = this.#remaining;
        if (frame === undefined) {
            return;
        }
        if (this.#expandingCurrent) {
            if (frame.parent !== undefined) {
                frame.parent = { ...frame.parent, index: frame.parent.index + 1 };
            }
        } else {
            this.#remaining = { ...frame, index: frame.index + 1 };
        }
    }

    #peekStep(): CursorStep | undefined {
        this.#requireIdle();
        if (this.#ended) {
            return undefined;
        }
        if (!this.#isContainmentTraversal) {
            return this.#current === undefined ? { edge: this.#root, rest: undefined } : this.#findNext();
        }
        this.#current?.requireLive(true);
        this.#pending ??= this.#current === undefined ? { edge: this.#root, rest: undefined } : this.#findNext();
        this.#pending?.edge.requireLive(true);
        return this.#pending;
    }

    #findNext(): CursorStep | undefined {
        let frame = this.#remaining;
        while (frame !== undefined) {
            const owner = frame.owner;
            const properties = owner.type.properties;
            if (frame.field >= properties.length) {
                frame = frame.parent;
                continue;
            }
            const property = properties[frame.field];
            if (!followsEdge(property, this.#strategy)) {
                frame = { owner, field: frame.field + 1, sequence: undefined, index: 0, parent: frame.parent };
                continue;
            }
            const nextField: CursorFrame = {
                owner,
                field: frame.field + 1,
                sequence: undefined,
                index: 0,
                parent: frame.parent,
            };
            if (property.kind === "containment" || property.kind === "reference") {
                const child = property.get(owner.model);
                if (isObject(child)) {
                    const next = this.#nextModel(child);
                    if (next !== undefined) {
                        return {
                            edge: new CursorEdge(next.identity, next.type, owner, property, undefined, 0),
                            rest: nextField,
                        };
                    }
                }
            } else {
                const collection = property.get(owner.model);
                if (isObject(collection)) {
                    const sequence = frame.sequence ?? new CursorSequence(
                        collection,
                        !this.#isContainmentTraversal && !isContainmentProperty(property),
                    );
                    sequence.requireLive();
                    if (sequence.collection !== collection) {
                        throw staleError();
                    }
                    for (let index = frame.index; index < sequence.count; index++) {
                        const member = sequence.at(index);
                        if (!isObject(member)) {
                            continue;
                        }
                        const next = this.#nextModel(member);
                        if (next === undefined) {
                            continue;
                        }
                        return {
                            edge: new CursorEdge(next.identity, next.type, owner, property, sequence, index),
                            rest: { owner, field: frame.field, sequence, index: index + 1, parent: frame.parent },
                        };
                    }
                }
            }
            frame = nextField;
        }
        return undefined;
    }

    #nextModel(value: object): { identity: object; type: SnapshotType } | undefined {
        const identity = unwrapReadOnly(value);
        const type = typeOf(identity, this.#registry);
        if (this.#strategy === "uniqueNode" && type.immutable !== true && this.#expanded.has(identity)) {
            return undefined;
        }
        return { identity, type };
    }

    #requireOpen(): void {
        if (this.#closed) {
            throw new Error("The cursor has been closed.");
        }
    }

    #requireIdle(): void {
        this.#requireOpen();
        if (this.#editing) {
            throw new Error("The cursor is already editing its current slot.");
        }
    }
}

interface TraversalFrame {
    readonly identity: object;
    readonly type: SnapshotType;
    propIndex: number;
    iter: Iterator<unknown> | undefined;
}

interface VisitFrame extends TraversalFrame {
    readonly projected: object;
}

interface CursorStep {
    readonly edge: CursorEdge;
    readonly rest: CursorFrame | undefined;
}

interface CursorFrame {
    readonly owner: CursorEdge;
    readonly field: number;
    readonly sequence: CursorSequence | undefined;
    readonly index: number;
    parent: CursorFrame | undefined;
}

class CursorEdge {
    insertionIndex: number;
    inserted = false;
    expected: object | null;
    readonly slot: ContainmentSlot<object, object> | undefined;
    #slotVersion = 0;

    constructor(
        readonly model: object,
        readonly type: SnapshotType,
        readonly owner: CursorEdge | undefined,
        readonly property: ModelEdgeProperty | undefined,
        readonly sequence: CursorSequence | undefined,
        readonly index: number,
    ) {
        this.insertionIndex = index + 1;
        this.expected = model;
        if (sequence === undefined && owner !== undefined && property?.kind === "containment") {
            this.slot = containmentSlotOf(owner.model, property.name ?? property.wireName);
            this.#slotVersion = this.slot?.__vmfVersion ?? 0;
        }
    }

    get #hasWritableOwner(): boolean {
        return this.owner !== undefined && this.owner.type.immutable !== true;
    }

    get canInsertAfter(): boolean {
        return this.#hasWritableOwner && this.sequence !== undefined && this.sequence.canEditPosition;
    }

    get canReplace(): boolean {
        if (!this.#hasWritableOwner || this.property === undefined) {
            return false;
        }
        if (this.sequence === undefined) {
            return this.property.kind === "containment" || this.property.kind === "reference";
        }
        return this.sequence.canEditPosition && !this.inserted;
    }

    completeInsertion(): void {
        this.inserted = true;
        this.insertionIndex++;
    }

    refresh(): void {
        this.sequence?.refresh();
        if (this.slot !== undefined) {
            this.#slotVersion = this.slot.__vmfVersion;
        }
    }

    read(): unknown {
        if (this.sequence !== undefined) {
            return this.sequence.at(this.index);
        }
        return this.property!.get(this.owner!.model);
    }

    isLive(includeAncestors: boolean): boolean {
        for (let edge: CursorEdge | undefined = this; edge?.owner !== undefined; edge = edge.owner) {
            if (edge.sequence !== undefined) {
                if (!edge.sequence.isLive || edge.index >= edge.sequence.count) {
                    return false;
                }
                if (edge.sequence.collection !== edge.property!.get(edge.owner.model)) {
                    return false;
                }
            }
            if (edge.slot !== undefined && edge.slot.__vmfVersion !== edge.#slotVersion) {
                return false;
            }
            if (edge.read() !== edge.expected) {
                return false;
            }
            if (!includeAncestors) {
                return true;
            }
        }
        return true;
    }

    requireLive(includeAncestors: boolean): void {
        if (!this.isLive(includeAncestors)) {
            throw staleError();
        }
    }
}

class CursorSequence {
    readonly editable: EditableList | undefined;
    readonly #versioned: { readonly __vmfVersion: number } | undefined;
    readonly #referenceList: ReferenceList<object> | undefined;
    readonly #fallback: readonly unknown[] | undefined;
    readonly #allowIndexedChanges: boolean;
    #version = 0;

    constructor(readonly collection: object, allowIndexedChanges: boolean) {
        this.#allowIndexedChanges = allowIndexedChanges;
        if (collection instanceof ContainmentList) {
            this.editable = collection;
            this.#versioned = collection;
            this.refresh();
        } else if (collection instanceof ReferenceList) {
            this.editable = collection;
            this.#versioned = collection;
            this.#referenceList = collection;
            this.refresh();
        } else if (collection instanceof ContainmentSet || collection instanceof ReferenceSet) {
            this.#versioned = collection;
            this.#fallback = collection.toArray();
            this.refresh();
        } else {
            this.#fallback = [...(collection as Iterable<unknown>)];
        }
    }

    get canEditPosition(): boolean {
        return this.editable !== undefined;
    }

    get count(): number {
        return this.editable !== undefined ? this.editable.count : this.#fallback!.length;
    }

    get isLive(): boolean {
        return this.#versioned === undefined || this.#currentVersion === this.#version;
    }

    get #currentVersion(): number {
        if (this.#allowIndexedChanges && this.#referenceList !== undefined) {
            return this.#referenceList.__vmfStructureVersion;
        }
        return this.#versioned!.__vmfVersion;
    }

    at(index: number): unknown {
        return this.editable !== undefined ? this.editable.at(index) : this.#fallback![index];
    }

    refresh(): void {
        if (this.#versioned !== undefined) {
            this.#version = this.#currentVersion;
        }
    }

    requireLive(): void {
        if (!this.isLive) {
            throw staleError();
        }
    }
}

function bindRoot(root: unknown, registry: SnapshotRegistry): { identity: object; type: SnapshotType; viewed: boolean } {
    if (!isObject(root)) {
        throw new TypeError("Expected a VMF model object.");
    }
    const viewed = isReadOnlyView(root);
    const identity = unwrapReadOnly(root);
    return { identity, type: typeOf(identity, registry), viewed };
}

function typeOf(model: object, registry: SnapshotRegistry): SnapshotType {
    const constructor = Object.getPrototypeOf(model)?.constructor as ModelConstructor<object> | undefined;
    if (typeof constructor !== "function") {
        throw new TypeError("Expected a VMF model object.");
    }
    return registry.typeForClass(constructor, "$");
}

function followsEdge(property: SnapshotProperty, strategy: ModelTraversalStrategy): property is ModelEdgeProperty {
    switch (property.kind) {
        case "containment":
        case "containmentList":
        case "containmentSet":
            return true;
        case "reference":
        case "referenceList":
        case "referenceSet":
            return strategy !== "containmentTree";
        default:
            return false;
    }
}

function isContainmentProperty(property: ModelEdgeProperty): boolean {
    return property.kind === "containment" || property.kind === "containmentList" || property.kind === "containmentSet";
}

function requireStrategy(strategy: ModelTraversalStrategy): void {
    if (strategy !== "containmentTree" && strategy !== "uniqueNode" && strategy !== "uniqueProperty") {
        throw new RangeError(`Unknown traversal strategy '${String(strategy)}'.`);
    }
}

function isObject(value: unknown): value is object {
    return typeof value === "object" && value !== null;
}

function staleError(): Error {
    return new Error("A model edge used by this cursor has changed.");
}
