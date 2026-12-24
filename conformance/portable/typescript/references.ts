import { findUsages, ReferenceIndex, SnapshotRegistry, type ReferenceUsage } from "@mihosoft/vmf-runtime";
import {
    ListChild, ListChildProperties, ListModel, ModelProperties, ModelSnapshot as Graph,
    ReadOnlyListChildProperties, Reference,
} from "./build/generated/eu/mihosoft/vmf/portable/equality/model.g.js";
import {
    Holder, Item, ModelSnapshot as Links, Partner,
} from "./build/generated/eu/mihosoft/vmf/portable/references/model.g.js";
import {
    Item as Choice, Member, ModelSnapshot as Sets, Picks, Team,
} from "./build/generated/eu/mihosoft/vmf/portable/collections/model.g.js";
import {
    ImmutableType, ModelSnapshot as Values, Tint,
} from "./build/generated/eu/mihosoft/vmf/portable/immutable/model.g.js";

function check(ok: boolean, message: string): void {
    if (!ok) throw new Error(message);
}

function same(actual: readonly ReferenceUsage[], expected: readonly ReferenceUsage[]): void {
    check(actual.length === expected.length && actual.every((use, i) =>
        use.owner === expected[i].owner && use.property === expected[i].property &&
        use.position === expected[i].position), "index disagrees with fresh scan");
}

function occurrences(): void {
    const holder = new Holder(), target = new Item(), twin = new Item();
    holder.item = target;
    holder.items.add(target);
    holder.items.add(twin);
    holder.items.add(target);
    const index = Links.indexReferences(holder);
    const before = index.findUsages(target.asReadOnly());
    check(Object.isFrozen(before) && before.every(Object.isFrozen), "read-only occurrence snapshot");
    check(before.length === 3 && before[0].property.name === "item" && before[0].position === undefined
        && before[1].position === 0 && before[2].position === 2, "property and slot order");
    check(index.findUsages(twin).length === 1, "content-equal target is distinct");
    holder.items.removeAt(0);
    same(index.findUsages(target), Links.findUsages(holder, target));
    check(before[2].position === 2 && index.findUsages(target)[1].position === 1, "stable previous positions");
    index.close();
    index.close();
    let closed = false;
    try { index.findUsages(target); } catch { closed = true; }
    check(closed, "closed index");

    // A native reference list rejects nulls. A registry getter may still expose sparse slots.
    const sparse = new SnapshotRegistry(Links.registry.types.map(type => type.runtimeType !== Holder ? type : {
        ...type, properties: type.properties.map(p => p.name !== "items" ? p : {
            ...p, get: () => [target, null, twin, target],
        }),
    }));
    check(findUsages(holder, target, sparse)[2].position === 3, "null occupies a slot");

    const pair = new Partner(), other = new Partner();
    const inverse = Links.indexReferences(other);
    pair.partner = other;
    check(inverse.findUsages(pair)[0].owner === other && !inverse.findUsages(other).length, "reciprocal cycle");
    pair.partner = null;
    check(!inverse.findUsages(pair).length, "opposite removal");
    inverse.close();
    const base = new ImmutableType({ name: "value" }), tint = new Tint({ base });
    const immutable = Values.indexReferences(tint);
    check(immutable.findUsages(base)[0].owner === tint, "immutable root");
    immutable.close();
}

function sets(): void {
    const picks = new Picks(), first = new Choice(), target = new Choice();
    const index = Sets.indexReferences(picks);
    picks.choices.add(first);
    picks.choices.add(target);
    picks.favorites.add(target);
    const uses = index.findUsages(target);
    check(uses.length === 2 && uses[0].position === 1 && uses[1].position === undefined, "ordered and unordered");
    picks.choices.removeAt(0);
    check(index.findUsages(target)[0].position === 0, "ordered-set position changes");
    picks.favorites.remove(target);
    same(index.findUsages(target), Sets.findUsages(picks, target));
    index.close();
    const team = new Team(), member = new Member(), teams = Sets.indexReferences(member);
    team.members.add(member);
    check(teams.findUsages(team)[0].position === 0, "opposite list updated through set");
    team.members.remove(member);
    check(!teams.findUsages(team).length, "opposite list removed");
    teams.close();
}

