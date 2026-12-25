import * as vmf from "@mihosoft/vmf-runtime";
import { UndoHistory, ChangeRecorder, type EditBatch, type ModelChange } from "@mihosoft/vmf-runtime";
import { ListChild, ListChildProperties, ListModel, Reference } from "./build/generated/eu/mihosoft/vmf/portable/equality/model.g.js";
import { Bin, Binding, Catalog, Inventory, Item, Member, Part, Product, Rate, Roster, Stock, Team } from "./build/generated/eu/mihosoft/vmf/portable/collections/model.g.js";
import { Directory, EntityOneB, EntityOneC, EntityTwoB, EntityTwoC, Partner } from "./build/generated/eu/mihosoft/vmf/portable/references/model.g.js";
import { Catalog as Document, Section } from "./build/generated/eu/mihosoft/vmf/portable/documents/model.g.js";
import { Box, Node } from "./build/generated/eu/mihosoft/vmf/portable/tree/model.g.js";
import * as q from "./build/generated/eu/mihosoft/vmf/portable/delegation/model.g.js";
import { bindings, replacements } from "./hosts/delegation.js";
import { Row, Sheet, Workbook } from "./build/generated/eu/mihosoft/vmf/portable/validation/model.g.js";

function check(ok: boolean, message: string): void {
    if (!ok) throw new Error(message);
}

function expectFailure(action: () => void, expected: unknown): void {
    try {
        action();
    } catch (error) {
        check(error === expected, "first failure must propagate");
        return;
    }
    throw new Error("Missing failure");
}

function values(batch: EditBatch): string {
    return batch.changes.map(change => change.newValue).join(",");
}

// Only model changes expose a public edit boundary. A free function used to
// bypass root checks, completion and history, even when named "edit".
function editApi(): void {
    check(!("edit" in vmf) && !("atomicEdit" in vmf), "ambiguous module-level edit export");
    const root = new Node(), changes = root.vmfChanges;
    const history = UndoHistory.open(root);
    let entered = false;
    const asyncAction = async () => { entered = true; };
    for (const invoke of [() => changes.edit(asyncAction), () => changes.atomicEdit(asyncAction)]) {
        let rejected = false;
        try { invoke(); } catch (error) { rejected = error instanceof TypeError; }
        check(rejected && !entered && !changes.isEditing && !history.canUndo, "async callback entered an edit");
    }
    const deferred = () => { root.name = "Applied"; return Promise.resolve(); };
    let failures = 0;
    try { changes.atomicEdit(deferred); } catch (error) { if (error instanceof TypeError) failures++; }
    check(!root.name && !history.canUndo, "promise must roll back an atomic edit");
    try { changes.edit(deferred); } catch (error) { if (error instanceof TypeError) failures++; }
    check(failures === 2 && root.name === "Applied" && history.canUndo, "ordinary edit keeps the synchronous prefix");
    history.close();
}

// U1-U2. A move can expose different inverse events to each recursive observer.
function move(): void {
    const left = new ListModel(), right = new ListModel(), child = new ListChild(), external = new Reference();
    child.parent = left;
    child.reference = external;
    const roots = [left, right, child];
    const live = roots.map((): ModelChange[] => []);
    const batches = roots.map((): EditBatch[] => []);
    for (const [i, root] of roots.entries()) {
        root.vmfChanges.addListener(event => live[i].push(event));
        root.vmfChanges.afterEdit(batch => {
            check(!root.vmfChanges.isEditing && child.parent === right && child.name === "Final", "settled state");
            batches[i].push(batch);
        });
    }
    left.vmfChanges.edit(() => right.vmfChanges.edit(() => {
        child.vmfChanges.edit(() => {
            child.parent = right;
            child.name = "Final";
            external.name = "Outside";
        });
        check(batches[2].length === 1 && !batches[0].length && !batches[1].length, "independent roots");
    }));
    for (const i of roots.keys()) {
        const events = batches[i][0].changes;
        check(batches[i].length === 1 && events.length === live[i].length, "one full batch");
        check(events.every((e, j) => e.source !== external && e.source === live[i][j].source
            && e.property === live[i][j].property && e.kind === live[i][j].kind), "recursive visibility");
        check(Object.isFrozen(batches[i][0]) && Object.isFrozen(events) && events.every(Object.isFrozen), "read-only");
    }
    const removal = batches[0][0].changes[0];
    check(removal.kind === "remove" && removal.values?.[0] === child && Object.isFrozen(removal.values), "old owner");
    check(batches[1][0].changes.some(e => e.kind === "add" && e.values?.[0] === child), "new owner");
    check(batches[2][0].changes.some(e => e.property === "parent" && e.newValue === right), "inverse");
}

