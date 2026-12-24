"""W1-W4 on the Panel and Workshop declarations used by the other three targets."""

from __future__ import annotations

import gc
import weakref
from collections.abc import Callable, Iterator
from contextlib import contextmanager

import vmf_runtime as vmf
from eu.mihosoft.vmf.example.workshops.model import (
    ModelSnapshot as Site, Station, StationProperties, Workshop, WorkshopSite,
)
from probe.plant.model import Gauge, GaugeProperties, ModelSnapshot as Plant, Panel
from vmf_query import LiveQuery, ModelQuery, QueryDelta

if not __debug__:
    raise RuntimeError("Enable Python assertions for query conformance checks.")

level = GaugeProperties.level_mm


def above(value: float) -> bool:
    return value > 80


def readings(panel: Panel) -> ModelQuery[Gauge]:
    return ModelQuery(panel, Gauge, Plant.registry).warn_when(level, above, "gauge.high", "Above 80")


def identities(items: tuple[Gauge, ...]) -> list[int]:
    return [id(item) for item in items]


class Probe:
    """Compare every settled state and delta with a fresh filter and a full application rule."""

    def __init__(
        self, panel: Panel, high: LiveQuery[Gauge], predicate: Callable[[Gauge], bool] = lambda g: above(g.level_mm)
    ) -> None:
        self.panel = panel
        self.high = high
        self.predicate = predicate
        self.deltas: list[QueryDelta[Gauge]] = []
        high.on_changed(self.deltas.append)
        self.verify()

    def verify(self) -> None:
        expected = tuple(g for g in self.panel.gauges if self.predicate(g))
        assert identities(self.high.items) == identities(expected) and self.high.count == len(expected)
        warnings = [(i, g) for i, g in enumerate(self.panel.gauges) if above(g.level_mm)]
        assert len(warnings) == len(self.high.issues)
        for (i, gauge), issue in zip(warnings, self.high.issues):
            assert isinstance(issue, vmf.ValidationIssue)
            assert issue.object is gauge and issue.property is level.bind(gauge)
            assert issue.path == f"gauges[{i}].level_mm" and issue.model_path == f"/gauges/{i}/levelMm"
            assert issue.severity == "warning" and issue.code == "gauge.high" and issue.message == "Above 80"

    def findings(self) -> list[tuple[int, str]]:
        return [(id(issue.object), issue.model_path) for issue in self.high.issues]

    @contextmanager
    def step(self, label: str) -> Iterator[None]:
        old = identities(self.high.items)
        previous = self.findings()
        yield
        self.verify()
        current = identities(self.high.items)
        added = [key for key in current if key not in old]
        removed = [key for key in old if key not in current]
        changed = previous != self.findings()
        assert len(self.deltas) == int(bool(added or removed or changed)), label
        for delta in self.deltas:
            assert identities(delta.added) == added and identities(delta.removed) == removed, label
            assert delta.issues_changed == changed, label
        self.deltas.clear()


@contextmanager
def expect_failure(expected: BaseException | None = None) -> Iterator[None]:
    try:
        yield
    except (RuntimeError, TypeError) as error:
        if expected is not None:
            assert error is expected
    else:
        raise AssertionError("Missing failure")


