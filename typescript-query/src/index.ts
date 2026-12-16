import {
    changesOf, isInstance, isReadOnlyView, modelTypeOf,
    type ModelChange, type ModelConstructor, type ModelProperty, type PropertyDescriptor,
    type SnapshotRegistry, type SnapshotType, type ValidationIssue,
} from "@mihosoft/vmf-runtime";

/** Net membership changes by identity. Reread issues when a warning moves or changes. */
export interface QueryDelta<T> {
    readonly added: readonly T[];
    readonly removed: readonly T[];
    readonly issuesChanged: boolean;
}

export interface QueryIssue<T> extends ValidationIssue {
    readonly object: T;
    readonly property: ModelProperty;
}

export interface LiveQuery<T> {
    readonly count: number;
    readonly items: readonly T[];
    readonly issues: readonly QueryIssue<T>[];
    onChanged(listener: (delta: QueryDelta<T>) => void): () => void;
    close(): void;
}

interface Condition<T> {
    matches(change: ModelChange): boolean;
    test(item: T): boolean;
}

interface Rule<T> extends Condition<T> {
    property(item: T): ModelProperty;
    code: string;
    message: string;
}

interface Definition<T extends object> {
    root: object;
    type: ModelConstructor<T>;
    registry: SnapshotRegistry;
    filter?: Condition<T>;
    rule?: Rule<T>;
}

function condition<T extends object, V>(property: PropertyDescriptor<T, V>, test: (value: V) => boolean): Condition<T> {
    return { matches: change => property.select(change) !== undefined, test: item => test(property.get(item)) };
}

/** A reusable definition. Predicates must be pure functions of their one declared dependency. */
export class ModelQuery<T extends object> {
    private constructor(private readonly definition: Definition<T>) {}

    static from<T extends object>(root: object, type: ModelConstructor<T>, registry: SnapshotRegistry): ModelQuery<T> {
        if (isReadOnlyView(root)) throw new TypeError("Observe the original model root.");
        return new ModelQuery({ root, type, registry });
    }

    where<V>(property: PropertyDescriptor<T, V>, test: (value: V) => boolean): ModelQuery<T> {
        if (this.definition.filter) throw new Error("The query already has a filter.");
        return new ModelQuery({ ...this.definition, filter: condition(property, test) });
    }

    /** Evaluate independently of filter membership, including candidates outside the result. */
    warnWhen<V>(property: PropertyDescriptor<T, V>, test: (value: V) => boolean,
                code: string, message: string): ModelQuery<T> {
        if (this.definition.rule) throw new Error("The query already has a warning rule.");
        if (!code.trim()) throw new TypeError("A warning needs a code.");
        const rule: Rule<T> = { ...condition(property, test), property: item => property.bind(item), code, message };
        return new ModelQuery({ ...this.definition, rule });
    }

    observe(): LiveQuery<T> {
        return new Observation(this.definition);
    }
}

interface Location {
    model: object;
    path: string;
    modelPath: string;
    attached: boolean;
}

function schema(registry: SnapshotRegistry, model: object): SnapshotType {
    return registry.typeForClass(Object.getPrototypeOf(model).constructor, "$");
}

function containment(kind: string): boolean {
    return kind === "containment" || kind === "containmentList" || kind === "containmentSet";
}

function pointer(name: string): string {
    return "/" + name.replaceAll("~", "~0").replaceAll("/", "~1");
}

// Follow the validator's logical names, including when a wire key has a different spelling.
function* locations(root: object, registry: SnapshotRegistry, attached: Set<unknown>): IterableIterator<Location> {
    const seen = new Set<object>();
    const stack: Location[] = [{ model: root, path: "", modelPath: "", attached: false }];
    while (stack.length) {
        const location = stack.pop()!;
        const { model } = location;
        if (seen.has(model)) continue;
        seen.add(model);
        location.attached ||= attached.has(model);
        yield location;
        const children: Location[] = [];
        for (const prop of schema(registry, model).properties) {
            if (!containment(prop.kind)) continue;
            const value = prop.get(model);
            if (value == null) continue;
            const name = prop.name ?? prop.wireName;
            const path = location.path + name, modelPath = location.modelPath + pointer(name);
            if (prop.kind === "containment") {
                children.push({ model: value as object, path: path + ".", modelPath, attached: location.attached });
            } else {
                let i = 0;
                for (const child of value as Iterable<object | null>) {
                    if (child != null) children.push({
                        model: child, path: path + "[" + i + "].", modelPath: modelPath + "/" + i, attached: location.attached,
                    });
                    i++;
                }
            }
        }
        for (let i = children.length - 1; i >= 0; i--) stack.push(children[i]);
    }
}

