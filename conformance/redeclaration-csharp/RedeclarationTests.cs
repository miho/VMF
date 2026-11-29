using System.Text.Json.Nodes;
using Eu.Mihosoft.Vmf.Conformance.Redeclarations;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public class RedeclarationTests
{

    [Fact]
    public void SchemaPreservesBothRangesOnARedeclaredScalar()
    {
        var schema = JsonNode.Parse(ModelSnapshot.GenerateJsonSchema<Reconfigured>(SnapshotSchemaProfile.Plain));
        var level = schema!["properties"]!["level"]!;
        var declared = Assert.Single(level["allOf"]!.AsArray())!;
        Assert.Equal(2, declared["minimum"]!.GetValue<int>());
        Assert.Equal(8, declared["maximum"]!.GetValue<int>());
        var inherited = Assert.Single(declared["allOf"]!.AsArray())!;
        Assert.Equal(1, inherited["minimum"]!.GetValue<int>());
        Assert.Equal(9, inherited["maximum"]!.GetValue<int>());
    }

    [Fact]
    public void TypedSnapshotsUseEffectiveFieldAliasesAndExplicitNullsAcrossRuntimes()
    {
        var specimen = SettingCatalog.NewBuilder().WithEntries([
            Settings.NewBuilder().WithMeasures([7]).Build(),
            Reconfigured.NewBuilder().WithMeasures([5, 6]).Build(),
            Reconfigured.NewBuilder().WithName(null).Build(),
            new Unconfigured(),
            ExplicitNull.NewBuilder().WithName("visible").Build()
        ]).WithFrozen(RevisedSetting.NewBuilder().WithLabel("retained").Build()).Build();
        string native = ModelSnapshot.WriteWithoutReferences(specimen);
        VerifyWire(native);
        string? exchange = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_REDECLARATIONS");
        if (exchange is null) return;
        string java = File.ReadAllText(Path.Combine(exchange, "java-redeclarations.json"));
        VerifyWire(java);
        Assert.True(JsonNode.DeepEquals(JsonNode.Parse(java), JsonNode.Parse(native)));
        File.WriteAllText(Path.Combine(exchange, "csharp-redeclarations.json"), native);
    }

    private static void VerifyWire(string wire)
    {
        var snapshot = JsonNode.Parse(wire)!;
        var document = snapshot["entries"]!.AsArray();
        Assert.Equal(5, document.Count);
        Assert.Equal("origin", document[0]!["display_name"]!.GetValue<string>());
        Assert.False(document[0]!.AsObject().ContainsKey("name"));
        Assert.Equal("reconfigured", document[1]!["name"]!.GetValue<string>());
        Assert.False(document[1]!.AsObject().ContainsKey("display_name"));
        Assert.True(document[2]!.AsObject().ContainsKey("name"));
        Assert.Null(document[2]!["name"]);
        Assert.False(document[3]!.AsObject().ContainsKey("name"));
        Assert.Equal("visible", document[4]!["optional_name"]!.GetValue<string>());

        Assert.Equal("retained", snapshot["frozen"]!["caption"]!.GetValue<string>());
        Assert.False(snapshot["frozen"]!.AsObject().ContainsKey("label"));
        var restored = ModelSnapshot.ReadWithoutReferences<SettingCatalog>(wire);
        var entries = restored.Entries;
        VerifyEntry(Assert.IsType<Settings>(entries[0]), "origin", "origin", 2);
        VerifyEntry(Assert.IsType<Reconfigured>(entries[1]), "reconfigured", "reconfigured", 4);
        VerifyEntry(Assert.IsType<Reconfigured>(entries[2]), null, "reconfigured", 4);
        VerifyEntry(Assert.IsType<Unconfigured>(entries[3]), null, null, 0);
        VerifyEntry(Assert.IsType<ExplicitNull>(entries[4]), "visible", null, 0);
        Assert.Equal([7], entries[0].Measures);
        Assert.Equal([5, 6], entries[1].Measures);
        var frozen = Assert.IsType<RevisedSetting>(restored.Frozen);
        Assert.Equal("retained", frozen.Label);
        Assert.Equal(6, frozen.Limit);
    }

    private static void VerifyEntry(Settings entry, string? expected, string? declared, int levelDefault)
    {
        var fields = ModelSnapshot.Reflection.Reflect(entry);
        var name = Assert.Single(fields.Properties, property => property.Name == "name");
        var level = Assert.Single(fields.Properties, property => property.Name == "level");
        Assert.Equal(expected, entry.Name);
        Assert.Equal(declared, name.DefaultValue);
        Assert.Equal(expected != declared, name.IsSet);
        Assert.Equal(levelDefault, entry.Level);
        Assert.Equal(levelDefault, level.DefaultValue);
    }
}
