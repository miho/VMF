import { __vmfInAtomicEdit, changesOf, type ModelChange } from "./changes.js";
import { findModelType, modelTypeOf, type ModelProperty } from "./reflection.js";
import type { SnapshotRegistry, SnapshotType } from "./snapshot-registry.js";
import { traverse } from "./traversal.js";
import { unwrapReadOnly } from "./views.js";

/** One non-owning reference. The supplied root determines the owner's projection. */
export interface ReferenceUsage {
    readonly owner: object;
    readonly property: ModelProperty;
    /** Zero-based list or ordered-set slot. Absent for a single reference or unordered set. */
    readonly position?: number;
}

function targetIdentity(target: object): object {
    if (!findModelType(target)) throw new TypeError("Expected a VMF model target.");
    return unwrapReadOnly(target);
}

function* owners(root: object, registry: SnapshotRegistry): IterableIterator<object> {
    // Traversal may revisit a shared immutable value at each occurrence.
    const seen = new Set<object>();
    for (const owner of traverse(root, registry, "containmentTree")) {
        const identity = unwrapReadOnly(owner);
        if (!seen.has(identity)) {
            seen.add(identity);
            yield owner;
        }
    }
}

function typeOf(owner: object, registry: SnapshotRegistry): SnapshotType {
    return registry.typeForClass(Object.getPrototypeOf(unwrapReadOnly(owner)).constructor, "$");
}

function references(owner: object, type: SnapshotType,
                    visit: (target: object, name: string, position?: number) => void): void {
    const identity = unwrapReadOnly(owner);
    for (const prop of type.properties) {
        if (prop.kind !== "reference" && prop.kind !== "referenceList" && prop.kind !== "referenceSet") continue;
        const name = prop.name ?? prop.wireName;
        const value = prop.get(identity);
        if (value == null) continue;
        if (prop.kind === "reference") {
            visit(unwrapReadOnly(value as object), name);
        } else {
            let slot = 0;
            for (const item of value as Iterable<object | null>) {
                if (item != null) visit(unwrapReadOnly(item), name, prop.kind === "referenceList" ? slot : undefined);
                slot++;
            }
        }
    }
}

function usage(owner: object, name: string, position?: number): ReferenceUsage {
    const property = modelTypeOf(owner).property(name);
    if (!property) throw new TypeError("Missing VMF property " + name);
    return Object.freeze(position === undefined ? { owner, property } : { owner, property, position });
}

/** Scan the root's containment tree once, without installing listeners. */
export function findUsages(root: object, target: object, registry: SnapshotRegistry): readonly ReferenceUsage[] {
    const key = targetIdentity(target);
    const result: ReferenceUsage[] = [];
    for (const owner of owners(root, registry)) {
        references(owner, typeOf(owner, registry), (value, name, position) => {
            if (value === key) result.push(usage(owner, name, position));
        });
    }
    return Object.freeze(result);
}

interface Owner {
    readonly view: object;
    readonly type: SnapshotType;
    readonly order: number;
    readonly targets: Set<object>;
}

class Table {
    readonly owners = new Map<object, Owner>();
    readonly incoming = new Map<object, Map<number, ReferenceUsage[]>>();
    readonly dirty = new Set<Owner>();

    constructor(root: object, registry: SnapshotRegistry) {
        for (const view of owners(root, registry)) {
            const owner = { view, type: typeOf(view, registry), order: this.owners.size, targets: new Set<object>() };
            this.owners.set(unwrapReadOnly(view), owner);
            this.read(owner);
        }
    }

    private read(owner: Owner): void {
        references(owner.view, owner.type, (target, name, position) => {
            let byOwner = this.incoming.get(target);
            if (!byOwner) {
                byOwner = new Map();
                this.incoming.set(target, byOwner);
            }
            let occurrences = byOwner.get(owner.order);
            if (!occurrences) {
                occurrences = [];
                byOwner.set(owner.order, occurrences);
                owner.targets.add(target);
            }
            occurrences.push(usage(owner.view, name, position));
        });
    }

    /** Return false when a structural change requires new membership and traversal order. */
    invalidate(change: ModelChange): boolean {
        const owner = this.owners.get(change.source);
        if (!owner) return true;
        const kind = owner.type.properties.find(p => (p.name ?? p.wireName) === change.property)?.kind;
        if (kind === "containment" || kind === "containmentList" || kind === "containmentSet") return false;
        if ((kind === "reference" || kind === "referenceList" || kind === "referenceSet") && !this.dirty.has(owner)) {
            this.dirty.add(owner);
            for (const target of owner.targets) {
                const byOwner = this.incoming.get(target)!;
                byOwner.delete(owner.order);
                if (!byOwner.size) this.incoming.delete(target);
            }
            owner.targets.clear();
        }
        return true;
    }

    lookup(key: object): readonly ReferenceUsage[] {
        // Read final values once, even when nested listeners delivered several edits out of order.
        for (const owner of this.dirty) this.read(owner);
        this.dirty.clear();
        const matches = this.incoming.get(key);
        if (!matches) return Object.freeze([]);
        const result = [...matches.keys()].sort((a, b) => a - b).flatMap(order => matches.get(order)!);
        return Object.freeze(result);
    }
}

/** Single-writer lookup after a mutation returns or at edit completion. Close when finished. */
export class ReferenceIndex {
    #root?: object;
    #table?: Table;
    #stop?: () => void;

    constructor(root: object, private readonly registry: SnapshotRegistry) {
        this.#root = root;
        // A rollback delivers no events. Never cache tentative values.
        if (__vmfInAtomicEdit()) typeOf(root, registry);
        else this.#table = new Table(root, registry);
        if (!modelTypeOf(root).immutable) {
            this.#stop = changesOf(unwrapReadOnly(root)).addListener(change => {
                if (this.#table && !this.#table.invalidate(change)) this.#table = undefined;
            });
        }
    }

    findUsages(target: object): readonly ReferenceUsage[] {
        if (!this.#root) throw new Error("Reference index is closed.");
        if (__vmfInAtomicEdit()) return findUsages(this.#root, target, this.registry);
        const key = targetIdentity(target);
        try {
            this.#table ??= new Table(this.#root, this.registry);
            return this.#table.lookup(key);
        } catch (error) {
            this.#table = undefined;
            throw error;
        }
    }

    close(): void {
        this.#stop?.();
        this.#stop = undefined;
        this.#table = undefined;
        this.#root = undefined;
    }
}
