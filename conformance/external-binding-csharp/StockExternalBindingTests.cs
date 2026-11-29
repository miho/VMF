using System.Globalization;
using System.Text;
using System.Text.Json;
using Eu.Mihosoft.Vmf.Conformance.Externalbinding.Host;
using Eu.Mihosoft.Vmftest.Genericseries;
using Eu.Mihosoft.Vmftest.Journalvalues;
using Eu.Mihosoft.Vmftest.Readonlyexternallist;
using Mihosoft.Vmf.Runtime;
using Xunit;
using ArchiveSnapshot = Eu.Mihosoft.Vmftest.Journalvalues.ModelSnapshot;
using BufferSnapshot = Eu.Mihosoft.Vmftest.Readonlyexternallist.ModelSnapshot;
using StateSnapshot = Eu.Mihosoft.Vmftest.Genericseries.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public class StockExternalBindingTests
{
    private static readonly Guid First = Guid.Parse("b0e36ead-e4e3-4de7-bca4-b2ba2a7c6035");
    private static readonly Guid Second = Guid.Parse("7bfefa79-00d2-44b6-823a-b7c29e8d2246");
    private static readonly Guid Third = Guid.Parse("0daa4f9e-7295-4f23-8c73-f99b7d04553b");
    private static readonly JournalBinding Archive = new("test.archive", 1, static entry => ((ArchiveEntry)entry).Id!,
        null, JournalValueCodecs.Standard.WithImmutable<DocumentRevision>("test.document-revision/v1",
            static revision => revision.Number.ToString(CultureInfo.InvariantCulture),
            static text => new DocumentRevision(int.Parse(text, CultureInfo.InvariantCulture))));

    [Fact]
    public void StockReadOnlyExternalListIsLiveAndExchangesTheOriginalByValuePayload()
    {
        var text = new StringBuilder("first");
        var root = Sample.NewBuilder().WithLabels(["label"]).WithBuffers([text, null])
            .WithEntries([new Entry { Name = "owned" }]).Build();
        var view = root.AsReadOnly();
        Assert.Same(text, view.Buffers[0]);
        Assert.IsNotAssignableFrom<IList<StringBuilder?>>(view.Buffers);
        Assert.Same(view.Buffers, BufferSnapshot.Reflection.Reflect(view).FindProperty("buffers")!.Get());
        text.Append(" & changed");
        Assert.Equal("first & changed", view.Buffers[0]!.ToString());

        string? directory = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_EXTERNAL_TYPE");
        var codecs = new (string Extension, Func<Sample, string> Write, Func<string, Sample> Read)[]
        {
            ("json", BufferSnapshot.Write, BufferSnapshot.Read<Sample>),
            ("xml", BufferSnapshot.WriteXml, BufferSnapshot.ReadXml<Sample>),
            ("yaml", BufferSnapshot.WriteYaml, BufferSnapshot.ReadYaml<Sample>)
        };
        foreach (var codec in codecs)
        {
            var snapshot = codec.Write(root);
            VerifySnapshot(codec.Read(snapshot));
            if (directory is null) continue;
            VerifySnapshot(codec.Read(File.ReadAllText(Path.Combine(directory, $"java-stock-external-list.{codec.Extension}"))));
            File.WriteAllText(Path.Combine(directory, $"csharp-stock-external-list.{codec.Extension}"), snapshot);
        }
    }

    [Fact]
    public void BuildersTransferNativeExternalValuesWithoutCopyingTheirInstances()
    {
        var text = new StringBuilder("source");
        var child = new Entry { Name = "owned" };
        var source = Sample.NewBuilder().WithBuffers([text, null, text]).WithEntries([child]).Build();
        var staged = Sample.NewBuilder().ApplyFrom(source);
        source.Buffers.Clear();
        text.Append("-updated");

        var existing = new StringBuilder("existing");
        var target = Sample.NewBuilder().WithBuffers([existing]).Build();
        var buffers = target.Buffers;
        staged.ApplyTo(target);
        Assert.Same(buffers, target.Buffers);
        Assert.Collection(buffers, value => Assert.Same(existing, value), value => Assert.Same(text, value),
            Assert.Null, value => Assert.Same(text, value));
        Assert.Same(child, Assert.Single(target.Entries));
        Assert.Empty(source.Entries);
        Assert.Equal("source-updated", target.AsReadOnly().Buffers[1]!.ToString());

        staged.AppendCollections(false).ApplyTo(target);
        Assert.Collection(buffers, value => Assert.Same(text, value), Assert.Null, value => Assert.Same(text, value));

        var entry = ArchiveEntry.NewBuilder().WithId("source").WithScratch(text).Build();
        var imported = ArchiveEntry.NewBuilder().ApplyFrom(entry).Build();
        Assert.Same(text, imported.Scratch);
        imported.Scratch = null;
        ArchiveEntry.NewBuilder().ApplyFrom(imported).ApplyTo(entry);
        Assert.Null(entry.Scratch);
    }

    [Fact]
    public void StockGenericSeriesUsesTheDirectNestedEnumBinding()
    {
        var model = StateSeries.NewBuilder().WithLatest(ThreadPhase.NEW)
            .WithSamples([ThreadPhase.BLOCKED, null, ThreadPhase.RUNNABLE]).Build();
        SampleSeries<ThreadPhase?> typed = model;
        Assert.Equal(ThreadPhase.NEW, typed.Latest);
        Assert.Equal(typeof(ThreadPhase?), StateSnapshot.Reflection.Reflect(model).FindProperty("latest")!.ValueType);

        string? directory = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_EXTERNAL_TYPE");
        var codecs = new (string Extension, Func<StateSeries, string> Write, Func<string, StateSeries> Read)[]
        {
            ("json", StateSnapshot.Write, StateSnapshot.Read<StateSeries>),
            ("xml", StateSnapshot.WriteXml, StateSnapshot.ReadXml<StateSeries>),
            ("yaml", StateSnapshot.WriteYaml, StateSnapshot.ReadYaml<StateSeries>),
        };
        foreach (var codec in codecs)
        {
            string wire = codec.Write(model);
            if (directory is not null)
            {
                File.WriteAllText(Path.Combine(directory, $"csharp-stock-state-series.{codec.Extension}"), wire);
                wire = File.ReadAllText(Path.Combine(directory, $"java-stock-state-series.{codec.Extension}"));
            }
            var restored = codec.Read(wire).AsReadOnly();
            Assert.Equal(ThreadPhase.NEW, restored.Latest);
            Assert.Equal(new ThreadPhase?[] { ThreadPhase.BLOCKED, null, ThreadPhase.RUNNABLE }, restored.Samples);
        }
    }

    [Fact]
    public void StockUuidAndDocumentRevisionJournalRetainsCodecIdsAndBothFrames()
    {
        var entry = Baseline();
        using var recorder = JournalRecorder<ArchiveEntry>.Start(entry, ArchiveSnapshot.Registry, Archive, "initial", 0);
        entry.SourceId = Second;
        entry.RelatedIds.Add(Third);
        entry.Revision = new DocumentRevision(2);
        Assert.NotNull(recorder.PublishFrame());

        entry.RelatedIds[0] = First;
        entry.Revision = new DocumentRevision(3);
        var journal = recorder.Finish();

        string? directory = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_EXTERNAL_TYPE");
        var codecs = new (string Extension, Func<ChangeJournal, string> Write, Func<string, ChangeJournal> Read)[]
        {
            ("json", JournalJson.Write, JournalJson.Read),
            ("xml", JournalXml.Write, JournalXml.Read),
            ("yaml", JournalYaml.Write, JournalYaml.Read)
        };
        foreach (var codec in codecs)
        {
            var document = codec.Write(journal);
            VerifyArchive(codec.Read(document));
            if (directory is null) continue;
            VerifyArchive(codec.Read(File.ReadAllText(Path.Combine(directory, $"java-stock-archive-journal.{codec.Extension}"))));
            File.WriteAllText(Path.Combine(directory, $"csharp-stock-archive-journal.{codec.Extension}"), document);
        }
    }

    private static ArchiveEntry Baseline()
    {
        var entry = new ArchiveEntry { Id = "entry", SourceId = First, Revision = new DocumentRevision(1) };
        entry.RelatedIds.Add(Second);
        return entry;
    }

    private static void VerifySnapshot(Sample model)
    {
        Assert.Equal("label", Assert.Single(model.Labels));
        Assert.Equal(2, model.Buffers.Count);
        Assert.Equal("first & changed", model.Buffers[0]!.ToString());
        Assert.Null(model.Buffers[1]);
        Assert.Equal("owned", Assert.Single(model.Entries)!.Name);
    }

    private static void VerifyArchive(ChangeJournal journal)
    {
        Assert.Equal(1, journal.WireVersion);
        Assert.Equal(2, journal.Transactions.Count);
        var first = journal.Transactions[0].Operations;
        var uuid = Assert.IsType<JournalSet>(first[0]).After;
        var edition = Assert.IsType<JournalSet>(first[2]).After;
        Assert.Equal("java.uuid/v1", uuid.CodecId);
        Assert.Equal(Second.ToString("D"), uuid.Text);
        Assert.Equal("test.document-revision/v1", edition.CodecId);
        Assert.Equal("2", edition.Text);

        var replay = JournalReplayer.Replay(Baseline(), Archive, "initial", journal, ArchiveSnapshot.Registry);
        Assert.Equal(Second, replay.SourceId);
        Assert.Equal([First, Third], replay.RelatedIds);
        Assert.Equal(new DocumentRevision(3), replay.Revision);
    }
}
