import { edit } from "@mihosoft/vmf-runtime";
import { ModelQuery, type LiveQuery, type QueryDelta } from "@mihosoft/vmf-query";
import { Gauge, GaugeProperties, ModelSnapshot as Plant, Panel } from "./probe/plant/model.g.js";
import {
    ModelSnapshot as Site, Station, StationProperties, Workshop, WorkshopSite,
} from "./eu/mihosoft/vmf/example/workshops/model.g.js";

function check(ok: boolean, label: string): void {
    if (!ok) throw new Error(label);
}

function expectFailure(action: () => void, expected?: Error): void {
    try { action(); } catch (error) {
        if (expected && error !== expected) throw error;
        return;
    }
    throw new Error("Missing failure");
}

function same<T>(left: readonly T[], right: readonly T[]): boolean {
    return left.length === right.length && left.every((item, i) => item === right[i]);
}

function gauge(value: number): Gauge {
    const item = new Gauge();
    item.levelMm = value;
    return item;
}

const level = GaugeProperties.levelMm;
const above = (value: number) => value > 80;
function readings(panel: Panel) {
    return ModelQuery.from(panel, Gauge, Plant.registry).warnWhen(level, above, "gauge.high", "Above 80");
}

// Compare with a fresh filter and a full application rule over every gauge after each mutation.
function probe(panel: Panel, high: LiveQuery<Gauge>, filter = (g: Gauge) => above(g.levelMm)) {
    const deltas: QueryDelta<Gauge>[] = [];
    high.onChanged(delta => deltas.push(delta));
    function verify(label: string): void {
        const all = panel.gauges.toArray();
        const matches = all.filter(filter);
        check(same(matches, high.items) && high.count === matches.length, label + ": membership");
        const warned = all.filter(g => above(g.levelMm));
        check(high.issues.length === warned.length && high.issues.every((issue, i) => {
            const item = warned[i], index = all.indexOf(item);
            return issue.object === item && issue.property === level.bind(item)
                && issue.path === "gauges[" + index + "].levelMm" && issue.modelPath === "/gauges/" + index + "/levelMm"
                && issue.severity === "warning" && issue.code === "gauge.high" && issue.message === "Above 80";
        }), label + ": diagnostics");
    }
    verify("initial");
    return (label: string, write: () => void) => {
        const old = high.items, issues = high.issues;
        write();
        verify(label);
        const added = high.items.filter(item => !old.includes(item));
        const removed = old.filter(item => !high.items.includes(item));
        const changed = issues.length !== high.issues.length || issues.some((issue, i) =>
            issue.object !== high.issues[i].object || issue.modelPath !== high.issues[i].modelPath);
        check(deltas.length === (added.length || removed.length || changed ? 1 : 0), label + ": delta count");
        for (const delta of deltas) {
            check(same(delta.added, added) && same(delta.removed, removed) && delta.issuesChanged === changed,
                label + ": delta");
            check(Object.isFrozen(delta) && Object.isFrozen(delta.added) && Object.isFrozen(delta.removed), label);
        }
        deltas.length = 0;
    };
}

