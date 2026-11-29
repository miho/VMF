using Eu.Mihosoft.Vmf.Conformance.Referencedefaults;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed partial class ProjectedDefaultsTests
{

    private static ModelProperty Field(object owner, string name) =>
        ModelSnapshot.Reflection.Reflect(owner).FindProperty(name)!;

    private static IReadOnlyList<object> Captured(object owner, string name) =>
        Assert.IsAssignableFrom<IReadOnlyList<object>>(Field(owner, name).DefaultValue);

    private static void Calls(params string[] expected)
    {
        Assert.Equal(expected, ProjectedDefaultBindings.Events);
        ProjectedDefaultBindings.Events.Clear();
    }
}
