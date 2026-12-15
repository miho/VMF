import eu.mihosoft.vmf.conformance.covariance.*;
import probe.plant.*;

import java.util.ArrayList;
import java.util.List;

/** A real consumer. The verification task also compiles each marked misuse. */
public final class PanelAccess {
    public static void main(String[] args) throws ReflectiveOperationException {
        var panel = Panel.newInstance();
        var gauge = Gauge.newInstance();
        var level = Gauge.Properties.levelMm;
        var field = Gauge.Properties.class.getField("levelMm");
        check(java.lang.reflect.Modifier.isStatic(field.getModifiers())
                && java.lang.reflect.Modifier.isFinal(field.getModifiers()) && field.get(null) == level);
        var reading = level.property(gauge);
        check(level.declarationId().equals("probe.plant.Gauge.levelMm"));
        check(reading.getName().equals("levelMm"));
        check(reading.annotationByKey("vmf:wire:name:json").orElseThrow().getValue().equals("level_mm"));
        check(reading.annotationByKey("vmf:wire:name:journal").orElseThrow().getValue().equals("reading"));

        Panel.Properties.gauges.get(panel).add(gauge);
        var seen = new ArrayList<Double>();
        var batches = new ArrayList<Long>();
        var observe = level.observe(gauge, change -> seen.add(change.newValue()));
        var projected = new ArrayList<eu.mihosoft.vmf.runtime.core.Change>();
        var monitor = gauge.asReadOnly().vmf().changes().addPropertyListener("levelMm", projected::add);
        var complete = panel.vmf().changes().afterEdit(batch ->
                batches.add(batch.changes().stream().filter(level::matches).count()));
        double previous = level.get(gauge);
        panel.vmf().edit(() -> {
            panel.setId("panel");
            level.set(gauge, previous + 1.0);
            gauge.setLevelMm(previous + 2.0);
        });
        observe.unsubscribe();
        monitor.unsubscribe();
        check(projected.size() == 2 && projected.stream().allMatch(level::matches));
        check(projected.stream().allMatch(ReadOnlyGauge.Properties.levelMm::matches));
        check(projected.get(0).object() == gauge.asReadOnly());
        complete.unsubscribe();
        level.set(gauge, previous);
        check(seen.equals(List.of(1.0, 2.0)) && batches.equals(List.of(2L)));
        ReadOnlyGauge view = ReadOnlyPanel.Properties.gauges.get(panel.asReadOnly()).get(0);
        check(ReadOnlyGauge.Properties.levelMm.get(view) == previous);

        var tag = ValueTag.newBuilder().withTitle("tag").build();
        check(ValueTag.Properties.title.get(tag).equals("tag"));
        var pick = NarrowPick.newInstance();
        var item = ClassifiedItem.newInstance();
        NarrowPick.Properties.current.set(pick, item);
        ClassifiedItem selected = NarrowPick.Properties.current.get(pick);
        check(PickTrait.Properties.current.get(pick) == selected && selected == item);

        var sample = probe.names.Sample.newBuilder().withDefault("initial").build();
        var keyword = probe.names.Sample.VmfProperties.__default;
        check(keyword.name().equals("default") && keyword.get(sample).equals("initial"));
        keyword.set(sample, "changed");
        check(sample.getDefault().equals("changed"));
        probe.names.Sample.VmfProperties.properties.set(sample, "ok");
        check(sample.getProperties().equals("ok"));
        var result = new ArrayList<Integer>();
        var generic = probe.names.Measurement.VmfProperties.reading(int.class);
        var token = generic.observeRecursive(sample, change -> result.add(change.newValue()));
        generic.set(sample, 7);
        token.unsubscribe();
        check(result.equals(List.of(7)));

        // reject: Gauge.Properties.levelMM.get(gauge);
        // reject: level.get(panel);
        // reject: level.observe(panel, change -> {});
        // reject: level.set(gauge, "one");
        // reject: level.set(view, 1.0);
        // reject: ReadOnlyGauge.Properties.levelMm.set(view, 1.0);
        // reject: ReadOnlyPanel.Properties.gauges.get(panel.asReadOnly()).get(0).setLevelMm(1.0);
        // reject: Panel.Properties.gauges.set(panel, panel.getGauges());
        // reject: ValueTag.Properties.title.set(tag, "no");
        // reject: PickTrait.Properties.current.set(pick, item);
        // reject: NarrowPick.Properties.current.set(pick, PickableItem.newInstance());
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected typed property result");
    }
}