def gauges() -> None:
    a, b, twin = Gauge(level_mm=70), Gauge(level_mm=90), Gauge(level_mm=90)
    panel = Panel(gauges=[a, b, twin])
    stream = panel.vmf_changes
    definition = readings(panel).where(level, above)
    with definition.observe() as high:
        probe = Probe(panel, high)
        assert high.count == 2 and isinstance(high.items, tuple) and isinstance(high.issues, tuple)
        seen: list[float] = []
        stop = level.subscribe(a, lambda event: seen.append(event.new_value))
        stream.start()
        with probe.step("transient"), stream.edit():
            a.level_mm = 90
            a.level_mm = 70
        with probe.step("swap"), stream.edit():
            a.level_mm = 90
            with stream.edit():
                b.level_mm = 60
            assert identities(high.items) == [id(b), id(twin)]
        stream.stop()
        stop()
        assert seen == [90, 70, 90] and len(stream.history) == 4
        first, second = stream.history[2:]
        with probe.step("undo"), stream.edit():
            second.undo()
            first.undo()
        with probe.step("redo"), stream.edit():
            first.redo()
            second.redo()
        with probe.step("unrelated"):
            a.id = "g1"
        failure = RuntimeError("partial")
        with probe.step("partial"), expect_failure(failure), stream.edit():
            a.level_mm = 80
            raise failure
        with probe.step("rollback"), expect_failure(failure), panel.vmf_changes.atomic_edit():
            a.level_mm = 85
            raise failure
        with probe.step("ordinary"):
            a.level_mm = 81
        with probe.step("equal replacement"):
            panel.gauges.set(2, Gauge(level_mm=90))
        with probe.step("detached"):
            twin.level_mm = 60
        with probe.step("shift warning paths"):
            panel.gauges.insert(0, twin)
        with probe.step("reattach"), stream.edit():
            panel.gauges.remove_at(0)
            twin.level_mm = 95
            panel.gauges.insert(0, twin)
        with probe.step("reorder warnings"):
            panel.gauges.move(0, 3)
        with probe.step("remove"):
            panel.gauges.remove_at(3)
        with probe.step("reverse writes"), stream.edit():
            b.level_mm = 99
            a.level_mm = 0
        with probe.step("multiple removals"), stream.edit():
            panel.gauges.at(2).level_mm = 0
            b.level_mm = 70

        def unsubscribed(delta: QueryDelta[Gauge]) -> None:
            raise AssertionError("Unsubscribed listener called")

        off = high.on_changed(unsubscribed)
        off()
        off()
        with probe.step("one observer left"):
            a.level_mm = 99
        with expect_failure(), stream.edit():
            definition.observe()
        with expect_failure(), panel.vmf_changes.atomic_edit():
            definition.observe()
        with expect_failure():
            ModelQuery(panel.as_read_only(), Gauge, Plant.registry).observe()
    high.close()
    a.level_mm = 40
    assert not high.count and not high.items and not high.issues
    with expect_failure():
        high.on_changed(unsubscribed)

    with readings(panel).where(GaugeProperties.id, lambda value: value == "selected").observe() as only:
        selected = Probe(panel, only, lambda g: g.id == "selected")
        with selected.step("excluded warning"):
            a.level_mm = 90
        with selected.step("select"):
            a.id = "selected"
        with selected.step("clear warning only"):
            a.level_mm = 40


def callbacks() -> None:
    panel, item = Panel(), Gauge(level_mm=70)
    failure = RuntimeError("insertion")

    def initialize(event: vmf.ModelChange) -> None:
        if event.property == "gauges":
            item.level_mm = 90
            raise failure

    def broken_filter(value: float) -> bool:
        if value == 95:
            raise failure
        return above(value)

    def throw(delta: QueryDelta[Gauge]) -> None:
        raise failure

    with readings(panel).where(level, above).observe() as high:
        probe = Probe(panel, high)
        stop = panel.vmf_changes.add_listener(initialize)
        with probe.step("initialize during insertion"), expect_failure(failure):
            panel.gauges.add(item)
        stop()
        with probe.step("after insertion"):
            item.level_mm = 65
        broken = readings(panel).where(level, broken_filter).observe()
        off = high.on_changed(throw)
        other: list[QueryDelta[Gauge]] = []
        high.on_changed(other.append)
        with probe.step("listener failure"), expect_failure(failure):
            item.level_mm = 90
        assert len(other) == 1
        off()
        with probe.step("predicate failure"), expect_failure(failure):
            item.level_mm = 95
        assert not broken.items and not broken.issues and not broken.count

    with ModelQuery(panel, Gauge, Plant.registry).where(level, above).observe() as query:
        seen: list[str] = []

        def correct(delta: QueryDelta[Gauge]) -> None:
            if delta.added:
                delta.added[0].level_mm = 55
                query.on_changed(lambda event: seen.append("late"))

        query.on_changed(correct)
        query.on_changed(lambda delta: seen.append("add" if delta.added else "remove"))
        panel.gauges.add(Gauge(level_mm=90))
        assert seen == ["add", "remove"]


def order_and_root() -> None:
    a, b = Gauge(level_mm=90), Gauge(level_mm=90)
    panel = Panel(gauges=[a, b])
    with ModelQuery(panel, Gauge, Plant.registry).where(level, above).observe() as live:
        previous = live.items
        deltas: list[QueryDelta[Gauge]] = []
        live.on_changed(deltas.append)
        panel.gauges.move(0, 1)
        assert identities(previous) == [id(a), id(b)] and identities(live.items) == [id(b), id(a)] and not deltas
        with panel.vmf_changes.edit():
            a.level_mm = 40
            b.level_mm = 50
        assert len(deltas) == 1 and identities(deltas[0].removed) == [id(b), id(a)]
        with panel.vmf_changes.edit():
            a.level_mm = 90
            b.level_mm = 90
        assert len(deltas) == 2 and identities(deltas[1].added) == [id(b), id(a)]

    with ModelQuery(a, Gauge, Plant.registry).warn_when(level, above, "high", "High").observe() as root:
        assert identities(root.items) == [id(a)] and root.issues[0].model_path == "/levelMm"
        a.level_mm = 70
        assert root.count == 1 and not root.issues


