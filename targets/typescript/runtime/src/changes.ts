import { ReplayPlan, type ReplayInfo } from "./replay.js";

/**
 * The kind of a property change: a single value was set, or elements of a list or set, or entries of a map, were
 * added, removed or replaced.
 */
export type ChangeKind = "set" | "add" | "remove" | "replace";

/** A change of one property of one model object. */
export interface ModelChange {
    /** True for notifications caused by native undo or redo, including inverse links. */
    readonly isReplay?: boolean;
    readonly source: object;
    readonly property: string;
    readonly kind: ChangeKind;
    /** The previous value of a "set" change. */
    readonly oldValue?: unknown;
    /** The new value of a "set" change. */
    readonly newValue?: unknown;
    /** The added elements of an "add" or "replace" change, or the removed elements of a "remove" change. */
    readonly values?: readonly unknown[];
    /** The elements a "replace" change replaced. */
    readonly replaced?: readonly unknown[];
    /** The positions of the elements in an ordered list. */
    readonly indices?: readonly number[];
    /** The keys of the entries of a map change, one for each value. */
    readonly keys?: readonly unknown[];
}

export type ModelChangeListener = (change: ModelChange) => void;

/** A completed synchronous scope. A failed action still leaves its applied changes in the model. */
export interface EditBatch {
    readonly changes: readonly ModelChange[];
    /** Also distinguishes a thrown undefined from a successful action. */
    readonly failed: boolean;
    readonly failure: unknown;
}

interface Completion {
    readonly listener: (batch: EditBatch) => void;
}

interface EditEntry {
    readonly order: number;
    readonly change: ModelChange;
}

/** "local" observes one object; "recursive" also observes everything the object contains at the time of a change. */
export type ListenerScope = "local" | "recursive";

interface Effect {
    readonly group?: object;
    readonly journalOpposite?: boolean;
    /** One mutator and its automatic side effects stay together when a step spans several roots. */
    readonly mutation: object;
    readonly info?: ReplayInfo;
    readonly change: ModelChange;
    readonly undo: () => void;
    readonly redo: () => void;
}

type Session = UndoHistory | ChangeRecorder;

// Each occurrence has its own recipients. A saved mutation can replay under different parents.
interface Capture {
    readonly first: number;
    readonly sessions: Set<Session>;
}

/** @internal The state changes of an edit in progress, in the order they were applied. */
export interface Frame {
    group?: object;
    pendingRules?: [Rule, ModelChange][];
    ruleFailure?: { error: unknown };
    journalOpposite?: boolean;
    readonly origin: object;
    readonly effects: Effect[];
    mutation?: object;
    captures?: Capture[];
    /** Delivery only. Never retain the former parents in the undo stack. */
    paths?: object[][];
}

type AtomicFrame = Frame & { readonly captures: Capture[]; rollback?: Map<JournalSink, () => void> };

/** @internal Freeze creation records at the write, before a later edit or observer can change them. */
interface JournalSink {
    capture(change: ModelChange): void;
    savepoint(): () => void;
}

interface Rule {
    run: ModelChangeListener;
    running: boolean;
}

interface Registration {
    readonly listener: ModelChangeListener;
    readonly recursive: boolean;
}

interface WatchCounts {
    managed: number;
    journals: number;
    listeners: number;
    recording: number;
    registered: boolean;
    collected: boolean;
}

/** @internal The listeners and the recording of one model object. Every {@link ModelChanges} of the object uses them. */
export interface Watch {
    rules?: Map<string, Rule>;
    journal?: JournalSink;
    undoHistory?: UndoHistory;
    captures?: Set<ChangeRecorder>;
    listeners: readonly Registration[];
    completions: readonly Completion[];
    /** Undefined outside delivery, null until a listener defers work. */
    ready?: (() => void)[] | null;
    /** Undefined outside a scope, null inside one without subscribers at entry. */
    pending?: EditEntry[] | null;
    /** A primitive throw cannot key a WeakMap. Keep its secondary failures until the next scope. */
    primitiveFailure?: { first: unknown; later: unknown[] };
    recorder: ModelChanges | undefined;
    handle: ModelChanges | undefined;
    /** @internal Tracks this object's share of `listening`/`recording` so GC can release it without unsubscribing. */
    readonly counts: WatchCounts;
}

/** @internal What the change machinery keeps on, and reads from, the containment link of a model object. */
export interface WatchedLink {
    /** The object that contains the model object. */
    readonly owner: object | undefined;
    __vmfWatch: Watch | undefined;
}

let active: AtomicFrame | undefined;
// Keep the root guarded through deferred delivery, after the rollback frame has closed.
let atomicRoot: object | undefined;
let queryDepth = 0;
let maintenance: { frame: Frame; owner: object } | undefined;
let created: Set<object> | undefined;

/** @internal A rule may prepare a new child before it joins the tree. */
export function __vmfCreated(link: object): void {
    if (maintenance) (created ??= new Set()).add(link);
}