// U1, U2, U5. Ancestor delivery can be nested even though the batch is causal.
function causal(record: boolean): void {
    const root = new ListModel(), child = new ListChild(), changes = root.vmfChanges;
    child.parent = root;
    child.name = "A";
    const live: unknown[] = [], batches: EditBatch[] = [];
    const stop = changes.afterEdit(batch => batches.push(batch));
    changes.addListener(event => live.push(event.newValue));
    const off = child.vmfChanges.addListener(event => {
        if (event.newValue === "B") child.name = "A";
    });
    if (record) changes.start();
    const result = changes.edit(() => changes.edit(() => {
        child.name = "B";
        check(changes.isEditing && !batches.length, "nested scope");
        return 42;
    }));
    off();
    check(result === 42 && live.join(",") === "A,B" && values(batches[0]) === "B,A", "causal order");
    const selected = ListChildProperties.name.select(batches[0].changes[0]);
    check(selected?.source === child && selected.newValue === "B", "typed selection from a batch");
    check(changes.isRecording === record && changes.history.length === (record ? 2 : 0), "independent recording");
    if (record) {
        changes.stop();
        const [first, second] = changes.history;
        changes.edit(() => { second.undo(); first.undo(); });
        changes.edit(() => { first.redo(); second.redo(); });
        check(batches.length === 3 && batches.every(b => values(b) === "B,A"), "undo/redo");
    }
    stop();
    changes.edit(() => { child.name = "Unobserved"; });
    check(batches.length === (record ? 3 : 1), "closed");
}

// U3. Distinguish duplicate registrations and snapshot recipients before dispatch.
function subscriptions(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    const collect = (batch: EditBatch) => batches.push(batch);
    let cancel = () => {};
    changes.edit(() => {
        changes.afterEdit(batch => { cancel(); collect(batch); });
        changes.edit(() => { root.name = "Too early"; });
    });
    root.name = "Unscoped";
    changes.edit(() => {});
    check(!batches.length, "no late, empty or unscoped batch");
    const off = changes.afterEdit(collect);
    cancel = changes.afterEdit(collect);
    changes.edit(() => {
        root.name = "First";
        off(); off();
        changes.afterEdit(collect);
    });
    check(batches.length === 2 && batches[0] === batches[1], "fixed recipients");
    changes.edit(() => { root.name = "Second"; });
    check(batches.length === 4 && batches[2] === batches[3], "late subscription");
}

// A successful atomic block contributes its committed events and one existing undo unit.
function atomic(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    changes.start();
    changes.afterEdit(batch => batches.push(batch));
    changes.edit(() => {
        root.vmfChanges.atomicEdit(() => {
            root.name = "A";
            root.name = "B";
        });
        try {
            changes.edit(() => { root.name = "C"; throw new Error("handled"); });
        } catch {
            check(root.name === "C", "caught failure keeps the applied change");
        }
    });
    changes.stop();
    check(batches.length === 1 && !batches[0].failed && values(batches[0]) === "A,B,C", "handled failure");
    check(changes.history.length === 2 && changes.history[0].changes.length === 2, "atomic history grouping");
}

// U4. Live failures, completion failures, partial state, reentry and atomic rollback.
function failures(): void {
    const root = new ListModel(), changes = root.vmfChanges, batches: EditBatch[] = [];
    const live = Object.freeze(new Error("live")), completion = new Error("completion");
    const off = changes.addListener(() => { throw live; });
    const first = changes.afterEdit(() => { throw completion; });
    changes.afterEdit(batch => batches.push(batch));
    expectFailure(() => changes.edit(() => { root.name = "Partial"; }), live);
    check(root.name === "Partial" && batches[0].failure === live && batches[0].failed, "partial action");
    check(changes.suppressedErrors(live)[0] === completion, "later failure");
    off();
    expectFailure(() => changes.edit(() => { root.name = "Success"; }), completion);
    check(!batches[1].failed && !changes.isEditing, "completion failure does not revise status");
    first();
    expectFailure(() => changes.edit(() => root.vmfChanges.atomicEdit(() => {
        root.name = "Rolled back";
        throw live;
    })), live);
    check(root.name === "Success" && batches.length === 2, "atomic rollback stays silent");
    changes.afterEdit(batch => {
        if (root.name === "Outer") {
            root.name = "Unscoped";
            changes.edit(() => { root.name = "Inner"; });
            check(values(batch) === "Outer", "immutable in-flight batch");
        }
    });
    changes.edit(() => { root.name = "Outer"; });
    check(batches.length === 4 && values(batches[3]) === "Inner", "fresh scope");
    const last = changes.afterEdit(() => { throw completion; });
    expectFailure(() => changes.edit(() => { root.name = "Applied"; throw undefined; }), undefined);
    check(changes.suppressedErrors(undefined)[0] === completion, "primitive throw retains later failures");
    last();
    check(batches[4].failed && root.name === "Applied", "primitive failure");
}

function liveHistory(): void {
    const root = new ListModel(), child = new ListChild(), external = new ListModel();
    const changes = root.vmfChanges, history = UndoHistory.open(root);
    const batches: EditBatch[] = [], cursors: boolean[] = [], inverse: boolean[] = [], fresh: boolean[] = [];
    child.vmfChanges.addListener(event => {
        if (event.property !== "parent") return;
        inverse.push(!!event.isReplay);
        if (event.isReplay) external.name = "derived" + inverse.length;
    });
    external.vmfChanges.addListener(event => fresh.push(!!event.isReplay));
    changes.afterEdit(batch => { batches.push(batch); cursors.push(history.canUndo); });
    changes.edit(() => { child.parent = root; child.name = "Inspect"; });
    check(history.undo() === "applied" && !child.parent, "undo");
    const error = new Error("failed");
    expectFailure(() => root.vmfChanges.atomicEdit(() => { root.name = "discard"; throw error; }), error);
    check(history.canRedo && !history.canUndo && !root.name, "rollback preserves redo");
    check(history.redo() === "applied" && child.parent === root, "redo");
    check(cursors.join() === "true,false,true", "move before completion");
    check(batches[0].changes.every(c => !c.isReplay) &&
        batches.slice(1).every(batch => batch.changes.every(c => !!c.isReplay)), "replay batches");
    check(inverse.join() === "false,true,true" && fresh.join() === "false,false", "inverse and listener flags");
    expectFailure(() => changes.edit(() => { child.name = "Applied"; throw error; }), error);
    check(batches[3].failure === error && history.undo() === "applied" && child.name === "Inspect", "partial step");
    const off = changes.addListener(() => { throw error; });
    expectFailure(() => history.redo(), error);
    off();
    check(history.canUndo && !history.canRedo && child.name === "Applied", "delivery failed after full replay");
    history.close();
}

