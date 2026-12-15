import eu.mihosoft.vmf.query.VMFQuery;
import probe.plant.Gauge;
import probe.plant.Panel;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Count application work independently of elapsed time or the speed of the test machine. */
final class QueryCost {
    private QueryCost() {}

    static void verify() {
        for (int size : new int[]{1, 64, 4096}) scaling(size);
        var retainedPanel = Panel.newInstance();
        var releasedQuery = closedQuery(retainedPanel);
        var retainedHandles = closedHandles();
        // A control distinguishes a disabled explicit GC from a retained object.
        var control = new WeakReference<>(new Object());
        System.gc();
        System.gc();
        if (control.get() == null) {
            check(releasedQuery.get() == null, "A live panel retained a closed query");
            check(((WeakReference<?>) retainedHandles[2]).get() == null, "Closed handles retained the panel");
            check(((WeakReference<?>) retainedHandles[3]).get() == null, "Closed handles retained a gauge");
            System.out.println("Java released the graph, predicates, results and subscriptions after close.");
        }
        Reference.reachabilityFence(retainedPanel);
        Reference.reachabilityFence(retainedHandles);
    }

    private static void scaling(int size) {
        var panel = Panel.newInstance();
        var gauges = new ArrayList<Gauge>(size);
        for (int i = 0; i < size; i++) gauges.add(Gauge.newInstance());
        panel.getGauges().addAll(gauges);
        var one = gauges.get(size / 2);
        int[] evaluations = new int[2];
        var level = Gauge.Properties.levelMm;
        try (var high = VMFQuery.from(panel, Gauge.class)
                .where(level, value -> { evaluations[0]++; return value > 80; })
                .warnWhen(level, value -> { evaluations[1]++; return value > 80; }, "high", "Above 80")
                .observe()) {
            check(evaluations[0] == size && evaluations[1] == size, "Initial pass");
            evaluations[0] = evaluations[1] = 0;
            one.setId("unrelated");
            check(evaluations[0] == 0 && evaluations[1] == 0, "Unrelated property");
            one.setLevelMm(90);
            check(high.count() == 1 && high.items().get(0) == one && high.issues().get(0).getObject() == one,
                    "Exact owner");
            check(evaluations[0] == 1 && evaluations[1] == 1, "One change must evaluate one gauge");
            System.out.printf("Java %d gauges, one reading change: %d predicate, %d rule%n",
                    size, evaluations[0], evaluations[1]);
            evaluations[0] = evaluations[1] = 0;
            panel.vmf().edit(() -> {
                one.setLevelMm(75);
                one.setLevelMm(99);
                one.setLevelMm(70);
            });
            check(high.count() == 0 && high.issues().isEmpty(), "Group result");
            check(evaluations[0] == 1 && evaluations[1] == 1, "One evaluation per affected gauge per edit");

            evaluations[0] = evaluations[1] = 0;
            var extra = Gauge.newBuilder().withLevelMm(95).build();
            panel.getGauges().add(0, extra);
            check(high.count() == 1 && high.items().get(0) == extra, "New match on insertion");
            check(evaluations[0] == 1 && evaluations[1] == 1, "Evaluate only the new child");
            panel.getGauges().remove(0);
            extra.setLevelMm(75);
            check(high.count() == 0 && high.issues().isEmpty(), "Removed warning");
            check(evaluations[0] == 1 && evaluations[1] == 1, "No evaluation on removal or detached write");
        }
        one.setLevelMm(90);
        check(evaluations[0] == 1 && evaluations[1] == 1, "Closed query still evaluating");
    }

    private static WeakReference<?> closedQuery(Panel panel) {
        try (var high = VMFQuery.from(panel, Gauge.class).where(Gauge.Properties.levelMm, n -> n > 80).observe()) {
            return new WeakReference<>(high);
        }
    }

    private static Object[] closedHandles() {
        var panel = Panel.newInstance();
        var gauge = Gauge.newBuilder().withLevelMm(99).build();
        panel.getGauges().add(gauge);
        var level = Gauge.Properties.levelMm;
        // Hold both subscription handles, force the caches, and deliberately capture the graph.
        try (var high = VMFQuery.from(panel, Gauge.class)
                .where(level, n -> n > 80 && gauge != null)
                .warnWhen(level, n -> n > 80, "high", "Above 80").observe()) {
            check(high.items().size() == 1 && high.issues().size() == 1, "Expected cached match and diagnostic");
            var token = high.onChanged(delta -> Reference.reachabilityFence(panel));
            return new Object[]{high, token, new WeakReference<>(panel), new WeakReference<>(gauge)};
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
