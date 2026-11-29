using System.Collections;
using System.Text.Json;
using Eu.Mihosoft.Vmftest.Referenceends;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public class StockReferenceDefaultTests
{

    [Theory]
    [InlineData("json")]
    [InlineData("yaml")]
    [InlineData("xml")]
    public void StockDocumentsPreserveExplicitMembersAndEmptyReferenceSets(string format)
    {
        var seed = LabelBook.NewBuilder().Build();
        var configured = LabelBook.NewBuilder().WithLabels([new Label("explicit")]).Build();
        foreach (bool references in new[] { false, true })
        {
            var codec = SnapshotCodec<LabelBook>(format, references);
            Assert.Equal("initial", Assert.Single(codec.Read(codec.Write(seed)).Labels).Name);
            Assert.Equal("explicit", Assert.Single(codec.Read(codec.Write(configured)).Labels).Name);
        }

        var empty = DefaultNetwork.NewBuilder().WithNearby([]).Build();
        var emptyCodec = SnapshotCodec<DefaultNetwork>(format, references: true);
        var restored = emptyCodec.Read(emptyCodec.Write(empty));
        var field = Field(restored, "nearby");
        var resetTarget = DefaultMember(field);
        Assert.Empty(restored.Nearby);
        Assert.True(field.IsSet);
        field.Reset();
        Assert.Same(resetTarget, Assert.Single(restored.Nearby));
        Assert.False(field.IsSet);
    }

    private static ModelProperty Field(object model, string name) =>
        ModelSnapshot.Reflection.Reflect(model).FindProperty(name)!;

    private static object DefaultMember(ModelProperty field) =>
        Assert.Single(((IEnumerable)field.DefaultValue!).Cast<object>());

    private static (Func<T, string> Write, Func<string, T> Read) SnapshotCodec<T>(string format, bool references) where T : class =>
        (format, references) switch
        {
            ("json", false) => (ModelSnapshot.WritePlain<T>, ModelSnapshot.ReadPlain<T>),
            ("json", true) => (ModelSnapshot.Write, ModelSnapshot.Read<T>),
            ("yaml", false) => (ModelSnapshot.WritePlainYaml<T>, ModelSnapshot.ReadPlainYaml<T>),
            ("yaml", true) => (ModelSnapshot.WriteYaml, ModelSnapshot.ReadYaml<T>),
            ("xml", false) => (ModelSnapshot.WritePlainXml<T>, ModelSnapshot.ReadPlainXml<T>),
            ("xml", true) => (ModelSnapshot.WriteXml, ModelSnapshot.ReadXml<T>),
            _ => throw new ArgumentOutOfRangeException(nameof(format)),
        };
}