function atomicMembership(): void {
    const root = new Roster(), ports = root.ports;
    ports.putAll([["a", 1], ["b", null], ["c", 3]]);
    root.tags.add("before");
    root.stages.addAll(["a", "b"]);
    const first = new Member(), second = new Member();
    root.members.add(first);
    root.members.add(second);
    root.selected.add(first);
    root.queue.add(first);
    const left = new Bin(), right = new Bin(), item = new Part();
    root.bins.add(left);
    root.bins.add(right);
    left.items.add(item);
    const events: ModelChange[] = [], batches: EditBatch[] = [];
    root.vmfChanges.addListener(e => events.push(e));
    root.vmfChanges.afterEdit(e => batches.push(e));
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    const edit = () => {
        ports.remove("b");
        ports.put("d", 4);
        root.tags.add("after");
        root.stages.add("c");
        root.selected.add(second);
        root.queue.add(second);
        right.items.add(item);
        check(item.bin === right && root.selected.count === 2 && !events.length, "tentative membership");
    };
    const cancel = Error("cancel");
    expectFailure(() => root.vmfChanges.atomicEdit(() => {
        ports.put("a", 17);
        root.tags.remove("before");
        edit();
        ports.clear();
        root.tags.clear();
        root.queue.clear();
        throw cancel;
    }), cancel);
    check(ports === root.ports && [...ports.keys()].join() === "a,b,c" && ports.get("a") === 1 && ports.get("b") === null, "null and order");
    check([...root.tags].join() === "before" && [...root.stages].join() === "a,b" && item.bin === left, "membership rollback");
    check(left.items.contains(item) && root.queue.at(0) === first && !root.selected.contains(second), "identity rollback");
    check(!events.length && !batches.length && !recorder.changes.length && !history.canUndo, "silent membership rollback");
    root.vmfChanges.atomicEdit(edit);
    check(batches.length === 1 && events.length > 0, "membership completion");
    check(history.undo() === "applied" && !history.canUndo && item.bin === left, "undo membership");
    check(ports.has("b") && !ports.has("d") && !root.tags.contains("after") && root.stages.count === 2, "undo scalar membership");
    check(root.queue.count === 1 && !root.selected.contains(second), "undo identity membership");
    check(history.redo() === "applied" && item.bin === right && root.selected.contains(second), "redo membership");
    history.close();
    recorder.close();
}

function outside(action: () => void): void {
    try { action(); } catch (error) {
        check(error instanceof Error && error.message.includes("atomic root"), "expected endpoint rejection");
        return;
    }
    throw new Error("Cross-root link accepted");
}

function atomicKeys(): void {
    const root = new Inventory(), left = new Stock(), right = new Stock();
    root.stores.add(left);
    root.stores.add(right);
    function product(sku: string): Product {
        const item = new Product();
        item.sku = sku;
        return item;
    }
    const one = product("a"), two = product("b");
    left.items.add(one);
    left.items.add(two);
    right.items.add(product("c"));
    const x = new Item(), y = new Item(), z = new Item();
    const first = new Binding(), second = new Binding();
    first.target = x;
    second.target = y;
    left.bindings.add(first);
    left.bindings.add(second);
    const positive = new Rate(), negative = new Rate(), nan = new Rate();
    negative.code = -0;
    nan.code = NaN;
    root.rates.add(positive);
    root.rates.add(nan);
    let events = 0, batches = 0;
    root.vmfChanges.addListener(() => events++);
    root.vmfChanges.afterEdit(() => batches++);

    function edit(): void {
        one.sku = "new";
        right.items.add(one);
        first.target = z;
        root.rates.add(negative);
        check(one.stock === right && right.findItemsBySku("new") === one, "moved key");
        check(!left.findBindingsByTarget(x) && left.findBindingsByTarget(z) === first, "identity key");
        check(root.findRatesByCode(-0) === negative && root.findRatesByCode(0) === positive, "signed zero keys");
        check(!events && !batches, "early delivery");
    }
    function restored(): void {
        check(one.stock === left && left.items.at(0) === one && left.items.at(1) === two, "owners and order");
        check(left.findItemsBySku("a") === one && right.items.count === 1, "key rollback");
        check(left.findBindingsByTarget(x) === first && left.findBindingsByTarget(y) === second, "identity rollback");
        check(!root.findRatesByCode(-0) && root.findRatesByCode(NaN) === nan, "floating key rollback");
    }
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    for (const invalid of [
        () => one.sku = "c", () => one.sku = null, () => first.target = y,
        () => left.items.add(product("b")), () => right.items.add(new Product()),
        () => { two.sku = "c"; right.items.add(two); },
        () => negative.code = 0, () => negative.code = NaN,
    ]) {
        try {
            root.vmfChanges.atomicEdit(() => { edit(); invalid(); });
            throw new Error("Invalid key accepted");
        } catch (error) {
            if (!/keyed entry|already has this/i.test(String(error))) throw error;
        }
        restored();
        check(!history.canUndo && !events && !batches && !recorder.changes.length, "key failure leaked");
    }
    root.vmfChanges.atomicEdit(edit);
    check(batches === 1 && history.undo() === "applied" && !history.canUndo, "one keyed step");
    restored();
    check(history.redo() === "applied" && one.stock === right && first.target === z, "redo keyed step");
    history.close();
    recorder.close();
    const saved = ChangeRecorder.capture(root, () => root.vmfChanges.atomicEdit(() => {
        one.sku = "free";
        one.stock = left;
    }));
    check(saved.canUndo, "fresh key");
    right.items.add(product("new"));
    check(!saved.canUndo, "claimed key makes undo stale");
    events = 0;
    try {
        saved.undo();
        throw new Error("Stale undo accepted");
    } catch (error) {
        if (!(error instanceof Error && error.message === "Stale model edit.")) throw error;
    }
    check(!events && one.stock === left && left.findItemsBySku("free") === one, "no partial undo");
}

