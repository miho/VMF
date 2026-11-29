using Eu.Mihosoft.Vmf.Conformance.Opposites;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Eu.Mihosoft.Vmf.Example.Workshops;
using Mihosoft.Vmf.Runtime;
using Xunit;
using Opposites = Eu.Mihosoft.Vmf.Conformance.Opposites.ModelSnapshot;
using Values = Eu.Mihosoft.Vmf.Conformance.Values.ModelSnapshot;
using Workshops = Eu.Mihosoft.Vmf.Example.Workshops.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public class ShallowCopyTests
{
    [Fact]
    public void SharedPhysicalListInterleavesDistinctModeledOwnersAndItsProjection()
    {
        var source = new CollectionProfile();
        var raw = source.Messages;
        var copy = Values.Reflection.ShallowCopy(source);
        Assert.Same(raw, copy.Messages);
        var sourceChanges = source.VmfChanges;
        var copyChanges = copy.VmfChanges;
        var trace = new List<string>();
        using var first = raw.AddListener(_ => trace.Add($"raw0:{sourceChanges.History.Count}"));
        using var sourceLocal = sourceChanges.AddLocalListener(change =>
        {
            Assert.Same(source, change.Source);
            trace.Add($"source:{sourceChanges.History.Count}");
        });
        var projected = source.AsReadOnly().Messages;
        var copyView = copy.AsReadOnly();
        using var projectedFirst = projected.AddListener(_ => trace.Add($"projected0:{sourceChanges.History.Count}"));
        using var later = raw.AddListener(_ => trace.Add($"raw1:{copyChanges.History.Count}"));
        using var copyReadOnly = copyView.VmfChanges.AddLocalListener(change =>
        {
            Assert.Same(copyView, change.Source);
            trace.Add("readonly-copy");
        });
        using var projectedLast = projected.AddListener(_ => trace.Add("projected1"));
        using var copyLocal = copyChanges.AddLocalListener(change =>
        {
            Assert.Same(copy, change.Source);
            trace.Add($"copy:{copyChanges.History.Count}");
        });
        sourceChanges.Start();
        copyChanges.Start();
        raw.Add("outer");
        sourceChanges.Stop();
        copyChanges.Stop();

        Assert.Equal(["raw0:0", "source:0", "projected0:1", "readonly-copy", "projected1", "raw1:0", "copy:0"], trace);
        Assert.Same(source, Assert.Single(sourceChanges.History).Source);
        Assert.Same(copy, Assert.Single(copyChanges.History).Source);
    }

    [Fact]
    public void RawCallbackCanActivateTheShallowOwnersModeledRelayOnAnExistingProjection()
    {
        var source = new CollectionProfile();
        var raw = source.Messages;
        var copy = Values.Reflection.ShallowCopy(source);
        var view = copy.AsReadOnly();
        var trace = new List<string>();
        IDisposable? modeled = null;
        using var rawListener = raw.AddListener(_ =>
        {
            trace.Add("raw");
            modeled = view.VmfChanges.AddLocalListener(change =>
            {
                Assert.Same(view, change.Source);
                trace.Add("readonly-copy");
            });
        });
        using var projected = source.AsReadOnly().Messages.AddListener(_ => trace.Add("projected"));
        try
        {
            raw.Add("first");
            Assert.Equal(["raw", "projected", "readonly-copy"], trace);
        }
        finally
        {
            modeled?.Dispose();
        }
    }

    [Fact]
    public void OrdinaryListsStayIndependentUntilMaterializedByAccessOrObservation()
    {
        var source = new CollectionProfile();
        var copy = Values.Reflection.ShallowCopy(source);
        Assert.NotSame(source.Messages, copy.Messages);
        var again = Values.Reflection.ShallowCopy(source);
        Assert.Same(source.Messages, again.Messages);

        var observed = new CollectionProfile();
        using (observed.VmfChanges.AddLocalListener(_ => { })) { }
        var observedCopy = Values.Reflection.ShallowCopy(observed);
        Assert.Same(observed.Messages, observedCopy.Messages);

        var raw = new ArchiveNode();
        var view = raw.AsReadOnly();
        var viewCopy = Values.Reflection.ShallowCopy(view);
        raw.Trail.Add(new ArchiveNode());
        Assert.Empty(viewCopy.Trail);
        var sharedView = Values.Reflection.ShallowCopy(view);
        Assert.Same(view.Trail[0], sharedView.Trail[0]);
        raw.Trail.Clear();
        Assert.Empty(sharedView.Trail);
    }

    [Fact]
    public void RecursiveHistoryRecordsBothLogicalOwnersWithoutCopyingPriorHistory()
    {
        var original = new ArchiveNode { Name = "original" };
        original.VmfChanges.Start();
        original.Trail.Add(null);
        var copy = Values.Reflection.ShallowCopy(original);
        Assert.Single(original.VmfChanges.History);
        Assert.Empty(copy.VmfChanges.History);
        Assert.False(copy.VmfChanges.IsRecording);
        original.VmfChanges.Stop();

        var root = new ArchiveNode();
        root.Children.AddRange([copy, original]);
        root.VmfChanges.Start();
        original.Trail.Add(null);
        Assert.Collection(root.VmfChanges.History, change => Assert.Same(copy, change.Source),
            change => Assert.Same(original, change.Source));
        root.VmfChanges.Stop();
    }

    [Fact]
    public void SharedListHistoryReplaysIntoBothListsOfAFreshCheckpoint()
    {
        var original = new ArchiveNode { Name = "original" };
        original.Trail.Add(null);
        var copy = Values.Reflection.ShallowCopy(original);
        copy.Name = "copy";
        var root = new ArchiveNode { Name = "root" };
        root.Children.AddRange([original, copy]);
        string checkpoint = Values.Write(root);
        var binding = new JournalBinding("conformance.shallow-copy", 1, model => ((ArchiveNode)model).Name!);

        var journal = JournalRecorder<ArchiveNode>.RecordFrame(root, Values.Registry, binding, "initial", 0,
            _ => copy.Trail.Add(null));
        Assert.Equal(["original", "copy"], Assert.Single(journal.Transactions).Operations.Select(operation => operation.Target));
        var fresh = Values.Read<ArchiveNode>(checkpoint);
        var replayed = JournalReplayer.Replay(fresh, binding, "initial", JournalJson.Read(JournalJson.Write(journal)), Values.Registry);
        Assert.All(fresh.Children, child => Assert.Single(child.Trail));
        Assert.All(replayed.Children, child => Assert.Equal(new ArchiveNode?[] { null, null }, child.Trail));
    }

    [Fact]
    public void ReusesTargetsOnlyWhenTheOppositeCanAccommodateBothOwners()
    {
        var first = new Endpoint { Id = "first" };
        var second = new Endpoint { Id = "second" };
        first.Links.Add(second);
        first.Groups.AddRange([second, null, second]);
        first.Supervisor = second;
        var oppositeChanges = new List<string>();
        using var watch = second.VmfChanges.AddLocalListener(change => oppositeChanges.Add(change.PropertyName));
        var copy = Opposites.Reflection.ShallowCopy(first);
        Assert.Equal("first", copy.Id);
        Assert.NotSame(first.Groups, copy.Groups);
        Assert.Equal(new Endpoint?[] { second, null, second }, copy.Groups);
        Assert.Same(second, Assert.Single(copy.Links));
        Assert.Same(second, copy.Supervisor);
        Assert.True(second.Panels.Contains(first));
        Assert.True(second.Panels.Contains(copy));
        Assert.True(second.Members.Contains(first));
        Assert.True(second.Members.Contains(copy));
        Assert.Contains(first, second.Reports);
        Assert.Contains(copy, second.Reports);
        Assert.Contains("panels", oppositeChanges);

        first.Peer = second;
        Assert.Throws<InvalidOperationException>(() => Opposites.Reflection.ShallowCopy(first));
        Assert.Throws<InvalidOperationException>(() => Opposites.Reflection.ShallowCopy(second)); // reports has an inverse scalar
        Assert.Same(second, first.Peer);
        Assert.Same(first, second.Peer);
        Assert.Equal(2, second.Panels.Count);
    }
}
