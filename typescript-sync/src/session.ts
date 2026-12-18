import { deepCopy, JournalConflict, type Journal } from "@mihosoft/vmf-runtime";

/** A detached committed graph and its position in one journal history. */
export interface JournalCheckpoint<T extends object> {
    readonly model: string;
    readonly version: number;
    readonly root: string;
    readonly checkpoint: string;
    readonly sequence: number;
    readonly state: T;
}

/** A committed checkpoint and the exact outstanding document, if any. */
export interface JournalClientState<T extends object> {
    readonly checkpoint: JournalCheckpoint<T>;
    readonly pending: string | null;
}

/** Atomically replace the active record and archive any unresolved request. Throw or return false to abort. */
export type ClientStore<T extends object> =
    (next: JournalClientState<T>, unresolved: JournalClientState<T> | null) => void | boolean;

function checkPersistence(result: unknown): void {
    if (result === false) throw new Error("Checkpoint persistence failed");
    if (result != null && typeof (result as PromiseLike<unknown>).then === "function") {
        // Observe native rejections, including promises from other realms. Calling a
        // custom thenable's own then() could start a deferred write.
        try { Promise.prototype.then.call(result, undefined, () => {}); }
        catch { /* The native method rejects non-Promise receivers. */ }
        throw new TypeError("Checkpoint persistence must be synchronous");
    }
}

/** A private replica with one outstanding proposal and a one-reply retry window. */
export class JournalSession<T extends object> {
    #model: T;
    #sequence: number;
    #pending?: { text: string; model: T; sequence: number };
    #last?: { request: string; reply: string };
    #busy = false;
    #store?: ClientStore<T>;

    constructor(private readonly journal: Journal<T>, checkpoint: T, sequence = 0) {
        this.#model = journal.copyCheckpoint(checkpoint, sequence);
        this.#sequence = sequence;
    }

    /** Bootstrap from a trusted source, pinning the expected history and root locally. */
    static fromCheckpoint<T extends object>(journal: Journal<T>, root: string, value: JournalCheckpoint<T>): JournalSession<T> {
        if (value.model !== journal.model || value.version !== journal.version ||
            value.checkpoint !== journal.checkpoint || value.root !== root) {
            throw new JournalConflict("Checkpoint belongs to another journal or root");
        }
        if (!Number.isSafeInteger(value.sequence)) throw new TypeError("Invalid checkpoint sequence");
        if (!value.state || journal.rootId(value.state) !== root) throw new TypeError("Invalid checkpoint root");
        return new JournalSession(journal, value.state, value.sequence);
    }

    /** Validate and save the initial record. Use resumeClient for an existing record. */
    static openClient<T extends object>(journal: Journal<T>, root: string, saved: JournalClientState<T>,
                                        store: ClientStore<T>): JournalSession<T> {
        const session = JournalSession.resumeClient(journal, root, saved, store);
        session.#save(session.#model, session.sequence, saved.pending);
        return session;
    }