function atomicOpposites(): void {
    const root = new Directory(), a = new Partner(), b = new Partner(), c = new Partner(), d = new Partner();
    for (const partner of [a, b, c, d]) root.people.add(partner);
    a.partner = b;
    c.partner = d;
    const source = new EntityOneB(), other = new EntityOneB(), old = new EntityTwoB(), next = new EntityTwoB();
    root.sources.add(source);
    root.sources.add(other);
    root.targets.add(old);
    root.targets.add(next);
    source.ref = old;
    other.ref = old;
    const left = new EntityOneC(), right = new EntityTwoC();
    root.left.add(left);
    root.right.add(right);
    const outsider = new Partner(), linked = new Partner();
    root.people.add(linked);
    linked.partner = outsider;
    const seen: ModelChange[] = [], batches: EditBatch[] = [];
    root.vmfChanges.addListener(e => seen.push(e));
    root.vmfChanges.afterEdit(e => batches.push(e));
    const history = UndoHistory.open(root), cancel = Error("cancel");
    const edit = () => {
        a.partner = c;
        check(b.partner === null && d.partner === null && c.partner === a, "displaced partners");
        b.partner = d;
        source.ref = next;
        left.refs.add(right);
        check(next.refs.at(0) === source && old.refs.at(0) === other && right.refs.at(0) === left && !seen.length, "tentative opposites");
    };
    const restored = () => {
        check(a.partner === b && b.partner === a && c.partner === d && d.partner === c, "both pairs");
        check(source.ref === old && old.refs.at(0) === source && !next.refs.count, "original incoming position");
        check(!left.refs.count && !right.refs.count, "both lists");
    };
    expectFailure(() => root.vmfChanges.atomicEdit(() => { edit(); throw cancel; }), cancel);
    restored();
    outside(() => root.vmfChanges.atomicEdit(() => { a.partner = outsider; }));
    outside(() => root.vmfChanges.atomicEdit(() => { a.partner = linked; }));
    restored();
    check(linked.partner === outsider && outsider.partner === linked && !seen.length && !batches.length && !history.canUndo, "isolated pairs");
    root.vmfChanges.atomicEdit(edit);
    check(batches.length === 1 && seen.length > 0, "reciprocal completion");
    check(history.undo() === "applied" && !history.canUndo, "undo opposites");
    restored();
    check(history.redo() === "applied" && a.partner === c && b.partner === d && source.ref === next && right.refs.at(0) === left, "redo opposites");
    history.close();

    const release = ChangeRecorder.capture(root, () => root.vmfChanges.atomicEdit(() => { a.partner = null; }));
    check(release.canUndo, "released pair is restorable");
    const newcomer = new Partner();
    newcomer.partner = c;
    check(!release.canUndo && c.partner === newcomer && a.partner === null, "preserve newer pair");

    const roster = new Roster(), member = new Member(), team = new Team();
    roster.teams.add(team);
    const secondTeam = new Team();
    roster.teams.add(secondTeam);
    roster.members.add(member);
    const h = UndoHistory.open(roster);
    outside(() => roster.vmfChanges.atomicEdit(() => { team.members.add(new Member()); }));
    expectFailure(() => roster.vmfChanges.atomicEdit(() => {
        team.members.add(member);
        check(member.teams.at(0) === team, "inverse list");
        throw cancel;
    }), cancel);
    check(!team.members.count && !member.teams.count && !h.canUndo, "inverse membership rollback");
    roster.vmfChanges.atomicEdit(() => { member.teams.add(team); });
    check(team.members.contains(member), "inverse set");
    check(h.undo() === "applied" && !team.members.count && !member.teams.count, "undo two ends");
    check(h.redo() === "applied" && team.members.contains(member), "redo two ends");
    roster.vmfChanges.atomicEdit(() => {
        member.teams.removeAt(0);
        secondTeam.members.add(member);
    });
    check(h.undo() === "applied" && member.teams.at(0) === team, "undo edit from both ends");
    check(h.redo() === "applied" && member.teams.at(0) === secondTeam, "redo edit from both ends");
    h.close();
}

