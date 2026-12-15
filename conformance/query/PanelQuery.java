import eu.mihosoft.vmf.example.workshops.Station;
import eu.mihosoft.vmf.example.workshops.Workshop;
import eu.mihosoft.vmf.example.workshops.WorkshopSite;
import eu.mihosoft.vmf.query.VMFQuery;
import eu.mihosoft.vmf.runtime.core.ModelValidator;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.ValidationIssue;
import probe.plant.Gauge;
import probe.plant.Panel;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static eu.mihosoft.vmf.runtime.core.ValidationIssue.Severity.WARNING;

public final class PanelQuery {
    public static void main(String[] args) {
        gauges();
        reorderMembers();
        initializeDuringInsertion(false);
        initializeDuringInsertion(true);
        editFromQueryCallback();
        callbackFailures();
        separateDependencies();
        reparent();
        QueryCost.verify();
        System.out.println("Java verified incremental query membership, deltas and validation.");
    }

    private static Probe<Gauge> gaugeProbe(Panel panel, VMFQuery.Live<Gauge> live, Predicate<Gauge> matches) {
        var validator = ModelValidator.builder().withRule(Gauge.class, (g, context) -> {
            if (g.getLevelMm() > 80) context.report(WARNING, "gauge.high", "levelMm", "Above 80");
        }).build();
        return new Probe<>(live, () -> panel.getGauges().stream().filter(matches).collect(Collectors.toList()),
                () -> validator.validate(panel).getIssues());
    }

    private static VMFQuery<Gauge> readings(Panel panel) {
        return VMFQuery.from(panel, Gauge.class)
                .warnWhen(Gauge.Properties.levelMm, v -> v > 80, "gauge.high", "Above 80");
    }

    private static void gauges() {
        var first = Gauge.newBuilder().withLevelMm(70).build();
        var second = Gauge.newBuilder().withLevelMm(90).build();
        var twin = Gauge.newBuilder().withLevelMm(90).build();
        var panel = Panel.newBuilder().withGauges(first, second, twin).build();
        var high = readings(panel).where(Gauge.Properties.levelMm, v -> v > 80).observe();
        try (high) {
            var probe = gaugeProbe(panel, high, g -> g.getLevelMm() > 80);
            check(high.count() == 2, "equal-valued gauges have distinct identities");
            var changes = panel.vmf().changes();
            var readings = new ArrayList<Double>();
            var listener = Gauge.Properties.levelMm.observe(first, e -> readings.add(e.newValue()));
            changes.start();
            probe.step("transient crossing", () -> panel.vmf().edit(() -> {
                first.setLevelMm(90);
                first.setLevelMm(70);
            }));
            probe.step("grouped swap", () -> panel.vmf().edit(() -> {
                first.setLevelMm(90);
                panel.vmf().edit(() -> second.setLevelMm(60));
                check(probe.deltas.isEmpty(), "no intermediate delta");
            }));
            changes.stop();
            listener.unsubscribe();
            var transaction = changes.transactions().get(0);
            check(readings.equals(List.of(90.0, 70.0, 90.0)) && transaction.changes().size() == 4,
                    "immediate observation and history keep intermediate writes");
            probe.step("undo", () -> panel.vmf().edit(transaction::undo));
            check(second.getLevelMm() == 90 && first.getLevelMm() == 70, "restored readings");
            probe.step("redo", () -> panel.vmf().edit(() ->
                    transaction.changes().forEach(change -> change.apply(change.object()))));
            probe.step("unrelated", () -> first.setId("g1"));
            probe.step("failed edit", () -> {
                var failure = new IllegalStateException("interrupted");
                try {
                    panel.vmf().edit(() -> { first.setLevelMm(80); throw failure; });
                    throw new AssertionError("missing edit failure");
                } catch (IllegalStateException ex) {
                    check(ex == failure, "propagated edit failure");
                }
            });
            probe.step("ordinary crossing", () -> first.setLevelMm(81));
            var replacement = Gauge.newBuilder().withLevelMm(90).build();
            probe.step("replace equal gauge", () -> panel.vmf().edit(() -> {
                panel.getGauges().remove(2);
                panel.getGauges().add(replacement);
            }));
            probe.step("detached", () -> twin.setLevelMm(60));
            probe.step("shift warning paths", () -> panel.getGauges().add(0, twin));
            probe.step("change while detached", () -> panel.vmf().edit(() -> {
                panel.getGauges().remove(0);
                twin.setLevelMm(95);
                panel.getGauges().add(0, twin);
            }));
            probe.step("remove", () -> panel.getGauges().remove(0));
            var extra = high.onChanged(delta -> { throw new AssertionError("unsubscribed"); });
            extra.unsubscribe();
            probe.step("remaining observer", () -> first.setLevelMm(0));
            check(high.count() == 1, "one active warning before close");
        }
        first.setLevelMm(90);
        check(high.count() == 0 && high.items().isEmpty() && high.issues().isEmpty(), "closed query");
    }

