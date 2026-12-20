namespace Mihosoft.Vmf.Runtime;

// Each typed collection supplies its own comparer and capacity. A projection only lives for one check.
internal delegate bool ReplayProjection(IReadOnlyList<ModelCollectionEntry> remove, IReadOnlyList<ModelCollectionEntry> add,
    int? insertionSize);
internal interface IReplaySource
{
    ReplayProjection Project();
}

/// <summary>Dry run the affected slots in replay order, including earlier detachments in the same step.</summary>
internal sealed class ReplayPlan
{
    private readonly Dictionary<object, Dictionary<string, object?>> slots = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<IContainment, List<object?>> members = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<object, IContainment?> parents = new(ReferenceEqualityComparer.Instance);

    internal static bool Accepts(ModelChange change, bool undo) =>
        !change.IsContainment && change.Kind != ModelChangeKind.Property
            ? change.IsCurrent(undo) : new ReplayPlan().Accept(change, undo, null);

    private static IContainment? Place(ModelChange change)
    {
        if (ModelChanges.FindObservationNode(change.Source) is not { } node) return null;
        for (int i = 0; i < node.ContainmentCount; i++)
        {
            var field = node.ContainmentAt(i);
            if (field.PropertyName == change.PropertyName) return field;
        }
        return null;
    }

    private IContainment? Parent(object child, ContainmentLink? link = null) =>
        parents.TryGetValue(child, out var owner) ? owner
            : (link ?? (child as IModelLinkAccess)?.VmfContainmentLink)?.CurrentCollection;

    private object? Projected(object owner, string property, object? live) =>
        slots.TryGetValue(owner, out var state) && state.TryGetValue(property, out var value) ? value : live;

    private List<object?> Items(IContainment place)
    {
        if (!members.TryGetValue(place, out var items))
            members.Add(place, items = Enumerable.Range(0, place.SlotCount).Select(place.ChildAt).ToList());
        return items;
    }

    private bool Transfer(IContainment place, IEnumerable<object?> remove, IEnumerable<object?> add, List<object?> retained)
    {
        foreach (var child in remove.Distinct(ReferenceEqualityComparer.Instance))
        {
            if (child is null || retained.Contains(child, ReferenceEqualityComparer.Instance)) continue;
            if (!ReferenceEquals(Parent(child, place.GetChildLink(child)), place)) return false;
            parents[child] = null;
        }
        foreach (var child in add.Distinct(ReferenceEqualityComparer.Instance))
        {
            if (child is null) continue;
            var old = Parent(child, place.GetChildLink(child));
            if (old is not null && (!ReferenceEquals(old, place) || !retained.Contains(child, ReferenceEqualityComparer.Instance)))
                return false;
            for (IContainment? ancestor = place; ancestor is not null; ancestor = Parent(ancestor.OwnerObject, ancestor.OwnerLink))
                if (ReferenceEquals(ancestor.OwnerObject, child)) return false;
            parents[child] = place;
        }
        return true;
    }

    internal bool Accept(ModelChange change, bool undo, IReadOnlyList<ModelChange>? group)
    {
        if (!slots.TryGetValue(change.Source, out var fields)) slots.Add(change.Source, fields = []);
        bool first = !fields.TryGetValue(change.PropertyName, out var previous);
        bool matches = first ? change.IsCurrent(undo)
            : change.Kind != ModelChangeKind.Property || change.MatchesPropertyValue(previous, undo);
        if (!matches && (undo || group is null || change is not ReciprocalReferenceChange reference
            || !reference.IsCurrentAfterPrecedingRemoval(group, first, previous))) return false;

        var place = change.IsContainment && !change.IsInverse ? Place(change) : null;
        if (change.Kind == ModelChangeKind.Property)
        {
            object? before = undo ? change.NewValue : change.OldValue;
            object? after = undo ? change.OldValue : change.NewValue;
            if (place is not null && !Transfer(place, [before], [after], [])) return false;
            fields[change.PropertyName] = after;
            var parent = Parent(change.Source);
            return parent is not IKeyedContainment { HasKey: true } || parent.ValidMembers(Items(parent), Projected);
        }

        if (change is not ModelCollectionChange edit) return true;
        var remove = undo ? edit.Added : edit.Removed;
        var add = undo ? edit.Removed : edit.Added;
        // A pure insertion has no existing element to match. Check its position in the projected list.
        int? insertionSize = remove.Count == 0 ? edit.CountBefore - edit.RemovedCount : null;
        if (place is null)
        {
            if (group is null || edit.ReplaySource is null) return true;
            if (first) fields[change.PropertyName] = edit.ReplaySource.Project();
            return ((ReplayProjection)fields[change.PropertyName]!)(remove, add, insertionSize);
        }
        fields[change.PropertyName] = null;
        var items = Items(place);
        if (insertionSize is int size && items.Count != size) return false;
        for (int i = remove.Count - 1; i >= 0; i--)
        {
            var entry = remove[i];
            int at = entry.Index ?? items.FindIndex(x => ReferenceEquals(x, entry.Value));
            if ((uint)at >= (uint)items.Count || !ReferenceEquals(items[at], entry.Value)) return false;
            items.RemoveAt(at);
        }
        if (!Transfer(place, remove.Select(e => e.Value), add.Select(e => e.Value), items)) return false;
        foreach (var entry in add)
        {
            int at = entry.Index ?? items.Count;
            if ((uint)at > (uint)items.Count) return false;
            items.Insert(at, entry.Value);
        }
        return place.ValidMembers(items, Projected);
    }
}