function graph(): void {
    const root = new ListModel(), outside = new ListModel(), a = new ListChild(), b = new ListChild();
    const target = new Reference(), other = new Reference();
    root.children.add(a);
    root.children.add(b);
    a.reference = b.reference = target;
    a.sibling = b;
    b.sibling = a;
    const view = root.asReadOnly();
    const index = Graph.indexReferences(root), projected = Graph.indexReferences(view);
    function compare(): void {
        for (const value of [target, other, a, b, root]) {
            same(index.findUsages(value), Graph.findUsages(root, value));
            same(projected.findUsages(value), Graph.findUsages(view, value));
        }
    }
    compare();
    check(!index.findUsages(root).length && index.findUsages(a).length === 1, "skip both containment ends");
    const use = projected.findUsages(target)[0];
    check(use.owner === a.asReadOnly() && ListChildProperties.reference.matches(use)
        && ReadOnlyListChildProperties.reference.matches(use) && !ModelProperties.reference.matches(use),
        "descriptor checks owner even with identical property names");
    root.children.move(0, 1);
    check(index.findUsages(target)[0].owner === b, "containment order");
    a.parent = outside;
    compare();
    check(index.findUsages(target).length === 1 && index.findUsages(a).length === 1, "detached owner and external target");
    a.reference = other;
    a.parent = root;
    compare();
    root.vmfChanges.start();
    a.reference = target;
    a.parent = outside;
    root.vmfChanges.stop();
    const [change, move] = root.vmfChanges.history;
    compare();
    move.undo();
    compare();
    change.undo();
    compare();
    change.redo();
    compare();
    move.redo();
    compare();
    a.parent = root;
    compare();
    let completed = 0;
    const stop = root.vmfChanges.afterEdit(batch => {
        compare();
        check(batch.failed, "failed edit still reflects applied state");
        completed++;
    });
    const failure = new Error("partial");
    try {
        root.vmfChanges.edit(() => {
            a.reference = other;
            root.vmfChanges.edit(() => { b.parent = null; });
            throw failure;
        });
    } catch (error) { check(error === failure, "propagate failure"); }
    check(completed === 1, "completion observes current index");
    stop();
    // A live index reads tentative changes without caching them. Register it before the edit.
    const pending = Graph.indexReferences(root);
    try {
        root.vmfChanges.atomicEdit(() => {
            a.reference = target;
            same(pending.findUsages(target), Graph.findUsages(root, target));
            compare();
            let rejected = false;
            try { Graph.indexReferences(root); } catch { rejected = true; }
            check(rejected, "opening a subscription during an atomic edit must fail");
            throw failure;
        });
    } catch (error) { check(error === failure, "rollback"); }
    compare();
    same(pending.findUsages(target), Graph.findUsages(root, target));
    same(pending.findUsages(other), Graph.findUsages(root, other));
    pending.close();
    const off = a.vmfChanges.addListener(event => {
        if (event.newValue === target) a.reference = other;
    });
    a.reference = target;
    off();
    compare();
    index.close();
    projected.close();
}

// Count actual reads to rule out an implementation that scans the entire tree on every lookup.
function incremental(): void {
    let reads = 0;
    const registry = new SnapshotRegistry(Graph.registry.types.map(type => type.runtimeType !== ListChild ? type : {
        ...type, properties: type.properties.map(p => p.name !== "reference" ? p : {
            ...p, get: (owner: object) => { reads++; return p.get(owner); },
        }),
    }));
    const root = new ListModel(), target = new Reference();
    for (let i = 0; i < 128; i++) root.children.add(new ListChild());
    const index = new ReferenceIndex(root, registry);
    const first = root.children.at(0);
    first.name = "Unrelated";
    index.findUsages(target);
    check(reads === 128, "unrelated edit should not reread any owner");
    first.reference = new Reference();
    first.reference = target;
    check(index.findUsages(target)[0].owner === first && reads === 129, "one dirty owner");
    index.close();
}

function lifecycle(): void {
    const root = new ListModel(), changes = root.vmfChanges;
    const listen = changes.addListener.bind(changes);
    let attached = 0, detached = 0;
    changes.addListener = (listener, scope) => {
        const remove = listen(listener, scope);
        attached++;
        return () => { detached++; remove(); };
    };
    Graph.findUsages(root, root);
    check(attached === 0, "scan subscribed");
    const index = Graph.indexReferences(root.asReadOnly());
    check(attached === 1 && detached === 0, "one subscription to the backing root");
    index.close();
    index.close();
    check(detached === 1, "close unsubscribes exactly once");
}

occurrences();
sets();
graph();
incremental();
lifecycle();
