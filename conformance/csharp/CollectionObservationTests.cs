using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public class CollectionObservationTests
{
    [Fact]
    public void ScalarSequenceEmitsIndexedEditAndOnlyAcceptedChangesAreRecorded()
    {
        var model = new CollectionProfile();
        var changes = model.VmfChanges;
        var events = new List<ModelChange>();
        using var watch = changes.AddLocalListener(events.Add);
        changes.Start();
        model.Phases.AddRange(["first", "second"]);
        Assert.False(model.Phases.Add("first"));
        Assert.ThrowsAny<ArgumentException>(() => model.Phases.AddRange(["bad1", "bad2"]));
        model.Phases.Move(1, 0);
        changes.Stop();

        Assert.Equal(2, events.Count);
        var insert = Assert.IsType<ModelCollectionChange>(events[0]);
        Assert.Equal(ModelChangeKind.List, insert.Kind);
        Assert.Equal("phases", insert.PropertyName);
        Assert.Same(model, insert.Source);
        Assert.Empty(insert.Removed);
        Assert.Equal([new ModelCollectionEntry("first", 0), new ModelCollectionEntry("second", 1)], insert.Added);
        var move = Assert.IsType<ModelCollectionChange>(events[1]);
        Assert.Equal([new ModelCollectionEntry("first", 0), new ModelCollectionEntry("second", 1)], move.Removed);
        Assert.Equal([new ModelCollectionEntry("second", 0), new ModelCollectionEntry("first", 1)], move.Added);

        var transaction = Assert.Single(changes.Transactions);
        Assert.True(transaction.Undo());
        Assert.Empty(model.Phases);
        Assert.True(transaction.Redo());
        Assert.Equal(["second", "first"], model.Phases);

        var copy = new CollectionProfile();
        insert.Apply(copy);
        move.Apply(copy);
        Assert.Equal(["second", "first"], copy.Phases);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void OrdinaryScalarFiltersUseSparsePositionsForHistoryAndCompatibleApply(bool retain)
    {
        double?[] candidates = [-0.0, null, double.NaN];
        double?[] before = ScalarFilterReadings();
        int[] positions = retain ? [0, 3, 7] : [1, 2, 4, 5, 6];
        double?[] survivors = retain ? [before[1], null, before[4], before[5], before[6]] : [before[0], 4.0, 7.0];
        var profile = new CollectionProfile();
        IModelList<double?> readings = profile.Readings;
        readings.AddRange(before);
        var events = new List<ModelListChange<double?>>();
        var viewEvents = new List<ModelListChange<double?>>();
        using var observer = readings.AddListener(events.Add);
        using var viewObserver = profile.AsReadOnly().Readings.AddListener(viewEvents.Add);

        var changes = profile.VmfChanges;
        changes.Start();
        Assert.True(retain ? readings.RetainAll(candidates) : readings.RemoveAll(candidates));
        changes.Stop();
        var removal = Assert.IsType<ModelCollectionChange>(Assert.Single(changes.History));
        var direct = Assert.Single(events);
        var projected = Assert.Single(viewEvents);
        Assert.Same(profile.AsReadOnly().Readings, projected.Source);
        Assert.Equal(positions, direct.Removed.Select(pair => pair.Index));
        Assert.Equal(positions, projected.Removed.Select(pair => pair.Index));
        Assert.Equal(positions, removal.Removed.Select(pair => pair.Index!.Value));
        AssertBits(positions.Select(index => before[index]), direct.Removed.Select(pair => pair.Value));
        AssertBits(survivors, readings);

        Assert.True(removal.Undo());
        AssertBits(before, readings);
        Assert.Equal(retain ? 4 : 3, events.Count);
        if (retain)
        {
            Assert.Equal(0, Assert.Single(events[1].Added).Index);
            Assert.Equal(3, Assert.Single(events[2].Added).Index);
            Assert.Equal(7, Assert.Single(events[3].Added).Index);
        }
        else
        {
            Assert.Equal(new[] { 1, 2 }, events[1].Added.Select(pair => pair.Index));
            Assert.Equal(new[] { 4, 5, 6 }, events[2].Added.Select(pair => pair.Index));
            readings[1] = +0.0;
            Assert.False(removal.CanRedo);
            readings[1] = -0.0;
        }
        Assert.True(removal.Redo());
        Assert.Equal(positions, events[^1].Removed.Select(pair => pair.Index));
        AssertBits(survivors, readings);
        int eventCount = events.Count;
        Assert.False(retain ? readings.RetainAll(candidates) : readings.RemoveAll(candidates));
        Assert.Equal(eventCount, events.Count);

        var other = new CollectionProfile();
        double?[] otherBefore = [91, 92, 93, 94, 95, 96, 97, 98];
        other.Readings.AddRange(otherBefore);
        var receiverEvents = new List<ModelListChange<double?>>();
        using var watchingReceiver = other.Readings.AddListener(receiverEvents.Add);
        removal.Apply(other);
        var receiverRemoval = Assert.Single(receiverEvents);
        Assert.Equal(positions, receiverRemoval.Removed.Select(pair => pair.Index));
        AssertBits(positions.Select(index => otherBefore[index]), receiverRemoval.Removed.Select(pair => pair.Value));
        double?[] receiverSurvivors = retain ? [92, 93, 95, 96, 97] : [91, 94, 98];
        AssertBits(receiverSurvivors, other.Readings);
    }

    private static double?[] ScalarFilterReadings() =>
        [+0.0, -0.0, null, 4.0, -0.0, BitConverter.Int64BitsToDouble(0x7ff8000000000042L),
            BitConverter.Int64BitsToDouble(unchecked((long)0xfff8000000000017UL)), 7.0];

    private static void AssertBits(IEnumerable<double?> expected, IEnumerable<double?> actual) =>
        Assert.Equal(expected.Select(ToBits), actual.Select(ToBits));

    private static long? ToBits(double? value) => value is double number ? BitConverter.DoubleToInt64Bits(number) : null;
}
