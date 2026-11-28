using Xunit;
using Core = Eu.Mihosoft.Vmftest.Staticreflection;
using Values = Eu.Mihosoft.Vmf.Conformance.Values;

namespace Vmf.CSharp.Conformance;

public class StockModelMergeTests
{

    [Fact]
    public void AReferencedOverlayRootRetainsItsOwnConcreteTypeAndCycle()
    {
        var template = new Core.TypeA();
        var overlay = new Core.TypeC { Name = "reference payload", PropA1 = 9 };
        overlay.Prop = overlay;
        var reflection = Core.ModelSnapshot.Reflection;

        var merged = reflection.Merge(template, overlay);
        var member = Assert.IsType<Core.TypeC>(merged.Prop);
        Assert.NotSame(overlay, member);
        Assert.Same(member, member.Prop);
        Assert.Equal("reference payload", member.Name);
        Assert.Equal(9, merged.PropA1);
        Assert.Same(overlay, overlay.Prop);
        Assert.Null(template.Prop);
    }

    [Fact]
    public void RejectsAnIncompatibleSharedFieldWithoutChangingEitherGraph()
    {
        var template = new Values.DefaultSettings();
        var entry = new Values.ScalarEntry();
        var overlay = new Values.ScalarBatch();
        overlay.Entries.Add(entry);
        var reflection = Values.ModelSnapshot.Reflection;

        var failure = Assert.Throws<ArgumentException>(() => reflection.Merge<object>(template, overlay));
        Assert.Contains("entries", failure.Message);
        Assert.Empty(template.Entries);
        Assert.Same(entry, Assert.Single(overlay.Entries));
    }
}
