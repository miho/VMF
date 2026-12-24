namespace Mihosoft.Vmf.Runtime;

// Each typed collection supplies its own comparer and capacity. A projection only lives for one check.
internal delegate bool ReplayProjection(IReadOnlyList<ModelCollectionEntry> remove, IReadOnlyList<ModelCollectionEntry> add,
    int? insertionSize);
internal interface IReplaySource
{
    ReciprocalEndpoint? OppositeSource => null;
    ReplayProjection Project();
}

/// <summary>Dry run the affected slots in replay order, including earlier detachments in the same step.</summary>
internal sealed class ReplayPlan
{
    private readonly Dictionary<object, Dictionary<string, object?>> slots = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<IContainment, List<object?>> members = new(ReferenceEqualityComparer.Instance);
    private readonly Dictionary<object, IContainment?> parents = new(ReferenceEqualityComparer.Instance);

    internal static bool Accepts(ModelChange change, bool undo) =>
        change.Parts is null && !change.IsContainment && change.Kind != ModelChangeKind.Property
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
        if (change.Parts is { } parts)
        {
            for (int i = 0; i < parts.Count; i++)
                if (!Accept(parts[undo ? parts.Count - i - 1 : i], undo, parts)) return false;
            return true;
        }
        var fields = Fields(change.Source);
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
            if (group is not null && change is ReciprocalReferenceChange scalar
                && !Opposites(scalar.Endpoint, null, [before], [after])) return false;
            fields[change.PropertyName] = after;
            var parent = Parent(change.Source);
            return parent is not IKeyedContainment { HasKey: true } || parent.ValidMembers(Items(parent), Projected);
        }

        if (change is not ModelCollectionChange edit) return true;
        var remove = undo ? edit.Added : edit.Removed;
        var add = undo ? edit.Removed : edit.Added;
        // A pure insertion has no existing element to match. Check its position in the projected list.
        int? insertionSize = remove.Count == 0 ? edit.CountBefore - edit.RemovedCount : null;
        var endpoint = edit.ReplaySource?.OppositeSource;
        if (place is null && endpoint is null)
        {
            if (group is null || edit.ReplaySource is null) return true;
            if (first) fields[change.PropertyName] = edit.ReplaySource.Project();
            return ((ReplayProjection)fields[change.PropertyName]!)(remove, add, insertionSize);
        }
        var items = endpoint is null ? Items(place!) : Links(endpoint);
        if (place is not null) fields[change.PropertyName] = null;
        if (insertionSize is int size && items.Count != size) return false;
        for (int i = remove.Count - 1; i >= 0; i--)
        {
            var entry = remove[i];
            int at = entry.Index ?? items.FindIndex(x => ReferenceEquals(x, entry.Value));
            if ((uint)at >= (uint)items.Count || !ReferenceEquals(items[at], entry.Value)) return false;
            items.RemoveAt(at);
        }
        if (place is not null && !Transfer(place, remove.Select(e => e.Value), add.Select(e => e.Value), items)) return false;
        foreach (var entry in add)
        {
            int at = entry.Index ?? items.Count;
            if ((uint)at > (uint)items.Count) return false;
            items.Insert(at, entry.Value);
        }
        if (place is not null) return place.ValidMembers(items, Projected);
        if (endpoint!.IsUnique && items.Distinct(ReferenceEqualityComparer.Instance).Count() != items.Count) return false;
        return Opposites(endpoint, items, remove.Select(e => e.Value), add.Select(e => e.Value));
    }

    private Dictionary<string, object?> Fields(object owner)
    {
        if (!slots.TryGetValue(owner, out var fields)) slots.Add(owner, fields = []);
        return fields;
    }

    private List<object?> Links(ReciprocalEndpoint endpoint)
    {
        var fields = Fields(endpoint.Owner);
        if (!fields.TryGetValue(endpoint.Name, out var links)) fields.Add(endpoint.Name, links = endpoint.Values.ToList());
        return (List<object?>)links!;
    }

    // Only primary writes replay. Mirror their inverse effects in the same
    // projection so a later write can safely depend on a cleared or added link.
    private bool Opposites(ReciprocalEndpoint source, List<object?>? items, IEnumerable<object?> removed, IEnumerable<object?> added)
    {
        var deltas = ReciprocalEndpoint.CollectionDeltas(removed, added);
        foreach (var (target, delta) in deltas)
        {
            if (delta == 0) continue;
            var destination = source.Opposite(target);
            if (destination == source) continue;
            var owner = source.Owner;
            bool retained = delta < 0 && items?.Contains(target, ReferenceEqualityComparer.Instance) == true;
            if (!destination.IsCollection)
            {
                var current = Projected(target, destination.Name, destination.Value);
                if (delta < 0 && !ReferenceEquals(current, owner)
                    || delta > 0 && current is not null && !ReferenceEquals(current, owner)) return false;
                Fields(target)[destination.Name] = delta > 0 || retained ? owner : null;
                continue;
            }
            var links = Links(destination);
            if (source.IsUnique || destination.IsUnique)
            {
                if (retained) continue;
                if (delta < 0)
                {
                    if (links.RemoveAll(item => ReferenceEquals(item, owner)) == 0) return false;
                }
                else if (!links.Contains(owner, ReferenceEqualityComparer.Instance)) links.Add(owner);
            }
            else
            {
                for (int i = delta; i < 0; i++)
                {
                    int index = links.FindIndex(value => ReferenceEquals(value, owner));
                    if (index < 0) return false;
                    links.RemoveAt(index);
                }
                for (int i = 0; i < delta; i++) links.Add(owner);
            }
        }
        return true;
    }
}