function listMinima(): void {
    const book = new Workbook(), left = new Sheet(), right = new Sheet();
    book.sheets.add(left);
    book.sheets.add(right);
    const { columns, rows } = left;
    const a = new Row(), b = new Row();
    a.label = "A";
    b.label = "B";
    columns.add("Title");
    rows.add(a);
    rows.add(b);
    right.columns.add("Title");
    right.rows.add(new Row());
    right.rows.add(new Row());
    const history = UndoHistory.open(book), changes = book.vmfChanges;
    changes.atomicEdit(() => {
        columns.clear();
        rows.clear();
        columns.add("Name");
        rows.add(b);
        rows.add(a);
        book.requireValid();
    });
    check(history.undo() === "applied" && !history.canUndo, "one step for both lists");
    check([...columns].join() === "Title" && rows.count === 2 && rows.at(0) === a && rows.at(1) === b, "undo refill");

    const events: string[] = [], recorder = ChangeRecorder.open(book);
    changes.addListener(c => events.push(c.property));
    changes.afterEdit(() => events.push("batch"));
    try {
        changes.atomicEdit(() => {
            columns.clear();
            a.sheet = right;
            book.requireValid();
        });
        throw new Error("Undersized lists accepted");
    } catch (error) {
        if (!(error instanceof vmf.ModelValidationError) || error.issues.length !== 2) throw error;
    }
    check(!events.length && !recorder.changes.length && !history.canUndo && history.canRedo, "silent validation failure");
    check([...columns].join() === "Title" && rows.count === 2 && rows.at(0) === a && rows.at(1) === b, "rollback order");
    check(a.sheet === left && b.sheet === left && right.rows.count === 2, "rollback parent links");
    recorder.close();
    check(history.redo() === "applied" && !history.canRedo, "redo preserved");
    check([...columns].join() === "Name" && rows.count === 2 && rows.at(0) === b && rows.at(1) === a, "redo refill");
    check(a.sheet === left && b.sheet === left, "redo parent links");

    changes.atomicEdit(() => columns.clear());
    check(!columns.count && book.validate().length === 1, "draft without explicit validation");
    history.close();
}

function atomicMoves(): void {
    try {
        new Catalog().vmfChanges.atomicEdit(() => { throw new Error("Unsupported root entered the body"); });
        throw new Error("Unsupported root accepted");
    } catch (failure) {
        check(String(failure).includes("supported generated"), "reject before the body runs");
    }
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    child.name = "Draft";
    child.parent = left;
    const history = UndoHistory.open(root), batches: EditBatch[] = [], observed: string[] = [];
    root.vmfChanges.afterEdit(batch => batches.push(batch));
    left.vmfChanges.addListener(e => { if (e.property === "name") observed.push("left:" + child.name); });
    right.vmfChanges.addListener(e => { if (e.property === "name") observed.push("right:" + child.name); });
    root.vmfChanges.atomicEdit(() => {
        child.name = "Moving";
        child.parent = right;
        root.vmfChanges.atomicEdit(() => { child.name = "Moved"; });
        check(!batches.length && !observed.length, "early delivery");
    });
    check(observed.join() === "left:Moved,right:Moved" && batches.length === 1, "late delivery to the original parent");
    check(history.undo() === "applied" && !history.canUndo && child.parent === left && child.name === "Draft", "undo move");
    check(history.redo() === "applied" && child.parent === right && String(child.name) === "Moved", "redo move");
    history.close();
    const last = new Box(), inner = new Box(), outer = new Box(), error = Error("cancel");
    inner.inner = last;
    outer.inner = inner;
    const slots = UndoHistory.open(outer);
    expectFailure(() => outer.vmfChanges.atomicEdit(() => { outer.inner = last; throw error; }), error);
    check(last.outer === inner && inner.outer === outer && !slots.canUndo, "restore links");
    outer.vmfChanges.atomicEdit(() => { outer.inner = last; });
    check(last.outer === outer && inner.outer === null, "promote");
    check(slots.undo() === "applied" && inner.inner === last && outer.inner === inner, "undo promotion");
    slots.close();
}

function failedMove(): void {
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    child.name = "Draft";
    const original = left.children;
    for (const item of [new Node(), child, new Node()]) original.add(item);
    const changes = root.vmfChanges, batches: EditBatch[] = [], moves: number[] = [];
    left.vmfChanges.addListener(() => moves.push(original.count), "local");
    changes.afterEdit(batch => batches.push(batch));
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    const error = Error("cancel");
    const move = () => {
        child.name = "Moved";
        child.parent = right;
        check(child.parent === right && right.children.at(0) === child && !batches.length, "inside move");
        throw error;
    };
    expectFailure(() => changes.atomicEdit(move), error);
    check(!moves.length && !batches.length && !history.canUndo && !recorder.changes.length
        && child.parent === left && original.at(1) === child && child.name === "Draft", "silent rollback");
    expectFailure(() => changes.edit(move), error);
    check(moves.join() === "2" && batches.length === 1 && batches[0].failure === error
        && child.parent === right && child.name === "Moved", "failed move stays live");
    check(history.undo() === "applied" && !history.canUndo && moves.join() === "2,3"
        && child.parent === left && original.at(1) === child && child.name === "Draft", "visible undo");
    check(history.redo() === "applied" && child.parent === right && child.name === "Moved"
        && batches.length === 3, "redo failed move");
    recorder.close();
    history.close();
}