    private static void reorderMembers() {
        var first = Gauge.newBuilder().withLevelMm(90).build();
        var second = Gauge.newBuilder().withLevelMm(85).build();
        var panel = Panel.newBuilder().withGauges(first, second).build();
        try (var high = VMFQuery.from(panel, Gauge.class).where(Gauge.Properties.levelMm, v -> v > 80).observe()) {
            var probe = new Probe<>(high, () -> panel.getGauges().stream()
                    .filter(g -> g.getLevelMm() > 80).collect(Collectors.toList()),
                    () -> panel.vmf().content().validate().getIssues());
            var original = high.items();
            probe.step("order only", () -> panel.vmf().edit(() -> {
                panel.getGauges().remove(0);
                panel.getGauges().add(first);
            }));
            check(original.get(0) == first && high.items().get(0) == second, "fresh order and stable snapshot");
        }
    }

    private static void initializeDuringInsertion(boolean throwing) {
        var panel = Panel.newInstance();
        var gauge = Gauge.newBuilder().withLevelMm(70).build();
        var failure = new IllegalStateException("initialization interrupted");
        try (var high = readings(panel).where(Gauge.Properties.levelMm, v -> v > 80).observe()) {
            var probe = gaugeProbe(panel, high, g -> g.getLevelMm() > 80);
            // This later listener initializes the child as part of the insertion itself.
            var listener = panel.vmf().changes().addRecursiveListener(change -> {
                if (!"gauges".equals(change.propertyName())) return;
                gauge.setLevelMm(90);
                if (throwing) throw failure;
            });
            probe.step("later root listener", () -> {
                try {
                    panel.getGauges().add(gauge);
                    check(!throwing, "missing insertion listener failure");
                } catch (IllegalStateException ex) {
                    if (ex != failure) throw ex;
                }
            });
            listener.unsubscribe();
            check(high.count() == 1 && high.issues().size() == 1, "initialized reading");
            probe.step("after initialization", () -> gauge.setLevelMm(70));
        }
    }

