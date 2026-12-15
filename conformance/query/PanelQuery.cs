using Eu.Mihosoft.Vmf.Example.Workshops;
using Mihosoft.Vmf.Query;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;
using PlantSnapshot = Probe.Plant.ModelSnapshot;
using WorkshopSnapshot = Eu.Mihosoft.Vmf.Example.Workshops.ModelSnapshot;
using static QueryChecks;

Gauges();
ReorderMembers();
InitializeDuringInsertion(false);
InitializeDuringInsertion(true);
EditFromQueryCallback();
CallbackFailures();
SeparateDependencies();
Reparent();
QueryCost.Verify();
Console.WriteLine("C# verified incremental query membership, deltas and validation.");

static QueryProbe<Gauge> GaugeProbe(Panel panel, LiveQuery<Gauge> live, Func<Gauge, bool> matches)
{
    var validator = ModelValidator.NewBuilder(PlantSnapshot.Reflection).WithRule<Gauge>((g, context) =>
    {
        if (g.LevelMm > 80) context.Report(ValidationSeverity.Warning, "gauge.high", "levelMm", "Above 80");
    }).Build();
    return new QueryProbe<Gauge>(live, () => panel.Gauges.OfType<Gauge>().Where(matches).ToList(),
        () => validator.Validate(panel).Issues);
}

static ModelQuery<Gauge> Readings(Panel panel) => ModelQuery.From<Gauge>(panel, PlantSnapshot.Reflection)
    .WarnWhen(Gauge.Properties.LevelMm, v => v > 80, "gauge.high", "Above 80");

static void Gauges()
{
    var first = new Gauge { LevelMm = 70 };
    var second = new Gauge { LevelMm = 90 };
    var twin = new Gauge { LevelMm = 90 };
    var panel = new Panel { Gauges = { first, second, twin } };
    var high = Readings(panel).Where(Gauge.Properties.LevelMm, v => v > 80).Observe();
    using (high)
    {
        var probe = GaugeProbe(panel, high, g => g.LevelMm > 80);
        Check(high.Count == 2, "equal-valued gauges have distinct identities");
        var changes = panel.VmfChanges;
        var readings = new List<double>();
        using var listener = Gauge.Properties.LevelMm.Observe(first, e => readings.Add(e.NewValue));
        changes.Start();
        probe.Step("transient crossing", () => panel.Edit(() =>
        {
            first.LevelMm = 90;
            first.LevelMm = 70;
        }));
        probe.Step("grouped swap", () => panel.Edit(() =>
        {
            first.LevelMm = 90;
            panel.Edit(() => second.LevelMm = 60);
            Check(probe.Deltas.Count == 0, "no intermediate delta");
        }));
        changes.Stop();
        listener.Dispose();
        var transaction = changes.Transactions.Single();
        Check(readings.SequenceEqual([90.0, 70.0, 90.0]) && transaction.Changes.Count == 4,
            "immediate observation and history keep intermediate writes");
        probe.Step("undo", () => panel.Edit(() => Check(transaction.Undo(), "undo readings")));
        Check(second.LevelMm == 90 && first.LevelMm == 70, "restored readings");
        probe.Step("redo", () => panel.Edit(() => Check(transaction.Redo(), "redo readings")));
        probe.Step("unrelated", () => first.Id = "g1");
        probe.Step("failed edit", () =>
        {
            var failure = new InvalidOperationException("interrupted");
            try
            {
                panel.Edit(() => { first.LevelMm = 80; throw failure; });
                throw new InvalidOperationException("missing edit failure");
            }
            catch (InvalidOperationException ex) when (ReferenceEquals(ex, failure)) { }
        });
        probe.Step("ordinary crossing", () => first.LevelMm = 81);
        var replacement = new Gauge { LevelMm = 90 };
        probe.Step("replace equal gauge", () => panel.Edit(() =>
        {
            panel.Gauges.RemoveAt(2);
            panel.Gauges.Add(replacement);
        }));
        probe.Step("detached", () => twin.LevelMm = 60);
        probe.Step("shift warning paths", () => panel.Gauges.Insert(0, twin));
        probe.Step("change while detached", () => panel.Edit(() =>
        {
            panel.Gauges.RemoveAt(0);
            twin.LevelMm = 95;
            panel.Gauges.Insert(0, twin);
        }));
        probe.Step("remove", () => panel.Gauges.RemoveAt(0));
        var extra = high.OnChanged(_ => throw new InvalidOperationException("unsubscribed"));
        extra.Dispose();
        probe.Step("remaining observer", () => first.LevelMm = 0);
        Check(high.Count == 1, "one active warning before close");
    }
    first.LevelMm = 90;
    Check(high.Count == 0 && high.Items.Count == 0 && high.Issues.Count == 0, "closed query");
}