/** @internal Protect lazy binding and execution, including nested queries. */
export function delegatedQuery<B extends object, T>(resolve: () => B, name: keyof B, invoke: (binding: B) => T): T {
    queryDepth++;
    try {
        const binding = resolve();
        const method = binding[name];
        if (typeof method !== "function" || method.constructor?.name === "AsyncFunction")
            throw new TypeError("Delegated queries must be synchronous.");
        return runSynchronous(() => invoke(binding));
    } finally { queryDepth--; }
}

/** @internal */
export function __vmfRequireAtomicIdle(): void {
    if (maintenance) throw new Error("Cannot change a binding or recording session during maintenance.");
    if (queryDepth) throw new Error("Cannot change a binding or recording session from a query.");
    if (atomicRoot) throw new Error("Cannot change a recording session during an atomic edit.");
}
let replaying = false;
// Defined only during observed scopes. Overlapping roots use the same delivery order.
let deliveryOrder: number | undefined;
const suppressed = new WeakMap<object, unknown[]>();
/** The number of listeners and of recordings. While both are zero, nobody can observe a change. */
let listening = 0;
let recording = 0;
let journals = 0;
let linkOf: (model: object) => WatchedLink | undefined = () => undefined;
/** Listeners and recordings of objects that have no containment link. Generated model objects have one. */
const unlinked = new WeakMap<object, Watch>();
/** Releases an observed or recording object's share of the global counters if it is collected without unsubscribing. */
const watchFinalizer = typeof FinalizationRegistry === "function"
    ? new FinalizationRegistry<WatchCounts>(counts => {
        if (!counts.collected) {
            counts.collected = true;
            counts.registered = false;
            listening -= counts.listeners;
            recording -= counts.recording;
            managed -= counts.managed;
            journals -= counts.journals;
            counts.journals = 0;
            counts.managed = 0;
            counts.listeners = 0;
            counts.recording = 0;
        }
    })
    : undefined;

function trackWatch(model: object, counts: WatchCounts): void {
    if (watchFinalizer !== undefined && !counts.registered && !counts.collected) {
        // Register once on first use. Only the numeric counters and flags survive an abandoned
        // model. Explicit stop/unsubscribe already subtract their shares, even when reused.
        counts.registered = true;
        watchFinalizer.register(model, counts);
    }
}

/** @internal Lets the containment code tell the change machinery where a model object keeps its containment link. */
export function __vmfUseContainers(lookup: (model: object) => WatchedLink | undefined): void {
    linkOf = lookup;
}

// Reject declared async functions before calling them. Also check for returned promises.
function runSynchronous<T>(body: () => T): T {
    if (body.constructor?.name === "AsyncFunction") throw new TypeError("Model edits must be synchronous.");
    const result = body();
    if (result != null && typeof (result as { then?: unknown }).then === "function") {
        throw new TypeError("Model edits must be synchronous.");
    }
    return result;
}

/** @internal True while an atomic edit defers notifications and may roll back silently. */
export function __vmfInAtomicEdit(): boolean {
    return active !== undefined;
}

/** @internal The editor boundary covers both ends and any displaced partner. */
export function __vmfRequireEndpoints(...ends: (object | null)[]): void {
    const root = maintenance?.owner ?? atomicRoot;
    if (!root) return;
    for (const endpoint of ends) {
        if (endpoint === null) continue;
        let node: object | undefined = endpoint;
        while (node && node !== root) node = linkOf(node)?.owner;
        if (!node || (endpoint as { __vmfAtomicEdits?: boolean }).__vmfAtomicEdits !== true)
            throw new Error("All reciprocal endpoints must be contained in the atomic root.");
    }
}

/**
 * @internal Opens the record of a change that a property or collection is about to apply, as an edit of its own
 * unless an edit is open. Without an open edit and without anybody who may observe the change (`watched`) there is
 * no record: the caller changes the state and registers nothing. That is why a property or collection checks
 * everything before it changes anything: a change without a record cannot be taken back.
 */
export function __vmfBegin(origin: object, watched: boolean): Frame | undefined {
    __vmfRequireEditable(origin);
    const frame = active ?? maintenance?.frame;
    if (frame) {
        frame.mutation = undefined;
        if (managed) {
            const sessions = new Set<Session>();
            collectSessions(sessions, origin);
            frame.captures!.push({ first: frame.effects.length, sessions });
        }
        return frame;
    }
    return watched ? { origin, effects: [] } : undefined;
}

function parents(source: object): object[] {
    const path: object[] = [];
    for (let p = linkOf(source)?.owner; p; p = linkOf(p)?.owner) path.push(p);
    return path;
}

