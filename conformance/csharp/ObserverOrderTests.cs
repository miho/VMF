using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;
using SummarySnapshot = Eu.Mihosoft.Vmf.Conformance.Modelsummaries.ModelSnapshot;
using SummaryValues = Eu.Mihosoft.Vmf.Conformance.Modelsummaries.SummaryValues;

namespace Vmf.CSharp.Conformance;

public class ObserverOrderTests
{

    public enum RecordingAction { Start, Stop, Restart, Clear }

    [Theory]
    [InlineData(RecordingAction.Start, false, false)]
    [InlineData(RecordingAction.Start, false, true)]
    [InlineData(RecordingAction.Start, true, true)]
    [InlineData(RecordingAction.Stop, false, false)]
    [InlineData(RecordingAction.Stop, false, true)]
    [InlineData(RecordingAction.Stop, true, true)]
    [InlineData(RecordingAction.Restart, false, false)]
    [InlineData(RecordingAction.Restart, false, true)]
    [InlineData(RecordingAction.Restart, true, true)]
    [InlineData(RecordingAction.Clear, false, false)]
    [InlineData(RecordingAction.Clear, false, true)]
    [InlineData(RecordingAction.Clear, true, true)]
    public void ScalarRecordingLifecycleTakesEffectAtTheCurrentRelay(
        RecordingAction action, bool insideAncestor, bool existingRelay)
    {
        var root = new ArchiveNode { Name = "root" };
        var child = new ArchiveNode { Name = "initial" };
        root.Children.Add(child);
        var recording = root.VmfChanges;
        var live = new List<string>();
        var duringCallback = new List<string>();

        void ChangeRecording(ModelChange change)
        {
            if (change.NewValue is not "outer") return;
            ApplyRecordingAction(recording, action);
            child.Name = "nested";
            duringCallback.AddRange(RecordedValues(recording));
        }

        using var local = insideAncestor ? null : child.VmfChanges.AddPropertyListener("name", ChangeRecording);
        using var ancestor = existingRelay ? recording.AddRecursiveListener(change =>
        {
            if (!ReferenceEquals(change.Source, child)) return;
            live.Add(Assert.IsType<string>(change.NewValue));
            if (insideAncestor) ChangeRecording(change);
        }) : null;

        if (action != RecordingAction.Start)
        {
            recording.Start();
            root.Name = "seed";
        }
        child.Name = "outer";

        string[] expected = action == RecordingAction.Stop ? ["seed"]
            : insideAncestor || (action == RecordingAction.Start && !existingRelay) ? ["nested"] : ["nested", "outer"];
        string[] visible = action == RecordingAction.Stop ? ["seed"]
            : insideAncestor && action != RecordingAction.Start ? [] : ["nested"];
        Assert.Equal(visible, duringCallback);
        // Recordings started, stopped or cleared inside a listener are not part of the portable contract: compare
        // which edits were recorded, not their order.
        Assert.Equal(expected, RecordedValues(recording).Order(StringComparer.Ordinal));
        Assert.Equal(insideAncestor ? ["outer", "nested"] : existingRelay ? ["nested", "outer"] : [], live);
        recording.Stop();
        Assert.Equal(expected, Assert.Single(recording.Transactions).Changes
            .Select(change => Assert.IsType<string>(change.NewValue)).Order(StringComparer.Ordinal));
    }

    private static void ApplyRecordingAction(ModelChanges recording, RecordingAction action)
    {
        switch (action)
        {
            case RecordingAction.Start:
                recording.Start();
                break;
            case RecordingAction.Stop:
                recording.Stop();
                break;
            case RecordingAction.Restart:
                recording.Stop();
                recording.Start();
                break;
            case RecordingAction.Clear:
                recording.Clear();
                break;
        }
    }

    private static IEnumerable<string> RecordedValues(ModelChanges recording) =>
        recording.History.Select(change => Assert.IsType<string>(change.NewValue));

    [Fact]
    public void NativeStopDuringScalarDeliveryCannotProduceAPartialPortableJournal()
    {
        var root = new ArchiveNode { Name = "initial" };
        var binding = new JournalBinding("conformance.observer-order", 1, _ => "root");
        using var local = root.VmfChanges.AddLocalListener(_ => root.VmfChanges.Stop());
        using var recorder = JournalRecorder<ArchiveNode>.Start(root, ModelSnapshot.Registry, binding, "initial", 0);
        root.Name = "committed";
        Assert.Empty(root.VmfChanges.History);
        Assert.Throws<InvalidOperationException>(() => recorder.Finish());
        Assert.Equal("committed", root.Name);
    }

    [Fact]
    public void APortableFrameCannotPublishWhileAScalarEditAwaitsItsRecordingRelay()
    {
        var root = new ArchiveNode { Name = "root" };
        var child = new ArchiveNode { Name = "initial" };
        root.Children.Add(child);
        var binding = new JournalBinding("conformance.observer-order", 1,
            model => ((ArchiveNode)model).Parent is null ? "root" : "child");
        JournalRecorder<ArchiveNode>? active = null;
        using var local = child.VmfChanges.AddPropertyListener("name", change =>
        {
            if (change.NewValue is not "outer") return;
            child.Name = "nested";
            Assert.Equal("nested", Assert.Single(root.VmfChanges.History).NewValue);
            var failure = Assert.Throws<InvalidOperationException>(() => active!.PublishFrame());
            Assert.Contains("pending in native history", failure.Message);
        });
        using var recorder = JournalRecorder<ArchiveNode>.Start(root, ModelSnapshot.Registry, binding, "initial", 0);
        active = recorder;

        child.Name = "outer";

        Assert.Equal("nested", child.Name);
        Assert.False(root.VmfChanges.IsRecording);
        Assert.Throws<ObjectDisposedException>(() => recorder.Finish());
    }
}