static void ReorderMembers()
{
    var first = new Gauge { LevelMm = 90 };
    var second = new Gauge { LevelMm = 85 };
    var panel = new Panel { Gauges = { first, second } };
    using var high = ModelQuery.From<Gauge>(panel, PlantSnapshot.Reflection)
        .Where(Gauge.Properties.LevelMm, v => v > 80).Observe();
    var validator = ModelValidator.NewBuilder(PlantSnapshot.Reflection).Build();
    var probe = new QueryProbe<Gauge>(high,
        () => panel.Gauges.OfType<Gauge>().Where(g => g.LevelMm > 80).ToList(),
        () => validator.Validate(panel).Issues);
    var original = high.Items;
    probe.Step("order only", () => panel.Edit(() =>
    {
        panel.Gauges.RemoveAt(0);
        panel.Gauges.Add(first);
    }));
    Check(ReferenceEquals(original[0], first) && ReferenceEquals(high.Items[0], second),
        "fresh order and stable snapshot");
}

static void InitializeDuringInsertion(bool throwing)
{
    var panel = new Panel();
    var gauge = new Gauge { LevelMm = 70 };
    var failure = new InvalidOperationException("initialization interrupted");
    using var high = Readings(panel).Where(Gauge.Properties.LevelMm, v => v > 80).Observe();
    var probe = GaugeProbe(panel, high, g => g.LevelMm > 80);
    // This later listener initializes the child as part of the insertion itself.
    using (panel.VmfChanges.AddRecursiveListener(change =>
    {
        if (change.PropertyName != "gauges") return;
        gauge.LevelMm = 90;
        if (throwing) throw failure;
    }))
    {
        probe.Step("later root listener", () =>
        {
            try
            {
                panel.Gauges.Add(gauge);
                Check(!throwing, "missing insertion listener failure");
            }
            catch (InvalidOperationException ex) when (ReferenceEquals(ex, failure)) { }
        });
    }
    Check(high.Count == 1 && high.Issues.Count == 1, "initialized reading");
    probe.Step("after initialization", () => gauge.LevelMm = 70);
}

static void EditFromQueryCallback()
{
    var panel = new Panel();
    var gauge = new Gauge { LevelMm = 90 };
    var seen = new List<double>();
    var late = new List<QueryDelta<Gauge>>();
    using var high = Readings(panel).Where(Gauge.Properties.LevelMm, v => v > 80).Observe();
    var probe = GaugeProbe(panel, high, g => g.LevelMm > 80);
    using var recursive = Gauge.Properties.LevelMm.ObserveRecursive(panel, e => seen.Add(e.NewValue));
    using (high.OnChanged(delta =>
    {
        if (delta.Added.Count == 0) return;
        probe.Verify("inserted gauge before callback edit");
        Check(probe.Deltas.Count == 1, "initial insertion delta");
        gauge.LevelMm = 70;
        high.OnChanged(late.Add);
        Check(seen.SequenceEqual([70.0]), "E4 reaches the attached child inside the query callback");
    }))
    {
        panel.Gauges.Add(gauge);
    }
    probe.Verify("query callback");
    Check(probe.Deltas.Count == 2, "ungrouped insertion and correction");
    Check(late.Count == 0, "new subscriber skips the queued correction");
    var insertion = probe.Deltas[0];
    var correction = probe.Deltas[1];
    Check(ReferenceEquals(insertion.Added.Single(), gauge) && insertion.Removed.Count == 0 && insertion.IssuesChanged
        && ReferenceEquals(correction.Removed.Single(), gauge) && correction.Added.Count == 0 && correction.IssuesChanged,
        "ordered callback deltas");
    probe.Deltas.Clear();
    probe.Step("still attached", () => gauge.LevelMm = 90);
    Check(ReferenceEquals(late.Single().Added.Single(), gauge), "new subscriber receives future delta");
    Check(seen.SequenceEqual([70.0, 90.0]), "single recursive delivery after attachment");
}

static void CallbackFailures()
{
    var gauge = new Gauge { LevelMm = 70 };
    var panel = new Panel { Gauges = { gauge } };
    var failure = new InvalidOperationException("query callback");
    using var high = Readings(panel).Where(Gauge.Properties.LevelMm, v => v > 80).Observe();
    using var throwing = high.OnChanged(_ => throw failure);
    var probe = GaugeProbe(panel, high, g => g.LevelMm > 80);
    // A subscriber runs after the result is current. Later subscribers still receive the delta.
    probe.Step("throwing subscriber", () => ExpectFailure(90));
    throwing.Dispose();
    probe.Step("reuse after listener failure", () => gauge.LevelMm = 70);

    // A failing predicate cannot produce a current result. Only that observation must close.
    using var broken = Readings(panel).Where(Gauge.Properties.LevelMm,
        value => value == 95 ? throw failure : value > 80).Observe();
    probe.Step("cache before predicate failure", () => gauge.LevelMm = 90);
    Check(broken.Items.Count == 1 && broken.Issues.Count == 1, "initial cached warning");
    probe.Step("throwing predicate", () => ExpectFailure(95));
    probe.Step("independent result", () => gauge.LevelMm = 91);
    Check(broken.Count == 0 && broken.Items.Count == 0 && broken.Issues.Count == 0,
        "failed observation released its result");

    void ExpectFailure(double value)
    {
        try
        {
            panel.Edit(() => gauge.LevelMm = value);
            throw new InvalidOperationException("Missing query failure");
        }
        catch (InvalidOperationException ex) when (ReferenceEquals(ex, failure)) { }
    }
}

