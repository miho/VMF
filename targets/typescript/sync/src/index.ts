/**
 * Preview API for local model synchronization and journal sessions.
 * Pin the matching VMF runtime. APIs and saved session formats may change.
 * @packageDocumentation
 */
import {
    changesOf, containmentLinkOf, WritableProperty,
    type ContainmentList, type ModelChange, type PropertyDescriptor,
} from "@mihosoft/vmf-runtime";

export { JournalSession, type ClientStore, type JournalCheckpoint, type JournalClientState } from "./session.js";

export type Direction = "left-to-right" | "right-to-left";
export type Propagation = Direction | "both";
export type Deletion = "reject" | "propagate";
type Mode = Propagation | "check";
type Side = 0 | 1;
type Pair<T> = [T, T];

export interface SyncIssue {
    readonly code: string;
    readonly rule: string;
    readonly key: string | null;
    readonly properties: readonly string[];
    readonly objects: readonly object[];
}

export interface SyncResult {
    readonly ok: boolean;
    readonly issues: readonly SyncIssue[];
    readonly writes: number;
    readonly examined: number;
}

export interface Link<T> {
    readonly source: T | null;
    readonly target: T | null;
    readonly connection: object;
}

export interface Editor<T extends object> {
    readonly root: object;
    readonly items: ContainmentList<any, T>;
    readonly key: PropertyDescriptor<T, string | null>;
    readonly create: (key: string) => T;
}

export interface Connections<T> {
    readonly read: () => Iterable<Link<T>>;
    /** A null target requests removal. */
    readonly write: (source: T, target: T | null) => void;
}

// Rules keep their type parameters at registration. A plan operates on heterogeneous fields by index.
interface Field {
    readonly props: Pair<WritableProperty<any, any>>;
    readonly forward: (value: any) => unknown;
    readonly reverse?: (value: any) => unknown;
}

interface Rules {
    editors: Pair<Editor<any>>;
    keys: Pair<string>;
    fields: Map<string, Field>;
    links: Map<string, Pair<Connections<any>>>;
}

interface Row {
    key: string;
    items: Pair<object | null>;
    values: Map<string, Pair<unknown>>;
    edges: Map<string, Pair<object | null>>;
}

type Rows = Map<string, Row>;
type Dirty = Map<string, Set<string>>;

function issue(code: string, rule: string, key: string | null, properties: string[],
               ...objects: (object | null)[]): SyncIssue {
    return { code, rule, key, properties, objects: objects.filter(o => o != null) };
}

function destination(direction: Direction): Side {
    if (direction === "left-to-right") return 1;
    if (direction === "right-to-left") return 0;
    throw new TypeError("Invalid direction");
}

const sides = [0, 1] as const;
const blank = (s: string | null): boolean => typeof s !== "string" || /^\p{White_Space}*$/u.test(s);
const identity = (value: unknown) => value;
const same = (a: unknown, b: unknown): boolean => a === b || (Number.isNaN(a) && Number.isNaN(b));
const samePair = (a: Pair<unknown>, b: Pair<unknown>): boolean => same(a[0], b[0]) && same(a[1], b[1]);

function readField(row: Row, field: Field): Pair<unknown> {
    const read = (i: Side) => row.items[i] === null ? null : field.props[i].get(row.items[i]);
    return [read(0), read(1)];
}

/** Single-writer synchronization of independent models. Conversions must be pure. */
export class SyncMapping<L extends object, R extends object> {
    readonly #rules: Rules;

