using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class JournalCompositionTests
{
    private static readonly JournalBinding Model = ModelSnapshot.CreateJournalBinding("Rack", 1);
    private static readonly SnapshotRegistry Registry = ModelSnapshot.Registry;

    [Theory]
    [InlineData(false, 0)]
    [InlineData(true, 0)]
    [InlineData(false, 1)]
    [InlineData(true, 1)]
    public void ComposesAndExchangesEveryPrefix(bool wire, int start)
    {
        var binding = wire ? Model.WithWirePropertyNames() : Model;
        var initial = Station(start);
        var working = Station(start);
        using var recorder = JournalRecorder<Rack>.Start(working, Registry, binding, $"c{start}", start);
        if (start == 0)
        {
            working.Meters.Add(Sample());
            recorder.PublishFrame();
        }
        working.Meters[0]!.LevelMm = 3.75;
        recorder.PublishFrame();
        working.Meters.Clear();
        var a = recorder.Finish();
        var boundary = JournalReplayer.Replay(initial, binding, a.Checkpoint, a, Registry);
        var b = JournalRecorder<Rack>.RecordFrame(Station(), Registry, binding, "c3", 3,
            r => r.Meters.Add(new Meter { Serial = "b", LevelMm = 5.75 }));
        string beforeA = JournalJson.Write(a), beforeB = JournalJson.Write(b);
        var raw = Journal(start, [.. a.Transactions, .. b.Transactions]);
        Assert.Contains("duplicate journal creation", Assert.Throws<InvalidOperationException>(() =>
            JournalReplayer.Replay(initial, binding, a.Checkpoint, raw, Registry)).Message);

        var history = new JournalHistory<Rack>(binding, Registry);
        history.AddSegment("c3", boundary, b);
        history.AddSegment(a.Checkpoint, initial, a);
        Assert.Contains("Ambiguous", Assert.Throws<InvalidOperationException>(() => history.Compose([])).Message);
        var result = history.Compose(["b"]);
        Assert.Equal(beforeA, JournalJson.Write(a));
        Assert.Equal(beforeB, JournalJson.Write(b));
        if (start == 0) Assert.Empty(initial.Meters);
        else Assert.Equal(2.5, Assert.Single(initial.Meters)!.LevelMm);
        Assert.Empty(boundary.Meters);
        Assert.Empty(history.Seek(3).Meters);
        Assert.Equal(5.75, Assert.Single(history.Seek(4).Meters)!.LevelMm);

        Check("json", JournalJson.Write, JournalJson.Read);
        Check("yaml", JournalYaml.Write, JournalYaml.Read);
        Check("xml", JournalXml.Write, JournalXml.Read);

        void Check(string extension, Func<ChangeJournal, string> write, Func<string, ChangeJournal> read)
        {
            string payload = write(result);
            Verify(read(payload), binding, wire, start);
            var exchange = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_JOURNAL_COMPOSITION");
            if (exchange is null) return;
            string name = (wire ? "wire-" : "model-") + start + "." + extension;
            Verify(read(File.ReadAllText(Path.Combine(exchange, "java-" + name))), binding, wire, start);
            File.WriteAllText(Path.Combine(exchange, "csharp-" + name), payload);
        }
    }

    [Theory]
    [InlineData("csharp-model-0", false)]
    [InlineData("java-wire-0", true)]
    public void ReplaysPublishedPreview4Documents(string name, bool wire)
    {
        string prefix = Path.Combine(AppContext.BaseDirectory, "fixtures", "journal-preview4", name);
        var binding = wire ? Model.WithWirePropertyNames() : Model;
        Verify(JournalJson.Read(File.ReadAllText(prefix + ".json")), binding, wire, 0);
        Verify(JournalYaml.Read(File.ReadAllText(prefix + ".yaml")), binding, wire, 0);
        Verify(JournalXml.Read(File.ReadAllText(prefix + ".xml")), binding, wire, 0);
    }

    private static void Verify(ChangeJournal journal, JournalBinding binding, bool wire, int start)
    {
        Assert.Equal(start, journal.BaseSequence);
        Assert.Equal($"c{start}", journal.Checkpoint);
        Assert.Equal(4 - start, journal.Transactions.Count);
        string level = wire ? "reading" : "levelMm";
        var definitions = journal.Transactions.SelectMany(frame => frame.Operations).SelectMany(op => op.Created);
        if (start == 1) Assert.Empty(definitions);
        else
        {
            var definition = Assert.Single(definitions);
            Assert.Equal("b", definition.Id);
            Assert.Equal("meter-v1", definition.Type);
            Assert.Contains(level, definition.Properties.Keys);
        }
        var last = journal.Transactions[^1].Operations;
        Assert.Equal(2, last.Count);
        var attach = Assert.Single(last.OfType<JournalListEdit>());
        Assert.Equal(JournalListEditKind.Add, attach.Kind);
        Assert.Equal(wire ? "channels" : "meters", attach.Property);
        Assert.Equal("b", Assert.Single(attach.After).Text);
        var update = Assert.Single(last.OfType<JournalSet>());
        Assert.Equal("b", update.Target);
        Assert.Equal(level, update.Property);
        Assert.Equal(JournalValue.FromScalar(3.75).Text, update.Before.Text);
        Assert.Equal(JournalValue.FromScalar(5.75).Text, update.After.Text);

        var history = new JournalHistory<Rack>(binding, Registry);
        history.AddSegment($"c{start}", Station(start), journal);
        double?[] levels = [null, 2.5, 3.75, null, 5.75];
        for (int i = start; i <= 4; i++)
        {
            var meters = history.Seek(i).Meters;
            if (levels[i] is not { } expected) Assert.Empty(meters);
            else
            {
                var meter = Assert.Single(meters)!;
                Assert.Equal("b", meter.Serial);
                Assert.Equal(expected, meter.LevelMm);
            }
        }
    }

    private static Rack Station(int start = 0)
    {
        var rack = new Rack { Code = "station" };
        if (start == 1) rack.Meters.Add(Sample());
        return rack;
    }

    private static Meter Sample() => new() { Serial = "b", LevelMm = 2.5 };

    private static ChangeJournal Journal(int start, params JournalFrame[] frames) =>
        new("Rack", 1, "station", $"c{start}", start, frames);

    [Fact]
    public void RefusesDiscontinuitiesTypeChangesAndDuplicatesWithinAnOptedInSegment()
    {
        var add = JournalRecorder<Rack>.RecordFrame(Station(), Registry, Model, "c0", 0, r => r.Meters.Add(Sample()));
        var remove = JournalRecorder<Rack>.RecordFrame(Station(1), Registry, Model, "c1", 1, r => r.Meters.Clear());
        var valid = Journal(0, add.Transactions[0], remove.Transactions[0]);
        var adjacent = new JournalHistory<Rack>(Model, Registry);
        adjacent.AddSegment("c0", Station(), add);
        adjacent.AddSegment("c1", Station(1), remove);
        Assert.Equal(2, adjacent.Compose([]).Transactions.Count);
        adjacent.AddSegment("c2", Station(), Journal(2, new JournalFrame(3, add.Transactions[0].Operations)));
        adjacent.AddSegment("c3", Station(1), Journal(3));
        Assert.Empty(Assert.Single(adjacent.Compose(["b"]).Transactions[2].Operations).Created);

        Reject("Non-adjacent", valid, Station(), Journal(1));
        Reject("Non-adjacent", valid, Station(), Journal(3));
        var wrong = Station(1);
        wrong.Meters[0]!.LevelMm = 99;
        Reject("Checkpoint differs", add, wrong, Journal(1));
        Reject("Incompatible", valid, Station(), JournalRecorder<Rack>.RecordFrame(Station(), Registry, Model,
            "c2", 2, r => r.Meters.Add(new LoggingMeter { Serial = "b" })));
        var introduce = add.Transactions[0].Operations;
        Reject("duplicate journal creation", valid, Station(), Journal(2, new(3, introduce),
            new(4, remove.Transactions[0].Operations), new(5, introduce)));

        static void Reject(string text, ChangeJournal first, Rack boundary, ChangeJournal second)
        {
            var history = new JournalHistory<Rack>(Model, Registry);
            history.AddSegment("c0", Station(), first);
            history.AddSegment(second.Checkpoint, boundary, second);
            Assert.Contains(text, Assert.Throws<InvalidOperationException>(() => history.Compose(["b"])).Message);
        }
    }

    [Fact]
    public void RetainsCollectionStateAndFreshReferencesBeforeFurtherEditsInTheSameFrame()
    {
        var binding = Model.WithWirePropertyNames();
        var initial = Station();
        var old = new LoggingMeter { Serial = "b" };
        old.Notes.Add("old");
        old.Flags.Add(1);
        old.Flags.Add(2);
        old.Counts.Add("one", 1);
        old.Counts.Add("two", 2);
        old.Labels.Add(1, "old");
        initial.Meters.Add(old);
        var history = new JournalHistory<Rack>(binding, Registry);
        var working = ModelSnapshot.Read<Rack>(ModelSnapshot.Write(initial));
        history.AddSegment("c8", initial, JournalRecorder<Rack>.RecordFrame(working, Registry, binding, "c8", 8,
            r => r.Meters.Clear()));
        var next = JournalRecorder<Rack>.RecordFrame(Station(), Registry, binding, "c9", 9, r =>
        {
            var peer = new Meter { Serial = "x" };
            var restored = new LoggingMeter { Serial = "b", Peer = peer, LevelMm = 4 };
            restored.Notes.AddRange(["new", "new"]);
            restored.Flags.Add(2);
            restored.Flags.Add(3);
            restored.Counts.Add("two", null);
            restored.Counts.Add("one", 1);
            restored.Labels.Add(2, "new");
            r.Meters.Add(restored);
            r.Meters.Add(peer);
            restored.LevelMm = 6;
        });
        history.AddSegment("c9", Station(), next);
        var result = JournalReplayer.Replay(initial, binding, "c8", history.Compose(["b"]), Registry);
        var b = Assert.IsType<LoggingMeter>(result.Meters[0]);
        Assert.Same(result.Meters[1], b.Peer);
        Assert.Equal(6, b.LevelMm);
        Assert.Equal(["new", "new"], b.Notes);
        Assert.Equal([2, 3], b.Flags.Order());
        Assert.Equal(["two", "one"], b.Counts.Keys);
        Assert.Null(b.Counts["two"]);
        Assert.Equal("new", b.Labels[2]);
    }
}