    private static void editFromQueryCallback() {
        var panel = Panel.newInstance();
        var gauge = Gauge.newBuilder().withLevelMm(90).build();
        var seen = new ArrayList<Double>();
        var late = new ArrayList<VMFQuery.Delta<Gauge>>();
        try (var high = readings(panel).where(Gauge.Properties.levelMm, v -> v > 80).observe()) {
            var probe = gaugeProbe(panel, high, g -> g.getLevelMm() > 80);
            var recursive = Gauge.Properties.levelMm.observeRecursive(panel, e -> seen.add(e.newValue()));
            var listener = high.onChanged(delta -> {
                if (delta.added().isEmpty()) return;
                probe.verify("inserted gauge before callback edit");
                check(probe.deltas.size() == 1, "initial insertion delta");
                gauge.setLevelMm(70);
                high.onChanged(late::add);
                check(seen.equals(List.of(70.0)), "E4 reaches the attached child inside the query callback");
            });
            panel.getGauges().add(gauge);
            listener.unsubscribe();
            probe.verify("query callback");
            check(probe.deltas.size() == 2, "ungrouped insertion and correction");
            check(late.isEmpty(), "new subscriber skips the queued correction");
            var insertion = probe.deltas.get(0);
            var correction = probe.deltas.get(1);
            check(insertion.added().size() == 1 && insertion.added().get(0) == gauge
                    && insertion.removed().isEmpty() && insertion.issuesChanged()
                    && correction.removed().size() == 1 && correction.removed().get(0) == gauge
                    && correction.added().isEmpty() && correction.issuesChanged(), "ordered callback deltas");
            probe.deltas.clear();
            probe.step("still attached", () -> gauge.setLevelMm(90));
            check(late.size() == 1 && late.get(0).added().get(0) == gauge, "new subscriber receives future delta");
            check(seen.equals(List.of(70.0, 90.0)), "single recursive delivery after attachment");
            recursive.unsubscribe();
        }
    }

    private static void callbackFailures() {
        var gauge = Gauge.newBuilder().withLevelMm(70).build();
        var panel = Panel.newBuilder().withGauges(gauge).build();
        var failure = new IllegalStateException("query callback");
        try (var high = readings(panel).where(Gauge.Properties.levelMm, v -> v > 80).observe()) {
            var throwing = high.onChanged(delta -> { throw failure; });
            var probe = gaugeProbe(panel, high, g -> g.getLevelMm() > 80);
            // A subscriber runs after the result is current. Later subscribers still receive the delta.
            probe.step("throwing subscriber", () -> expectFailure(panel, gauge, 90, failure));
            throwing.unsubscribe();
            probe.step("reuse after listener failure", () -> gauge.setLevelMm(70));

            // A failing predicate cannot produce a current result. Only that observation must close.
            try (var broken = readings(panel).where(Gauge.Properties.levelMm, value -> {
                if (value == 95) throw failure;
                return value > 80;
            }).observe()) {
                probe.step("cache before predicate failure", () -> gauge.setLevelMm(90));
                check(broken.items().size() == 1 && broken.issues().size() == 1, "initial cached warning");
                probe.step("throwing predicate", () -> expectFailure(panel, gauge, 95, failure));
                probe.step("independent result", () -> gauge.setLevelMm(91));
                check(broken.count() == 0 && broken.items().isEmpty() && broken.issues().isEmpty(),
                        "failed observation released its result");
            }
        }
    }

    private static void expectFailure(Panel panel, Gauge gauge, double value, RuntimeException expected) {
        try {
            panel.vmf().edit(() -> gauge.setLevelMm(value));
            throw new AssertionError("Missing query failure");
        } catch (RuntimeException ex) {
            if (ex != expected) throw ex;
        }
    }

    private static void separateDependencies() {
        var gauge = Gauge.newBuilder().withLevelMm(90).build();
        var panel = Panel.newBuilder().withGauges(gauge).build();
        try (var selected = readings(panel).where(Gauge.Properties.id, "selected"::equals).observe()) {
            var probe = gaugeProbe(panel, selected, g -> "selected".equals(g.getId()));
            check(selected.count() == 0 && selected.issues().size() == 1, "warning outside filter");
            probe.step("select without changing warning", () -> gauge.setId("selected"));
            probe.step("clear warning without deselecting", () -> gauge.setLevelMm(70));
            probe.step("deselect", () -> gauge.setId("other"));
            probe.step("warn on excluded gauge", () -> gauge.setLevelMm(90));
        }
    }

