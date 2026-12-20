using Eu.Mihosoft.Vmftest.Performance;
using Mihosoft.Vmf.Runtime;

namespace Vmf.Performance;

// Separate diagnostics corresponding to ModelScenarios.observerCases() in the Java lane.
static partial class ModelScenarios
{
    private enum Observer { None, Direct, DirectNamed, Manual, Named, Predicate, Mixed, Distinct, Both }
    private enum Selection { Sparse, Match, Miss }

    public static List<Scenario> ObserverCases() =>
    [
        Scalar("setter", Observer.None, 0),
        Scalar("direct-manual-1", Observer.Direct, 1),
        Scalar("direct-named-1", Observer.DirectNamed, 1),
        Scalar("native-manual-1", Observer.Manual, 1),
        Scalar("native-named-1", Observer.Named, 1),
        Scalar("native-predicate-1", Observer.Predicate, 1),
        Scalar("native-manual-16", Observer.Manual, 16),
        Scalar("native-named-16", Observer.Named, 16),
        Scalar("native-predicate-16", Observer.Predicate, 16),
        Scalar("native-mixed-16", Observer.Mixed, 16),
        Scalar("native-mixed-16", Observer.Mixed, 16, record: true),
        Scalar("native-named-1", Observer.Named, 1, Selection.Match),
        Scalar("native-named-16", Observer.Named, 16, Selection.Match),
        Scalar("native-named-1", Observer.Named, 1, Selection.Miss),
        Scalar("native-named-16", Observer.Named, 16, Selection.Miss),
        Scalar("native-named-1", Observer.Named, 1, record: true),
        Scalar("native-named-1", Observer.Named, 1, Selection.Match, true),
        Scalar("native-named-1", Observer.Named, 1, Selection.Miss, true),
        new("observer-reparent-named-match", 255, () => Reparent(true, "children")),
        new("observer-reparent-named-miss", 255, () => Reparent(true, "value")),
        new("observer-reparent-named-match-recording", 255, () => Reparent(true, "children", true)),
        new("observer-reparent-named-miss-recording", 255, () => Reparent(true, "value", true)),
        Scalar("native-named-16", Observer.Named, 16, record: true),
        Scalar("native-named-16", Observer.Named, 16, Selection.Match, true),
        Scalar("native-named-16", Observer.Named, 16, Selection.Miss, true),
        Scalar("native-distinct-16", Observer.Distinct, 16, Selection.Match),
        Scalar("native-distinct-16", Observer.Distinct, 16, Selection.Miss),
        Scalar("native-both-scopes", Observer.Both, 2, Selection.Miss),
        Scalar("native-both-scopes", Observer.Both, 2, Selection.Match),
        Scalar("native-both-scopes", Observer.Both, 2, Selection.Sparse, true),
        Scalar("direct-named-1", Observer.DirectNamed, 1, Selection.Miss)
    ];

    private static Scenario Scalar(string name, Observer observer, int subscribers,
        Selection selection = Selection.Sparse, bool record = false)
    {
        string suffix = selection.ToString().ToLowerInvariant() + (record ? "-recording" : "");
        return new($"observer-{name}-{suffix}", 4096, () => ScalarBatch(observer, subscribers, selection, record));
    }

    private static Batch ScalarBatch(Observer observer, int subscribers, Selection selection, bool record)
    {
        var root = Node("root", 0);
        var leaf = Chain(root);
        var observed = observer == Observer.Both ? leaf : root;
        var changes = observed.VmfChanges;
        var counters = new int[subscribers];
        var subscriptions = new IDisposable[subscribers];
        int unexpected = 0;
        for (int i = 0; i < subscribers; i++)
        {
            int slot = i;
            bool broad = observer == Observer.Mixed && slot == 0;
            void Direct(ModelPropertyNotification change)
            {
                if (!ReferenceEquals(change.Source, leaf)) unexpected++;
                if (change.PropertyName == "value") counters[slot]++;
                else if (observer == Observer.DirectNamed) unexpected++;
            }
            void Receive(ModelChange change)
            {
                if (!ReferenceEquals(change.Source, leaf) || change.Kind != ModelChangeKind.Property
                    || !broad && change.PropertyName != "value") unexpected++;
                counters[slot]++;
            }
            subscriptions[i] = observer switch
            {
                Observer.Direct => leaf.VmfChanges.AddDirectPropertyListener(Direct),
                Observer.DirectNamed => leaf.VmfChanges.AddDirectPropertyListener("value", Direct),
                Observer.Manual => changes.AddRecursiveListener(change =>
                {
                    if (change.PropertyName == "value") Receive(change);
                }),
                Observer.Mixed when broad => changes.AddRecursiveListener(Receive),
                Observer.Distinct when slot == 0 =>
                    changes.AddPropertyListener("id", _ => unexpected++, ModelChangeScope.Recursive),
                Observer.Both => changes.AddPropertyListener("value", Receive,
                    slot == 0 ? ModelChangeScope.Local : ModelChangeScope.Recursive),
                Observer.Named or Observer.Mixed or Observer.Distinct =>
                    changes.AddPropertyListener("value", Receive, ModelChangeScope.Recursive),
                Observer.Predicate => changes.AddFilteredListener(
                    change => change.PropertyName == "value", Receive, ModelChangeScope.Recursive),
                _ => throw new InvalidOperationException("Unknown observer")
            };
        }
        var recorder = record ? ChangeRecorder.Open(observed) : null;

        return new(iterations =>
        {
            for (int i = 1; i <= iterations; i++)
            {
                if (selection == Selection.Match || selection == Selection.Sparse && (i & 7) == 0) leaf.Value = i;
                else leaf.Weight = i;
            }
        }, iterations =>
        {
            int matches = selection == Selection.Match ? iterations : selection == Selection.Miss ? 0 : iterations / 8;
            int value = selection == Selection.Sparse ? matches * 8 : matches;
            int weight = selection == Selection.Match ? 0 : iterations - (value == iterations ? 1 : 0);
            Require(leaf.Value == value && leaf.Weight == weight, "Lost a scalar assignment");
            Require(unexpected == 0, "Incorrect source, name or kind");
            for (int i = 0; i < subscribers; i++)
            {
                int expected = observer == Observer.Mixed && i == 0 ? iterations : matches;
                if (observer == Observer.Distinct && i == 0) expected = 0;
                Require(counters[i] == expected, $"Expected {expected} notifications, got {counters[i]}");
                subscriptions[i].Dispose();
            }
            if (recorder is not null) VerifyHistory(recorder, iterations);
        });
    }

    private static void VerifyHistory(ChangeRecorder recorder, int expected)
    {
        using (recorder)
        {
            Require(recorder.Changes.Count == expected, "Recording lost an edit filtered from delivery");
            var transaction = recorder.PublishTransaction();
            Require(recorder.Transactions.Count == 1 && transaction.Changes.Count == expected,
                "The transaction must include all edits");
        }
    }
}
