using Mihosoft.Vmf.Runtime;
using Xunit;
using Hierarchy = Eu.Mihosoft.Vmf.Conformance.Hierarchy;
using Numeric = Eu.Mihosoft.Vmf.Conformance.Numeric;
using Values = Eu.Mihosoft.Vmf.Conformance.Values;

namespace Vmf.CSharp.Conformance;

public class ModelTypeCatalogTests
{

    [Fact]
    public void GenericApplicationsSubstituteThroughIntermediateTypes()
    {
        var catalog = Numeric.ModelSnapshot.TypeCatalog;
        var root = catalog.Find(typeof(Numeric.NumericSeries<>))!;
        var doubles = catalog.Find(typeof(Numeric.DoubleSeries))!;
        var longs = catalog.Find(typeof(Numeric.LongSeries))!;
        Assert.True(root.IsInterfaceOnly);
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
