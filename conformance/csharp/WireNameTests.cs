using System.Text.Json.Nodes;
using System.Xml.Linq;
using Eu.Mihosoft.Vmf.Jackson.Test.Wirename;
using Mihosoft.Vmf.Runtime;
using Xunit;
using WireSnapshot = Eu.Mihosoft.Vmf.Jackson.Test.Wirename.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public sealed class WireNameTests
{
    [Fact]
    public void JournalPropertyNamesAreOptInAndPreserveCodecsAndCustomTypes()
    {
        var codecs = JournalValueCodecs.Standard.WithImmutable<Uri>("uri", u => u.AbsoluteUri, text => new Uri(text));
        var original = WireSnapshot.CreateJournalBinding("wire.plant", 3, codecs);
        var binding = original.WithObjectTypes(_ => "custom-tank", (_, id) => new WireTank { Id = id })
            .WithWirePropertyNames();
        var plant = SamplePlant();
        var tank = plant.Units[0]!;
        Assert.Equal("volumeLiters", original.PropertyKey(tank, "volumeLiters"));
        Assert.Equal("plant_name_j", binding.PropertyKey(plant, "name"));
        Assert.Equal("externalRef", binding.PropertyKey(plant, "externalRef")); // JSON-only override
        Assert.Equal("vol_journal", binding.PropertyKey(tank, "volumeLiters"));
        Assert.Equal("max_bar", binding.PropertyKey(tank, "maxPressureBar"));
        Assert.Equal("tag_label", binding.PropertyKey(plant.LegacyTags[0]!, "label"));
        Assert.Same(codecs, binding.ValueCodecs);
        Assert.Equal("tank-1", binding.Id(tank));
        var journal = JournalRecorder<WirePlant>.RecordFrame(plant, WireSnapshot.Registry, binding, "cp", 0L, p =>
        {
            p.Name = "Edited";
            p.LegacyTags[0]!.Label = "beta";
            p.Units.Add(new WireTank { Id = "tank-2", VolumeLiters = 18, MaxPressureBar = 2 });
        });
        var creation = journal.Transactions.Single().Operations.SelectMany(op => op.Created).Single();
        Assert.Equal("custom-tank", creation.Type);
        Assert.Contains("vol_journal", creation.Properties.Keys);
        Assert.Contains("max_bar", creation.Properties.Keys);
        var checkpoint = SamplePlant();
        var restored = JournalReplayer.Replay(checkpoint, binding, "cp", JournalJson.Read(JournalJson.Write(journal)),
            WireSnapshot.Registry);
        Assert.Equal("Edited", restored.Name);
        Assert.Equal("beta", restored.LegacyTags[0]!.Label);
        Assert.Equal(2, Assert.IsType<WireTank>(restored.Units[2]).MaxPressureBar);
        Assert.Throws<InvalidOperationException>(() =>
            JournalReplayer.Replay(checkpoint, original, "cp", journal, WireSnapshot.Registry));
        Assert.Equal("Pilot", checkpoint.Name);
        Assert.Equal(2, checkpoint.Units.Count);
    }

    [Fact]
    public void AmbiguousJournalKeysAreRejectedBeforeRecordingOrCreatingInstances()
    {
        var type = new SnapshotType("panel", typeof(WirePlant), () => throw new Exception("Unexpected creation"),
            new[] {
                new SnapshotProperty("id", "id", SnapshotPropertyKind.Scalar, typeof(string),
                    p => ((WirePlant)p).Id, set: (p, value) => ((WirePlant)p).Id = (string?)value) { IsIdProperty = true },
                new SnapshotProperty("display", "name", SnapshotPropertyKind.Scalar, typeof(string),
                    p => ((WirePlant)p).Name, set: (p, value) => ((WirePlant)p).Name = (string?)value)
                    { FormatWireNames = new Dictionary<string, string> { ["journal"] = "id" } }
            });
        var binding = JournalBinding.ForModel("test", 1, new SnapshotRegistry(new[] { type }));
        var error = Assert.Throws<InvalidOperationException>(() => binding.WithWirePropertyNames());
        Assert.Contains("panel.name", error.Message);
        Assert.Contains("'id'", error.Message);
        Assert.Equal("name", binding.PropertyKey(new WirePlant(), "name"));
        Assert.Throws<InvalidOperationException>(() =>
            new JournalBinding("manual", 1, _ => "id").WithWirePropertyNames());
    }

    private static WirePlant SamplePlant()
    {
        var tank = WireTank.NewBuilder()
            .WithId("tank-1")
            .WithVolumeLiters(250.5)
            .WithMaxPressureBar(4.2)
            .Build();
        var unit = WireUnit.NewBuilder()
            .WithId("unit-1")
            .WithVolumeLiters(80.0)
            .Build();
        var tag = LegacyTag.NewBuilder()
            .WithId("tag-1")
            .WithLabel("alpha")
            .Build();
        var plant = WirePlant.NewBuilder()
            .WithId("plant-1")
            .WithName("Pilot")
            .WithExternalRef("urn:plant:pilot")
            .Build();
        plant.Units.Add(tank);
        plant.Units.Add(unit);
        plant.PrimaryUnit = tank;
        plant.LegacyTags.Add(tag);
        return plant;
    }

    [Fact]
    public void GeneratedModelRoundTripsSeparateWireNamesAcrossJsonXmlYamlSchemaAndJournal()
    {
        var plant = SamplePlant();

        // 1. JSON: uses default @WireName, JSON-specific "$ref", and legacy vmf:jackson:rename
        string json = WireSnapshot.Write(plant);
        var jsonObj = JsonNode.Parse(json)!.AsObject();
        Assert.Equal("Pilot", jsonObj["display_name"]!.GetValue<string>());
        Assert.Equal("urn:plant:pilot", jsonObj["$ref"]!.GetValue<string>());
        Assert.Equal("tank-1", jsonObj["primary_unit"]!.GetValue<string>());
        var firstUnit = jsonObj["units"]![0]!.AsObject();
        Assert.Equal("tank", firstUnit["@vmf-type"]!.GetValue<string>());
        Assert.Equal(250.5, firstUnit["vol_l"]!.GetValue<double>());
        Assert.Equal(4.2, firstUnit["max_bar"]!.GetValue<double>());
        Assert.Equal("alpha", jsonObj["legacyTags"]![0]!.AsObject()["tag_label"]!.GetValue<string>());

        var fromJson = WireSnapshot.Read<WirePlant>(json);
        Assert.Equal("Pilot", fromJson.Name);
        Assert.Equal("urn:plant:pilot", fromJson.ExternalRef);
        var jsonTank = Assert.IsType<WireTank>(fromJson.PrimaryUnit);
        Assert.Same(fromJson.Units[0], jsonTank);
        Assert.Equal(4.2, jsonTank.MaxPressureBar);
        Assert.Equal("alpha", fromJson.LegacyTags[0]!.Label);

        // 2. XML: uses format = "xml" root element, discriminator, and property element names
        string xml = WireSnapshot.WriteXml(plant);
        var doc = XDocument.Parse(xml);
        var root = Assert.IsType<XElement>(doc.Root);
        Assert.Equal("PlantXml", root.Name.LocalName);
        Assert.Equal("Pilot", root.Element("display-name")?.Value);
        Assert.Equal("urn:plant:pilot", root.Element("external-ref")?.Value);
        Assert.Equal("tank-1", root.Element("primary-unit")?.Value);
        var firstXmlUnit = root.Element("plant-units")?.Elements("item").First();
        Assert.NotNull(firstXmlUnit);
        Assert.Equal("TankXml", firstXmlUnit!.Element("vmf-type")?.Value);
        Assert.Equal("250.5", firstXmlUnit.Element("volume-liters")?.Value);
        Assert.Equal("4.2", firstXmlUnit.Element("max-bar")?.Value);
        Assert.Equal("alpha", root.Element("legacyTags")?.Elements("item").First().Element("tag_label")?.Value);

        var fromXml = WireSnapshot.ReadXml<WirePlant>(xml);
        Assert.Equal("Pilot", fromXml.Name);
        Assert.Equal("urn:plant:pilot", fromXml.ExternalRef);
        var xmlTank = Assert.IsType<WireTank>(fromXml.PrimaryUnit);
        Assert.Same(fromXml.Units[0], xmlTank);
        Assert.Equal(250.5, xmlTank.VolumeLiters);
        Assert.Equal(4.2, xmlTank.MaxPressureBar);
        Assert.Equal("alpha", fromXml.LegacyTags[0]!.Label);

        // 3. YAML: uses format = "yaml" overrides where present and falls back otherwise
        string yaml = WireSnapshot.WriteYaml(plant);
        Assert.Contains("plant_name_yaml", yaml);
        Assert.Contains("tank_yaml", yaml);
        Assert.Contains("vol_yaml", yaml);
        Assert.Contains("externalRef", yaml);

        var fromYaml = WireSnapshot.ReadYaml<WirePlant>(yaml);
        Assert.Equal("Pilot", fromYaml.Name);
        Assert.Equal("urn:plant:pilot", fromYaml.ExternalRef);
        Assert.Same(fromYaml.Units[0], fromYaml.PrimaryUnit);
        Assert.Equal(250.5, fromYaml.PrimaryUnit!.VolumeLiters);

        // 4. Draft-07 JSON Schema: uses JSON-specific overrides and default @WireName
        string schemaText = WireSnapshot.GenerateJsonSchema<WirePlant>(SnapshotSchemaProfile.References);
        var schema = JsonNode.Parse(schemaText)!.AsObject();
        var plantProps = schema["definitions"]!["plant"]!["properties"]!.AsObject();
        Assert.NotNull(plantProps["display_name"]);
        Assert.NotNull(plantProps["$ref"]);
        Assert.NotNull(plantProps["primary_unit"]);
        Assert.NotNull(schema["definitions"]!["tank"]!["properties"]!["vol_l"]);
        Assert.NotNull(schema["definitions"]!["legacy-tag"]!["properties"]!["tag_label"]);

        // 5. ChangeJournal: uses format = "journal" wire type names automatically
        var binding = WireSnapshot.CreateJournalBinding("wire.plant", 1);
        var checkpoint = SamplePlant();
        var working = WireSnapshot.Read<WirePlant>(WireSnapshot.Write(checkpoint));
        var journal = JournalRecorder<WirePlant>.RecordFrame(working, WireSnapshot.Registry, binding, "cp-1", 0L, model =>
        {
            model.Units.Add(WireTank.NewBuilder()
                .WithId("tank-2")
                .WithVolumeLiters(500.0)
                .WithMaxPressureBar(6.0)
                .Build());
        });
        string journalJson = JournalJson.Write(journal);
        Assert.Contains("\"tank/v1\"", journalJson);
        var replayed = JournalReplayer.Replay(checkpoint, binding, "cp-1", JournalJson.Read(journalJson), WireSnapshot.Registry);
        Assert.Equal(3, replayed.Units.Count);
        var replayedTank = Assert.IsType<WireTank>(replayed.Units[2]);
        Assert.Equal(500.0, replayedTank.VolumeLiters);

        // 6. Reflection: exposes vmf:wire:type, vmf:wire:type:<format>, vmf:wire:name, vmf:wire:name:<format>
        var plantRefl = WireSnapshot.Reflection.Reflect(plant);
        Assert.Equal("plant", plantRefl.AnnotationByKey("vmf:wire:type")?.Value);
        Assert.Equal("PlantXml", plantRefl.AnnotationByKey("vmf:wire:type:xml")?.Value);
        Assert.Equal("plant/v1", plantRefl.AnnotationByKey("vmf:wire:type:journal")?.Value);
        Assert.Equal("display_name", plantRefl.FindProperty("name")!.AnnotationByKey("vmf:wire:name")?.Value);
        Assert.Equal("display-name", plantRefl.FindProperty("name")!.AnnotationByKey("vmf:wire:name:xml")?.Value);
        var tankRefl = WireSnapshot.Reflection.Reflect(plant.Units[0]!);
        Assert.Equal("vol_pb", tankRefl.FindProperty("volumeLiters")!.AnnotationByKey("vmf:wire:name:protobuf")?.Value);
        var legacyRefl = WireSnapshot.Reflection.Reflect(plant.LegacyTags[0]!);
        Assert.Equal("legacy-tag", legacyRefl.AnnotationByKey("vmf:wire:type")?.Value);
        Assert.Equal("tag_label", legacyRefl.FindProperty("label")!.AnnotationByKey("vmf:jackson:rename")?.Value);
    }
}