    constructor(left: Editor<L>, right: Editor<R>) {
        if (left.root === right.root || Object.is(left.items, right.items)) {
            throw new TypeError("Independent roots and item lists required");
        }
        this.#rules = { editors: [{ ...left }, { ...right }], keys: [left.key.name, right.key.name],
            fields: new Map(), links: new Map() };
    }

    #requireName(name: string): void {
        if (blank(name) || name === "items" || this.#rules.fields.has(name) || this.#rules.links.has(name)) {
            throw new TypeError("Invalid or duplicate rule name " + name);
        }
    }

    /** No conversion means identity. Supplying only forward defines a one-way field. */
    field<T>(name: string, left: WritableProperty<L, T>, right: WritableProperty<R, NoInfer<T>>): this;
    field<A, B>(name: string, left: WritableProperty<L, A>, right: WritableProperty<R, B>,
                forward: (value: A) => B, reverse?: (value: B) => A): this;
    field(name: string, left: WritableProperty<L, any>, right: WritableProperty<R, any>,
          forward?: (value: any) => unknown, reverse?: (value: any) => unknown): this {
        this.#requireName(name);
        const props: Field["props"] = [left, right];
        for (const i of sides) {
            const prop = props[i];
            if (!(prop instanceof WritableProperty) || prop.kind !== "scalar") {
                throw new TypeError("Expected writable scalar properties");
            }
            if (prop.name === this.#rules.keys[i]
                || [...this.#rules.fields.values()].some(f => f.props[i].name === prop.name)) {
                throw new TypeError("Mapped fields must be independent of keys and other fields");
            }
        }
        if (!forward && reverse) throw new TypeError("Expected a forward conversion");
        this.#rules.fields.set(name, { props, forward: forward ?? identity, reverse: forward ? reverse : identity });
        return this;
    }

    links(name: string, left: Connections<L>, right: Connections<R>): this {
        this.#requireName(name);
        this.#rules.links.set(name, [{ ...left }, { ...right }]);
        return this;
    }

    check(): SyncResult {
        return new Update(this.#rules, "check", "reject").apply();
    }

    transform(direction: Direction): SyncResult {
        const target = this.#rules.editors[destination(direction)];
        if (target.items.count) {
            return { ok: false, writes: 0, examined: 0,
                issues: [issue("nonempty-target", "items", null, this.#rules.keys, target.root)] };
        }
        return this.reconcile(direction, "reject");
    }

    reconcile(direction: Direction, deletion: Deletion): SyncResult {
        destination(direction);
        return new Update(this.#rules, direction, deletion).apply();
    }

    open(propagation: Propagation, deletion: Deletion): SyncSession {
        if (propagation !== "both") destination(propagation);
        const rules = { ...this.#rules, fields: new Map(this.#rules.fields), links: new Map(this.#rules.links) };
        const initial = new Update(rules, "check", deletion);
        if (initial.issues.length) throw new Error("Reconcile the models before opening a session");
        return new Session(rules, propagation, deletion, initial.rows);
    }
}

/** Build the entire proposed agreement before invoking a factory, setter or connection writer. */
class Update {
    rows: Rows = new Map();
    readonly issues: SyncIssue[] = [];
    readonly #create: (() => void)[] = [];
    readonly #assign: (() => boolean)[] = [];
    readonly #connect: (() => void)[] = [];
    readonly #remove = new Set<object>();
    readonly #examined: number;

    constructor(private rules: Rules, private mode: Mode, private deletion: Deletion,
                previous?: Rows, private dirty?: Dirty) {
        if (deletion !== "reject" && deletion !== "propagate") throw new TypeError("Invalid deletion policy");
        if (dirty) {
            for (const [key, names] of dirty) {
                const old = previous!.get(key)!;
                const row = { ...old, values: new Map(old.values) };
                for (const name of names) row.values.set(name, readField(row, rules.fields.get(name)!));
                this.rows.set(key, row);
            }
        } else {
            this.#read();
        }
        this.#examined = this.rows.size;
        if (this.issues.length) return;
        for (const [key, row] of this.rows) {
            const old = previous?.get(key);
            if (!row.items[0] || !row.items[1]) {
                if (!this.#membership(row, old, row.items[0] ? 1 : 0)) continue;
            }
            for (const name of dirty?.get(key) ?? row.values.keys()) this.#resolve(row, old, name);
        }
        // A newly drawn incoming link can conflict with deletion of its target.
        if (!dirty && !this.issues.length) {
            for (const row of this.rows.values()) {
                for (const [name, edges] of row.edges) {
                    const target = row.values.get(name)![0] as string | null;
                    if (target !== null && !this.rows.has(target)) {
                        this.issues.push(issue("conflict", name, row.key, [name], ...row.items, ...edges));
                    }
                }
            }
        }
    }

    #read(): void {
        const ids: Pair<Map<object, string>> = [new Map(), new Map()];
        for (const i of sides) {
            const side = this.rules.editors[i];
            for (const item of side.items) {
                const key = item == null ? null : side.key.get(item);
                if (key === null || blank(key)) {
                    this.issues.push(issue("invalid-key", "items", null, this.rules.keys, item ?? side.root));
                    continue;
                }
                let row = this.rows.get(key);
                if (!row) {
                    row = { key, items: [null, null], values: new Map(), edges: new Map() };
                    this.rows.set(key, row);
                }
                if (row.items[i]) {
                    this.issues.push(issue("duplicate-key", "items", key, this.rules.keys, row.items[i], item));
                    continue;
                }
                ids[i].set(item, key);
                row.items[i] = item;
            }
        }
        if (this.issues.length) return;
        for (const row of this.rows.values()) {
            for (const [name, rule] of this.rules.fields) row.values.set(name, readField(row, rule));
            for (const name of this.rules.links.keys()) {
                row.values.set(name, [null, null]);
                row.edges.set(name, [null, null]);
            }
        }
        for (const [name, links] of this.rules.links) {
            for (const i of sides) {
                for (const { source, target, connection } of links[i].read()) {
                    const from = ids[i].get(source);
                    const to = ids[i].get(target);
                    if (from === undefined || to === undefined) {
                        this.issues.push(issue("dangling-link", name, source && this.rules.editors[i].key.get(source),
                            [name], source, target, connection));
                        continue;
                    }
                    const row = this.rows.get(from)!;
                    const edges = row.edges.get(name)!;
                    if (row.values.get(name)![i] !== null) {
                        this.issues.push(issue("ambiguous-link", name, from, [name], ...row.items, edges[i], connection));
                    } else {
                        row.values.get(name)![i] = to;
                        edges[i] = connection;
                    }
                }
            }
        }
    }

    #membership(row: Row, old: Row | undefined, missing: Side): boolean {
        const { key, items } = row;
        const { keys, editors } = this.rules;
        if (this.mode === "check") {
            this.issues.push(issue("missing-item", "items", key, keys, ...items));
            return false;
        }
        const remove = this.mode === "both" ? !!old : missing !== destination(this.mode);
        if (!remove) {
            const side = editors[missing];
            this.#create.push(() => {
                const item = side.create(key);
                if (!item || side.key.get(item) !== key || containmentLinkOf(item).owner) {
                    throw new Error("Expected a new unattached item with key " + key);
                }
                items[missing] = item;
                side.items.add(item);
            });
            return true;
        }
        const i = missing === 0 ? 1 : 0;
        if (this.mode === "both" && old
            && [...row.values].some(([name, v]) => !same(v[i], old.values.get(name)![i]))) {
            this.issues.push(issue("conflict", "items", key, keys, ...old.items, ...items));
        } else if (this.deletion === "reject") {
            this.issues.push(issue("deletion-rejected", "items", key, keys, ...items));
        } else {
            for (const [name, links] of this.rules.links) {
                if (row.values.get(name)![i] !== null) this.#connect.push(() => links[i].write(items[i], null));
            }
            this.#remove.add(items[i]!);
            this.rows.delete(key);
        }
        return false;
    }

    #resolve(row: Row, old: Row | undefined, name: string): void {
        const prop = this.rules.fields.get(name);
        const [left, right] = row.values.get(name)!;
        const projected = prop && row.items[0] ? prop.forward(left) : left;
        if (same(projected, right) && (!prop || row.items.every(Boolean))) return;

        const report = (code: string) => {
            this.issues.push(issue(code, name, row.key, prop ? prop.props.map(p => p.name) : [name],
                ...row.items, ...row.edges.get(name) ?? []));
        };
        let dest: Side;
        if (!row.items[0]) dest = 0;
        else if (!row.items[1]) dest = 1;
        else if (this.mode === "check") return report(prop ? "field-difference" : "link-difference");
        else if (this.mode === "both") {
            const before = old?.values.get(name);
            const leftChanged = !before || !same(before[0], left);
            const rightChanged = !before || !same(before[1], right);
            if (leftChanged === rightChanged) return report("conflict");
            dest = leftChanged ? 1 : 0;
        } else dest = destination(this.mode);

        let value = dest ? projected : right;
        if (prop) {
            if (!dest) {
                if (!prop.reverse) return report("one-way");
                value = prop.reverse(right);
                if (!same(prop.forward(value), right)) return report("invalid-reverse");
            }
            this.#assign.push(() => {
                const receiver = row.items[dest];
                const property = prop.props[dest];
                if (same(property.get(receiver), value)) return false;
                property.set(receiver, value);
                return true;
            });
        } else {
            if (value === null && this.deletion === "reject") return report("deletion-rejected");
            const rule = this.rules.links.get(name)![dest];
            this.#connect.push(() => rule.write(row.items[dest],
                value === null ? null : this.rows.get(value as string)!.items[dest]));
        }
        row.values.set(name, dest ? [left, value] : [value, right]);
    }

    apply(): SyncResult {
        const examined = this.#examined;
        if (this.issues.length) return { ok: false, writes: 0, examined, issues: this.issues };
        let writes = 0;
        for (const create of this.#create) { create(); writes++; }
        for (const assign of this.#assign) if (assign()) writes++;
        for (const connect of this.#connect) { connect(); writes++; }
        if (this.#remove.size) {
            for (const { items } of this.rules.editors) {
                for (let i = items.count - 1; i >= 0; i--) {
                    if (this.#remove.has(items.at(i))) { items.removeAt(i); writes++; }
                }
            }
        }
        if (writes && !this.dirty) this.rows = this.verify(this.rows);
        return { ok: true, writes, examined, issues: [] };
    }

    verify(expected: Rows): Rows {
        const actual = new Update(this.rules, "check", "reject");
        if (actual.issues.length || expected.size !== actual.rows.size) throw unexpectedChange();
        for (const [key, row] of expected) {
            const observed = actual.rows.get(key);
            if (!observed || !samePair(row.items, observed.items)) throw unexpectedChange();
            for (const [name, pair] of row.values) {
                if (!samePair(pair, observed.values.get(name)!)) throw unexpectedChange();
            }
        }
        return actual.rows;
    }
}

function unexpectedChange(): Error {
    return new Error("Unexpected model changes during synchronization");
}

export interface SyncSession {
    /** Reported conflicts leave edits pending for repair. Thrown errors end the session. */
    flush(): SyncResult;
    close(): void;
}

class Session implements SyncSession {
    readonly #owners = new Map<object, [string, Side]>();
    readonly #dirty: Dirty = new Map();
    readonly #stop: (() => void)[] = [];
    #structural = false;
    #flushing = false;
    #rules?: Rules;

    constructor(rules: Rules, private mode: Propagation, private deletion: Deletion, private agreement: Rows) {
        this.#rules = rules;
        this.#index();
        try {
            for (const { root } of rules.editors) {
                this.#stop.push(changesOf(root).addListener(event => this.#changed(event), "recursive"));
            }
        } catch (error) {
            this.close();
            throw error;
        }
    }

    #index(): void {
        this.#owners.clear();
        for (const [key, row] of this.agreement) {
            for (const i of sides) this.#owners.set(row.items[i]!, [key, i]);
        }
    }

    #changed(event: ModelChange): void {
        if (this.#structural || !this.#rules) return;
        const owner = this.#owners.get(event.source);
        if (owner) {
            const [key, i] = owner;
            for (const [name, field] of this.#rules.fields) {
                if (!field.props[i].select(event)) continue;
                if (!this.#dirty.has(key)) this.#dirty.set(key, new Set());
                this.#dirty.get(key)!.add(name);
                return;
            }
        }
        this.#structural = true;
    }

    flush(): SyncResult {
        const rules = this.#rules;
        if (!rules || this.#flushing) throw new Error("Session is closed or already flushing");
        if (!this.#structural && !this.#dirty.size) return { ok: true, issues: [], writes: 0, examined: 0 };
        this.#flushing = true;
        try {
            const full = this.#structural;
            const update = new Update(rules, this.mode, this.deletion, this.agreement, full ? undefined : this.#dirty);
            const result = update.apply();
            if (!result.ok) return result;
            if (full) {
                this.agreement = update.rows;
                this.#index();
            } else {
                for (const [key, row] of update.rows) this.agreement.set(key, row);
                // Keep observing during application. A listener can change an unrelated field or restructure the graph.
                if (this.#structural) {
                    this.agreement = update.verify(this.agreement);
                    this.#index();
                } else {
                    for (const [key, names] of this.#dirty) {
                        const row = this.agreement.get(key)!;
                        for (const name of names) {
                            if (!samePair(readField(row, rules.fields.get(name)!), row.values.get(name)!)) {
                                throw unexpectedChange();
                            }
                        }
                    }
                }
            }
            this.#dirty.clear();
            this.#structural = false;
            return result;
        } catch (error) {
            this.close();
            throw error;
        } finally {
            this.#flushing = false;
        }
    }

    close(): void {
        for (const stop of this.#stop.splice(0)) stop();
        this.#dirty.clear();
        this.#owners.clear();
        this.agreement.clear();
        this.#rules = undefined;
    }
}