enum Dirty { None = 0, Filter = 1, Warning = 2, Both = 3 }

interface Row<T> {
    item: T;
    position: number;
    path: string;
    modelPath: string;
    included: boolean;
    issue?: QueryIssue<T>;
}

function evaluate<T extends object>(query: Definition<T>, item: T, position: number,
                                    path: string, modelPath: string, old: Row<T> | undefined, flags: Dirty): Row<T> {
    const included = flags & Dirty.Filter ? query.filter?.test(item) ?? true : old!.included;
    const rule = query.rule;
    let issue: QueryIssue<T> | undefined;
    if (rule && (flags & Dirty.Warning ? rule.test(item) : old?.issue)) {
        if (old?.issue && old.modelPath === modelPath) {
            issue = old.issue;
        } else {
            const property = rule.property(item);
            issue = Object.freeze({
                object: item, property, code: rule.code, modelCode: rule.code, message: rule.message,
                severity: "warning", path: path + property.name, modelPath: modelPath + pointer(property.name),
            });
        }
    }
    return { item, position, path, modelPath, included, issue };
}

class Changes<T> {
    added: Row<T>[] = [];
    removed: Row<T>[] = [];
    issuesChanged = false;

    compare(previous?: Row<T>, current?: Row<T>): void {
        if (!previous?.included && current?.included) this.added.push(current);
        if (previous?.included && !current?.included) this.removed.push(previous);
        this.issuesChanged ||= previous?.issue !== current?.issue;
    }

    snapshot(): QueryDelta<T> {
        const ordered = (rows: Row<T>[]) => Object.freeze(rows.sort((a, b) => a.position - b.position).map(r => r.item));
        return Object.freeze({ added: ordered(this.added), removed: ordered(this.removed), issuesChanged: this.issuesChanged });
    }
}

interface Subscription<T> { callback?: (delta: QueryDelta<T>) => void }

class Observation<T extends object> implements LiveQuery<T> {
    #query?: Definition<T>;
    #rows = new Map<object, Row<T>>();
    #count = 0;
    #items?: readonly T[];
    #issues?: readonly QueryIssue<T>[];
    #stop?: () => void;
    #listeners = new Set<Subscription<T>>();
    #notifications: { delta: QueryDelta<T>; listeners: Subscription<T>[] }[] = [];
    #publishing = false;
    #pending?: ModelChange[];

