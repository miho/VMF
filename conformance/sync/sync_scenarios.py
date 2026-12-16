"""Execute the language-neutral editor operations against generated Python objects."""
import gc
import json
import sys
import weakref
from pathlib import Path

from probe.workflow.model import (
    Activity, ActivityProperties, ModelSnapshot as WorkflowJson, ReadOnlyActivityProperties,
    ReadOnlyWorkflowProperties, Workflow, WorkflowProperties,
)
from probe.diagram.model import Arrow, Diagram, ModelSnapshot as DiagramJson, Vertex, VertexProperties
from workflow_demo import by_key, mapping


def remove_last(items, matches):
    for index in reversed(range(len(items))):
        if matches(items[index]):
            del items[index]
            return
    raise AssertionError("Missing object to remove")


def scenario(test):
    w, d = Workflow(), Diagram()
    forward_only = test.get("forwardOnly", False)
    rules = mapping(w, d, forward_only)
    session = None

    def activity(key):
        return next(a for a in w.steps if a.code == key)

    def vertex(key):
        return next(v for v in d.vertices if v.key == key)

    def arrow(key):
        return next(a for a in d.arrows if a.source.key == key)

    def edit(action, key, value=None):
        match action:
            case "addActivity": w.steps.add(Activity(code=key, title=value))
            case "addVertex": d.vertices.add(Vertex(key=key, caption=value))
            case "title": activity(key).title = value
            case "caption": vertex(key).caption = value
            case "layout": vertex(key).x, vertex(key).y = 27, 58
            case "next": activity(key).next = None if value is None else activity(value)
            case "addArrow": d.arrows.add(Arrow(source=vertex(key), target=vertex(value)))
            case "retarget": arrow(key).target = vertex(value)
            case "removeArrow": remove_last(d.arrows, lambda a: a.source.key == key)
            case "removeActivity": remove_last(w.steps, lambda a: a.code == key)
            case "removeVertex": remove_last(d.vertices, lambda v: v.key == key)
            case _: raise AssertionError(action)

    def run(step):
        nonlocal session
        for op in step.get("edit", []):
            edit(*op)
        selected = vertex(step["sameVertex"]) if "sameVertex" in step else None
        connection = arrow(step["sameArrow"]) if "sameArrow" in step else None
        direction = step.get("direction", "left-to-right")
        deletion = step.get("deletion", "reject")
        events = []
        stops = [model.vmf_changes.add_listener(lambda e: events.append(e.property)) for model in (w, d)]
        result = None
        try:
            match step["op"]:
                case "transform": result = rules.transform(direction)
                case "check":
                    result = rules.check()
                    assert result.writes == 0 and not events
                case "reconcile": result = rules.reconcile(direction, deletion)
                case "open":
                    assert session is None
                    session = rules.open(direction, deletion)
                case "flush": result = session.flush()
                case "close":
                    session.close()
                    session = None
                case _: raise AssertionError(step)
        finally:
            for stop in stops:
                stop()
        if "issue" in step:
            assert not events and not result.ok and result.writes == 0
            code, key, *name = step["issue"]
            problem = next((p for p in result.issues if p.code == code and p.key == key
                            and (not name or p.rule == name[0])), None)
            assert problem and problem.properties, result
            if code == "duplicate-key":
                objects = [a for a in w.steps if a.code == key]
                if len(objects) < 2:
                    objects = [v for v in d.vertices if v.key == key]
                assert len(problem.objects) == 2 and set(map(id, objects)) == set(map(id, problem.objects))
            if code == "ambiguous-link":
                objects = [activity(key), vertex(key), *(e for e in d.arrows if e.source is vertex(key))]
                assert len(objects) == 4 and set(map(id, objects)) <= set(map(id, problem.objects))
        else:
            assert result is None or result.ok, result
        if "events" in step:
            assert sorted(events) == sorted(step["events"]), events
            if not events and result:
                assert result.writes == 0
        if selected is not None:
            assert vertex(step["sameVertex"]) is selected
        if connection is not None:
            assert arrow(step["sameArrow"]) is connection
        if "layout" in step:
            v = vertex(step["layout"])
            assert (v.x, v.y) == (27, 58)
        if "state" in step:
            assert len(w.steps) == len(d.vertices) == len(step["state"])
            assert len(d.arrows) == sum(target is not None for _, _, target in step["state"])
            for key, title, target in step["state"]:
                assert activity(key).title == title
                assert vertex(key).caption == (title.upper() if forward_only and title else title)
                assert activity(key).next is (None if target is None else activity(target))
                if target is not None:
                    assert arrow(key).source is vertex(key) and arrow(key).target is vertex(target)
            assert rules.check().ok

    try:
        for index, step in enumerate(test["steps"], 1):
            try:
                run(step)
            except Exception as error:
                raise AssertionError((test["name"], index, step)) from error
    finally:
        if session:
            session.close()


