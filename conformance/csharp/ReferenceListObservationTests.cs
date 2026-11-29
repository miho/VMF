using Eu.Mihosoft.Vmf.Conformance.Opposites;
using Eu.Mihosoft.Vmf.Conformance.Ordinarycontainment;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class ReferenceListObservationTests
{

    [Fact]
    public void ReciprocalReferenceListProjectsOneSparseInverseRemoval()
    {
        var owner = new Endpoint();
        var group = new Endpoint();
        var list = owner.Groups;
        list.AddRange([group, null, group]);

        VerifySparseRemoval(list, owner.AsReadOnly().Groups, group, group.AsReadOnly(),
            () => Assert.True(group.Members.Remove(owner)));

        Assert.Null(Assert.Single(list));
        Assert.Empty(group.Members);
    }

    private static void VerifySparseRemoval<T, TView>(IReadOnlyList<T> list, IReadOnlyList<TView> view,
        T value, TView projectedValue, Action edit)
        where T : class?
        where TView : class?
    {
        var mutable = new List<ModelListChange<T>>();
        var projected = new List<ModelListChange<TView>>();
        using var watchList = list.AddListener(mutable.Add);
        using var watchView = view.AddListener(projected.Add);
        edit();

        var native = Assert.Single(mutable);
        Assert.Same(list, native.Source);
        Assert.Empty(native.Added);
        Assert.Equal([0, 2], native.Removed.Select(entry => entry.Index));
        Assert.All(native.Removed, entry => Assert.Same(value, entry.Value));
        var readOnly = Assert.Single(projected);
        Assert.Same(view, readOnly.Source);
        Assert.Empty(readOnly.Added);
        Assert.Equal([0, 2], readOnly.Removed.Select(entry => entry.Index));
        Assert.All(readOnly.Removed, entry => Assert.Same(projectedValue, entry.Value));
    }
}