    constructor(query: Definition<T>) {
        const stream = modelTypeOf(query.root).immutable ? undefined : changesOf(query.root);
        if (stream?.isEditing || stream?.isInAtomicEdit) throw new Error("Start observing outside an edit.");
        this.#query = query;
        this.#rebuild(query, new Map(), new Set());
        if (!stream) return;
        const complete = stream.afterEdit(batch => this.#refresh(batch.changes));
        const immediate = stream.addListener(change => {
            if (!this.#query || stream.isEditing) return;
            if (this.#pending) {
                this.#pending.push(change);
            } else if (this.#structural(this.#query, change)) {
                // Initialization by a later insertion listener belongs to this attachment.
                this.#pending = [change];
                stream.whenObservationReady(() => {
                    const pending = this.#pending;
                    this.#pending = undefined;
                    if (pending) this.#refresh(pending);
                });
            } else {
                this.#refresh([change]);
            }
        });
        this.#stop = () => { immediate(); complete(); };
    }

    get count(): number { return this.#count; }
    get items(): readonly T[] {
        return this.#items ??= Object.freeze([...this.#rows.values()].filter(row => row.included).map(row => row.item));
    }
    get issues(): readonly QueryIssue<T>[] {
        return this.#issues ??= Object.freeze([...this.#rows.values()].flatMap(row => row.issue ? [row.issue] : []));
    }

    onChanged(callback: (delta: QueryDelta<T>) => void): () => void {
        if (!this.#query) throw new Error("Query is closed.");
        const listeners = this.#listeners;
        const entry: Subscription<T> = { callback };
        listeners.add(entry);
        return () => { entry.callback = undefined; listeners.delete(entry); };
    }

    #structural(query: Definition<T>, change: ModelChange): boolean {
        return schema(query.registry, change.source).properties.some(prop =>
            containment(prop.kind) && (prop.name ?? prop.wireName) === change.property);
    }

    #refresh(events: readonly ModelChange[]): void {
        const query = this.#query;
        if (!query) return;
        const dirty = new Map<object, Dirty>();
        let attachments: Set<unknown> | undefined;
        for (const change of events) {
            if (this.#structural(query, change)) {
                // A subtree may have been edited out of scope and reattached in the same edit.
                attachments ??= new Set();
                if (change.kind === "set") attachments.add(change.newValue);
                if (change.kind === "add" || change.kind === "replace") {
                    for (const child of change.values ?? []) attachments.add(child);
                }
            }
            if (!this.#rows.has(change.source)) continue;
            let flags = Dirty.None;
            if (query.filter?.matches(change)) flags |= Dirty.Filter;
            if (query.rule?.matches(change)) flags |= Dirty.Warning;
            if (flags) dirty.set(change.source, (dirty.get(change.source) ?? 0) | flags);
        }
        if (!attachments && !dirty.size) return;
        const changes = new Changes<T>();
        try {
            if (attachments) {
                this.#rebuild(query, dirty, attachments, changes);
                this.#items = this.#issues = undefined;
            } else {
                for (const [item, flags] of dirty) {
                    const old = this.#rows.get(item)!;
                    const next = evaluate(query, old.item, old.position, old.path, old.modelPath, old, flags);
                    this.#rows.set(item, next);
                    changes.compare(old, next);
                }
                this.#count += changes.added.length - changes.removed.length;
                if (changes.added.length || changes.removed.length) this.#items = undefined;
                if (changes.issuesChanged) this.#issues = undefined;
            }
        } catch (error) {
            this.close();
            throw error;
        }
        if (this.#listeners.size && (changes.issuesChanged || changes.added.length || changes.removed.length)) {
            this.#publish(changes.snapshot());
        }
    }

    #rebuild(query: Definition<T>, dirty: Map<object, Dirty>, attached: Set<unknown>, changes?: Changes<T>): void {
        const rows = new Map<object, Row<T>>();
        let count = 0;
        for (const location of locations(query.root, query.registry, attached)) {
            if (!isInstance(location.model, query.type)) continue;
            const item = location.model as T;
            const old = this.#rows.get(item);
            const flags = !old || location.attached ? Dirty.Both : dirty.get(item) ?? Dirty.None;
            const next = evaluate(query, item, rows.size, location.path, location.modelPath, old, flags);
            rows.set(item, next);
            if (next.included) count++;
            changes?.compare(old, next);
        }
        if (changes) for (const [item, old] of this.#rows) if (!rows.has(item)) changes.compare(old);
        this.#rows = rows;
        this.#count = count;
    }

    #publish(delta: QueryDelta<T>): void {
        // A callback can synchronously issue another edit. Snapshot its recipients before returning.
        this.#notifications.push({ delta, listeners: [...this.#listeners] });
        if (this.#publishing) return;
        this.#publishing = true;
        const errors: unknown[] = [];
        try {
            while (this.#notifications.length) {
                const next = this.#notifications.shift()!;
                for (const entry of next.listeners) {
                    try { entry.callback?.(next.delta); } catch (error) { errors.push(error); }
                }
            }
        } finally {
            this.#publishing = false;
        }
        if (errors.length === 1) throw errors[0];
        if (errors.length) throw new AggregateError(errors, "Query callbacks failed.");
    }

    close(): void {
        this.#stop?.();
        this.#stop = this.#query = this.#pending = undefined;
        this.#rows.clear();
        this.#count = 0;
        this.#items = this.#issues = undefined;
        this.#notifications.length = 0;
        for (const entry of this.#listeners) entry.callback = undefined;
        this.#listeners.clear();
    }
}
