import { deepCopy, type Journal } from "@mihosoft/vmf-runtime";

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

    get sequence(): number { return this.#sequence; }

    /** Resend this exact document after an ambiguous transport failure. */
    get pending(): string | undefined { return this.#pending?.text; }

    snapshot(): T { return deepCopy(this.#model, this.journal.registry); }

    #guard(action: () => string): string {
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

    /** Validate a proposal, optionally record a reply edit, then commit both. */
    receive(request: string, respond: (working: T) => void = () => {}): string {
        return this.#guard(() => {
            if (request === this.#last?.request) return this.#last.reply;
            const { model, sequence } = this.journal.replay(this.#model, this.#sequence, request);
            if (sequence === this.#sequence) throw new TypeError("An exchange needs a nonempty proposal");
            const next = this.journal.recordFrameWithResult(model, sequence, respond);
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