static void SeparateDependencies()
{
    var gauge = new Gauge { LevelMm = 90 };
    var panel = new Panel { Gauges = { gauge } };
    using var selected = Readings(panel).Where(Gauge.Properties.Id, id => id == "selected").Observe();
    var probe = GaugeProbe(panel, selected, g => g.Id == "selected");
    Check(selected.Count == 0 && selected.Issues.Count == 1, "warning outside filter");
    probe.Step("select without changing warning", () => gauge.Id = "selected");
    probe.Step("clear warning without deselecting", () => gauge.LevelMm = 70);
    probe.Step("deselect", () => gauge.Id = "other");
    probe.Step("warn on excluded gauge", () => gauge.LevelMm = 90);
}

static void Reparent()
{
    var left = new Workshop { Stations = { new Station { Name = "Idle" } } };
    var right = new Workshop { Stations = { new Station { Name = "Idle" } } };
    var site = new WorkshopSite { Workshops = { left, right } };
    var station = new Station { Name = "Check" };
    left.Stations.Add(station);
    left.Favorites.Add(new Station { Name = "Check" });
    var validator = ModelValidator.NewBuilder(WorkshopSnapshot.Reflection).WithRule<Station>((s, context) =>
    {
        if (s.Name == "Check") context.Report(ValidationSeverity.Warning, "station.check", "name", "Inspect");
    }).Build();
    using var active = ModelQuery.From<Station>(site, WorkshopSnapshot.Reflection)
        .Where(Station.Properties.Name, name => name != "Idle")
        .WarnWhen(Station.Properties.Name, name => name == "Check", "station.check", "Inspect").Observe();
    var probe = new QueryProbe<Station>(active, () => site.Workshops
        .SelectMany(w => w.Stations).Where(s => s.Name != "Idle").ToList(),
        () => validator.Validate(site).Issues);
    probe.Step("reparent", () => site.Edit(() => station.Workshop = right));
    Check(active.Issues.Single().Path == "/workshops/1/stations/1/name", "moved path");
    probe.Step("clear warning only", () => station.Name = "Ready");

    probe.Step("make room in right workshop", () => right.Stations.RemoveAt(0));
    // A nested insertion finishes before the outer child has been initialized.
    var pending = new Station { Name = "Check" };
    using var listener = site.VmfChanges.AddRecursiveListener(change =>
    {
        if (ReferenceEquals(change.Source, left) && change.PropertyName == "stations")
        {
            right.Stations.Add(new Station { Name = "Check" });
            pending.Name = "Idle";
        }
    });
    probe.Step("nested insertion", () => left.Stations.Add(pending));
}

// Compare each settled state and its delta with independent scans in containment order.
sealed class QueryProbe<T> where T : class, IModelLinkAccess
{
    private readonly LiveQuery<T> live;
    private readonly Func<IReadOnlyList<T>> scan;
    private readonly Func<IReadOnlyList<ValidationDiagnostic>> validate;
    public List<QueryDelta<T>> Deltas { get; } = [];

    public QueryProbe(LiveQuery<T> live, Func<IReadOnlyList<T>> scan, Func<IReadOnlyList<ValidationDiagnostic>> validate)
    {
        this.live = live;
        this.scan = scan;
        this.validate = validate;
        live.OnChanged(Deltas.Add);
        Verify("initial");
    }

    public void Verify(string label)
    {
        var after = scan();
        Check(live.Count == after.Count && live.Items.SequenceEqual(after, ReferenceEqualityComparer.Instance),
            label + " membership");
        Check(SameIssues(live.Issues, validate()), label + " diagnostics");
    }

    public void Step(string label, Action edit)
    {
        var before = scan();
        var previous = validate();
        edit();
        Verify(label);
        var after = live.Items;
        var issues = live.Issues;
        IEqualityComparer<T> identity = ReferenceEqualityComparer.Instance;
        var added = after.Except(before, identity).ToList();
        var removed = before.Except(after, identity).ToList();
        var changed = !SameIssues(previous, issues);
        var notify = added.Count != 0 || removed.Count != 0 || changed;
        Check(Deltas.Count == (notify ? 1 : 0), label + " notification count");
        if (Deltas.Count == 0) return;
        var delta = Deltas.Single();
        Check(delta.Added.SequenceEqual(added, identity) && delta.Removed.SequenceEqual(removed, identity)
            && delta.IssuesChanged == changed, label + " delta");
        Deltas.Clear();
    }

    private static bool SameIssues(IReadOnlyList<ValidationDiagnostic> a, IReadOnlyList<ValidationDiagnostic> b) =>
        a.Count == b.Count && a.Zip(b).All(pair =>
        {
            var (x, y) = pair;
            return ReferenceEquals(x.Object, y.Object) && x.Severity == y.Severity && x.Code == y.Code
                && x.Message == y.Message && x.Path == y.Path && x.Property?.Name == y.Property?.Name;
        });
}

static class QueryChecks
{
    public static void Check(bool condition, string label)
    {
        if (!condition) throw new InvalidOperationException(label);
    }
}