/** @internal Completes what {@link __vmfBegin} opened: an edit of its own is recorded and reported to listeners. */
export function __vmfEnd(frame: Frame | undefined): void {
    if (frame === undefined) return;
    if (frame.pendingRules) {
        const pending = frame.pendingRules;
        frame.pendingRules = undefined;
        const previous = maintenance;
        // An ordinary source only needs per-write routing once a rule adds more writes.
        if (!previous && frame !== active) {
            if (managed) {
                const sessions = new Set<Session>();
                collectSessions(sessions, frame.origin);
                for (const e of frame.effects) if (!e.info?.inverse) collectSessions(sessions, e.change.source);
                frame.captures = [{ first: 0, sessions }];
            }
            frame.paths = frame.effects.map(e => parents(e.change.source));
        }
        try {
            for (const [rule, change] of pending) {
                if (rule.running) throw new Error("Cyclic maintenance of " + change.property);
                maintenance = { frame, owner: change.source };
                rule.running = true;
                try { runSynchronous(() => rule.run(snapshotChange(change))); }
                finally { rule.running = false; }
            }
        } catch (error) {
            frame.ruleFailure ??= { error };
            throw error;
        } finally {
            maintenance = previous;
            if (!previous) {
                created = undefined;
                frame.group = undefined;
            }
            // Keep applied writes and publish them even on an ordinary failure (U4).
            if (!previous && frame !== active) complete(frame);
        }
    } else if (frame !== active && !maintenance) complete(frame);
}

/** @internal Registers a state change that was just applied, with the way back and the way forward again. */
export function __vmfEffect(frame: Frame, change: ModelChange, undo: () => void, redo: () => void, info?: ReplayInfo): void {
    if (managed && frame.captures?.length && !info?.inverse) collectSessions(frame.captures.at(-1)!.sessions, change.source);
    const rule = listening && watchAt(change.source, linkOf(change.source))?.rules?.get(change.property);
    if (rule) {
        if (!frame.group) {
            frame.group = {};
            // A transfer can release the child before reaching its maintained
            // destination. Include only earlier effects of this same write.
            for (let i = frame.effects.length - 1; i >= 0 && frame.effects[i].mutation === frame.mutation; i--) {
                frame.effects[i] = { ...frame.effects[i], group: frame.group };
            }
        }
        (frame.pendingRules ??= []).push([rule, change]);
    }
    frame.effects.push({ group: frame.group, journalOpposite: frame.journalOpposite, mutation: frame.mutation ??= {},
        change: { ...change, isReplay: false }, undo, redo, info });
    if ((atomicRoot || maintenance) && listening) {
        // A later write can move the source. Route this change through the parents
        // it had at the write, while letting callbacks read the committed model.
        (frame.paths ??= []).push(parents(change.source));
    }
    if (journals && !info?.inverse && !frame.journalOpposite) captureJournal(change);
}

/** @internal Rejects a change outside of an edit while an edit is undone or redone. */
export function __vmfRequireEditable(origin?: object): void {
    if (origin && (atomicRoot || maintenance) && (origin as { __vmfAtomicEdits?: boolean }).__vmfAtomicEdits !== true)
        throw new Error("Unsupported model declaration in atomic edit.");
    if (origin && maintenance) {
        let node: object | undefined = origin;
        while (node && node !== maintenance.owner) node = linkOf(node)?.owner;
        if (!node && !created?.has(linkOf(origin)!)) throw new Error("Maintenance may only write the local subtree.");
    }
    if (queryDepth) throw new Error("Cannot write from a delegated query.");
    if (atomicRoot && !active) throw new Error("Cannot write during atomic delivery.");
    if (replaying && active === undefined) {
        throw new Error("A model cannot be edited while an edit is undone or redone.");
    }
}

/**
 * @internal True if somebody may observe a change of the object: an edit is open, or the object or one of its
 * containers has a listener or records.
 */
export function __vmfWatched(model: object): boolean {
    if (active !== undefined) {
        return true;
    }
    if (listening === 0 && recording === 0 && managed === 0 && journals === 0) {
        return false;
    }
    for (let current: object | undefined = model; current !== undefined;) {
        const link = linkOf(current);
        const watch = watchAt(current, link);
        if (watch !== undefined && (watch.rules?.size || watch.listeners.length > 0 || watch.recorder !== undefined || watch.undoHistory || watch.captures?.size || watch.journal || watch.pending != null)) {
            return true;
        }
        current = link?.owner;
    }
    return false;
}

/** @internal True if somebody may observe a change of any object: an edit is open, or there are listeners or recordings. */
export function __vmfWatching(): boolean {
    return active !== undefined || listening > 0 || recording > 0 || managed > 0 || journals > 0;
}

/** Result of a checked operation. Observer exceptions still propagate to the caller. */
export type UndoResult = "applied" | "empty" | "stale";

let managed = 0;
let deliveries = 0;
const touched = new Set<UndoHistory>();
// Only the delivery loop can feed a session or finalize its pending step.
const append = Symbol("append");
const finish = Symbol("finish");

function mutableStream(root: object): ModelChanges {
    const stream = (root as { vmfChanges?: unknown }).vmfChanges;
    if (stream !== undefined && !(stream instanceof ModelChanges)) throw new TypeError("Expected a mutable root.");
    return changesOf(root);
}