function gauges(): void {
    const panel = new Panel(), a = gauge(70), b = gauge(90), twin = gauge(90);
    for (const item of [a, b, twin]) panel.gauges.add(item);
    const definition = readings(panel).where(level, above);
    const high = definition.observe(), stream = panel.vmfChanges;
    const step = probe(panel, high);
    check(high.count === 2 && Object.isFrozen(high.items) && Object.isFrozen(high.issues), "initial snapshot");
    const seen: number[] = [];
    const stop = level.subscribe(a, event => seen.push(event.newValue!));
    stream.start();
    step("transient", () => stream.edit(() => { a.levelMm = 90; a.levelMm = 70; }));
    step("swap", () => stream.edit(() => {
        a.levelMm = 90;
        stream.edit(() => { b.levelMm = 60; });
        check(same(high.items, [b, twin]), "last completed result during edit");
    }));
    stream.stop();
    stop();
    check(same(seen, [90, 70, 90]) && stream.history.length === 4, "ordinary events and history");
    const [,, first, second] = stream.history;
    step("undo", () => stream.edit(() => { second.undo(); first.undo(); }));
    step("redo", () => stream.edit(() => { first.redo(); second.redo(); }));
    step("unrelated", () => { a.id = "g1"; });
    const failure = new Error("partial");
    step("partial", () => expectFailure(() => stream.edit(() => { a.levelMm = 80; throw failure; }), failure));
    step("rollback", () => expectFailure(() => edit(panel, () => { a.levelMm = 85; throw failure; }), failure));
    step("ordinary", () => { a.levelMm = 81; });
    step("equal replacement", () => panel.gauges.set(2, gauge(90)));
    step("detached", () => { twin.levelMm = 60; });
    step("paths shift", () => panel.gauges.insert(0, twin));
    step("reattach", () => stream.edit(() => {
        panel.gauges.removeAt(0);
        twin.levelMm = 95;
        panel.gauges.insert(0, twin);
    }));
    step("reorder warnings", () => panel.gauges.move(0, 3));
    step("remove", () => panel.gauges.removeAt(3));
    step("reverse writes", () => stream.edit(() => { b.levelMm = 99; a.levelMm = 0; }));
    step("multiple removals", () => stream.edit(() => { panel.gauges.at(2).levelMm = 0; b.levelMm = 70; }));
    const unsubscribe = high.onChanged(() => { throw failure; });
    unsubscribe();
    unsubscribe();
    step("one observer left", () => { a.levelMm = 99; });
    expectFailure(() => stream.edit(() => definition.observe()));
    expectFailure(() => edit(panel, () => definition.observe()));
    expectFailure(() => ModelQuery.from(panel.asReadOnly(), Gauge, Plant.registry).observe());
    high.close();
    high.close();
    a.levelMm = 40;
    check(!high.count && !high.items.length && !high.issues.length, "closed observation");
    expectFailure(() => high.onChanged(() => {}));

    const only = readings(panel).where(GaugeProperties.id, id => id === "selected").observe();
    const select = probe(panel, only, g => g.id === "selected");
    select("excluded warning", () => { a.levelMm = 90; });
    select("select", () => { a.id = "selected"; });
    select("clear warning only", () => { a.levelMm = 40; });
    only.close();
}

function callbacks(): void {
    const panel = new Panel(), item = gauge(70), failure = new Error("insertion");
    const high = readings(panel).where(level, above).observe();
    const step = probe(panel, high);
    const stop = panel.vmfChanges.addListener(event => {
        if (event.property !== "gauges") return;
        item.levelMm = 90;
        throw failure;
    });
    step("initialize during insertion", () => expectFailure(() => panel.gauges.add(item), failure));
    stop();
    step("after insertion", () => { item.levelMm = 65; });
    const broken = readings(panel).where(level, value => {
        if (value === 95) throw failure;
        return above(value);
    }).observe();
    const off = high.onChanged(() => { throw failure; });
    let other = 0;
    high.onChanged(() => other++);
    step("listener failure", () => expectFailure(() => { item.levelMm = 90; }, failure));
    check(other === 1, "other listeners still called");
    off();
    step("predicate failure", () => expectFailure(() => { item.levelMm = 95; }, failure));
    check(!broken.items.length && !broken.count && !broken.issues.length, "fail closed");
    high.close();

    const query = ModelQuery.from(panel, Gauge, Plant.registry).where(level, above).observe();
    const seen: string[] = [];
    query.onChanged(delta => {
        if (!delta.added.length) return;
        delta.added[0].levelMm = 55;
        query.onChanged(() => seen.push("late"));
    });
    query.onChanged(delta => seen.push(delta.added.length ? "add" : "remove"));
    panel.gauges.add(gauge(90));
    check(same(seen, ["add", "remove"]), "reentrant delivery order");
    query.close();
}