    /** Resume the store's current record without writing it or sending a request. */
    static resumeClient<T extends object>(journal: Journal<T>, root: string, saved: JournalClientState<T>,
                                          store: ClientStore<T>): JournalSession<T> {
        if (typeof store !== "function") throw new TypeError("A durable client needs a store");
        const session = JournalSession.fromCheckpoint(journal, root, saved.checkpoint);
        const text = saved.pending;
        if (text !== null) {
            if (typeof text !== "string") throw new TypeError("Invalid pending document");
            const { model, sequence } = journal.replay(session.#model, session.sequence, text);
            if (sequence !== session.sequence + 1) throw new TypeError("A pending proposal needs exactly one frame");
            session.#pending = { text, model, sequence };
        }
        session.#store = store;
        return session;
    }

    #save(model: T, sequence: number, pending: string | null, archive = false): void {
        if (!this.#store) return;
        const next = { checkpoint: this.#detached(model, sequence), pending };
        const unresolved = archive ? { checkpoint: this.checkpoint(), pending: this.#pending!.text } : null;
        checkPersistence(this.#store(next, unresolved));
    }

    get sequence(): number { return this.#sequence; }

    /** Resend this exact document after an ambiguous transport failure. */
    get pending(): string | undefined { return this.#pending?.text; }

    snapshot(): T { return deepCopy(this.#model, this.journal.registry); }

    #detached(state: T, sequence: number): JournalCheckpoint<T> {
        const { model, version, checkpoint, registry } = this.journal;
        return { model, version, root: this.journal.rootId(state), checkpoint, sequence, state: deepCopy(state, registry) };
    }

    /** Export only committed state, even when a proposal is outstanding. */
    checkpoint(): JournalCheckpoint<T> { return this.#detached(this.#model, this.#sequence); }

    /** Replace a lagging replica atomically. An identical checkpoint is a no-op. */
    recover(value: JournalCheckpoint<T>): boolean {
        return this.#install(value, false);
    }

    /** Explicitly accept a newer checkpoint and archive an unresolved proposal atomically. */
    resolvePending(value: JournalCheckpoint<T>): void {
        if (!this.#store) throw new Error("Resolution requires a durable client");
        this.#install(value, true);
    }

    #install(value: JournalCheckpoint<T>, resolve: boolean): boolean {
        return this.#guard(() => {
            const next = JournalSession.fromCheckpoint(this.journal, this.journal.rootId(this.#model), value);
            if (next.#model.constructor !== this.#model.constructor || next.#sequence < this.#sequence) {
                throw new JournalConflict("Incompatible or older checkpoint");
            }
            if (next.#sequence === this.#sequence) {
                if (resolve) throw new JournalConflict("Resolution requires a newer checkpoint");
                if (!this.journal.sameState(this.#model, next.#model)) {
                    throw new JournalConflict("Divergent state at the same sequence");
                }
                return false;
            }
            this.#save(next.#model, next.#sequence, null, resolve);
            this.#model = next.#model;
            this.#sequence = next.#sequence;
            this.#pending = this.#last = undefined;
            return true;
        }, resolve);
    }

    #guard<R>(action: () => R, requirePending = false): R {
        if (this.#busy || (this.#pending && !requirePending)) throw new Error("Journal exchange in progress");
        if (requirePending && !this.#pending) throw new Error("No outstanding proposal");
        this.#busy = true;
        try { return action(); }
        finally { this.#busy = false; }
    }

    /** Stage a change without advancing the committed model. */
    prepare(edit: (working: T) => void): string {
        return this.#guard(() => {
            const pending = this.journal.recordFrameWithResult(this.#model, this.#sequence, edit);
            if (pending.sequence === this.#sequence) throw new TypeError("An exchange needs a nonempty proposal");
            this.#save(this.#model, this.#sequence, pending.text);
            this.#pending = pending;
            return pending.text;
        });
    }

    /** Persist the detached result and reply synchronously. Throw or return false to abort. */
    receive(request: string, respond: (working: T) => void = () => {},
            persist?: (next: JournalCheckpoint<T>, reply: string) => void | boolean): string {
        return this.#guard(() => {
            if (this.#store) throw new Error("A durable client cannot receive proposals");
            if (request === this.#last?.request) return this.#last.reply;
            const { model, sequence } = this.journal.replay(this.#model, this.#sequence, request);
            if (sequence === this.#sequence) throw new TypeError("An exchange needs a nonempty proposal");
            const next = this.journal.recordFrameWithResult(model, sequence, respond);
            if (persist) checkPersistence(persist(this.#detached(next.model, next.sequence), next.text));
            this.#model = next.model;
            this.#sequence = next.sequence;
            this.#last = { request, reply: next.text };
            return next.text;
        });
    }

    /** Advance only when a reply validates against the staged checkpoint. */
    confirm(reply: string): void {
        this.#guard(() => {
            const pending = this.#pending!;
            const next = this.journal.replay(pending.model, pending.sequence, reply);
            this.#save(next.model, next.sequence, null);
            this.#model = next.model;
            this.#sequence = next.sequence;
            this.#pending = this.#last = undefined;
        }, true);
    }

    /** Discard a proposal only after the receiver definitively refused it. */
    reject(): void {
        this.#guard(() => {
            this.#save(this.#model, this.#sequence, null);
            this.#pending = undefined;
        }, true);
    }
}
