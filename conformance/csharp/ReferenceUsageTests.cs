using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using System.Runtime.CompilerServices;
using Xunit;
using Opposites = Eu.Mihosoft.Vmf.Conformance.Opposites;
using Workshops = Eu.Mihosoft.Vmf.Example.Workshops;

namespace Vmf.CSharp.Conformance;

public sealed class ReferenceUsageTests
{
    [Fact]
    public void LookupDuringAttachCannotLeaveAStaleIndex()
    {
        var reflection = ModelSnapshot.Reflection;
        var root = new ArchiveNode();
        var child = new ArchiveNode();
        var target = new ArchiveNode();
        using var index = reflection.IndexReferences(root);
        ModelReferenceIndex? created = null;
        using var listener = root.VmfChanges.AddRecursiveListener(_ =>
        {
            index.FindUsages(target);
            created = reflection.IndexReferences(root);
            child.Anchor = target;
        });
        root.Children.Add(child);
        Assert.Single(Compare(reflection, root, index, target));
        using var nested = Assert.IsType<ModelReferenceIndex>(created);
        Assert.Single(Compare(reflection, root, nested, target));
    }

    [Fact]
    public void EqualTargetsAndFailure()
    {
        var reflection = ModelSnapshot.Reflection;
        var target = new ArchiveNode();
        var twin = new ArchiveNode();
        Assert.True(target.ContentEquals(twin));
        var root = new ArchiveNode { Anchor = target };
        var error = new ArgumentException("Observer rejected notification");
        using var observer = root.VmfChanges.AddPropertyListener("anchor", _ => throw error);
        using var index = reflection.IndexReferences(root);
        Assert.Empty(Compare(reflection, root, index, twin));
        Assert.Same(error, Assert.Throws<ArgumentException>(() => root.Edit(() => root.Anchor = twin)));
        Assert.Empty(Compare(reflection, root, index, target));
        Assert.Single(Compare(reflection, root, index, twin));
    }