function attach(root: object, watch: Watch): void {
    managed++;
    watch.counts.managed++;
    trackWatch(root, watch.counts);
}

function detach(watch: Watch): void {
    if (!watch.counts.collected) {
        watch.counts.managed--;
        managed--;
    }
}

/** @internal An independent journal owns only its own frame boundaries. */
export function __vmfJournal(root: object, sink: JournalSink): () => void {
    __vmfJournalBoundary();
    mutableStream(root);
    const watch = watchOf(root);
    if (watch.journal) throw new Error("A journal is already open for this root.");
    watch.journal = sink;
    journals++;
    watch.counts.journals++;
    trackWatch(root, watch.counts);
    return () => {
        if (watch.journal !== sink) return;
        watch.journal = undefined;
        if (!watch.counts.collected) {
            journals--;
            watch.counts.journals--;
        }
    };
}

/** @internal Publication is safe after the entire mutation has been delivered. */
export function __vmfJournalBoundary(): void {
    if (active || replaying || deliveries || queryDepth || maintenance) throw new Error("Wait for the edit or notification to complete.");
}

function captureJournal(change: ModelChange): void {
    for (let current: object | undefined = change.source; current;) {
        const link = linkOf(current);
        const sink = watchAt(current, link)?.journal;
        if (sink) {
            if (active) {
                const undo = active.rollback ??= new Map();
                if (!undo.has(sink)) undo.set(sink, sink.savepoint());
            }
            sink.capture(change);
        }
        current = link?.owner;
    }
}

// A maintained source is one recorder item. Replay and notification retain all its effects.
function recordedChanges(effects: readonly Effect[]): ModelChange[] {
    const result: ModelChange[] = [];
    for (let i = 0; i < effects.length; i++) {
        const effect = effects[i];
        if (!effect.group || effect.group !== effects[i - 1]?.group) result.push(effect.change);
    }
    return result;
}

/** Record native changes for custom tooling. A published ModelEdit survives clear and close. */
export class ChangeRecorder {
    readonly #effects: Effect[] = [];
    readonly #transactions: ModelEdit[] = [];
    #start = 0;

    private constructor(private stream: ModelChanges | undefined) {}

    static open(root: object): ChangeRecorder {
        __vmfRequireAtomicIdle();
        const recorder = new ChangeRecorder(mutableStream(root));
        const watch = watchOf(root);
        (watch.captures ??= new Set()).add(recorder);
        attach(root, watch);
        return recorder;
    }

    /** Return a detached transaction, including an empty one for a no-op. */
    static capture(root: object, body: () => void): ModelEdit {
        if (active) throw new Error("Open the capture outside the atomic edit.");
        const recorder = ChangeRecorder.open(root);
        try {
            body();
            return recorder.publishTransaction();
        } finally {
            recorder.close();
        }
    }

