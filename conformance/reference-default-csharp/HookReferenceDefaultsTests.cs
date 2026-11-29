using Eu.Mihosoft.Vmf.Conformance.Referencedefaults;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed partial class HookReferenceDefaultsTests
{

    private static void Initialized(HookSelection owner)
    {
        var seed = Assert.Single(owner.Queue);
        Assert.Equal("seed", seed.Code);
        Assert.Same(seed, Fallback(owner));
        Assert.Equal(4, Assert.Single(owner.Earlier));
        Assert.Equal("last", owner.Zulu);
        Assert.False(Field(owner).IsSet);
        Assert.Same(seed.AsReadOnly(), Fallback(owner.AsReadOnly()));
    }

    private static ModelProperty Field(object owner) =>
        ModelSnapshot.Reflection.Reflect(owner).FindProperty("queue")!;

    private static object Fallback(object owner) =>
        Assert.Single(Assert.IsAssignableFrom<IReadOnlyList<object>>(Field(owner).DefaultValue));

    private static void Calls(params string[] expected)
    {
        Assert.Equal(expected, HookReferenceDefaultBindings.Events);
        HookReferenceDefaultBindings.Events.Clear();
    }
}