def reparent() -> None:
    left, right = Workshop(stations=[Station(name="Idle")]), Workshop(stations=[Station(name="Idle")])
    site = WorkshopSite(workshops=[left, right])
    item = Station(name="Check")
    left.stations.add(item)
    left.favorites.add(Station(name="Check"))
    definition = (
        ModelQuery(site, Station, Site.registry)
        .where(StationProperties.name, lambda name: name != "Idle")
        .warn_when(StationProperties.name, lambda name: name == "Check", "station.check", "Inspect")
    )
    with definition.observe() as live:
        changes: list[QueryDelta[Station]] = []
        live.on_changed(changes.append)
        assert live.count == 1 and live.items[0] is item
        with site.vmf_changes.edit():
            item.workshop = right
        assert live.issues[0].model_path == "/workshops/1/stations/1/name"
        assert len(changes) == 1 and changes[0].issues_changed and not changes[0].added and not changes[0].removed
        item.name = "Ready"
        assert not live.issues and live.count == 1
        right.stations.remove_at(0)
        changes.clear()
        pending, other = Station(name="Check"), Station(name="Check")

        def initialize(event: vmf.ModelChange) -> None:
            if event.source is left and event.property == "stations":
                right.stations.add(other)
                pending.name = "Idle"

        stop = site.vmf_changes.add_listener(initialize)
        left.stations.add(pending)
        stop()
        assert live.count == 2 and live.items[0] is item and live.items[1] is other
        assert len(changes) == 1 and len(changes[0].added) == 1 and changes[0].added[0] is other


def cost(size: int) -> None:
    panel = Panel(gauges=[Gauge(level_mm=70) for _ in range(size)])
    filters = rules = 0

    def matches(value: float) -> bool:
        nonlocal filters
        filters += 1
        return above(value)

    def warns(value: float) -> bool:
        nonlocal rules
        rules += 1
        return above(value)

    def work(count: int) -> None:
        nonlocal filters, rules
        assert filters == rules == count, (size, count, filters, rules)
        filters = rules = 0

    definition = ModelQuery(panel, Gauge, Plant.registry).where(level, matches).warn_when(level, warns, "high", "High")
    first = panel.gauges.at(0)
    with definition.observe():
        work(size)
        first.id = "unrelated"
        work(0)
        first.level_mm = 90
        work(1)
        with panel.vmf_changes.edit():
            first.level_mm = 75
            first.level_mm = 99
            first.level_mm = 70
        work(1)
        extra = Gauge(level_mm=95)
        panel.gauges.insert(0, extra)
        work(1)
        panel.gauges.remove_at(0)
        extra.level_mm = 75
        work(0)
    first.level_mm = 90
    work(0)


def lifecycle() -> None:
    panel = Panel()
    live = readings(panel).observe()
    released = weakref.ref(live)
    live.close()
    del live
    gc.collect()
    assert released() is None, "A subscription retained a closed query"

    def closed_handles() -> tuple[LiveQuery[Gauge], Callable[[], None]]:
        gauge = Gauge(level_mm=90)
        root = Panel(gauges=[gauge])
        refs.extend((weakref.ref(root), weakref.ref(gauge)))

        def capture(delta: QueryDelta[Gauge]) -> None:
            root.validate()

        with readings(root).where(level, lambda value: value == gauge.level_mm).observe() as high:
            assert high.items and high.issues
            token = high.on_changed(capture)
        return high, token

    refs: list[weakref.ReferenceType[object]] = []
    closed, unsubscribe = closed_handles()
    gc.collect()
    assert all(ref() is None for ref in refs), "Closed query or listener handle retained the graph"
    unsubscribe()
    closed.close()


gauges()
callbacks()
order_and_root()
reparent()
lifecycle()
for n in (1, 64, 4096):
    cost(n)
print("Python verified incremental queries, warnings and evaluation counts at 1, 64 and 4096 gauges.")
