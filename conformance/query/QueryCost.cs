using System.Runtime.CompilerServices;
using Mihosoft.Vmf.Query;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

// Count application work independently of elapsed time or the speed of the test machine.
internal static class QueryCost
{
    internal static void Verify()
    {
        foreach (int size in new[] { 1, 64, 4096 }) Scaling(size);
        var retainedPanel = new Panel();
        var releasedQuery = ClosedQuery(retainedPanel);
        var retainedHandles = ClosedHandles();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        GC.WaitForPendingFinalizers();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        Check(!releasedQuery.IsAlive, "A live panel retained a closed query");
        Check(!retainedHandles.Panel.IsAlive && !retainedHandles.Gauge.IsAlive, "Closed handles retained the graph");
        Console.WriteLine("C# released the graph, predicates, results and subscriptions after disposal.");
        GC.KeepAlive(retainedPanel);
        GC.KeepAlive(retainedHandles);
    }

    private static void Scaling(int size)
    {
        var panel = new Panel();
        panel.Gauges.AddRange(Enumerable.Range(0, size).Select(_ => new Gauge()));
        var one = panel.Gauges[size / 2]!;
        int predicates = 0, rules = 0;
        var level = Gauge.Properties.LevelMm;
        using (var high = ModelQuery.From<Gauge>(panel, ModelSnapshot.Reflection)
                   .Where(level, value => { predicates++; return value > 80; })
                   .WarnWhen(level, value => { rules++; return value > 80; }, "high", "Above 80")
                   .Observe())
        {
            Check(predicates == size && rules == size, "Initial pass");
            predicates = rules = 0;
            one.Id = "unrelated";
            Check(predicates == 0 && rules == 0, "Unrelated property");
            one.LevelMm = 90;
            Check(high.Count == 1 && ReferenceEquals(high.Items.Single(), one) &&
                  ReferenceEquals(high.Issues.Single().Object, one), "Exact owner");
            Check(predicates == 1 && rules == 1, "One change must evaluate one gauge");
            Console.WriteLine($"C# {size} gauges, one reading change: {predicates} predicate, {rules} rule");
            predicates = rules = 0;
            panel.Edit(() =>
            {
                one.LevelMm = 75;
                one.LevelMm = 99;
                one.LevelMm = 70;
            });
            Check(high.Count == 0 && high.Issues.Count == 0, "Group result");
            Check(predicates == 1 && rules == 1, "One evaluation per affected gauge per edit");

            predicates = rules = 0;
            var extra = new Gauge { LevelMm = 95 };
            panel.Gauges.Insert(0, extra);
            Check(high.Count == 1 && ReferenceEquals(high.Items.Single(), extra), "New match on insertion");
            Check(predicates == 1 && rules == 1, "Evaluate only the new child");
            panel.Gauges.RemoveAt(0);
            extra.LevelMm = 75;
            Check(high.Count == 0 && high.Issues.Count == 0, "Removed warning");
            Check(predicates == 1 && rules == 1, "No evaluation on removal or detached write");
        }
        one.LevelMm = 90;
        Check(predicates == 1 && rules == 1, "Disposed query still evaluating");
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static WeakReference ClosedQuery(Panel panel)
    {
        using var high = ModelQuery.From<Gauge>(panel, ModelSnapshot.Reflection)
            .Where(Gauge.Properties.LevelMm, n => n > 80).Observe();
        return new WeakReference(high);
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static (object Query, IDisposable Token, WeakReference Panel, WeakReference Gauge) ClosedHandles()
    {
        var panel = new Panel();
        var gauge = new Gauge { LevelMm = 99 };
        panel.Gauges.Add(gauge);
        var level = Gauge.Properties.LevelMm;
        // Hold both subscription handles, force the caches, and deliberately capture the graph.
        using var high = ModelQuery.From<Gauge>(panel, ModelSnapshot.Reflection)
            .Where(level, n => n > 80 && gauge != null)
            .WarnWhen(level, n => n > 80, "high", "Above 80").Observe();
        Check(high.Items.Count == 1 && high.Issues.Count == 1, "Expected cached match and diagnostic");
        var token = high.OnChanged(delta => GC.KeepAlive(panel));
        return (high, token, new WeakReference(panel), new WeakReference(gauge));
    }

    private static void Check(bool ok, string message)
    {
        if (!ok) throw new InvalidOperationException(message);
    }
}
