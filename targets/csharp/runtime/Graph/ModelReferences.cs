using System.Collections;
using static Mihosoft.Vmf.Runtime.ModelReflectionRegistry;

namespace Mihosoft.Vmf.Runtime;

/// <summary>One occurrence at lookup time. The owner and its bound property remain live.</summary>
public sealed class ModelReferenceUsage
{
    internal ModelReferenceUsage(ModelBinding owner, PropertySchema field, int? position)
    {
        Owner = owner.Input;
        Property = new(owner, field);
        Position = position;
    }

    public object Owner { get; }
    public ModelProperty Property { get; }

    /// <summary>Zero-based slot for a list or ordered set. Null for scalars and unordered sets.</summary>
    public int? Position { get; }
}

public sealed partial class ModelReflectionRegistry
{
    /// <summary>
    /// Scans non-owning references in containment order without subscribing. Each occurrence of
    /// the target is returned, even if the target is outside the root. Mutable and read-only views
    /// share identity. The supplied root determines the result view.
    /// </summary>
    public IReadOnlyList<ModelReferenceUsage> FindUsages(object root, object target)
    {
        object identity = Bind(target).Identity;
        var result = new List<ModelReferenceUsage>();
        var seen = new HashSet<object>(ReferenceEqualityComparer.Instance);
        foreach (var view in Traverse(root, ModelTraversalStrategy.ContainmentTree))
        {
            var owner = Bind(view);
            if (!seen.Add(owner.Identity)) continue;
            foreach (var edge in References(owner))
            {
                if (ReferenceEquals(edge.Target, identity)) result.Add(new(owner, edge.Field, edge.Position));
            }
        }
        return result.AsReadOnly();
    }

    /// <summary>Opens a disposable index for repeated lookups within the supplied containment tree.</summary>
    public ModelReferenceIndex IndexReferences(object root) => new(Bind(root), Bind);

    internal static IEnumerable<(object Target, PropertySchema Field, int? Position)> References(ModelBinding owner)
    {
        foreach (var field in owner.Schema.Fields)
        {
            if (field.Snapshot is not { IsReference: true } property || field.Read(owner) is not { } value) continue;
            if (!property.IsCollection)
            {
                yield return (owner.Registry.Bind(value).Identity, field, null);
                continue;
            }
            int position = 0;
            foreach (object? member in (IEnumerable)value)
            {
                if (member is not null)
                {
                    yield return (owner.Registry.Bind(member).Identity, field, property.IsUnorderedSet ? null : position);
                }
                position++;
            }
        }
    }
}

/// <summary>
/// Single-writer index. Query after the mutator returns or at edit completion.
/// Live listeners may run before the index has received the change.
/// </summary>
public sealed class ModelReferenceIndex : IDisposable
{
    private readonly Func<object, ModelBinding> bind;
    private object? root;
    private IDisposable? subscription;
    private Table? table;

    internal ModelReferenceIndex(ModelBinding model, Func<object, ModelBinding> bind)
    {
        this.bind = bind;
        root = model.Input;
        var initial = new Table(model, bind);
        // A read-only change stream observes only the wrapped object. Use
        // the underlying stream for invalidation and read through root.
        if (!model.Schema.Snapshot.IsImmutable)
        {
            var changes = ModelChanges.For(model.Identity);
            subscription = changes.AddRecursiveListener(Changed);
            if (initial.CoveredBy(changes)) table = initial;
        }
        else table = initial;
    }

    private void Changed(ModelChange change)
    {
        if (table is null) return;
        if (change.IsContainment)
        {
            // Both membership and traversal order may change. Drop detached
            // owners now and coalesce all structural changes until lookup.
            table = null;
        }
        else if (change.IsModelReference)
        {
            table.Invalidate(change.Source);
        }
    }

    /// <summary>Returns a snapshot of occurrences in the same order as a fresh scan.</summary>
    public IReadOnlyList<ModelReferenceUsage> FindUsages(object target)
    {
        ObjectDisposedException.ThrowIf(root is null, this);
        // The cache describes committed values. A rollback sends no invalidation.
        if (AtomicEdits.Active) return bind(root).Registry.FindUsages(root, target);
        object identity = bind(target).Identity;
        var current = table;
        if (current is null)
        {
            var model = bind(root);
            current = new Table(model, bind);
            // An insertion listener can read the index, then edit a new child before
            // recursive observation reaches it. Only cache a fully observed tree.
            if (current.CoveredBy(ModelChanges.For(model.Identity))) table = current;
        }
        try
        {
            current.Refresh();
        }
        catch
        {
            table = null;
            throw;
        }
        if (!current.Incoming.TryGetValue(identity, out var matches)) return Array.Empty<ModelReferenceUsage>();
        var result = new List<ModelReferenceUsage>();
        foreach (var uses in matches.Values) result.AddRange(uses);
        return result.AsReadOnly();
    }

    /// <summary>Releases the subscription and all model identities. Safe to call twice.</summary>
    public void Dispose()
    {
        if (subscription is not null) AtomicEdits.RequireIdle();
        root = null;
        table = null;
        subscription?.Dispose();
        subscription = null;
    }

    private sealed class Owner(ModelBinding model, int order)
    {
        internal ModelBinding Model { get; } = model;
        internal int Order { get; } = order;
        internal List<object> Targets { get; } = new();
    }

    private sealed class Table
    {
        private readonly Dictionary<object, Owner> owners = new(ReferenceEqualityComparer.Instance);
        private readonly HashSet<Owner> pending = new();
        internal readonly Dictionary<object, SortedDictionary<int, List<ModelReferenceUsage>>> Incoming =
            new(ReferenceEqualityComparer.Instance);

        internal Table(ModelBinding root, Func<object, ModelBinding> bind)
        {
            foreach (var view in root.Registry.Traverse(root.Input, ModelTraversalStrategy.ContainmentTree))
            {
                var model = bind(view);
                var owner = new Owner(model, owners.Count);
                if (owners.TryAdd(model.Identity, owner)) Read(owner);
            }
        }

        internal bool CoveredBy(ModelChanges changes)
        {
            foreach (var owner in owners.Values)
            {
                if (!owner.Model.Schema.Snapshot.IsImmutable && !changes.ObservesRecursively(owner.Model.Identity))
                    return false;
            }
            return true;
        }

        private void Read(Owner owner)
        {
            foreach (var edge in References(owner.Model))
            {
                if (!Incoming.TryGetValue(edge.Target, out var uses)) Incoming.Add(edge.Target, uses = new());
                if (!uses.TryGetValue(owner.Order, out var occurrences))
                {
                    owner.Targets.Add(edge.Target);
                    uses.Add(owner.Order, occurrences = new());
                }
                occurrences.Add(new(owner.Model, edge.Field, edge.Position));
            }
        }

        internal void Invalidate(object identity)
        {
            if (!owners.TryGetValue(identity, out var owner) || !pending.Add(owner)) return;
            foreach (var target in owner.Targets)
            {
                var uses = Incoming[target];
                uses.Remove(owner.Order);
                if (uses.Count == 0) Incoming.Remove(target);
            }
            owner.Targets.Clear();
        }

        internal void Refresh()
        {
            // Read final values, independent of the delivery order of nested callbacks.
            if (pending.Count == 0) return;
            foreach (var owner in pending) Read(owner);
            pending.Clear();
        }
    }
}