function deferredCapture(): void {
    const root = new ListModel(), other = new ListModel(), child = new ListChild();
    child.parent = root;
    child.name = "Draft";
    const history = UndoHistory.open(root), recorder = ChangeRecorder.open(root);
    const unrelated = ChangeRecorder.open(other);
    const detach = () => {
        child.name = "Published";
        root.children.removeAt(0);
    };
    const error = new Error("rollback");
    expectFailure(() => other.vmfChanges.atomicEdit(() => { detach(); throw error; }), error);
    check(!history.canUndo && !recorder.changes.length && child.parent === root, "rollback drops pending captures");
    other.vmfChanges.atomicEdit(detach);
    check(!unrelated.changes.length, "atomic origin does not own edits to another tree");
    check(recorder.changes.filter(c => c.property === "name").length === 1, "record before detachment once");
    recorder.clear();
    check(history.undo() === "applied" && child.parent === root && child.name === "Draft", "undo atomic detach");
    recorder.clear();
    check(history.redo() === "applied" && !child.parent, "redo atomic detach");
    const saved = recorder.publishTransaction();
    recorder.close();
    history.close();
    unrelated.close();
    saved.undo();
    check(root.children.at(0) === child && child.name === "Draft", "recorder retains replay before detachment");
    root.children.add(new ListChild());
    const move = ChangeRecorder.capture(root, () => root.children.move(0, 1));
    move.undo();
    move.redo();
    check(root.children.at(1) === child, "move projects removal before insertion");
}

function replayAcrossParents(): void {
    const root = new Node(), left = new Node(), right = new Node(), child = new Node();
    root.children.add(left);
    root.children.add(right);
    left.children.add(child);
    child.name = "old";
    const rename = ChangeRecorder.capture(child, () => { child.name = "new"; });
    const sequence = ChangeRecorder.capture(root, () => {
        rename.undo();
        right.children.add(child);
        rename.redo();
    });
    const a = ChangeRecorder.open(left), b = ChangeRecorder.open(right);
    sequence.undo();
    const names = (r: ChangeRecorder) => r.changes.filter(c => c.property === "name").map(c => c.newValue);
    check(names(a).join() === "new" && names(b).join() === "old", "each owner records only its own rename");
    a.close();
    b.close();
}

function sessions(): void {
    const root = new ListModel();
    root.name = "start";
    const history = UndoHistory.open(root, 2);
    let rejected = false;
    try { UndoHistory.open(root); } catch { rejected = true; }
    check(rejected, "one undo owner");
    root.vmfChanges.atomicEdit(() => {
        let blocked = false;
        try { ChangeRecorder.capture(root, () => { root.name = "missed"; }); }
        catch { blocked = true; }
        check(blocked && root.name === "start", "a capture cannot finish before atomic delivery");
    });
    const recorder = ChangeRecorder.open(root);
    const tx = ChangeRecorder.capture(root, () => {
        root.name = "one";
        root.name = "two";
    });
    check(history.undo() === "applied" && root.name === "one", "independent steps");
    check(recorder.changes.length === 3 && recorder.publishTransaction().changes.length === 3, "record undo");
    check(recorder.publishTransaction().changes.length === 0 && recorder.transactions.length === 1, "empty");
    recorder.close();
    check(history.redo() === "applied", "closing capture preserves redo");
    history.close();
    const next = UndoHistory.open(root);
    history.close();
    check(!next.canUndo, "fresh history");
    tx.undo();
    check(root.name === "start" && next.canUndo, "detached transaction");
    next.close();
    tx.redo();
    check(root.name === "two", "checked redo");
}

function queries(): void {
    q.installModelBindings(bindings);
    const panel = new q.Panel(), reading = new q.Reading();
    panel.readings.add(reading);
    const method = vmf.modelTypeOf(reading).method("doubled")!;
    let events = 0;
    panel.vmfChanges.addListener(() => events++);
    const history = UndoHistory.open(panel);
    const abort = new Error("abort");
    for (const count of [-1, -2, 3]) {
        let rejected = false;
        try {
            panel.vmfChanges.atomicEdit(() => {
                reading.count = count;
                check(reading.doubled() === 6 && method.invoke(reading) === 6, "tentative query");
                throw abort;
            });
        } catch (error) {
            rejected = count === 3 ? error === abort : String(error).includes("delegated query");
        }
        check(rejected && !history.canUndo && !events && reading.count === 0 && ![...reading.notes].length, "query rollback");
    }
    panel.vmfChanges.atomicEdit(() => reading.count = 3);
    check(events === 1 && reading.doubled() === 6, "committed query");
    check(history.undo() === "applied" && reading.doubled() === 0, "query after undo");
    check(history.redo() === "applied" && reading.doubled() === 6, "query after redo");
    history.close();
    const square = new q.Square(), other = new q.Counter();
    square.vmfChanges.atomicEdit(() => { square.name = "A"; check(square.describe() === "shape A", "inherited"); });
    let entered = false;
    const body = () => { entered = true; };
    for (const action of [
        () => reading.replaceBehavior({ doubled: () => -1 }),
        () => panel.vmfChanges.atomicEdit(() => vmf.replaceBehavior(other, replacements.AlternativeCounter())),
        () => new q.Gallery().vmfChanges.atomicEdit(body),
        () => new q.Tile().vmfChanges.atomicEdit(body),
        () => other.vmfChanges.atomicEdit(body),
    ]) {
        let rejected = false;
        try { action(); } catch { rejected = true; }
        check(rejected && !entered && reading.doubled() === 6 && other.add(1) === 6, "unsafe binding");
    }
}

