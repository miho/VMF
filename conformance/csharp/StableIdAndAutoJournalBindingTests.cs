using System.Text.Json.Nodes;
using Eu.Mihosoft.Vmf.Conformance.External;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Eu.Mihosoft.Vmf.Jackson.Test.Stableid;
using Mihosoft.Vmf.Runtime;
using Xunit;
using StableIdSnapshot = Eu.Mihosoft.Vmf.Jackson.Test.Stableid.ModelSnapshot;
using ValuesSnapshot = Eu.Mihosoft.Vmf.Conformance.Values.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public sealed class StableIdAndAutoJournalBindingTests
{
    private static readonly Guid FirstUid = Guid.Parse("980e13c6-84a0-49d6-821d-737269635aef");
    private static readonly Guid SecondUid = Guid.Parse("b0e36ead-e4e3-4de7-bca4-b2ba2a7c6035");

    [Fact]
    public void ReplayIdentifiesEachHeaderMismatchBeforeApplyingFrames()
    {
        var root = new Plant { Id = "plant-1" };
        var binding = StableIdSnapshot.CreateJournalBinding("Plant", 1);
        var journal = new ChangeJournal("Plant", 1, "plant-1", "ckpt-0", 0, []);
        Plant Replay(JournalBinding model, string checkpoint = "ckpt-0") =>
            JournalReplayer.Replay(root, model, checkpoint, journal, StableIdSnapshot.Registry);

        var copy = Replay(binding);
        Assert.NotSame(root, copy);
        Assert.Equal("plant-1", copy.Id);
        Assert.Equal("Model ID mismatch. Binding expects 'Gauge', journal contains 'Plant'.",
            Assert.Throws<InvalidOperationException>(() => Replay(StableIdSnapshot.CreateJournalBinding("Gauge", 1))).Message);
        Assert.Equal("Model version mismatch. Binding expects 2, journal contains 1.",
            Assert.Throws<InvalidOperationException>(() => Replay(StableIdSnapshot.CreateJournalBinding("Plant", 2))).Message);
        Assert.Equal("Checkpoint ID mismatch. Caller supplied 'other', journal contains 'ckpt-0'.",
            Assert.Throws<InvalidOperationException>(() => Replay(binding, "other")).Message);
        root.Id = "other";
        Assert.Equal("Base sequence mismatch. Caller supplied 1, journal contains 0.",
            Assert.Throws<InvalidOperationException>(() =>
                JournalReplayer.Replay(root, binding, "ckpt-0", 1, journal, StableIdSnapshot.Registry)).Message);
        Assert.Equal("Root ID mismatch. Checkpoint contains 'other', journal contains 'plant-1'.",
            Assert.Throws<InvalidOperationException>(() => Replay(binding)).Message);
        Assert.Equal("other", root.Id);
    }

    private static SnapshotRegistry CreateArchiveIdRegistry() => new([
        new SnapshotType(
            "archive-root",
            typeof(ArchiveRoot),
            static () => new ArchiveRoot(),
            [
                new SnapshotProperty("head", SnapshotPropertyKind.Containment, typeof(ArchiveNode),
                    static owner => ((ArchiveRoot)owner).Head,
                    set: static (owner, value) => ((ArchiveRoot)owner).Head = (ArchiveNode?)value),
            ]),
        new SnapshotType(
            "archive-node",
            typeof(ArchiveNode),
            static () => new ArchiveNode(),
            [
                new SnapshotProperty("name", SnapshotPropertyKind.Scalar, typeof(string),
                    static owner => ((ArchiveNode)owner).Name,
                    set: static (owner, value) => ((ArchiveNode)owner).Name = (string?)value)
                {
                    IsIdProperty = true,
                },
                new SnapshotProperty("children", SnapshotPropertyKind.ContainmentList, typeof(ArchiveNode),
                    static owner => ((ArchiveNode)owner).Children,
                    add: static (owner, value) => ((ArchiveNode)owner).Children.Add((ArchiveNode)value)),
                new SnapshotProperty("anchor", SnapshotPropertyKind.Reference, typeof(ArchiveNode),
                    static owner => ((ArchiveNode)owner).Anchor,
                    set: static (owner, value) => ((ArchiveNode)owner).Anchor = (ArchiveNode?)value),
            ]),
    ]);

    private static SnapshotRegistry CreateGuidIdRegistry() => new([
        new SnapshotType(
            "uuid-entry",
            typeof(ExternalValueEntry),
            static () => new ExternalValueEntry(),
            [
                new SnapshotProperty("sourceId", SnapshotPropertyKind.Scalar, typeof(Guid?),
                    static owner => ((ExternalValueEntry)owner).SourceId,
                    set: static (owner, value) => ((ExternalValueEntry)owner).SourceId = (Guid?)value)
                {
                    IsIdProperty = true,
                },
                new SnapshotProperty("id", SnapshotPropertyKind.Scalar, typeof(string),
                    static owner => ((ExternalValueEntry)owner).Id,
                    set: static (owner, value) => ((ExternalValueEntry)owner).Id = (string?)value),
                new SnapshotProperty("children", SnapshotPropertyKind.ContainmentList, typeof(ExternalValueEntry),
                    static owner => ((ExternalValueEntry)owner).Children,
                    add: static (owner, value) => ((ExternalValueEntry)owner).Children.Add((ExternalValueEntry)value)),
            ]),
    ]);

    [Fact]
    public void OptionBRoundTripsAcrossJsonXmlYamlAndSchemaOmitsVmfIdOnDeclaredIdTypes()
    {
        var registry = CreateArchiveIdRegistry();
        var child = new ArchiveNode { Name = "child-1" };
        var head = new ArchiveNode { Name = "head-1" };
        head.Children.Add(child);
        head.Anchor = child;
        var root = new ArchiveRoot { Head = head };

        // JSON: ArchiveNode omits @vmf-id and references use its @Id ("child-1").
        string json = SnapshotJson.Write(root, registry);
        var jsonNode = JsonNode.Parse(json)!.AsObject();
        var headNode = jsonNode["head"]!.AsObject();
        Assert.Null(headNode["@vmf-id"]);
        Assert.Equal("child-1", headNode["anchor"]!.GetValue<string>());
        Assert.Null(headNode["children"]![0]!.AsObject()["@vmf-id"]);
        var fromJson = SnapshotJson.Read<ArchiveRoot>(json, registry);
        Assert.Same(fromJson.Head!.Children[0], fromJson.Head.Anchor);

        // XML: references use @Id ("child-1") without synthetic vmf-id on ArchiveNode.
        string xml = SnapshotXml.Write(root, registry);
        Assert.Contains("<anchor>child-1</anchor>", xml);
        Assert.DoesNotContain("<vmf-id>", xml);
        var fromXml = SnapshotXml.Read<ArchiveRoot>(xml, registry);
        Assert.Same(fromXml.Head!.Children[0], fromXml.Head.Anchor);

        // YAML: references use @Id ("child-1") without synthetic @vmf-id on ArchiveNode.
        string yaml = SnapshotYaml.Write(root, registry);
        Assert.Contains("\"anchor\": \"child-1\"", yaml);
        Assert.DoesNotContain("@vmf-id", yaml);
        var fromYaml = SnapshotYaml.Read<ArchiveRoot>(yaml, registry);
        Assert.Same(fromYaml.Head!.Children[0], fromYaml.Head.Anchor);

        // Draft-07 JSON Schema: ArchiveRoot (no @Id) keeps @vmf-id; ArchiveNode (declares @Id) omits @vmf-id.
        string schemaText = SnapshotSchema.Generate(typeof(ArchiveRoot), registry, SnapshotSchemaProfile.References);
        var schema = JsonNode.Parse(schemaText)!.AsObject();
        Assert.NotNull(schema["properties"]!["@vmf-id"]);
        var nodeSchemaProps = schema["definitions"]!["archive-node"]!["properties"]!.AsObject();
        Assert.Null(nodeSchemaProps["@vmf-id"]);
    }

    [Fact]
    public void JournalBindingForModelRecordsAndReplaysStringAndGuidIdGraphsAcrossFormats()
    {
        var registry = CreateArchiveIdRegistry();
        var binding = JournalBinding.ForModel("test.auto-archive", 1, registry);

        var checkpoint = new ArchiveNode { Name = "root-node" };
        checkpoint.Children.Add(new ArchiveNode { Name = "existing" });
        string snapshot = SnapshotJson.Write(checkpoint, registry);

        var working = SnapshotJson.Read<ArchiveNode>(snapshot, registry);
        var journal = JournalRecorder<ArchiveNode>.RecordFrame(working, registry, binding, "cp-1", 0L, static model =>
        {
            var added = new ArchiveNode { Name = "added-node" };
            model.Children.Add(added);
            model.Anchor = added;
        });

        foreach (var (write, read) in new (Func<ChangeJournal, string>, Func<string, ChangeJournal>)[]
        {
            (JournalJson.Write, JournalJson.Read),
            (JournalXml.Write, JournalXml.Read),
            (JournalYaml.Write, JournalYaml.Read),
        })
        {
            string wire = write(journal);
            var restored = JournalReplayer.Replay(
                SnapshotJson.Read<ArchiveNode>(snapshot, registry), binding, "cp-1", read(wire), registry);
            Assert.Equal(2, restored.Children.Count);
            Assert.Equal("added-node", restored.Children[1].Name);
            Assert.Same(restored.Children[1], restored.Anchor);
        }

        // Guid @Id automatic binding
        var guidRegistry = CreateGuidIdRegistry();
        var guidBinding = JournalBinding.ForModel("test.auto-guid", 1, guidRegistry);
        var guidStart = new ExternalValueEntry { SourceId = FirstUid, Id = "root" };
        string guidSnap = SnapshotJson.Write(guidStart, guidRegistry);
        var guidWork = SnapshotJson.Read<ExternalValueEntry>(guidSnap, guidRegistry);
        var guidJournal = JournalRecorder<ExternalValueEntry>.RecordFrame(
            guidWork, guidRegistry, guidBinding, "cp-guid", 0L, static model =>
            {
                model.Children.Add(new ExternalValueEntry { SourceId = SecondUid, Id = "child" });
            });

        var guidReplayed = JournalReplayer.Replay(
            SnapshotJson.Read<ExternalValueEntry>(guidSnap, guidRegistry),
            guidBinding, "cp-guid", JournalJson.Read(JournalJson.Write(guidJournal)), guidRegistry);
        Assert.Equal(SecondUid, Assert.Single(guidReplayed.Children).SourceId);
    }

    [Fact]
    public void CreateJournalBindingRejectsTypesWithoutDeclaredId()
    {
        var binding = ValuesSnapshot.CreateJournalBinding("test.missing-id", 1);
        var root = new ArchiveRoot();
        var error = Assert.Throws<InvalidOperationException>(() => binding.Id(root));
        Assert.Contains("@Id", error.Message);
    }

    [Fact]
    public void GeneratedStableIdModelSupportsCreateJournalBindingAndOptionBSnapshotsEndToEnd()
    {
        var binding = StableIdSnapshot.CreateJournalBinding("plant.twin", 1);
        var v1 = new Vessel { Id = "v-1", Label = "Feed", Volume = 10.0 };
        var checkpoint = new Plant { Id = "plant-1", Name = "Pilot" };
        checkpoint.Vessels.Add(v1);
        checkpoint.PrimaryVessel = v1;

        string json = StableIdSnapshot.Write(checkpoint);
        var doc = JsonNode.Parse(json)!.AsObject();
        Assert.Null(doc["@vmf-id"]);
        Assert.Equal("v-1", doc["primaryVessel"]!.GetValue<string>());
        Assert.Null(doc["vessels"]![0]!.AsObject()["@vmf-id"]);

        var working = StableIdSnapshot.Read<Plant>(json);
        var journal = JournalRecorder<Plant>.RecordFrame(working, StableIdSnapshot.Registry, binding, "cp-0", 0L, static model =>
        {
            var v2 = new Vessel { Id = "v-2", Label = "Reactor", Volume = 42.5 };
            var s1 = new Sensor { Uid = SecondUid, Kind = "temp" };
            model.Vessels.Add(v2);
            model.Sensors.Add(s1);
            model.PrimaryVessel = v2;
            model.WatchedSensors.Add(s1);
        });

        var replayed = JournalReplayer.Replay(
            StableIdSnapshot.Read<Plant>(json),
            binding,
            "cp-0",
            JournalJson.Read(JournalJson.Write(journal)),
            StableIdSnapshot.Registry);
        Assert.Equal(2, replayed.Vessels.Count);
        Assert.Same(replayed.Vessels[1], replayed.PrimaryVessel);
        Assert.Same(replayed, replayed.Vessels[1]!.PrimaryFor);
        Assert.Equal(SecondUid, Assert.Single(replayed.Sensors)!.Uid);
        Assert.Same(replayed.Sensors[0], Assert.Single(replayed.WatchedSensors));

        // Draft-07 schema omits @vmf-id on Plant/Vessel/Sensor (@Id) and retains it on Note (no @Id).
        var schema = JsonNode.Parse(SnapshotSchema.Generate<Plant>(StableIdSnapshot.Registry, SnapshotSchemaProfile.References))!.AsObject();
        Assert.Null(schema["properties"]!["@vmf-id"]);
        Assert.NotNull(schema["definitions"]!["eu.mihosoft.vmf.jackson.test.stableid.Note"]!["properties"]!["@vmf-id"]);
    }
}