    private static void reparent() {
        var site = WorkshopSite.newInstance();
        var left = Workshop.newInstance();
        var right = Workshop.newInstance();
        site.getWorkshops().add(left);
        site.getWorkshops().add(right);
        left.getStations().add(Station.newBuilder().withName("Idle").build());
        right.getStations().add(Station.newBuilder().withName("Idle").build());
        var station = Station.newBuilder().withName("Check").build();
        left.getStations().add(station);
        left.getFavorites().add(Station.newBuilder().withName("Check").build());
        var validator = ModelValidator.builder().withRule(Station.class, (s, context) -> {
            if ("Check".equals(s.getName())) context.report(WARNING, "station.check", "name", "Inspect");
        }).build();
        try (var active = VMFQuery.from(site, Station.class)
                .where(Station.Properties.name, name -> !"Idle".equals(name))
                .warnWhen(Station.Properties.name, "Check"::equals, "station.check", "Inspect").observe()) {
            var probe = new Probe<>(active, () -> site.getWorkshops().stream()
                    .flatMap(w -> w.getStations().stream()).filter(s -> !"Idle".equals(s.getName()))
                    .collect(Collectors.toList()), () -> validator.validate(site).getIssues());
            probe.step("reparent", () -> site.vmf().edit(() -> station.setWorkshop(right)));
            check(active.issues().get(0).getPath().equals("/workshops/1/stations/1/name"), "moved path");
            probe.step("clear warning only", () -> station.setName("Ready"));

            probe.step("make room in right workshop", () -> right.getStations().remove(0));
            // A nested insertion finishes before the outer child has been initialized.
            var pending = Station.newBuilder().withName("Check").build();
            var listener = site.vmf().changes().addRecursiveListener(change -> {
                if (change.object() == left && "stations".equals(change.propertyName())) {
                    right.getStations().add(Station.newBuilder().withName("Check").build());
                    pending.setName("Idle");
                }
            });
            probe.step("nested insertion", () -> left.getStations().add(pending));
            listener.unsubscribe();
        }
    }

    /** Compare each settled state and its delta with independent scans in containment order. */
    private static final class Probe<T extends VObject> {
        private final VMFQuery.Live<T> live;
        private final Supplier<List<T>> scan;
        private final Supplier<List<ValidationIssue>> validate;
        private final List<VMFQuery.Delta<T>> deltas = new ArrayList<>();

        Probe(VMFQuery.Live<T> live, Supplier<List<T>> scan, Supplier<List<ValidationIssue>> validate) {
            this.live = live;
            this.scan = scan;
            this.validate = validate;
            live.onChanged(deltas::add);
            verify("initial");
        }

        void verify(String label) {
            var after = scan.get();
            check(live.count() == after.size() && same(live.items(), after), label + " membership");
            check(sameIssues(live.issues(), validate.get()), label + " diagnostics");
        }

        void step(String label, Runnable edit) {
            var before = scan.get();
            var previous = validate.get();
            edit.run();
            verify(label);
            var after = live.items();
            var issues = live.issues();
            var added = difference(after, before);
            var removed = difference(before, after);
            boolean changed = !sameIssues(previous, issues);
            boolean notify = !added.isEmpty() || !removed.isEmpty() || changed;
            check(deltas.size() == (notify ? 1 : 0), label + " notification count");
            if (!deltas.isEmpty()) {
                var delta = deltas.remove(0);
                check(same(delta.added(), added) && same(delta.removed(), removed)
                        && delta.issuesChanged() == changed, label + " delta");
            }
        }

        private List<T> difference(List<T> a, List<T> b) {
            return a.stream().filter(x -> b.stream().noneMatch(y -> y == x)).collect(Collectors.toList());
        }

        private boolean same(List<T> a, List<T> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
            return true;
        }

        private boolean sameIssues(List<ValidationIssue> a, List<ValidationIssue> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) {
                var x = a.get(i);
                var y = b.get(i);
                if (x.getObject() != y.getObject() || x.getSeverity() != y.getSeverity()
                        || !x.getCode().equals(y.getCode()) || !x.getMessage().equals(y.getMessage())
                        || !x.getPath().equals(y.getPath()) || !x.getProperty().orElseThrow().getName()
                        .equals(y.getProperty().orElseThrow().getName())) return false;
            }
            return true;
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