function observeNewChild(): void {
    for (const first of [true, false]) {
        const owner = new Box(), old = new Box(), next = new Box();
        owner.inner = old;
        next.name = "before";
        const listen = () => owner.vmfChanges.addListener(e => {
            if (!e.isReplay && e.property === "inner" && owner.inner === next) next.name = "during";
        }, "local");
        if (first) listen();
        const h = UndoHistory.open(owner);
        if (!first) listen();
        owner.vmfChanges.edit(() => { owner.inner = next; });
        check(next.name === "during" && h.undo() === "applied" && owner.inner === old, "restore old child");
        check(next.name === "before" && !next.outer, "undo edit by attachment listener");
        check(h.redo() === "applied" && owner.inner === next && next.outer === owner && next.name === "during", "redo child");
        h.close();
    }
}

function maintainedSlot(atomic: boolean): void {
    const owner = new Box(), a = new Box(), b = new Box(), changes = owner.vmfChanges;
    const calls: unknown[] = [], events: string[] = [], abort = new Error("cancel");
    changes.addListener(e => {
        if (e.isReplay) return;
        check(!owner.inner || owner.inner.name === "ready", "partial child");
        events.push(e.property);
    });
    let rejected = false;
    try { changes.maintain("outer", () => {}); } catch (error) { rejected = error instanceof TypeError; }
    check(rejected, "container accepted");
    changes.maintain("inner", e => {
        const old = e.oldValue as Box | null, next = e.newValue as Box | null;
        check(e.source === owner && e.property === "inner" && owner.inner === next, "slot identity");
        check(!old?.outer && (!next || next.outer === owner), "incomplete links");
        calls.push(old, next);
        owner.name = !next ? "empty" : "full";
        if (next) next.name = "ready";
        if (next === b && !old) throw abort;
    });
    const h = UndoHistory.open(owner), r = ChangeRecorder.open(owner);
    if (atomic) for (const caught of [true, false]) {
        expectFailure(() => changes.atomicEdit(() => {
            if (caught) {
                try { owner.inner = b; } catch (error) { check(error === abort, "rule error"); }
            } else { owner.inner = a; throw abort; }
        }), abort);
        check(!owner.inner && !owner.name && !a.outer && !b.outer && !a.name && !b.name, "rollback links and metadata");
        check(!events.length && !r.changes.length && !h.canUndo, "leaked slot edit");
        calls.length = 0;
    }
    b.name = "ready";
    const body = () => {
        owner.inner = a;
        check(owner.name === "full" && a.name === b.name, "maintenance before next write");
        owner.inner = a;
        owner.inner = b;
        owner.inner = null;
        check(owner.name === "empty" && !events.length === atomic, "slot delivery");
    };
    if (atomic) changes.atomicEdit(body);
    else changes.edit(body);
    check(calls.length === 6 && [null, a, a, b, b, null].every((v, i) => calls[i] === v), "effective writes");
    check(!!events.length && r.changes.length === 3, "one recorder item per slot change");
    check(h.undo() === "applied" && !h.canUndo && !owner.name && !a.name, "undo slot");
    check(h.redo() === "applied" && owner.name === "empty" && a.name === "ready", "redo slot");
    check(calls.length === 6 && !a.outer && !b.outer, "repeated rule on replay");
    expectFailure(() => changes.edit(() => { owner.inner = b; }), abort);
    check(owner.inner === b && b.outer === owner && owner.name === "full", "lost ordinary writes");
    check(h.undo() === "applied" && !owner.inner && owner.name === "empty", "undo live failure");
    r.close(); h.close();
}

function slotTransfer(): void {
    const child = new Section(), equal = new Section(), x = new Document(), y = new Document();
    x.main = child;
    y.main = equal;
    const order: string[] = [];
    x.vmfChanges.maintain("main", () => {
        check(!x.main && y.main === child, "incomplete move");
        x.title = "moved";
        order.push("source");
    });
    y.vmfChanges.maintain("main", e => {
        check(!x.main && e.oldValue === (!y.main ? child : equal), "transfer identity");
        order.push(!y.main ? "remove" : "destination");
    });
    y.vmfChanges.edit(() => { y.main = child; });
    y.vmfChanges.atomicEdit(() => { y.sections.add(child); });
    check(!y.main && y.sections.at(0) === child && x.title === "moved", "slot to list");
    check(order.join() === "source,destination,remove", "implicit removal order");

    const doc = new Document(), section = new Section();
    doc.sections.add(section);
    doc.vmfChanges.maintain("main", () => {
        check(!doc.sections.count, "old list still owns child");
        section.name = "front";
    });
    const h = UndoHistory.open(doc), r = ChangeRecorder.open(doc);
    doc.vmfChanges.atomicEdit(() => { doc.main = section; });
    check(r.changes.length === 1 && section.name === "front", "split list to slot transfer");
    check(h.undo() === "applied" && !doc.main && doc.sections.at(0) === section && !section.name, "undo transfer");
    check(h.redo() === "applied" && doc.main === section, "redo transfer");
    r.close(); h.close();
}

