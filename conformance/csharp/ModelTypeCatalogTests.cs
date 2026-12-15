using Mihosoft.Vmf.Runtime;
using Xunit;
using Hierarchy = Eu.Mihosoft.Vmf.Conformance.Hierarchy;
using Numeric = Eu.Mihosoft.Vmf.Conformance.Numeric;
using Values = Eu.Mihosoft.Vmf.Conformance.Values;

namespace Vmf.CSharp.Conformance;

public class ModelTypeCatalogTests
{
    [Fact]
    public void ReflectedConstructionUsesNativeBuildersAndLiveOwnershipRules()
    {
        var catalog = Values.ModelSnapshot.TypeCatalog;
        var type = catalog.Find(typeof(Values.ArchiveNode))!;
        var child = new Values.ArchiveNode { Name = "child" };
        var builder = type.NewBuilder().With("name", "root")
            .With("children", new[] { child }).With("anchor", child);
        Assert.True(type.CanInstantiate);
        Assert.IsType<Values.ArchiveNode.Builder>(builder);
        Assert.Null(child.Parent);
        var root = Assert.IsType<Values.ArchiveNode>(builder.Build());
        Assert.Same(child, root.Anchor);
        Assert.Same(root, child.Parent);
        Assert.Same(child, Assert.Single(root.Children));
        var fresh = Assert.IsType<Values.ArchiveNode>(catalog.TypeOf(root.AsReadOnly())!.NewInstance());
        Assert.NotSame(root, fresh);
        Assert.Empty(fresh.Children);
        Assert.Null(fresh.Anchor);
        Assert.Throws<ArgumentException>(() => builder.With("name", 1));
        Assert.Throws<ArgumentException>(() => builder.With("trail", new[] { "wrong type" }));
        var profile = Assert.IsType<Values.CollectionProfile>(catalog.Find(typeof(Values.CollectionProfile))!
            .NewBuilder().With("limits", new Dictionary<string, long?> { ["a"] = 9 }).Build());
        Assert.Equal(9L, profile.Limits["a"]);
        var label = Assert.IsType<Values.ValueLabel>(catalog.Find(typeof(Values.ValueLabel))!
            .NewBuilder().With("text", "one").Build());
        Assert.Equal("one", label.Text);
    }

    [Fact]
    public void GenericApplicationsSubstituteThroughIntermediateTypes()
    {
        var catalog = Numeric.ModelSnapshot.TypeCatalog;
        var root = catalog.Find(typeof(Numeric.NumericSeries<>))!;
        var doubles = catalog.Find(typeof(Numeric.DoubleSeries))!;
        var longs = catalog.Find(typeof(Numeric.LongSeries))!;
        Assert.True(root.IsInterfaceOnly);
        Assert.False(root.CanInstantiate);
        Assert.Throws<InvalidOperationException>(() => root.NewBuilder());
        Assert.Throws<InvalidOperationException>(() => root.NewInstance());
        Assert.IsType<Numeric.DoubleSeries>(doubles.NewInstance());
        Assert.Same(root, catalog.Find(typeof(Numeric.NumericSeries<double>)));
        Assert.Equal("java.lang.Number", Assert.Single(Assert.Single(root.TypeParameters).UpperBounds).Name);
        Assert.Equal(ModelValueKind.Float64, Assert.Single(Assert.Single(doubles.DirectSupertypes).Arguments).Kind);
        Assert.True(catalog.IsSubtypeOf(doubles.Declaration, root.Declaration));
        var float64 = new ModelTypeUse(ModelValueKind.Float64, "float64");
        var closedRoot = new ModelTypeUse(ModelValueKind.Model, root.Name, arguments: [float64]);
        Assert.True(catalog.IsSubtypeOf(doubles.Declaration, closedRoot));
        Assert.False(catalog.IsSubtypeOf(longs.Declaration, closedRoot));
        Assert.False(catalog.IsSubtypeOf(closedRoot, root.Declaration));
    }
}
