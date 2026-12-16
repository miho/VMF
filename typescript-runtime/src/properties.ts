import { changesOf, type ListenerScope, type ModelChange } from "./changes.js";
import { isInstance } from "./model-types.js";
import type { ReferenceUsage } from "./references.js";
import { modelTypeOf, type ModelProperty } from "./reflection.js";
import { isReadOnlyView, projectChange, readOnly, unwrapReadOnly } from "./views.js";

/** A live event selected by a generated descriptor. Collection deltas keep the original positions and keys. */
export type PropertyChange<O, V> = ModelChange & {
    readonly source: O;
    readonly oldValue?: V;
    readonly newValue?: V;
};

/** Per-model metadata. Only subscriptions and bound values depend on a particular instance. */
export class PropertyDescriptor<O extends object, V> {
    constructor(private readonly ownerType: Parameters<typeof isInstance>[1], readonly declarationId: string, readonly name: string,
                protected readonly member: keyof O, readonly kind: string, private readonly projected = false) {
        Object.freeze(this);
    }

    get declaringType(): string {
        return this.declarationId.slice(0, this.declarationId.lastIndexOf("."));
    }

    protected receiver(owner: O): O {
        if (!this.accepts(owner)) throw new TypeError("Invalid owner for " + this.declarationId);
        return this.projected ? readOnly<O>(owner) : owner;
    }

    private accepts(owner: object): boolean {
        return (this.projected || !isReadOnlyView(owner))
            && isInstance(unwrapReadOnly(owner), this.ownerType);
    }

    get(owner: O): V {
        return this.receiver(owner)[this.member] as V;
    }

    bind(owner: O): ModelProperty {
        const property = modelTypeOf(this.receiver(owner)).property(this.name);
        if (!property) throw new TypeError("Missing VMF property " + this.name);
        return property;
    }

    /** Filter occurrences by owner and logical declaration, preserving either owner projection. */
    matches(usage: ReferenceUsage): boolean {
        return usage.property.name === this.name && isInstance(unwrapReadOnly(usage.owner), this.ownerType);
    }

    select(change: ModelChange): PropertyChange<O, V> | undefined {
        if (change.property !== this.name || !this.accepts(change.source)) return undefined;
        return (this.projected && !isReadOnlyView(change.source) ? projectChange(change) : change) as PropertyChange<O, V>;
    }

    subscribe(owner: O, listener: (event: PropertyChange<O, V>) => void): () => void {
        return this.listen(this.receiver(owner), listener, "local");
    }

    subscribeRecursive(root: object, listener: (event: PropertyChange<O, V>) => void): () => void {
        return this.listen(root, listener, "recursive");
    }

    private listen(root: object, listener: (event: PropertyChange<O, V>) => void, scope: ListenerScope): () => void {
        if (!this.projected && isReadOnlyView(root)) throw new TypeError("Expected a writable model");
        return changesOf(unwrapReadOnly(root)).addListener(change => {
            const event = this.select(change);
            if (event) listener(event);
        }, scope);
    }
}

/** Only generated for writable single-valued properties. */
export class WritableProperty<O extends object, V> extends PropertyDescriptor<O, V> {
    set(owner: O, value: V): void {
        this.receiver(owner)[this.member] = value as O[keyof O];
    }
}
