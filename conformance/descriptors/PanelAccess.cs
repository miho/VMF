using Eu.Mihosoft.Vmf.Conformance.Covariance;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

// A real consumer. The verification task also compiles each marked misuse.
var panel = new Panel();
var gauge = new Gauge();
var level = Gauge.Properties.LevelMm;
var field = typeof(Gauge.Properties).GetField(nameof(Gauge.Properties.LevelMm))!;
Check(field.IsStatic && field.IsInitOnly && ReferenceEquals(field.GetValue(null), level));
var reading = level.Property(gauge);
Check(level.DeclarationId == "probe.plant.Gauge.levelMm");
Check(reading.Name == "levelMm");
Check(reading.AnnotationByKey("vmf:wire:name:json")?.Value == "level_mm");
Check(reading.AnnotationByKey("vmf:wire:name:journal")?.Value == "reading");

Panel.Properties.Gauges.Get(panel).Add(gauge);
var seen = new List<double>();
var batches = new List<int>();
double previous = level.Get(gauge);
using (level.Observe(gauge, change => seen.Add(change.NewValue)))
using (panel.VmfChanges.AfterEdit(batch => batches.Add(batch.Changes.Count(level.Matches))))
{
    panel.Edit(() =>
    {
        panel.Id = "panel";
        level.Set(gauge, previous + 1.0);
        gauge.LevelMm = previous + 2.0;
    });
}
level.Set(gauge, previous);
Check(seen.SequenceEqual([1.0, 2.0]) && batches.SequenceEqual([2]));
IReadOnlyGauge view = Panel.ReadOnlyProperties.Gauges.Get(panel.AsReadOnly())[0]!;
Check(Gauge.ReadOnlyProperties.LevelMm.Get(view) == previous);

var tag = new ValueTag("tag");
Check(ValueTag.Properties.Title.Get(tag) == "tag");
var pick = new NarrowPick();
var item = new ClassifiedItem();
NarrowPick.Properties.Current.Set(pick, item);
ClassifiedItem? selected = NarrowPick.Properties.Current.Get(pick);
Check(ReferenceEquals(PickTrait.Properties.Current.Get(pick), selected) && ReferenceEquals(selected, item));

var sample = new Probe.Names.Sample { Default = "initial" };
var keyword = Probe.Names.Sample.VmfProperties.Default;
Check(keyword.Name == "default" && keyword.Get(sample) == "initial");
keyword.Set(sample, "changed");
Check(sample.Default == "changed");
Probe.Names.Sample.VmfProperties.Properties.Set(sample, "ok");
Check(sample.Properties == "ok");
var result = new List<int?>();
var generic = Probe.Names.Measurement<int?>.VmfProperties.Reading;
using (generic.ObserveRecursive(sample, change => result.Add(change.NewValue)))
    generic.Set(sample, 7);
Check(result.SequenceEqual([7]));

// reject: Gauge.Properties.LevelMM.Get(gauge);
// reject: level.Get(panel);
// reject: level.Observe(panel, change => {});
// reject: level.Set(gauge, "one");
// reject: level.Set(view, 1.0);
// reject: Gauge.ReadOnlyProperties.LevelMm.Set(view, 1.0);
// reject: Panel.ReadOnlyProperties.Gauges.Get(panel.AsReadOnly())[0]!.LevelMm = 1.0;
// reject: Panel.Properties.Gauges.Set(panel, panel.Gauges);
// reject: ValueTag.Properties.Title.Set(tag, "no");
// reject: PickTrait.Properties.Current.Set(pick, item);
// reject: NarrowPick.Properties.Current.Set(pick, new PickableItem());

static void Check(bool condition)
{
    if (!condition) throw new InvalidOperationException("Unexpected typed property result");
}
