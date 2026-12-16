import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { Activity, ActivityProperties, ModelSnapshot as WorkflowJson, ReadOnlyActivityProperties,
    ReadOnlyWorkflowProperties, Workflow, WorkflowProperties } from "../../examples/sync/build/js/workflow/probe/workflow/model.g.js";
import { Arrow, Diagram, ModelSnapshot as DiagramJson, Vertex, VertexProperties }
    from "../../examples/sync/build/js/diagram/probe/diagram/model.g.js";
import { byKey, mapping } from "../../examples/sync/build/js/workflow-demo.js";

function removeLast(items, matches) {
    for (let i = items.count - 1; i >= 0; --i) {
        if (matches(items.at(i))) return items.removeAt(i);
    }
    assert.fail("Missing object to remove");
}

function scenario(test) {
    const w = new Workflow(), d = new Diagram();
    const rules = mapping(w, d, test.forwardOnly);
    let session;
    const activity = key => [...w.steps].find(a => a.code === key);
    const vertex = key => [...d.vertices].find(v => v.key === key);
    const arrow = key => [...d.arrows].find(e => e.source.key === key);

    function edit(action, key, value) {
        switch (action) {
            case "addActivity": return w.steps.add(Object.assign(new Activity(), { code: key, title: value }));
            case "addVertex": return d.vertices.add(Object.assign(new Vertex(), { key, caption: value }));
            case "title": activity(key).title = value; break;
            case "caption": vertex(key).caption = value; break;
            case "layout": Object.assign(vertex(key), { x: 27, y: 58 }); break;
            case "next": activity(key).next = value === null ? null : activity(value); break;
            case "addArrow": return d.arrows.add(Object.assign(new Arrow(), { source: vertex(key), target: vertex(value) }));
            case "retarget": arrow(key).target = vertex(value); break;
            case "removeArrow": return removeLast(d.arrows, a => a.source.key === key);
            case "removeActivity": return removeLast(w.steps, a => a.code === key);
            case "removeVertex": return removeLast(d.vertices, v => v.key === key);
            default: assert.fail(action);
        }
    }

    function run(step) {
        for (const op of step.edit ?? []) edit(...op);
        const selected = step.sameVertex && vertex(step.sameVertex);
        const connection = step.sameArrow && arrow(step.sameArrow);
        const { direction = "left-to-right", deletion = "reject" } = step;
        const events = [];
        const stops = [w, d].map(root => root.vmfChanges.addListener(e => events.push(e.property)));
        let result;
        try {
            switch (step.op) {
                case "transform": result = rules.transform(direction); break;
                case "check":
                    result = rules.check();
                    assert.equal(result.writes + events.length, 0);
                    break;
                case "reconcile": result = rules.reconcile(direction, deletion); break;
                case "open":
                    assert.ok(!session);
                    session = rules.open(direction, deletion);
                    break;
                case "flush": result = session.flush(); break;
                case "close": session.close(); session = undefined; break;
                default: assert.fail(step.op);
            }
        } finally {
            stops.forEach(stop => stop());
        }
        if (step.issue) {
            assert.equal(result.writes + events.length, 0);
            assert.ok(!result.ok);
            const [code, key, name] = step.issue;
            const problem = result.issues.find(p => p.code === code && p.key === key && (!name || p.rule === name));
            assert.ok(problem?.properties.length);
            if (code === "duplicate-key") {
                let objects = [...w.steps].filter(a => a.code === key);
                if (objects.length < 2) objects = [...d.vertices].filter(v => v.key === key);
                assert.equal(problem.objects.length, 2);
                assert.ok(objects.length === 2 && objects.every(o => problem.objects.includes(o)));
            }
            if (code === "ambiguous-link") {
                const objects = [activity(key), vertex(key), ...[...d.arrows].filter(e => e.source === vertex(key))];
                assert.ok(objects.length === 4 && objects.every(o => problem.objects.includes(o)));
            }
        } else if (result) assert.deepEqual(result.issues, []);
        if (step.events) {
            assert.deepEqual(events.sort(), [...step.events].sort());
            if (!events.length && result) assert.equal(result.writes, 0);
        }
        if (step.sameVertex) assert.ok(selected && selected === vertex(step.sameVertex));
        if (step.sameArrow) assert.ok(connection && connection === arrow(step.sameArrow));
        if (step.layout) assert.deepEqual([vertex(step.layout).x, vertex(step.layout).y], [27, 58]);
        if (step.state) {
            assert.equal(w.steps.count, step.state.length);
            assert.equal(d.vertices.count, step.state.length);
            assert.equal(d.arrows.count, step.state.filter(row => row[2] !== null).length);
            for (const [key, title, target] of step.state) {
                assert.equal(activity(key).title, title);
                assert.equal(vertex(key).caption, test.forwardOnly && title ? title.toUpperCase() : title);
                assert.equal(activity(key).next, target === null ? null : activity(target));
                if (target !== null) {
                    assert.equal(arrow(key).source, vertex(key));
                    assert.equal(arrow(key).target, vertex(target));
                }
            }
            assert.ok(rules.check().ok);
        }
    }

    try {
        for (const [index, step] of test.steps.entries()) {
            try { run(step); }
            catch (cause) { throw new Error(test.name + " step " + (index + 1), { cause }); }
        }
    } finally { session?.close(); }
}