def descriptors():
    a, b = Activity(code="A"), Activity(code="B")
    w = Workflow(steps=[a])
    title = ActivityProperties.title
    assert title.declaring_type == "probe.workflow.Activity" and title.bind(a) is a.vmf_type.property("title")
    assert not hasattr(ReadOnlyActivityProperties.title, "set") and not hasattr(WorkflowProperties.steps, "set")
    changes, edges, members = [], [], []
    stop = title.subscribe_recursive(w, changes.append)
    local = ReadOnlyActivityProperties.next.subscribe(a.as_read_only(), edges.append)
    view = ReadOnlyWorkflowProperties.steps.subscribe(w.as_read_only(), members.append)
    title.set(a, "Plan")
    w.steps.add(b)
    a.next = b
    b.title = "Build"
    w.steps.remove(b)
    b.title = "Detached"
    stop()
    local()
    view()
    a.title = "Stopped"
    assert title.get(a) == "Stopped" and [c.source for c in changes] == [a, b]
    assert changes[0].new_value == "Plan"
    assert edges[0].source is a.as_read_only() and edges[0].new_value is b.as_read_only()
    assert members[0].values[0] is b.as_read_only() and members[0].indices == (1,)
    assert ReadOnlyActivityProperties.next.get(a.as_read_only()) is b.as_read_only()


def rename(size):
    w = Workflow(steps=[Activity(code=str(i), title="Plan") for i in range(size)])
    d = Diagram()
    conversions = 0

    def forward(value):
        nonlocal conversions
        conversions += 1
        return f"[{value}]"

    rules = by_key(w, d).field("title", ActivityProperties.title, VertexProperties.caption,
                               forward, lambda value: value[1:-1])
    assert rules.transform("left-to-right").ok
    with rules.open("both", "reject") as session:
        conversions = 0
        w.steps[size - 1].title = "Build"
        result = session.flush()
        assert result.ok and result.examined == result.writes == 1 and d.vertices[size - 1].caption == "[Build]"
        assert session.flush().examined == 0 and conversions == 1
        recorder = d.vmf_changes
        recorder.start()
        d.vertices[size - 1].caption = "[Review]"
        recorder.stop()
        assert session.flush().ok and w.steps[size - 1].title == "Review"
        recorder.history[-1].undo()
        assert session.flush().ok and w.steps[size - 1].title == "Build"
        d.vertices[size - 1].caption = "bad"
        assert session.flush().issues[0].code == "invalid-reverse" and w.steps[size - 1].title == "Build"
        d.vertices[size - 1].caption = "[Retry]"
        assert session.flush().ok and w.steps[size - 1].title == "Retry"
    w.steps[size - 1].title = "Independent"
    assert d.vertices[size - 1].caption == "[Retry]"
    return session, weakref.ref(w), weakref.ref(d)


def insertion_and_key_change():
    w, d = Workflow(), Diagram(vertices=[Vertex(key="A", caption="Plan")])
    a = Activity(code="A", title="Plan")
    rules = mapping(w, d)
    sessions = []
    first = w.vmf_changes.add_listener(lambda e: sessions.append(rules.open("both", "propagate"))
                                       if e.property == "steps" else None)
    second = w.vmf_changes.add_listener(lambda e: setattr(a, "title", "Initialized") if e.property == "steps" else None)
    w.steps.add(a)
    first()
    second()
    with sessions[0] as session:
        assert session.flush().ok and d.vertices[0].caption == "Initialized"
        original = d.vertices[0]
        a.code = "B"
        assert session.flush().ok and len(d.vertices) == 1
        assert d.vertices[0] is not original and d.vertices[0].key == "B" and rules.check().ok


def reload_and_repair():
    a, b = Activity(code="A"), Activity(code="B")
    a.next, b.next = b, a
    w, d = Workflow(steps=[a, b]), Diagram()
    assert mapping(w, d).transform("left-to-right").ok
    d.vertices[0].x = 27
    w = WorkflowJson.read(WorkflowJson.write(w), Workflow)
    d = DiagramJson.read(DiagramJson.write(d), Diagram)
    rules = mapping(w, d)
    selected, edge = d.vertices[0], d.arrows[0]
    assert w.steps[0] is not a and w.steps[0].next.next is w.steps[0]
    w.steps[0].title = "Design"
    assert rules.reconcile("left-to-right", "reject").writes == 1
    assert d.vertices[0] is selected and selected.x == 27 and d.arrows[0] is edge and edge.source is selected
    session = rules.open("both", "reject")
    stop = VertexProperties.caption.subscribe(selected, lambda _: setattr(d.vertices[1], "caption", "Side effect"))
    w.steps[0].title = "Changed"
    for _ in range(2):
        try:
            session.flush()
        except RuntimeError:
            pass
        else:
            raise AssertionError("Unexpected listener write must fail and close the session")
    stop()
    assert not rules.check().ok and rules.reconcile("left-to-right", "reject").ok


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable Python assertions for conformance checks")
    scenarios = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    for test in scenarios:
        scenario(test)
    descriptors()
    insertion_and_key_change()
    reload_and_repair()
    for size in (1, 64, 4096):
        closed, left, right = rename(size)
        gc.collect()
        assert left() is None and right() is None
    print(f"Python verified {len(scenarios)} shared synchronization scenarios, descriptors and incremental work.")