    [Fact]
    public void DisposalReleasesBothGraphAndSubscription()
    {
        var liveRoot = new ArchiveNode();
        var releasedIndex = ReleasedIndex(liveRoot);
        var (closed, releasedRoot) = ClosedIndex();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        GC.WaitForPendingFinalizers();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        Assert.False(releasedIndex.IsAlive);
        Assert.False(releasedRoot.IsAlive);
        GC.KeepAlive(liveRoot);
        GC.KeepAlive(closed);
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static WeakReference ReleasedIndex(ArchiveNode root)
    {
        using var index = ModelSnapshot.Reflection.IndexReferences(root);
        return new(index);
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static (ModelReferenceIndex, WeakReference) ClosedIndex()
    {
        var root = new ArchiveNode { Anchor = new ArchiveNode() };
        using var index = ModelSnapshot.Reflection.IndexReferences(root.AsReadOnly());
        return (index, new(root));
    }

    [Fact]
    public void OccurrencesAndMoves()
    {
        var reflection = ModelSnapshot.Reflection;
        var root = new ArchiveNode();
        var target = new ArchiveNode();
        var twin = new ArchiveNode();
        var owner = new ArchiveNode { Anchor = target };
        root.Children.Add(owner);
        root.Inset = target;
        owner.Trail.AddRange([target, null, twin, target]);
        owner.Featured.Add(twin);
        owner.Featured.Add(target);
        owner.Peers.Add(target);
        target.Anchor = owner;
        twin.Anchor = target; // External owner, reachable by reference only.
        var view = root.AsReadOnly();
        using var index = reflection.IndexReferences(root);
        using var readOnly = reflection.IndexReferences(view);
        var uses = Compare(reflection, root, index, target);
        Assert.All(uses, use => Assert.Same(owner, use.Owner));
        Assert.Equal(["anchor-1", "featured1", "peers-1", "trail0", "trail3"],
            uses.Select(use => use.Property.Name + (use.Position ?? -1)));
        Assert.Equal(2, Compare(reflection, root, index, twin).Count);
        Assert.Single(Compare(reflection, root, index, owner));
        Assert.Empty(Compare(reflection, root, index, root));
        var projected = Compare(reflection, view, readOnly, target);
        Assert.Same(owner.AsReadOnly(), projected[0].Owner);
        Assert.False(projected[0].Property.CanWrite);
        Assert.Same(target.AsReadOnly(), projected[0].Property.Get());
        Assert.Equal(5, index.FindUsages(target.AsReadOnly()).Count);
        owner.Featured.Move(1, 0);
        Compare(reflection, root, index, target);
        Compare(reflection, view, readOnly, target);
        owner.Trail.RemoveAt(0);
        Compare(reflection, root, index, target);
        Compare(reflection, view, readOnly, target);
        owner.Peers.Remove(target);
        Assert.Equal(3, Compare(reflection, root, index, target).Count);
        Assert.Equal(3, Compare(reflection, view, readOnly, target).Count);
        Assert.Equal(5, uses.Count);
        Assert.Equal(3, uses[4].Position);
        target.InsetOf = null;
        Assert.Equal(3, Compare(reflection, root, index, target).Count);
        owner.Parent = null;
        Assert.Empty(Compare(reflection, root, index, target));
        owner.Anchor = null;
        target.InsetOf = owner;
        root.Inset = owner;
        Assert.Equal(2, Compare(reflection, root, index, target).Count);
        target.Parent = root;
        Compare(reflection, root, index, owner);
        root.Children.Add(owner);
        target.Anchor = target;
        Compare(reflection, root, index, target);
        root.Children.Move(1, 0);
        Assert.Same(owner, Compare(reflection, root, index, target)[0].Owner);
        owner.Parent = target;
        Compare(reflection, root, index, target);
        Compare(reflection, view, readOnly, target);
        target.Parent = null;
        Assert.Empty(Compare(reflection, root, index, target));
        target.Parent = root;
        Assert.Equal(3, Compare(reflection, root, index, target).Count);
    }

    [Fact]
    public void EditsAndHistory()
    {
        var reflection = ModelSnapshot.Reflection;
        var root = new ArchiveNode();
        var child = new ArchiveNode();
        var target = new ArchiveNode();
        root.Children.Add(child);
        var index = reflection.IndexReferences(root);
        int completed = 0;
        using (root.VmfChanges.AfterEdit(_ =>
        {
            Assert.Equal(2, Compare(reflection, root, index, target).Count);
            completed++;
        }))
        using (child.VmfChanges.AddPropertyListener("anchor", _ => root.Anchor = target))
        {
            root.Edit(() => root.Edit(() => child.Anchor = target));
        }
        Assert.Equal(1, completed);
        root.VmfChanges.Start();
        root.Anchor = null;
        root.VmfChanges.Stop();
        Assert.Single(Compare(reflection, root, index, target));
        var change = Assert.Single(root.VmfChanges.History);
        Assert.True(change.Undo());
        Assert.Equal(2, Compare(reflection, root, index, target).Count);
        Assert.True(change.Redo());
        Assert.Single(Compare(reflection, root, index, target));
        index.Dispose();
        index.Dispose();
        root.Anchor = target;
        Assert.Throws<ObjectDisposedException>(() => index.FindUsages(target));
    }

    [Fact]
    public void ReciprocalReferences()
    {
        var reflection = Opposites.ModelSnapshot.Reflection;
        var graph = new Opposites.ReciprocalGraph();
        var a = new Opposites.Endpoint();
        var b = new Opposites.Endpoint();
        graph.Nodes.Add(a);
        graph.Nodes.Add(b);
        using var index = reflection.IndexReferences(graph);
        a.Supervisor = b;
        Assert.Equal("reports", Assert.Single(Compare(reflection, graph, index, a)).Property.Name);
        Assert.Equal("supervisor", Assert.Single(Compare(reflection, graph, index, b)).Property.Name);
        b.Reports.Clear();
        Assert.Empty(Compare(reflection, graph, index, a));
        Assert.Empty(Compare(reflection, graph, index, b));
    }

    [Fact]
    public void BeforeDeleteAndOptionalDocumentValidation()
    {
        var reflection = Workshops.ModelSnapshot.Reflection;
        var site = new Workshops.WorkshopSite();
        var left = new Workshops.Workshop();
        var right = new Workshops.Workshop();
        site.Workshops.Add(left);
        site.Workshops.Add(right);
        left.Stations.Add(new Workshops.Station { Name = "A" });
        right.Stations.Add(new Workshops.Station { Name = "B" });
        var station = new Workshops.Station { Name = "Shared", Workshop = right };
        left.Favorites.Add(station);
        var favorites = Workshops.Workshop.Properties.Favorites;
        var use = Assert.Single(reflection.FindUsages(site, station));
        Assert.Same(left, use.Owner);
        Assert.True(favorites.Matches(use));
        Assert.True(Workshops.Workshop.ReadOnlyProperties.Favorites.Matches(use));
        Assert.False(Workshops.Workshop.Properties.Stations.Matches(use));
        using (var index = reflection.IndexReferences(site.AsReadOnly()))
        {
            var projected = Assert.Single(index.FindUsages(station));
            Assert.True(favorites.Matches(projected));
            Assert.True(Workshops.Workshop.ReadOnlyProperties.Favorites.Matches(projected));
            Assert.False(Workshops.Workshop.Properties.Stations.Matches(projected));
            Assert.Same(left.AsReadOnly(), projected.Owner);
        }
        var validator = ModelValidator.NewBuilder(reflection).WithRule<Workshops.Workshop>((shop, context) =>
        {
            foreach (var favorite in favorites.Get(shop))
            {
                if (favorite.Workshop is not { } parent || !site.Workshops.Any(w => ReferenceEquals(w, parent)))
                {
                    context.Report(ValidationSeverity.Error, "external.favorite", favorites.Name,
                        "Favorite station is outside this site");
                }
            }
        }).Build();
        station.Workshop = left;
        Assert.True(validator.Validate(site).IsValid);
        station.Workshop = null;
        Assert.True(ModelValidator.NewBuilder(reflection).Build().Validate(site).IsValid);
        Assert.Equal("/workshops/0/favorites", Assert.Single(validator.Validate(site).Issues).Path);
        Assert.Contains(station, left.Favorites);
    }

    private static IReadOnlyList<ModelReferenceUsage> Compare(ModelReflectionRegistry reflection, object root,
        ModelReferenceIndex index, object target)
    {
        var scan = reflection.FindUsages(root, target);
        var result = index.FindUsages(target);
        Assert.Equal(scan.Count, result.Count);
        for (int i = 0; i < scan.Count; i++)
        {
            Assert.Same(scan[i].Owner, result[i].Owner);
            Assert.Equal(scan[i].Property.Name, result[i].Property.Name);
            Assert.Equal(scan[i].Position, result[i].Position);
        }
        return result;
    }
}
