using Eu.Mihosoft.Vmf.Conformance.Traits;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class NamedRoleContainmentTests
{

    [Theory]
    [InlineData("json", false)]
    [InlineData("json", true)]
    [InlineData("xml", false)]
    [InlineData("xml", true)]
    [InlineData("yaml", false)]
    [InlineData("yaml", true)]
    public void PortableSnapshotsRestoreConcreteRoleTypesAndNamedInverses(string format, bool references)
    {
        var built = new NamedRoleFolder();
        var single = NamedOwnedTask.NewBuilder().WithLabel("single").WithTaskNumber(71).Build();
        built.Single = single;
        built.Ordinary.Add(NamedOwnedNote.NewBuilder().WithLabel("ordinary").WithNote("L").Build());
        built.Ordered.Add(NamedOwnedTask.NewBuilder().WithLabel("ordered").WithTaskNumber(72).Build());
        built.Unordered.Add(NamedOwnedNote.NewBuilder().WithLabel("unordered").WithNote("S").Build());
        built.Selected = single;

        string Write() => (format, references) switch
        {
            ("json", false) => ModelSnapshot.WriteWithoutReferences(built, global::Mihosoft.Vmf.Runtime.ReferenceMode.Omit),
            ("json", true) => ModelSnapshot.Write(built),
            ("xml", false) => ModelSnapshot.WriteXmlWithoutReferences(built, global::Mihosoft.Vmf.Runtime.ReferenceMode.Omit),
            ("xml", true) => ModelSnapshot.WriteXml(built),
            ("yaml", false) => ModelSnapshot.WriteYamlWithoutReferences(built, global::Mihosoft.Vmf.Runtime.ReferenceMode.Omit),
            ("yaml", true) => ModelSnapshot.WriteYaml(built),
            _ => throw new ArgumentException(nameof(format))
        };
        NamedRoleFolder Read(string document) => (format, references) switch
        {
            ("json", false) => ModelSnapshot.ReadWithoutReferences<NamedRoleFolder>(document),
            ("json", true) => ModelSnapshot.Read<NamedRoleFolder>(document),
            ("xml", false) => ModelSnapshot.ReadXmlWithoutReferences<NamedRoleFolder>(document),
            ("xml", true) => ModelSnapshot.ReadXml<NamedRoleFolder>(document),
            ("yaml", false) => ModelSnapshot.ReadYamlWithoutReferences<NamedRoleFolder>(document),
            ("yaml", true) => ModelSnapshot.ReadYaml<NamedRoleFolder>(document),
            _ => throw new ArgumentException(nameof(format))
        };
        string output = Write();
        Verify(Read(output), references);
        if (Environment.GetEnvironmentVariable("VMF_CONFORMANCE_TRAITS") is { } exchange)
        {
            string filename = $"named-role-ownership-{(references ? "reference" : "values")}.{format}";
            Verify(Read(File.ReadAllText(Path.Combine(exchange, "java-" + filename))), references);
            File.WriteAllText(Path.Combine(exchange, "csharp-" + filename), output);
        }
    }

    private static void Verify(NamedRoleFolder folder, bool references)
    {
        var single = Assert.IsType<NamedOwnedTask>(folder.Single);
        var ordinary = Assert.IsType<NamedOwnedNote>(Assert.Single(folder.Ordinary));
        var ordered = Assert.IsType<NamedOwnedTask>(Assert.Single(folder.Ordered));
        var unordered = Assert.IsType<NamedOwnedNote>(Assert.Single(folder.Unordered));
        Assert.Equal(71, single.TaskNumber);
        Assert.Equal("L", ordinary.Note);
        Assert.Equal(72, ordered.TaskNumber);
        Assert.Equal("S", unordered.Note);
        Assert.Same(folder, single.SingleOwner);
        Assert.Same(folder, ordinary.OrdinaryOwner);
        Assert.Same(folder, ordered.OrderedOwner);
        Assert.Same(folder, unordered.UnorderedOwner);
        Assert.Same(folder.AsReadOnly(), folder.AsReadOnly().Single!.SingleOwner);
        Assert.Same(references ? single : null, folder.Selected);
    }
}