function orderAndRoot(): void {
    const panel = new Panel(), a = gauge(90), b = gauge(90);
    panel.gauges.add(a);
    panel.gauges.add(b);
    const all = ModelQuery.from(panel, Gauge, Plant.registry).where(level, above).observe();
    const snapshot = all.items;
    const deltas: QueryDelta<Gauge>[] = [];
    all.onChanged(delta => deltas.push(delta));
    panel.gauges.move(0, 1);
    check(same(snapshot, [a, b]) && same(all.items, [b, a]) && !deltas.length, "order only");
    panel.vmfChanges.edit(() => { a.levelMm = 40; b.levelMm = 50; });
    check(deltas.length === 1 && same(deltas[0].removed, [b, a]), "removals use previous order");
    panel.vmfChanges.edit(() => { a.levelMm = 90; b.levelMm = 90; });
    check(deltas.length === 2 && same(deltas[1].added, [b, a]), "additions use current order");
    all.close();

    const root = ModelQuery.from(a, Gauge, Plant.registry).warnWhen(level, above, "high", "High").observe();
    check(same(root.items, [a]) && root.issues[0].modelPath === "/levelMm", "root is a candidate");
    a.levelMm = 70;
    check(root.count === 1 && !root.issues.length, "warning without filter");
    root.close();
}

function reparent(): void {
    const site = new WorkshopSite(), left = new Workshop(), right = new Workshop();
    site.workshops.add(left);
    site.workshops.add(right);
    function station(name: string) { const result = new Station(); result.name = name; return result; }
    left.stations.add(station("Idle"));
    right.stations.add(station("Idle"));
    left.favorites.add(station("Check"));
    const item = station("Check");
    left.stations.add(item);
    const live = ModelQuery.from(site, Station, Site.registry)
        .where(StationProperties.name, name => name !== "Idle")
        .warnWhen(StationProperties.name, name => name === "Check", "station.check", "Inspect").observe();
    const changes: QueryDelta<Station>[] = [];
    live.onChanged(delta => changes.push(delta));
    check(same(live.items, [item]), "skip non-owning favorite");
    site.vmfChanges.edit(() => { item.workshop = right; });
    check(live.issues[0].modelPath === "/workshops/1/stations/1/name"
        && changes.length === 1 && changes[0].issuesChanged && !changes[0].added.length && !changes[0].removed.length,
        "moving the warning only");
    item.name = "Ready";
    check(!live.issues.length && live.count === 1, "clear warning only");
    right.stations.removeAt(0);
    changes.length = 0;
    const pending = station("Check"), other = station("Check");
    const stop = site.vmfChanges.addListener(event => {
        if (event.source === left && event.property === "stations") {
            right.stations.add(other);
            pending.name = "Idle";
        }
    });
    left.stations.add(pending);
    stop();
    check(same(live.items, [item, other]) && changes.length === 1 && same(changes[0].added, [other]),
        "nested insertion initialized once");
    live.close();
}

function cost(size: number): void {
    const panel = new Panel();
    for (let i = 0; i < size; i++) panel.gauges.add(gauge(70));
    let filters = 0, rules = 0;
    const live = ModelQuery.from(panel, Gauge, Plant.registry)
        .where(level, value => { filters++; return above(value); })
        .warnWhen(level, value => { rules++; return above(value); }, "high", "Above 80").observe();
    const first = panel.gauges.at(0);
    function work(count: number) {
        check(filters === count && rules === count, "evaluation counts at " + size);
        filters = rules = 0;
    }
    work(size);
    first.id = "unrelated";
    work(0);
    first.levelMm = 90;
    work(1);
    panel.vmfChanges.edit(() => { first.levelMm = 75; first.levelMm = 99; first.levelMm = 70; });
    work(1);
    const extra = gauge(95);
    panel.gauges.insert(0, extra);
    work(1);
    panel.gauges.removeAt(0);
    extra.levelMm = 75;
    work(0);
    live.close();
    first.levelMm = 90;
    work(0);
}

gauges();
callbacks();
orderAndRoot();
reparent();
for (const size of [1, 64, 4096]) cost(size);
console.log("TypeScript verified incremental queries, warnings and evaluation counts at 1, 64 and 4096 gauges.");