    get changes(): readonly ModelChange[] { return recordedChanges(this.#effects); }
    get transactions(): readonly ModelEdit[] { return this.#transactions.slice(); }

    publishTransaction(): ModelEdit {
        __vmfRequireAtomicIdle();
        if (!this.stream) throw new Error("Recorder is closed.");
        const transaction = new ModelEdit(this.stream.model, this.#effects.slice(this.#start));
        if (this.#start < this.#effects.length) this.#transactions.push(transaction);
        this.#start = this.#effects.length;
        return transaction;
    }

    clear(): void {
        __vmfRequireAtomicIdle();
        this.#start = this.#effects.length = this.#transactions.length = 0;
    }

    close(): void {
        if (!this.stream) return;
        __vmfRequireAtomicIdle();
        const watch = watchOf(this.stream.model);
        watch.captures?.delete(this);
        if (!watch.captures?.size) watch.captures = undefined;
        detach(watch);
        this.stream = undefined;
        this.clear();
    }

    /** @internal Receives one complete mutation from the same feed as UndoHistory. */
    [append](effects: readonly Effect[], first: number, end: number): void {
        if (!this.stream) return;
        for (let i = first; i < end; i++) this.#effects.push(effects[i]);
    }
}

/** Optional, root-local live undo stack. Manual recording and its history are independent. */
export class UndoHistory {
    readonly #done: Effect[][] = [];
    readonly #undone: Effect[][] = [];
    #pending: Effect[] = [];
    #moving = false;

    private constructor(private stream: ModelChanges | undefined, private readonly limit: number) {}

    /** Open once per mutable document. Omit the capacity for an unbounded history. */
    static open(root: object, maxSteps?: number): UndoHistory {
        __vmfRequireAtomicIdle();
        if (maxSteps !== undefined && (!Number.isSafeInteger(maxSteps) || maxSteps < 1)) {
            throw new RangeError("maxSteps must be a positive integer.");
        }
        const stream = mutableStream(root);
        const watch = watchOf(root);
        if (watch.undoHistory) throw new Error("An undo history is already open for this root.");
        const history = new UndoHistory(stream, maxSteps ?? Infinity);
        watch.undoHistory = history;
        attach(root, watch);
        return history;
    }

    get canUndo(): boolean { return this.#available(this.#done, true); }
    get canRedo(): boolean { return this.#available(this.#undone, false); }

    #available(stack: Effect[][], undo: boolean): boolean {
        return !this.#moving && this.#pending.length === 0 && stack.length > 0 && valid(stack[stack.length - 1], undo);
    }

    close(): void {
        if (!this.stream) return;
        this.clear();
        const watch = watchOf(this.stream.model);
        watch.undoHistory = undefined;
        detach(watch);
        this.stream = undefined;
    }

    clear(): void {
        __vmfRequireAtomicIdle();
        if (this.#moving) throw new Error("Cannot clear history during replay.");
        this.#done.length = this.#undone.length = this.#pending.length = 0;
        touched.delete(this);
    }

    /** @internal */
    [append](effects: readonly Effect[], first: number, end: number): void {
        if (!this.stream || this.#moving) return;
        for (let i = first; i < end; i++) this.#pending.push(effects[i]);
        touched.add(this);
    }

    /** @internal */
    [finish](): void {
        if (!this.stream || !this.#pending.length || this.stream.isEditing || deliveries) return;
        this.#done.push(this.#pending);
        this.#pending = [];
        if (this.#done.length > this.limit) this.#done.shift();
        this.#undone.length = 0;
        touched.delete(this);
    }

    undo(): UndoResult { return this.#move(this.#done, this.#undone, true); }
    redo(): UndoResult { return this.#move(this.#undone, this.#done, false); }

    #move(from: Effect[][], to: Effect[][], undo: boolean): UndoResult {
        const stream = this.stream;
        if (!stream) return "empty";
        if (stream.isEditing || active || deliveries || this.#moving) throw new Error("Cannot replay during an edit or delivery.");
        if (!from.length) return "empty";
        const step = from[from.length - 1];
        if (!valid(step, undo)) return "stale";
        stream.edit(() => {
            this.#moving = true;
            try {
                replay(step, undo, sequence => {
                    from.pop();
                    to.push(step);
                    if (recording) record(stream.model, sequence);
                });
            } catch (cause) {
                // Notifications run after the entire sequence. A failed observer leaves the move intact.
                if (from.at(-1) !== step) throw cause;
                this.#done.length = this.#undone.length = 0;
                throw new Error("Replay interrupted. Some writes may have been applied. History cleared.", { cause });
            } finally {
                this.#moving = false;
            }
        });
        return "applied";
    }
}

// A later write in this atomic edit or replay may move the source to another tree.
function collectSessions(found: Set<Session>, model: object): void {
    for (let current: object | undefined = model; current;) {
        const link = linkOf(current);
        const watch = watchAt(current, link);
        if (watch?.undoHistory) found.add(watch.undoHistory);
        if (watch?.captures) for (const recorder of watch.captures) found.add(recorder);
        current = link?.owner;
    }
}

/** A nested listener mutation belongs to the outer synchronous operation. */
function deliver(effects: readonly Effect[], replayed: boolean, captures?: Capture[], origin?: object, paths?: object[][]): void {
    deliveries++;
    try {
        if (managed && captures) {
            for (const [i, { first, sessions }] of captures.entries()) {
                const end = captures[i + 1]?.first ?? effects.length;
                if (first === end) continue;
                for (const session of sessions) session[append](effects, first, end);
            }
        } else if (managed && origin) {
            // An ordinary write is a single mutation delivered immediately.
            const found = new Set<Session>();
            collectSessions(found, origin);
            for (const effect of effects) if (!effect.info?.inverse) collectSessions(found, effect.change.source);
            for (const session of found) session[append](effects, 0, effects.length);
        }
        if (listening) notify(effects, replayed, paths);
    } finally {
        if (--deliveries === 0) for (const history of touched) history[finish]();
    }
}

function reversed(effect: Effect): Effect {
    return { ...effect, change: invert(effect.change), undo: effect.redo, redo: effect.undo };
}

function valid(effects: readonly Effect[], undo: boolean): boolean {
    const plan = new ReplayPlan();
    for (let i = 0; i < effects.length; i++) {
        const effect = effects[undo ? effects.length - 1 - i : i];
        if (!plan.accept(undo ? invert(effect.change) : effect.change, effect.info)) return false;
    }
    return true;
}

/** Everything one edit changed. A recorded edit can be undone and redone. */
export class ModelEdit {
    readonly #effects: readonly Effect[];

    constructor(readonly origin: object, effects: readonly Effect[]) {
        this.#effects = effects;
    }

    get changes(): readonly ModelChange[] {
        return recordedChanges(this.#effects);
    }

    get canUndo(): boolean { return valid(this.#effects, true); }
    get canRedo(): boolean { return valid(this.#effects, false); }

    /** Rejects a stale edit before changing the model. */
    undo(): void {
        replay(this.#effects, true);
    }

    /** Applies the edit again after it was undone. */
    redo(): void {
        replay(this.#effects, false);
    }
}

/** Observation and recording of one model object. */
export class ModelChanges {
    #history?: ModelEdit[];
    readonly #watch: Watch;

    constructor(readonly model: object) {
        this.#watch = watchOf(model);
    }

    /** Maintain dependent model state on a local scalar, single contained child or ordinary positional list before delivery. */
    maintain(property: string, run: ModelChangeListener): () => void {
        __vmfRequireAtomicIdle();
        const source = this.model as { __vmfAtomicEdits?: boolean; __vmfMaintenanceSources?: readonly string[] };
        if (source.__vmfAtomicEdits !== true || !source.__vmfMaintenanceSources?.includes(property))
            throw new TypeError("Expected a writable scalar, single contained child or ordinary positional list.");
        if (typeof run !== "function" || run.constructor?.name === "AsyncFunction")
            throw new TypeError("Maintenance rules must be synchronous.");
        const watch = this.#watch;
        const rules = watch.rules ??= new Map<string, Rule>();
        if (rules.has(property)) throw new Error("Duplicate maintenance rule.");
        const rule = { run, running: false };
        rules.set(property, rule);
        listening++;
        watch.counts.listeners++;
        trackWatch(this.model, watch.counts);
        return () => {
            __vmfRequireAtomicIdle();
            if (rules.get(property) !== rule) return;
            rules.delete(property);
            if (!watch.counts.collected) {
                listening--;
                watch.counts.listeners--;
            }
        };
    }

    /** Observe nonempty explicit scopes on this root. The returned function unsubscribes. */
    afterEdit(listener: (batch: EditBatch) => void): () => void {
        const watch = this.#watch;
        __vmfRequireAtomicIdle();
        const registration = { listener };
        watch.completions = [...watch.completions, registration];
        return () => {
            __vmfRequireAtomicIdle();
            watch.completions = watch.completions.filter(entry => entry !== registration);
        };
    }

    /** A rollback block currently defers immediate changes, even for writes on other roots. */
    get isInAtomicEdit(): boolean {
        return __vmfInAtomicEdit();
    }

    /** Run after the current outermost listener delivery on this stream, or immediately if idle. */
    whenObservationReady(action: () => void): void {
        const watch = this.#watch;
        if (watch.ready === undefined) action();
        else (watch.ready ??= []).push(action);
    }

    get isEditing(): boolean {
        return this.#watch.pending !== undefined;
    }

    /**
     * Group synchronous model changes. A body failure silently restores fields,
     * lists, managed maps, sets, containment and reciprocal references. All reciprocal
     * endpoints must belong to this root. Nested calls on the same root join the outer
     * atomic body. Listeners run after commit.
     */
    atomicEdit<T>(body: () => T): T {
        if (maintenance || queryDepth) throw new Error("Cannot start an atomic edit inside a rule or query.");
        if ((this.model as { __vmfAtomicEdits?: boolean }).__vmfAtomicEdits !== true) {
            throw new Error("Atomic edits require a supported generated mutable root.");
        }
        if (atomicRoot) {
            if (atomicRoot !== this.model || !active) throw new Error("Cannot start a different atomic edit.");
            return runSynchronous(body);
        }
        __vmfRequireEditable();
        return this.#editScope(() => {
            const frame: AtomicFrame = { origin: this.model, effects: [], captures: [] };
            atomicRoot = this.model;
            active = frame;
            try {
                let result: T;
                try {
                    result = runSynchronous(body);
                    if (frame.ruleFailure) throw frame.ruleFailure.error;
                } catch (error) {
                    active = undefined;
                    for (let index = frame.effects.length - 1; index >= 0; index--) {
                        frame.effects[index].undo();
                    }
                    if (frame.rollback) for (const restore of frame.rollback.values()) restore();
                    throw error;
                }
                active = undefined;
                complete(frame);
                return result;
            } finally {
                atomicRoot = undefined;
            }
        });
    }

    /**
     * Group recursive notifications and, when enabled, one live undo step. Immediate listeners
     * and manual recording keep their own timing. Use this.atomicEdit for rollback.
     */
    edit<T>(body: () => T): T {
        return this.#editScope(() => runSynchronous(body));
    }

    #editScope<T>(body: () => T): T {
        const watch = this.#watch;
        if (watch.pending !== undefined) return body();
        watch.primitiveFailure = undefined;
        const initial = watch.completions;
        if (initial.length === 0) {
            watch.pending = null;
            try {
                return body();
            } finally {
                watch.pending = undefined;
                watch.undoHistory?.[finish]();
            }
        }

        const entries: EditEntry[] = [];
        watch.pending = entries;
        const outermost = deliveryOrder === undefined;
        if (outermost) {
            deliveryOrder = 0;
            listening++; // Keep the ordinary event path active for the lifetime of the scopes.
        }
        let result!: T;
        let failed = false;
        let failure: unknown;
        let later: unknown[] | undefined;
        try {
            result = body();
        } catch (error) {
            failed = true;
            failure = error;
        } finally {
            watch.pending = undefined;
            watch.undoHistory?.[finish]();
            if (outermost) {
                deliveryOrder = undefined;
                listening--;
            }
        }

        if (entries.length > 0) {
            const recipients = initial === watch.completions ? initial
                : initial.filter(entry => watch.completions.includes(entry));
            const changes = entries.sort((a, b) => a.order - b.order).map(entry => entry.change);
            const batch: EditBatch = Object.freeze({ changes: Object.freeze(changes), failed, failure });
            for (const { listener } of recipients) {
                try {
                    listener(batch);
                } catch (error) {
                    if (failed) (later ??= []).push(error);
                    else failure = error;
                    failed = true;
                }
            }
        }
        if (later) {
            if (isObject(failure)) suppressed.set(failure, [...(suppressed.get(failure) ?? []), ...later]);
            else watch.primitiveFailure = { first: failure, later };
        }
        if (failed) throw failure;
        return result;
    }

    /** Later failures from the same notification, including when the primary Error is frozen. */
    suppressedErrors(error: unknown): readonly unknown[] {
        if (isObject(error)) return [...(suppressed.get(error) ?? [])];
        const record = this.#watch.primitiveFailure;
        return record && Object.is(record.first, error) ? [...record.later] : [];
    }

    /** Adds a listener and returns a function that removes it again. */
    addListener(listener: ModelChangeListener, scope: ListenerScope = "recursive"): () => void {
        __vmfRequireAtomicIdle();
        const registration: Registration = { listener, recursive: scope === "recursive" };
        const watch = this.#watch;
        const counts = watch.counts;
        // A new array for every change: a notification in progress keeps calling the listeners it started with.
        watch.listeners = [...watch.listeners, registration];
        listening++;
        counts.listeners++;
        trackWatch(this.model, counts);
        let removed = false;
        return () => {
            __vmfRequireAtomicIdle();
            if (removed) {
                return;
            }
            removed = true;
            if (!counts.collected) {
                listening--;
                counts.listeners--;
            }
            watch.listeners = watch.listeners.filter(candidate => candidate !== registration);
        };
    }

    /** @deprecated Use ChangeRecorder.open or UndoHistory.open. */
    start(): void {
        __vmfRequireAtomicIdle();
        const counts = this.#watch.counts;
        if (this.#watch.recorder === undefined) {
            recording++;
            counts.recording++;
            trackWatch(this.model, counts);
        }
        this.#watch.recorder = this;
    }

    /** @deprecated Use an owned ChangeRecorder. */
    stop(): void {
        __vmfRequireAtomicIdle();
        const counts = this.#watch.counts;
        if (this.#watch.recorder !== undefined) {
            if (!counts.collected) {
                recording--;
                counts.recording--;
            }
            this.#watch.recorder = undefined;
        }
    }

    /** @deprecated Use an owned ChangeRecorder. */
    get isRecording(): boolean {
        return this.#watch.recorder === this;
    }

    /** @deprecated Use ChangeRecorder.changes or transactions. */
    get history(): readonly ModelEdit[] {
        return this.#history?.slice() ?? [];
    }

    /** @deprecated Use an owned ChangeRecorder. */
    clear(): void {
        __vmfRequireAtomicIdle();
        this.#history = undefined;
    }

    /** @internal Adds the edit that was just completed, once. */
    __vmfRecord(edit: ModelEdit): void {
        if ((this.#history ??= []).at(-1) !== edit) {
            this.#history.push(edit);
        }
    }
}

/** The observation and recording handle of a model object. */
export function changesOf(model: object): ModelChanges {
    const watch = watchOf(model);
    return watch.handle ??= new ModelChanges(model);
}

/** The listeners and the recording of an object, if it has any: on its containment link, or without one in the table. */
function watchAt(model: object, link: WatchedLink | undefined): Watch | undefined {
    return link === undefined ? unlinked.get(model) : link.__vmfWatch;
}

function watchOf(model: object): Watch {
    const link = linkOf(model);
    let watch = watchAt(model, link);
    if (watch === undefined) {
        watch = {
            listeners: [],
            completions: [],
            recorder: undefined,
            handle: undefined,
            counts: { listeners: 0, recording: 0, managed: 0, journals: 0, registered: false, collected: false },
        };
        if (link === undefined) {
            unlinked.set(model, watch);
        } else {
            link.__vmfWatch = watch;
        }
    }
    return watch;
}

function complete(frame: Frame): void {
    if (frame.effects.length > 0) {
        if (recording > 0) {
            record(frame.origin, frame.effects);
        }
        if (managed || listening) deliver(frame.effects, false, frame.captures, frame.origin, frame.paths);
    }
}

/**
 * An edit belongs to the recordings of the object it was made on and of the objects that contain it. If there is
 * none, it belongs to the recordings of the objects it changed and of the objects that contain those.
 */
function record(origin: object, effects: readonly Effect[]): void {
    const completed = new ModelEdit(origin, effects);
    if (!recordFor(origin, completed)) {
        for (const effect of effects) {
            recordFor(effect.change.source, completed);
        }
    }
}

/** Adds the edit to the recordings of the object and of the objects that contain it. Returns true if there is one. */
function recordFor(model: object, completed: ModelEdit): boolean {
    let recorded = false;
    for (let current: object | undefined = model; current !== undefined;) {
        const link = linkOf(current);
        const recorder = watchAt(current, link)?.recorder;
        if (recorder !== undefined) {
            recorder.__vmfRecord(completed);
            recorded = true;
        }
        current = link?.owner;
    }
    return recorded;
}

/**
 * Reports the changes in their order, each to the listeners of the changed object and then to the recursive
 * listeners of the objects that contain it, nearest first. Effects are already in delivery order.
 */
function notify(effects: readonly Effect[], replayed: boolean, paths?: object[][]): void {
    let failure: unknown;
    let failed = false;
    const count = effects.length;
    for (let index = 0; index < count; index++) {
        const change = replayed ? { ...effects[index].change, isReplay: true } : effects[index].change;
        // Stamp before the nearest listener can cause another notification on the same path.
        const order = deliveryOrder === undefined ? 0 : deliveryOrder++;
        const path = paths?.[index];
        let parent = 0;
        let own = true;
        for (let current: object | undefined = change.source; current !== undefined;) {
            const link = linkOf(current);
            const watch = watchAt(current, link);
            if (watch !== undefined) {
                watch.pending?.push({ order, change: snapshotChange(change) });
                const outermost = watch.ready === undefined;
                if (outermost) watch.ready = null;
                const registrations = watch.listeners;
                for (let position = 0; position < registrations.length; position++) {
                    const registration = registrations[position];
                    if (own || registration.recursive) {
                        try {
                            registration.listener(change);
                        } catch (error) {
                            if (!failed) {
                                failed = true;
                                failure = error;
                            }
                        }
                    }
                }
                if (outermost) {
                    const actions = watch.ready;
                    watch.ready = undefined;
                    if (actions) for (const action of actions) {
                        try {
                            action();
                        } catch (error) {
                            if (!failed) {
                                failed = true;
                                failure = error;
                            }
                        }
                    }
                }
            }
            own = false;
            // Ordinary delivery follows moves made by a live listener.
            current = path ? path[parent++] : link?.owner;
        }
    }
    if (failed) {
        throw failure;
    }
}

function snapshotChange(change: ModelChange): ModelChange {
    const snapshot = { ...change };
    for (const key of ["values", "replaced", "indices", "keys"] as const) {
        const items = change[key];
        if (items) Object.assign(snapshot, { [key]: Object.freeze([...items]) });
    }
    return Object.freeze(snapshot);
}

function isObject(error: unknown): error is object {
    return (typeof error === "object" && error !== null) || typeof error === "function";
}

function replay(effects: readonly Effect[], backwards: boolean, applied?: (sequence: readonly Effect[]) => void): void {
    if (queryDepth || maintenance || atomicRoot || active || replaying) throw new Error("Cannot replay inside another edit.");
    let sequence = backwards ? [...effects].reverse().map(reversed) : effects;
    // A recorder can see the same saved operation twice in succession (undo, redo).
    if (sequence.some(e => e.group)) {
        const groups = new Map<object, object>();
        sequence = sequence.map(effect => {
            if (!effect.group) return effect;
            if (!groups.has(effect.group)) groups.set(effect.group, {});
            return { ...effect, group: groups.get(effect.group) };
        });
    }
    if (!applied && !valid(sequence, false)) throw new Error("Stale model edit.");
    const captures: Capture[] | undefined = managed ? [] : undefined;
    replaying = true;
    try {
        for (const [i, effect] of sequence.entries()) {
            if (captures) {
                if (i === 0 || effect.mutation !== sequence[i - 1].mutation) {
                    captures.push({ first: i, sessions: new Set() });
                }
                if (!effect.info?.inverse) collectSessions(captures.at(-1)!.sessions, effect.change.source);
            }
            effect.redo();
            if (journals && !effect.info?.inverse && !effect.journalOpposite) captureJournal({ ...effect.change, isReplay: true });
        }
        applied?.(sequence);
    } finally {
        replaying = false;
    }
    if (sequence.length && (listening || managed)) deliver(sequence, true, captures);
}

function invert(change: ModelChange): ModelChange {
    switch (change.kind) {
        case "set":
            return { ...change, oldValue: change.newValue, newValue: change.oldValue };
        case "add":
            return { ...change, kind: "remove" };
        case "remove":
            return { ...change, kind: "add" };
        case "replace":
            return { ...change, values: change.replaced, replaced: change.values };
    }
}