function descriptors() {
    const a = new Activity(), b = new Activity(), w = new Workflow();
    w.steps.add(a);
    const title = ActivityProperties.title;
    assert.equal(title.declaringType, "probe.workflow.Activity");
    assert.equal(title.bind(a), a.vmfType.property("title"));
    assert.equal(ReadOnlyActivityProperties.title.set, undefined);
    assert.equal(WorkflowProperties.steps.set, undefined);
    const changes = [], members = [], edges = [];
    const stop = title.subscribeRecursive(w, c => changes.push(c));
    const local = ReadOnlyActivityProperties.next.subscribe(a.asReadOnly(), e => edges.push(e));
    const view = ReadOnlyWorkflowProperties.steps.subscribe(w.asReadOnly(), e => members.push(e));
    title.set(a, "Plan");
    w.steps.add(b);
    a.next = b;
    b.title = "Build";
    w.steps.remove(b);
    b.title = "Detached";
    stop(); local(); view();
    a.title = "Stopped";
    assert.equal(title.get(a), "Stopped");
    assert.deepEqual(changes.map(c => c.source), [a, b]);
    assert.equal(changes[0].newValue, "Plan");
    assert.equal(edges[0].source, a.asReadOnly());
    assert.equal(edges[0].newValue, b.asReadOnly());
    assert.equal(members[0].values[0], b.asReadOnly());
    assert.deepEqual(members[0].indices, [1]);
    assert.equal(ReadOnlyActivityProperties.next.get(a.asReadOnly()), b.asReadOnly());
}

function rename(size) {
    const w = new Workflow(), d = new Diagram();
    for (let i = 0; i < size; i++) w.steps.add(Object.assign(new Activity(), { code: String(i), title: "Plan" }));
    let conversions = 0;
    const rules = byKey(w, d).field("title", ActivityProperties.title, VertexProperties.caption,
        value => { conversions++; return "[" + value + "]"; }, value => value.slice(1, -1));
    assert.ok(rules.transform("left-to-right").ok);
    const session = rules.open("both", "reject");
    const a = w.steps.at(size - 1), v = d.vertices.at(size - 1);
    conversions = 0;
    a.title = "Build";
    const result = session.flush();
    assert.ok(result.ok && result.examined === 1 && result.writes === 1 && v.caption === "[Build]");
    assert.equal(session.flush().examined, 0);
    assert.equal(conversions, 1);
    const recorder = d.vmfChanges;
    recorder.start();
    v.caption = "[Review]";
    recorder.stop();
    assert.ok(session.flush().ok && a.title === "Review");
    recorder.history.at(-1).undo();
    assert.ok(session.flush().ok && a.title === "Build");
    v.caption = "bad";
    assert.ok(session.flush().issues[0].code === "invalid-reverse" && a.title === "Build");
    v.caption = "[Retry]";
    assert.ok(session.flush().ok && a.title === "Retry");
    session.close();
    a.title = "Independent";
    assert.throws(() => session.flush(), /closed/);
    assert.equal(v.caption, "[Retry]");
}

function insertionAndKeyChange() {
    const w = new Workflow(), d = new Diagram();
    const a = Object.assign(new Activity(), { code: "A", title: "Plan" });
    const original = Object.assign(new Vertex(), { key: "A", caption: "Plan" });
    d.vertices.add(original);
    const rules = mapping(w, d);
    let session;
    const first = w.vmfChanges.addListener(e => {
        if (e.property === "steps") session = rules.open("both", "propagate");
    });
    const second = w.vmfChanges.addListener(e => {
        if (e.property === "steps") a.title = "Initialized";
    });
    w.steps.add(a);
    first();
    second();
    assert.ok(session.flush().ok && original.caption === "Initialized");
    a.code = "B";
    assert.ok(session.flush().ok && d.vertices.count === 1);
    assert.ok(d.vertices.at(0) !== original && d.vertices.at(0).key === "B" && rules.check().ok);
    session.close();
}

function reloadAndRepair() {
    const a = Object.assign(new Activity(), { code: "A" }), b = Object.assign(new Activity(), { code: "B" });
    a.next = b;
    b.next = a;
    let w = new Workflow(), d = new Diagram();
    w.steps.add(a);
    w.steps.add(b);
    assert.ok(mapping(w, d).transform("left-to-right").ok);
    d.vertices.at(0).x = 27;
    w = WorkflowJson.read(WorkflowJson.write(w), Workflow);
    d = DiagramJson.read(DiagramJson.write(d), Diagram);
    const rules = mapping(w, d);
    const selected = d.vertices.at(0), edge = d.arrows.at(0);
    assert.ok(w.steps.at(0) !== a && w.steps.at(0).next.next === w.steps.at(0));
    w.steps.at(0).title = "Design";
    assert.equal(rules.reconcile("left-to-right", "reject").writes, 1);
    assert.ok(d.vertices.at(0) === selected && selected.x === 27 && d.arrows.at(0) === edge && edge.source === selected);
    const session = rules.open("both", "reject");
    const stop = VertexProperties.caption.subscribe(selected, () => { d.vertices.at(1).caption = "Side effect"; });
    w.steps.at(0).title = "Changed";
    assert.throws(() => session.flush(), /Unexpected/);
    assert.throws(() => session.flush(), /closed/);
    stop();
    assert.ok(!rules.check().ok && rules.reconcile("left-to-right", "reject").ok);
}

const scenarios = JSON.parse(readFileSync(process.argv[2], "utf8"));
scenarios.forEach(scenario);
descriptors();
insertionAndKeyChange();
reloadAndRepair();
[1, 64, 4096].forEach(rename);
console.log("TypeScript verified", scenarios.length, "shared synchronization scenarios, descriptors and incremental work.");
