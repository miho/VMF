import { containmentKey } from "./collections.js";
import type { ModelChange } from "./changes.js";

/** Only data needed for native replay, including the hidden position of an unordered child. */
export interface ReplayInfo {
    readonly place?: object;
    readonly index?: number;
    /** Expected length when a list edit inserts without replacing an element. */
    readonly insertionSize?: number;
    readonly inverse?: boolean;
    readonly clear?: boolean;
}

interface Place {
    readonly owner: object;
    readonly value?: unknown;
    readonly __vmfKey?: { property: string; of(child: object): unknown };
}

type Collection = Iterable<unknown> & { __vmfUpperBound?: number; __vmfUnique?: boolean };

function attachment(child: object): Place | undefined {
    return (child as { __vmfContainerLink?: { __vmfAttachment?: Place } }).__vmfContainerLink?.__vmfAttachment;
}

/** Simulate only the touched slots, in replay order. No setter, listener or model copy runs here. */
export class ReplayPlan {
    readonly #owners = new Map<object, Place | undefined>();
    readonly #slots = new Map<object, Map<string, unknown>>();
    readonly #members = new Map<object, unknown[]>();
    readonly #maps = new Map<object, Map<unknown, unknown>>();

    #parent(child: object): Place | undefined {
        return this.#owners.has(child) ? this.#owners.get(child) : attachment(child);
    }

    #items(group: object): unknown[] {
        let items = this.#members.get(group);
        if (!items) {
            items = Array.from(group as Iterable<unknown>);
            this.#members.set(group, items);
        }
        return items;
    }

    #keys(place: Place): boolean {
        const rule = place.__vmfKey;
        if (!rule) return true;
        const seen = new Set<unknown>();
        for (const child of this.#items(place) as object[]) {
            const slots = this.#slots.get(child);
            const key = containmentKey(slots?.has(rule.property) ? slots.get(rule.property) : rule.of(child));
            if (key == null || seen.has(key)) return false;
            seen.add(key);
        }
        return true;
    }

    #transfer(place: Place, removed: readonly unknown[], added: readonly unknown[]): boolean {
        for (const child of removed as object[]) {
            if (this.#parent(child) !== place) return false;
            this.#owners.set(child, undefined);
        }
        for (const child of added as object[]) {
            if (this.#parent(child)) return false;
            for (let p: object | undefined = place.owner; p; p = this.#parent(p)?.owner) {
                if (p === child) return false;
            }
            this.#owners.set(child, place);
        }
        return this.#keys(place);
    }

    accept(change: ModelChange, info?: ReplayInfo): boolean {
        if (info?.inverse) return true; // Derived container notification has no write of its own.
        const { source, property, kind, keys, values = [], replaced = [] } = change;
        const place = info?.place as Place | undefined;
        const live = (source as Record<string, unknown>)[property];
        if (kind === "set") {
            let slots = this.#slots.get(source);
            if (!slots) this.#slots.set(source, slots = new Map());
            const before = slots.has(property) ? slots.get(property) : place ? place.value : live;
            if (!Object.is(before, change.oldValue)) return false;
            slots.set(property, change.newValue);
            if (place) return this.#transfer(place, before == null ? [] : [before],
                change.newValue == null ? [] : [change.newValue]);
            const parent = this.#parent(source);
            return !parent || parent.__vmfKey?.property !== property || this.#keys(parent);
        }

        const group = (place ?? live) as Collection;
        if (!group || !(Symbol.iterator in group)) return !place; // Unbound runtime collection.
        const upper = group.__vmfUpperBound ?? -1;
        const remove = kind === "add" ? [] : kind === "remove" ? values : replaced;
        const insert = kind === "remove" ? [] : values;
        if (keys) {
            let map = this.#maps.get(group);
            if (!map) this.#maps.set(group, map = new Map(group as Iterable<[unknown, unknown]>));
            if (info?.clear && map.size !== remove.length) return false;
            for (const [i, key] of keys.entries()) {
                if (map.has(key) !== (kind !== "add") || (kind !== "add" && !Object.is(map.get(key), remove[i]))) return false;
                if (kind === "remove") map.delete(key);
                else map.set(key, insert[i]);
            }
            return upper < 0 || map.size <= upper;
        }

        const items = this.#items(group);
        if (info?.clear && items.length !== remove.length) return false;
        if (kind === "add" && info?.insertionSize !== undefined && items.length !== info.insertionSize) return false;
        for (let i = remove.length - 1; i >= 0; --i) {
            const at = change.indices?.[i] ?? info?.index ?? items.findIndex(x => Object.is(x, remove[i]));
            if (at < 0 || at >= items.length || !Object.is(items[at], remove[i])) return false;
            items.splice(at, 1);
        }
        for (let i = 0; i < insert.length; ++i) {
            const at = change.indices?.[i] ?? info?.index ?? items.length;
            if (at < 0 || at > items.length || ((!change.indices || group.__vmfUnique) && items.includes(insert[i]))) return false;
            items.splice(at, 0, insert[i]);
        }
        if (upper >= 0 && items.length > upper) return false;
        return !place || this.#transfer(place, remove, insert);
    }
}