function maintenance(): void {
    const doc = new q.Reading(), changes = doc.vmfChanges;
    doc.notes.addAll(["a", "b", "c", "d"]);
    doc.spellings.addAll(["A", "B", "C", "D"]);
    const events: string[] = [], calls: unknown[] = [], batches: EditBatch[] = [];
    const abort = new Error("cancel");
    changes.addListener(c => {
        check(doc.notes.count === doc.spellings.count && doc.key === (doc.name?.trim() ?? null), "partial maintenance");
        events.push(c.property);
    });
    changes.afterEdit(batch => batches.push(batch));
    changes.maintain("name", () => {
        doc.key = doc.name!.trim();
        if (doc.key === "bad") throw abort;
    });
    const off = changes.maintain("notes", c => {
        calls.push(c.values![0]);
        doc.spellings.removeAt(c.indices![0]);
    });
    const h = UndoHistory.open(doc), r = ChangeRecorder.open(doc);
    doc.name = " First ";
    check(doc.key === "First" && events.join() === "name,key", "ordinary maintenance");
    check(h.undo() === "applied" && !h.canUndo && doc.key === null, "one ordinary step");
    events.length = batches.length = 0;
    r.clear();
    for (const fromRule of [true, false]) {
        expectFailure(() => changes.atomicEdit(() => {
            doc.notes.removeAt(1);
            doc.name = fromRule ? "bad" : " ok ";
            if (!fromRule) throw abort;
        }), abort);
        check(!events.length && !batches.length && !r.changes.length && !h.canUndo && h.canRedo, "rollback leaked");
        check(doc.name === null && doc.key === null && doc.notes.count === 4 && doc.spellings.count === 4, "restored");
    }
    calls.length = 0;
    changes.atomicEdit(() => {
        doc.notes.removeAt(1);
        check(doc.spellings.at(1) === "C", "first splice");
        changes.atomicEdit(() => doc.notes.removeAt(1));
        check(!events.length && [...doc.spellings].join() === "A,D", "second splice");
    });
    check(events.join() === "notes,spellings,notes,spellings" && Number(batches.length) === 1, "operation order");
    const saved = r.publishTransaction();
    check(h.undo() === "applied" && !h.canUndo && doc.spellings.count === 4, "undo spellings");
    check(h.redo() === "applied" && [...doc.spellings].join() === "A,D", "redo spellings");
    check(r.changes.length === 6 && saved.changes.length === 2, "one recorder item per maintained change");
    saved.undo();
    check(doc.spellings.count === 4 && doc.notes.count === 4, "direct undo");
    saved.redo();
    check([...doc.spellings].join() === "A,D" && calls.join() === "b,c", "direct replay");
    off(); r.close(); h.close();
    expectFailure(() => changes.atomicEdit(() => {
        try { doc.name = "bad"; } catch (error) { check(error === abort, "rule error"); }
    }), abort);
    check(doc.key === null, "swallowed rule failure committed");
    changes.maintain("key", () => { doc.name = "cycle"; });
    let cycle = false;
    try { changes.atomicEdit(() => { doc.name = " new "; }); }
    catch (error) { cycle = String(error).includes("Cyclic"); }
    check(cycle && doc.name === null && doc.key === null, "feedback cycle");
}

function maintainedChildren(): void {
    const root = new q.Panel(), child = new q.Reading(), abort = new Error("cancel");
    child.vmfChanges.maintain("name", () => { child.key = child.name!.trim(); });
    root.vmfChanges.maintain("readings", () => {
        if (!root.readings.count) root.metadata.removeAt(0);
        else {
            const spelling = new q.Reading();
            spelling.name = "literal";
            root.metadata.add(spelling);
        }
    });
    const h = UndoHistory.open(root);
    const off = root.vmfChanges.addListener(() => { throw abort; });
    expectFailure(() => root.vmfChanges.atomicEdit(() => { root.readings.add(child); child.name = " next "; }), abort);
    off();
    const original = root.metadata.at(0);
    check(child.key === "next" && original.name === "literal", "observer failed after maintenance");
    expectFailure(() => root.vmfChanges.atomicEdit(() => { root.readings.removeAt(0); throw abort; }), abort);
    check(root.readings.at(0) === child && root.metadata.at(0) === original, "rollback restored children");
    check(h.undo() === "applied" && !h.canUndo && child.key === null, "undo child");
    check(!root.readings.count && !root.metadata.count, "undo metadata");
    check(h.redo() === "applied" && root.metadata.at(0) === original, "restore original metadata");
    check(child.key === "next" && original.name === "literal", "restored maintained values");
    h.close();
}

function outsideOwner(): void {
    const root = new q.Panel(), other = new q.Panel(), foreign = new q.Reading();
    other.readings.add(foreign);
    root.vmfChanges.maintain("readings", () => root.metadata.add(foreign));
    let rejected = false;
    try { root.vmfChanges.atomicEdit(() => root.readings.add(new q.Reading())); }
    catch (error) { rejected = String(error).includes("subtree"); }
    check(rejected && !root.readings.count && !root.metadata.count && other.readings.at(0) === foreign, "foreign owner");
}

outsideOwner();

maintainedChildren();

maintenance();
observeNewChild();
maintainedSlot(false);
maintainedSlot(true);
slotTransfer();

queries();

editApi();
atomicMembership();
atomicKeys();
atomicOpposites();
listMinima();
atomicMoves();
failedMove();
deferredCapture();
replayAcrossParents();
sessions();
liveHistory();
move();
causal(false);
causal(true);
subscriptions();
atomic();
failures();
