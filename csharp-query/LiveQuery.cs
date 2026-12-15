using System.Collections;
using System.Globalization;
using System.Runtime.ExceptionServices;
using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Query;

/// <summary>
/// A containment query for a single writer. Ordinary changes are synchronous. Changes grouped by
/// Edit on the selected root become visible together at completion, including on failure.
/// </summary>
public sealed class LiveQuery<T> : IDisposable where T : class
{
    [Flags]
    private enum Dirty { None = 0, Filter = 1, Warning = 2, Both = Filter | Warning }
    private sealed record Row(T Item, int Position, string Path, bool Included, ValidationDiagnostic? Issue);
    private readonly record struct Location(object Model, string Path, bool Attached);

    private ModelQuery<T>? query;
    private IDisposable? immediate, completion;
    private Dictionary<T, int> positions = new(ReferenceEqualityComparer.Instance);
    private List<Row> rows = new();
    private IReadOnlyList<T>? items;
    private IReadOnlyList<ValidationDiagnostic>? issues;
    private readonly List<Subscription> listeners = new();
    private readonly Queue<(QueryDelta<T> Delta, Subscription[] Listeners)> pending = new();
    private bool publishing;

    internal LiveQuery(ModelQuery<T> definition)
    {
        var changes = definition.Immutable ? null : ModelChanges.For(definition.Root);
        if (changes?.IsEditing == true)
            throw new InvalidOperationException("Start observing outside an edit on the selected root.");
        query = definition;
        Reindex(definition, null, null, null);
        if (changes is null) return;
        completion = changes.AfterEdit(batch => Refresh(batch.Changes));
        immediate = changes.AddRecursiveListener(change =>
        {
            if (changes.IsEditing || query is null) return;
            // Later insertion listeners may still edit a child outside the recursive stream.
            if (change.IsContainment && !change.IsInverse)
                changes.WhenObservationReady(() => Refresh([change]));
            else Refresh([change]);
        });
        // A query constructed by an insertion listener missed the triggering notification.
        // Only in that case, recheck its initial snapshot once observation reaches the child.
        bool constructing = true;
        changes.WhenObservationReady(() =>
        {
            if (!constructing) Refresh([], recheck: true);
        });
        constructing = false;
    }

    public int Count { get; private set; }

    /// <summary>A snapshot in containment traversal order. The objects themselves remain live.</summary>
    public IReadOnlyList<T> Items => items ??= Array.AsReadOnly(
        rows.Where(row => row.Included).Select(row => row.Item).ToArray());

    public IReadOnlyList<ValidationDiagnostic> Issues => issues ??= Array.AsReadOnly(
        rows.Select(row => row.Issue).OfType<ValidationDiagnostic>().ToArray());

    public IDisposable OnChanged(Action<QueryDelta<T>> listener)
    {
        ObjectDisposedException.ThrowIf(query is null, this);
        ArgumentNullException.ThrowIfNull(listener);
        var subscription = new Subscription(listeners, listener);
        listeners.Add(subscription);
        return subscription;
    }

    private void Refresh(IReadOnlyList<ModelChange> changes, bool recheck = false)
    {
        if (query is not { } definition) return;
        Dictionary<T, Dirty>? dirty = null;
        HashSet<object>? attachments = recheck ? new(ReferenceEqualityComparer.Instance) { definition.Root } : null;
        foreach (var change in changes)
        {
            if (change.IsContainment && !change.IsInverse)
            {
                TrackAttachments(change, attachments ??= new(ReferenceEqualityComparer.Instance));
            }

            if (change.Source is not T item) continue;
            Dirty flags = Dirty.None;
            if (definition.Filter?.Matches(change) == true) flags |= Dirty.Filter;
            if (definition.Warning?.Condition.Matches(change) == true) flags |= Dirty.Warning;
            if (flags == Dirty.None) continue;
            dirty ??= new(ReferenceEqualityComparer.Instance);
            dirty[item] = dirty.GetValueOrDefault(item) | flags;
        }

        if (attachments is null && dirty is null) return;
        var delta = new Changes();
        try
        {
            if (attachments is not null)
            {
                Reindex(definition, dirty, attachments, delta);
                // A reorder can invalidate traversal order without changing membership.
                items = null;
                issues = null;
            }
            else
            {
                foreach (var (item, flags) in dirty!)
                {
                    if (!positions.TryGetValue(item, out int position)) continue;
                    var old = rows[position];
                    var current = Evaluate(definition, item, position, old.Path, old, flags);
                    rows[position] = current;
                    delta.Compare(old, current);
                }
                Count += delta.Added.Count - delta.Removed.Count;
                if (delta.Added.Count != 0 || delta.Removed.Count != 0) items = null;
                if (delta.IssuesChanged) issues = null;
            }
        }
        catch
        {
            // A throwing user predicate leaves no reliable incremental result.
            Dispose();
            throw;
        }
        if (listeners.Count != 0 && delta.HasChanges) Publish(delta.Snapshot());
    }

    private static void TrackAttachments(ModelChange change, HashSet<object> attachments)
    {
        // A detached subtree may have been edited outside the root's stream before reattachment.
        // A move within one list edit retains the same identities throughout.
        if (change is ModelCollectionChange collection)
        {
            var retained = new HashSet<object?>(collection.Removed.Select(entry => entry.Value),
                ReferenceEqualityComparer.Instance);
            foreach (var entry in collection.Added)
                if (entry.Value is { } child && !retained.Contains(child)) attachments.Add(child);
        }
        else if (change.NewValue is { } child && !ReferenceEquals(child, change.OldValue))
            attachments.Add(child);
    }

