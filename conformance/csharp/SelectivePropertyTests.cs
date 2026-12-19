using System.ComponentModel;
using System.Runtime.CompilerServices;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class SelectivePropertyTests
{
    [Fact]
    public void NamedScopesShareRegistrationOrderAndPredicatesStillInspectEveryChange()
    {
        var sample = new ScalarSample();
        var changes = sample.VmfChanges;
        var trace = new List<string>();
        using var wrongCase = changes.AddPropertyListener("IntValue", _ => Assert.Fail("Names are case sensitive"));
        using var first = changes.AddPropertyListener("intValue", _ => trace.Add("first"));
        using var recursive = changes.AddPropertyListener("intValue", _ => trace.Add("recursive"),
            ModelChangeScope.Recursive);
        using var third = ScalarSample.Properties.IntValue.Observe(sample, c => trace.Add($"typed:{c.NewValue}"));
        using var other = changes.AddPropertyListener("longValue", _ => trace.Add("long"));

        sample.IntValue = 1;
        sample.DoubleValue = 1;
        sample.LongValue = 1;
        Assert.Equal(["first", "recursive", "typed:1", "long"], trace);
        trace.Clear();
        first.Dispose();
        third.Dispose();
        sample.IntValue = 2;
        Assert.Equal(["recursive"], trace);

        trace.Clear();
        using (changes.AddFilteredListener(c =>
        {
            trace.Add($"test:{c.PropertyName}");
            return c.NewValue is double;
        }, _ => trace.Add("accepted")))
        {
            sample.IntValue = 3;
            sample.DoubleValue = 2;
        }
        sample.DoubleValue = 3;
        Assert.Equal(["recursive", "test:intValue", "test:doubleValue", "accepted"], trace);
        Assert.Equal(3, sample.DoubleValue);
    }

    [Fact]
    public void AReplacementInTheOtherScopeSeesNestedAndFutureWritesOnly()
    {
        var sample = new ScalarSample();
        var changes = sample.VmfChanges;
        var trace = new List<string>();
        IDisposable? recursive = null;
        using var local = changes.AddPropertyListener("intValue", change =>
        {
            trace.Add($"local {change.NewValue}");
            if (change.NewValue is not 1) return;
            recursive!.Dispose();
            recursive = changes.AddPropertyListener("intValue", next => trace.Add($"new {next.NewValue}"),
                ModelChangeScope.Recursive);
            sample.IntValue = 2;
        });
        recursive = changes.AddPropertyListener("intValue", _ => trace.Add("old"), ModelChangeScope.Recursive);
        sample.DoubleValue = 1;
        sample.IntValue = 1;
        sample.IntValue = 3;
        Assert.Equal(["local 1", "local 2", "new 2", "old", "local 3", "new 3"], trace);
        changes.Start();
        sample.DoubleValue = 2;
        sample.LongValue = 2;
        changes.Stop();
        Assert.Equal(["doubleValue", "longValue"], changes.History.Select(c => c.PropertyName));
        recursive.Dispose();
    }

    [Fact]
    public void NestedWritesUseTheNewSelectionEvenWhenAnOuterListenerFails()
    {
        var sample = new ScalarSample();
        var trace = new List<string>();
        var failure = new InvalidOperationException("outer");
        IDisposable? removed = null;
        using var first = sample.VmfChanges.AddPropertyListener("intValue", change =>
        {
            trace.Add($"first:{change.NewValue}");
            if (!Equals(change.NewValue, 1)) return;
            removed!.Dispose();
            sample.IntValue = 2;
            throw failure;
        });
        removed = sample.VmfChanges.AddPropertyListener("intValue", change => trace.Add($"removed:{change.NewValue}"));

        Assert.Same(failure, Assert.Throws<InvalidOperationException>(() => sample.IntValue = 1));
        sample.IntValue = 3;
        Assert.Equal(["first:1", "first:2", "removed:1", "first:3"], trace);
    }

    [Fact]
    public void ACloserListenerCanChangeTheAncestorSelectionBeforeItsTurn()
    {
        var root = new ArchiveNode();
        var leaf = new ArchiveNode();
        root.Children.Add(leaf);
        var trace = new List<string>();
        using var other = root.VmfChanges.AddPropertyListener("anchor", _ => Assert.Fail("Unexpected reference"),
            ModelChangeScope.Recursive);
        IDisposable? late = null;
        using var near = leaf.VmfChanges.AddPropertyListener("name", c =>
        {
            trace.Add($"near:{c.NewValue}");
            if (!Equals(c.NewValue, "outer")) return;
            late = root.VmfChanges.AddPropertyListener("name", next => trace.Add($"root:{next.NewValue}"),
                ModelChangeScope.Recursive);
            leaf.Name = "nested";
        });
        leaf.Name = "outer";
        late!.Dispose();
        leaf.Name = "last";
        Assert.Equal(["near:outer", "near:nested", "root:nested", "root:outer", "near:last"], trace);
    }

    [Fact]
    public void NativeAndReadOnlyDeliveryRemainIndependentOfNamedMisses()
    {
        var sample = new ScalarSample();
        var changes = sample.VmfChanges;
        var native = (INotifyPropertyChanged)sample;
        var trace = new List<string>();
        IDisposable? late = null;
        void NativeChange(object? sender, PropertyChangedEventArgs args)
        {
            trace.Add($"native:{args.PropertyName}");
            late ??= changes.AddPropertyListener("intValue", change => trace.Add($"modeled:{change.NewValue}"));
        }
        native.PropertyChanged += NativeChange;
        using var miss = changes.AddPropertyListener("description", _ => Assert.Fail("Unexpected description"));
        using var direct = changes.AddDirectPropertyListener("intValue", change => trace.Add($"direct:{change.NewValue}"));
        sample.IntValue = 1;
        Assert.Equal(["native:IntValue", "modeled:1", "direct:1"], trace);
        native.PropertyChanged -= NativeChange;
        late!.Dispose();
        direct.Dispose();

        var view = sample.AsReadOnly();
        var events = new List<ReadOnlyModelChange>();
        using var projected = view.VmfChanges.AddPropertyListener("intValue", events.Add);
        sample.IntValue = 2;
        sample.LongValue = 2;
        Assert.Same(view, Assert.Single(events).Source);
        Assert.Equal(2, events[0].NewValue);
    }

    [Fact]
    public void RecordingVersioningAndEditCompletionSeeUnselectedProperties()
    {
        var sample = new ScalarSample();
        var changes = sample.VmfChanges;
        using var watch = changes.AddPropertyListener("description", _ => Assert.Fail("Unexpected description"),
            ModelChangeScope.Recursive);
        var batches = new List<ModelEditBatch>();
        using (changes.AfterEdit(batches.Add))
            sample.Edit(() => { sample.IntValue = 1; sample.LongValue = 2; });
        Assert.Equal(["intValue", "longValue"], Assert.Single(batches).Changes.Select(c => c.PropertyName));

        changes.EnableModelVersioning();
        sample.IntValue = 2;
        changes.DisableModelVersioning();
        Assert.Equal(1, changes.ModelVersion.VersionNumber);

        changes.Start();
        sample.LongValue = 3;
        sample.IntValue = 4;
        changes.Stop();
        Assert.Equal(["longValue", "intValue"], changes.History.Select(c => c.PropertyName));
        var transaction = Assert.Single(changes.Transactions);
        Assert.True(transaction.Undo());
        Assert.Equal(2, sample.IntValue);
        Assert.Equal(2, sample.LongValue);
        Assert.True(transaction.Redo());
        Assert.Equal(4, sample.IntValue);
        Assert.Equal(3, sample.LongValue);
    }

    [Fact]
    public void UnselectedContainmentEditsStillUpdateRecursiveCoverage()
    {
        var left = new ArchiveNode();
        var right = new ArchiveNode();
        var branch = new ArchiveNode();
        var leaf = new ArchiveNode();
        branch.Children.Add(leaf);
        var seen = new List<string>();
        using var a = left.VmfChanges.AddPropertyListener("name", c => seen.Add($"left:{c.NewValue}"),
            ModelChangeScope.Recursive);
        using var b = right.VmfChanges.AddPropertyListener("name", c => seen.Add($"right:{c.NewValue}"),
            ModelChangeScope.Recursive);
        left.Children.Add(branch);
        leaf.Name = "one";
        right.Children.Add(branch);
        leaf.Name = "two";
        right.Children.Clear();
        leaf.Name = "off";
        left.Children.Add(branch);
        leaf.Name = "three";
        Assert.Equal(["left:one", "right:two", "left:three"], seen);
    }

    [Fact]
    public void RefreshReleasesTheRemovedObserverWhileAnotherNameRemainsActive()
    {
        var sample = new ScalarSample();
        using var remaining = sample.VmfChanges.AddPropertyListener("intValue", _ => { });
        var removed = AddAndRemove(sample);
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        GC.WaitForPendingFinalizers();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        Assert.False(removed.IsAlive);
        GC.KeepAlive(sample);
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static WeakReference AddAndRemove(ScalarSample sample)
    {
        var target = new object();
        using var listener = sample.VmfChanges.AddPropertyListener("longValue", _ => GC.KeepAlive(target));
        sample.LongValue = 42;
        return new(target);
    }
}
