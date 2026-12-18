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

/** A private replica with one outstanding proposal and a one-reply retry window. */
export class JournalSession<T extends object> {
    #model: T;
    #sequence: number;
    #pending?: { text: string; model: T; sequence: number };
    #last?: { request: string; reply: string };
    #busy = false;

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
        return this.#guard(() => {
            const next = JournalSession.fromCheckpoint(this.journal, this.journal.rootId(this.#model), value);
            if (next.#model.constructor !== this.#model.constructor || next.#sequence < this.#sequence) {
                throw new JournalConflict("Incompatible or older checkpoint");
            }
            if (next.#sequence === this.#sequence) {
                if (!this.journal.sameState(this.#model, next.#model)) {
                    throw new JournalConflict("Divergent state at the same sequence");
                }
                return false;
            }
            this.#model = next.#model;
            this.#sequence = next.#sequence;
            this.#last = undefined;
            return true;
        });
    }

    #guard<R>(action: () => R): R {
        if (this.#busy || this.#pending) throw new Error("Journal exchange in progress");
        this.#busy = true;
        try { return action(); }
        finally { this.#busy = false; }
    }

    /** Stage a change without advancing the committed model. */
    prepare(edit: (working: T) => void): string {
        return this.#guard(() => {
            const pending = this.journal.recordFrameWithResult(this.#model, this.#sequence, edit);
            if (pending.sequence === this.#sequence) throw new TypeError("An exchange needs a nonempty proposal");
            this.#pending = pending;
            return pending.text;
        });
    }

    /** Persist the detached result and reply synchronously before making either visible. */
    receive(request: string, respond: (working: T) => void = () => {},
            persist?: (next: JournalCheckpoint<T>, reply: string) => void): string {
        return this.#guard(() => {
            if (request === this.#last?.request) return this.#last.reply;
            const { model, sequence } = this.journal.replay(this.#model, this.#sequence, request);
            if (sequence === this.#sequence) throw new TypeError("An exchange needs a nonempty proposal");
            const next = this.journal.recordFrameWithResult(model, sequence, respond);
            if (persist) {
                const result: unknown = persist(this.#detached(next.model, next.sequence), next.text);
                if (result instanceof Promise) throw new TypeError("Checkpoint persistence must be synchronous");
            }
            this.#model = next.model;
            this.#sequence = next.sequence;
            this.#last = { request, reply: next.text };
            return next.text;
        });
    }

    /** Advance only when a reply validates against the staged checkpoint. */
    confirm(reply: string): void {
        if (!this.#pending) throw new Error("No outstanding proposal");
        const next = this.journal.replay(this.#pending.model, this.#pending.sequence, reply);
        this.#model = next.model;
        this.#sequence = next.sequence;
        this.#pending = this.#last = undefined;
    }

    /** Discard a proposal only after the receiver definitively refused it. */
    reject(): void {
        if (!this.#pending) throw new Error("No outstanding proposal");
        this.#pending = undefined;
    }
}