    private void Reindex(ModelQuery<T> definition, Dictionary<T, Dirty>? dirty,
        HashSet<object>? attachments, Changes? delta)
    {
        var next = new List<Row>(rows.Count);
        var index = new Dictionary<T, int>(rows.Count, ReferenceEqualityComparer.Instance);
        int count = 0;
        foreach (var location in Traverse(definition, attachments))
        {
            if (location.Model is not T item) continue;
            var old = positions.TryGetValue(item, out int previous) ? rows[previous] : null;
            var flags = old is null || location.Attached ? Dirty.Both : dirty?.GetValueOrDefault(item) ?? Dirty.None;
            var current = Evaluate(definition, item, next.Count, location.Path, old, flags);
            index.Add(item, next.Count);
            next.Add(current);
            if (current.Included) count++;
            delta?.Compare(old, current);
        }
        if (delta is not null)
            foreach (var old in rows)
                if (!index.ContainsKey(old.Item)) delta.Compare(old, null);
        positions = index;
        rows = next;
        Count = count;
    }

    private static Row Evaluate(ModelQuery<T> definition, T item, int position, string path, Row? old, Dirty flags)
    {
        bool included = (flags & Dirty.Filter) != 0 ? definition.Filter?.Test(item) ?? true : old!.Included;
        ValidationDiagnostic? issue = null;
        if (definition.Warning is { } rule)
        {
            bool report = (flags & Dirty.Warning) != 0 ? rule.Condition.Test(item) : old?.Issue is not null;
            if (report)
                issue = old?.Issue is not null && old.Path == path ? old.Issue
                    : ValidationDiagnostic.AtProperty(definition.Reflection, item, path, rule.Property,
                        ValidationSeverity.Warning, rule.Code, rule.Message);
        }
        return new(item, position, path, included, issue);
    }

    // Match ModelValidator's identity, field order and logical JSON Pointer paths.
    private static IEnumerable<Location> Traverse(ModelQuery<T> definition, HashSet<object>? attachments)
    {
        var seen = new HashSet<object>(ReferenceEqualityComparer.Instance);
        var stack = new Stack<Location>();
        var children = new List<Location>();
        stack.Push(new(definition.Root, "", false));
        while (stack.TryPop(out var location))
        {
            if (!seen.Add(location.Model)) continue;
            bool attached = location.Attached || attachments?.Contains(location.Model) == true;
            yield return location with { Attached = attached };
            children.Clear();
            foreach (var field in definition.Reflection.Reflect(location.Model).Properties)
            {
                if (!field.IsContainment || field.Get() is not { } value) continue;
                var path = location.Path + "/" + field.Name.Replace("~", "~0", StringComparison.Ordinal)
                    .Replace("/", "~1", StringComparison.Ordinal);
                if (!field.IsCollection)
                {
                    children.Add(new(value, path, attached));
                    continue;
                }
                int index = 0;
                foreach (object? member in (IEnumerable)value)
                {
                    if (member is not null)
                        children.Add(new(member, path + "/" + index.ToString(CultureInfo.InvariantCulture), attached));
                    index++;
                }
            }
            for (int i = children.Count - 1; i >= 0; i--) stack.Push(children[i]);
        }
    }

    private sealed class Changes
    {
        internal readonly List<Row> Added = new(), Removed = new();
        internal bool IssuesChanged { get; private set; }
        internal bool HasChanges => IssuesChanged || Added.Count != 0 || Removed.Count != 0;

        internal void Compare(Row? old, Row? current)
        {
            if (old?.Included != true && current?.Included == true) Added.Add(current);
            if (old?.Included == true && current?.Included != true) Removed.Add(old);
            // Unchanged findings reuse their diagnostic, even across a predicate reevaluation.
            IssuesChanged |= !ReferenceEquals(old?.Issue, current?.Issue);
        }

        internal QueryDelta<T> Snapshot() => new(Ordered(Added), Ordered(Removed), IssuesChanged);

        private static IReadOnlyList<T> Ordered(List<Row> changes) =>
            Array.AsReadOnly(changes.OrderBy(row => row.Position).Select(row => row.Item).ToArray());
    }

    private void Publish(QueryDelta<T> delta)
    {
        // A callback can synchronously trigger another edit. Deliver deltas in commit order.
        pending.Enqueue((delta, listeners.ToArray()));
        if (publishing) return;
        publishing = true;
        List<Exception>? errors = null;
        try
        {
            while (pending.TryDequeue(out var notification))
                foreach (var listener in notification.Listeners)
                    try { listener.Callback?.Invoke(notification.Delta); }
                    catch (Exception error) { (errors ??= new()).Add(error); }
        }
        finally { publishing = false; }
        if (errors?.Count == 1) ExceptionDispatchInfo.Throw(errors[0]);
        if (errors is not null) throw new AggregateException(errors);
    }

    private sealed class Subscription(List<Subscription> listeners, Action<QueryDelta<T>> callback) : IDisposable
    {
        private List<Subscription>? owner = listeners;
        internal Action<QueryDelta<T>>? Callback { get; private set; } = callback;

        public void Dispose()
        {
            owner?.Remove(this);
            owner = null;
            Callback = null;
        }
    }

    public void Dispose()
    {
        if (query is null) return;
        query = null;
        immediate?.Dispose();
        completion?.Dispose();
        immediate = completion = null;
        while (listeners.Count != 0) listeners[^1].Dispose();
        pending.Clear();
        rows.Clear();
        positions.Clear();
        items = null;
        issues = null;
        Count = 0;
    }
}
