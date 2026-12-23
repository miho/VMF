using Eu.Mihosoft.Vmf.Conformance.Values;
using Eu.Mihosoft.Vmf.Example.Workshops;
using Mihosoft.Vmf.Runtime;
using Xunit;
using ModelSnapshot = Eu.Mihosoft.Vmf.Conformance.Values.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public class EditTests
{
    [Fact]
    public void WorkshopRefreshesOnceAfterMoveAndRename()
    {
        var site = new WorkshopSite();
        var left = new Workshop();
        var right = new Workshop();
        site.Workshops.Add(left);
        site.Workshops.Add(right);
        var station = new Station { Name = "Start" };
        left.Stations.Add(station);
        var external = new Station();
        left.Favorites.Add(external);
        var batches = new List<ModelEditBatch>();
        var inverse = new List<ModelEditBatch>();
        using var childSubscription = station.VmfChanges.AfterEdit(inverse.Add);
        var live = new List<ModelChange>();
        var changes = site.VmfChanges;
        using var observe = changes.AddRecursiveListener(live.Add);
        using var subscription = changes.AfterEdit(batch =>
        {
            Assert.DoesNotContain(station, left.Stations);
            Assert.Same(station, Assert.Single(right.Stations));
            Assert.Same(right, station.Workshop);
            Assert.Equal("Inspection", station.Name);
            batches.Add(batch);
        });
        station.Name = "Unscoped";
        site.Edit(() => station.Name = "Unscoped");
        Assert.Empty(batches);
        live.Clear();
        site.Edit(() =>
        {
            station.Edit(() => station.Workshop = right);
            site.Edit(() => station.Name = "Inspection");
            external.Name = "Outside";
            Assert.Empty(batches);
        });
        var batch = Assert.Single(batches);
        Assert.Null(batch.Failure);
        Assert.Equal(live, batch.Changes);
        Assert.Equal(["stations", "stations", "name"], batch.Changes.Select(change => change.PropertyName));
        var links = Assert.Single(inverse).Changes;
        Assert.All(links, change =>
        {
            Assert.Same(station, change.Source);
            Assert.Equal("workshop", change.PropertyName);
        });
        Assert.Same(left, links[0].OldValue);
        Assert.Same(right, links[^1].NewValue);
        var removal = Assert.IsType<ModelCollectionChange>(batch.Changes[0]);
        Assert.Same(left, removal.Source);
        Assert.Same(station, Assert.Single(removal.Removed).Value);
        var addition = Assert.IsType<ModelCollectionChange>(Assert.Single(batch.Changes,
            change => ReferenceEquals(change.Source, right)));
        Assert.Same(station, Assert.Single(addition.Added).Value);
        Assert.DoesNotContain(batch.Changes, change => ReferenceEquals(change.Source, external));
        Assert.Same(station, batch.Changes[^1].Source);
        Assert.Throws<NotSupportedException>(() => ((IList<ModelChange>)batch.Changes).Clear());
        subscription.Dispose();
        observe.Dispose();
        site.Edit(() => station.Name = "Closed");
        Assert.Single(batches);
        Assert.Empty(changes.History);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void BatchesFollowCausalOrderIndependentlyOfNativeRecording(bool recording)
    {
        var root = new ArchiveNode();
        var child = new ArchiveNode { Name = "A" };
        root.Children.Add(child);
        var live = new List<object?>();
        var changes = root.VmfChanges;
        using var nested = child.VmfChanges.AddPropertyListener("name", change =>
        {
            if (change.NewValue is "B") child.Name = "A";
        });
        using var trace = changes.AddRecursiveListener(change => live.Add(change.NewValue));
        var batches = new List<ModelEditBatch>();
        var inner = new List<ModelEditBatch>();
        using var subscription = changes.AfterEdit(batches.Add);
        using var overlap = child.VmfChanges.AfterEdit(inner.Add);
        if (recording) changes.Start();
        root.Edit(() =>
        {
            child.Edit(() => child.Name = "B");
            Assert.Single(inner);
            Assert.Empty(batches);
        });
        nested.Dispose();
        trace.Dispose();
        overlap.Dispose();
        Assert.Equal(["A", "B"], live);
        Assert.Equal(["B", "A"], Values(Assert.Single(batches)));
        Assert.Equal(["B", "A"], Values(Assert.Single(inner)));
        Assert.Empty(changes.Transactions);
        if (recording)
        {
            changes.Stop();
            var transaction = Assert.Single(changes.Transactions);
            Assert.Equal(["B", "A"], transaction.Changes.Select(change => change.NewValue));
            root.Edit(() => Assert.True(transaction.Undo()));
            root.Edit(() => Assert.True(transaction.Redo()));
            Assert.Equal(3, batches.Count);
            Assert.Equal(["B", "A"], Values(batches[1]));
            Assert.Equal(["B", "A"], Values(batches[2]));
        }
        else
        {
            Assert.Empty(changes.History);
        }
    }

    [Fact]
    public void PartialFailureAndCompletionReentryLeaveTheNextEditIndependent()
    {
        var root = new ArchiveNode();
        var changes = root.VmfChanges;
        var batches = new List<ModelEditBatch>();
        var liveFailure = new InvalidOperationException("live");
        var completionFailure = new ArgumentException("completion");
        using var live = changes.AddLocalListener(_ => throw liveFailure);
        using var first = changes.AfterEdit(_ => throw completionFailure);
        using var second = changes.AfterEdit(batches.Add);
        var error = Assert.Throws<InvalidOperationException>(() => root.Edit(() => root.Name = "Partial"));
        Assert.Same(liveFailure, error);
        Assert.Same(completionFailure, Assert.Single(ModelChanges.GetSuppressedObserverExceptions(error)));
        Assert.Same(liveFailure, Assert.Single(batches).Failure);
        Assert.Equal("Partial", root.Name);
        live.Dispose();
        Assert.Same(completionFailure, Assert.Throws<ArgumentException>(() => root.Edit(() => root.Name = "Success")));
        Assert.Null(batches[1].Failure);
        first.Dispose();
        using var reentrant = changes.AfterEdit(batch =>
        {
            if (root.Name != "Outer") return;
            root.Name = "Unscoped";
            root.Edit(() => root.Name = "Inner");
            Assert.Equal(["Outer"], Values(batch));
        });
        root.Edit(() => root.Name = "Outer");
        Assert.Equal(4, batches.Count);
        Assert.Equal(["Inner"], Values(batches[3]));
    }

    [Fact]
    public void SubscriptionMustBeActiveAtEntryAndCompletion()
    {
        var root = new ArchiveNode();
        var changes = root.VmfChanges;
        var batches = new List<ModelEditBatch>();
        IDisposable? local = null;
        local = changes.AddLocalListener(_ => local!.Dispose());
        using var first = changes.AfterEdit(batches.Add);
        using var second = changes.AfterEdit(batches.Add);
        IDisposable? late = null;
        root.Edit(() =>
        {
            root.Name = "First";
            first.Dispose();
            first.Dispose();
            late = changes.AfterEdit(batches.Add);
        });
        Assert.Equal(["First"], Values(Assert.Single(batches)));
        root.Edit(() => root.Name = "Next");
        Assert.Equal(3, batches.Count);
        Assert.Same(batches[1], batches[2]);
        late!.Dispose();
    }

    [Fact]
    public void RecordingAndHistoryHaveIndependentBoundariesAndOwners()
    {
        var root = new ArchiveNode { Name = "start" };
        var history = UndoHistory.Open(root, 2);
        Assert.Throws<InvalidOperationException>(() => UndoHistory.Open(root));
        var recorder = ChangeRecorder.Open(root);
        var tx = ChangeRecorder.Capture(root, () => { root.Name = "one"; root.Name = "two"; });
        Assert.Equal(UndoResult.Applied, history.Undo());
        Assert.Equal("one", root.Name);
        Assert.Equal(3, recorder.Changes.Count);
        Assert.Equal(3, recorder.PublishTransaction().Changes.Count);
        Assert.Empty(recorder.PublishTransaction().Changes);
        Assert.Single(recorder.Transactions);
        recorder.Dispose();
        Assert.Equal(UndoResult.Applied, history.Redo());
        history.Dispose();
        using (var next = UndoHistory.Open(root))
        {
            history.Dispose();
            Assert.False(next.CanUndo);
            Assert.True(tx.Undo());
            Assert.Equal("start", root.Name);
            Assert.True(next.CanUndo);
        }
        Assert.True(tx.Redo());
        Assert.Equal("two", root.Name);
    }

    [Fact]
    public void LiveHistoryWithALocalListenerRejectsReentryAndReportsInterruptedReplay()
    {
        var root = new ArchiveNode { Name = "A" };
        using var history = UndoHistory.Open(root);
        using var subscription = root.VmfChanges.AddLocalListener(change =>
        {
            Assert.Throws<InvalidOperationException>(() => history.Undo());
            if (change.IsReplay) throw new ArgumentException("observer");
        });
        root.Name = "B";
        Assert.True(history.CanUndo);
        var failure = Assert.Throws<InvalidOperationException>(() => history.Undo());
        Assert.IsType<ArgumentException>(failure.InnerException);
        Assert.Equal("A", root.Name);
        Assert.False(history.CanUndo);
        Assert.False(history.CanRedo);
    }

    [Fact]
    public void LiveHistoryMovesBeforeCompletionAndMarksInverseReplay()
    {
        var root = new Workshop();
        var station = new Station();
        var external = new Station();
        using var history = UndoHistory.Open(root);
        var inverse = new List<ModelChange>();
        var fresh = new List<ModelChange>();
        using var derived = external.VmfChanges.AddLocalListener(fresh.Add);
        using var links = station.VmfChanges.AddLocalListener(change =>
        {
            if (change.PropertyName != "workshop") return;
            inverse.Add(change);
            if (change.IsReplay) external.Name = "derived" + inverse.Count;
        });
        var batches = new List<ModelEditBatch>();
        var cursors = new List<bool>();
        using var completed = root.VmfChanges.AfterEdit(batch =>
        {
            batches.Add(batch);
            cursors.Add(history.CanUndo);
        });
        root.Edit(() =>
        {
            root.Stations.Add(station);
            station.Name = "Inspect";
        });
        Assert.Equal(UndoResult.Applied, history.Undo());
        Assert.Null(station.Workshop);
        Assert.Equal(UndoResult.Applied, history.Redo());
        Assert.Same(root, station.Workshop);
        Assert.Equal([true, false, true], cursors);
        Assert.All(batches[0].Changes, change => Assert.False(change.IsReplay));
        Assert.All(batches.Skip(1).SelectMany(b => b.Changes), change => Assert.True(change.IsReplay));
        Assert.Equal([false, true, true], inverse.Select(change => change.IsReplay));
        Assert.Equal([false, false], fresh.Select(change => change.IsReplay));
        var error = Assert.Throws<ArgumentException>(() => root.Edit(() =>
        {
            station.Name = "Applied";
            throw new ArgumentException("partial");
        }));
        Assert.Same(error, batches[3].Failure);
        Assert.Equal(UndoResult.Applied, history.Undo());
        Assert.Equal("Inspect", station.Name);
    }

    [Fact]
    public void FailedMoveIsVisibleAndUndoRestoresTheOriginalPosition()
    {
        var root = new ArchiveNode();
        var left = new ArchiveNode();
        var right = new ArchiveNode();
        var child = new ArchiveNode { Name = "Draft" };
        root.Children.AddRange([left, right]);
        var original = left.Children;
        original.AddRange([new ArchiveNode(), child, new ArchiveNode()]);
        var batches = new List<ModelEditBatch>();
        var moves = new List<int>();
        using var raw = original.AddListener(_ => moves.Add(original.Count));
        using var done = root.VmfChanges.AfterEdit(batches.Add);
        using var history = UndoHistory.Open(root);
        var error = Assert.Throws<InvalidOperationException>(() => root.Edit(() =>
        {
            child.Name = "Moved";
            child.Parent = right;
            Assert.Equal([2], moves);
            Assert.Empty(batches);
            throw new InvalidOperationException("cancel");
        }));
        Assert.Same(error, Assert.Single(batches).Failure);
        Assert.Same(child, Assert.Single(right.Children));
        Assert.Same(right, child.Parent);
        Assert.Equal("Moved", child.Name);
        Assert.Equal(UndoResult.Applied, history.Undo());
        Assert.False(history.CanUndo);
        Assert.Equal([2, 3], moves);
        Assert.Same(child, original[1]);
        Assert.Same(left, child.Parent);
        Assert.Equal("Draft", child.Name);
        Assert.Equal(UndoResult.Applied, history.Redo());
        Assert.Same(right, child.Parent);
        Assert.Equal("Moved", child.Name);
        Assert.Equal(3, batches.Count);
    }

    [Fact]
    public void JournalRetainsEarlierChangesAndItsOwnFrameBoundary()
    {
        var root = new ArchiveNode { Name = "Start" };
        var baseline = new ArchiveNode { Name = "Start" };
        var binding = new JournalBinding("conformance.edits", 1, _ => "root");
        var batches = new List<ModelEditBatch>();
        var changes = root.VmfChanges;
        using var subscription = changes.AfterEdit(batches.Add);
        using var history = UndoHistory.Open(root);
        using var recorder = JournalRecorder<ArchiveNode>.Open(root, ModelSnapshot.Registry, binding, "base", 0);
        root.Name = "Prior";
        root.Edit(() => root.Name = "First");
        root.Edit(() => root.Name = "Last");
        Assert.Equal(2, batches.Count);
        Assert.Empty(changes.Transactions);
        Assert.Empty(changes.History);
        Assert.False(changes.IsRecording);
        Assert.False(changes.IsModelVersioningEnabled);
        Assert.Equal(UndoResult.Applied, history.Undo());
        Assert.Equal(UndoResult.Applied, history.Redo());
        var document = recorder.Finish();
        Assert.Equal(5, Assert.Single(document.Transactions).Operations.Count);
        var replayed = JournalReplayer.Replay(baseline, binding, "base", document, ModelSnapshot.Registry);
        Assert.Equal("Last", replayed.Name);
    }

    private static IEnumerable<object?> Values(ModelEditBatch batch) => batch.Changes.Select(change => change.NewValue);
}
