namespace Mihosoft.Vmf.Runtime;

/// <summary>One synchronous writer. As in Java, replay only raw stores and internal
/// publications in order. The body and inverse maintenance run once. Model listeners
/// and direct collection/property callbacks see the completed graph.</summary>
internal sealed class AtomicEdits(object root)
{
    [ThreadStatic] private static AtomicEdits? current;
    private readonly List<Action> restore = [];
    private readonly HashSet<object> snapshots = new(ReferenceEqualityComparer.Instance);
    private readonly List<Action> commit = [];
    private readonly List<Action> observers = [];
    private bool committed;
    private bool delivering;
    private object Root => root;

    internal static bool Active => current != null;
    internal static bool Recording => current is { committed: false };

    internal static void RequireIdle()
    {
        if (Active) throw new InvalidOperationException("Cannot change a recording session during an atomic edit.");
    }

    internal static void CheckWrite(object? owner)
    {
        if (current is null) return;
        if (current.committed) throw new InvalidOperationException("Cannot write during atomic delivery.");
        if (owner is not IModelLinkAccess { VmfSupportsAtomicEdit: true })
            throw new NotSupportedException("Unsupported model declaration in atomic edit.");
    }

    internal static void RequireEndpoints(params object?[] ends)
    {
        if (current is null) return;
        foreach (var endpoint in ends)
        {
            if (endpoint is null) continue;
            CheckWrite(endpoint);
            object? node = endpoint;
            while (node is not null && !ReferenceEquals(node, current.Root))
                node = (node as IModelLinkAccess)?.VmfContainmentLink?.Owner;
            if (node is null)
                throw new ArgumentException("All reciprocal endpoints must be contained in the atomic root.");
        }
    }

    internal static void Snapshot(object collection, Func<Action> capture)
    {
        if (current!.snapshots.Add(collection)) current.restore.Add(capture());
    }

    internal static void Store(Action undo, Action install)
    {
        current!.restore.Add(undo);
        current.commit.Add(install);
    }

    internal static void Signal(Action publish) => current!.commit.Add(publish);

    internal static bool DeferObserver<T>(Action<T> callback, T value)
    {
        if (current is not { delivering: false } scope) return false;
        scope.observers.Add(() => callback(value));
        return true;
    }

    // Elements are the original instances. Never call user setters, comparisons
    // or an observable collection to restore a failed edit.
    internal static void Range<T>(List<T> items, int index, T[] removed, T[] added, int[]? positions = null)
    {
        Store(() => Replace(added.Length, removed), () => Replace(removed.Length, added));
        void Replace(int count, T[] values)
        {
            if (positions is null)
            {
                if (count != 0) items.RemoveRange(index, count);
                if (values.Length != 0) items.InsertRange(index, values);
            }
            else if (count == values.Length)
            {
                for (int i = 0; i < count; i++) items[positions[i]] = values[i];
            }
            else ModelListSlots.Edit(items, positions, values);
        }
    }

    internal static void Run(object root, Action action)
    {
        foreach (var callback in Delegate.EnumerateInvocationList(action))
            if (callback.Method.IsDefined(typeof(System.Runtime.CompilerServices.AsyncStateMachineAttribute), false))
                throw new ArgumentException("Atomic edits must be synchronous.", nameof(action));
        if (current is { } outer)
        {
            if (!ReferenceEquals(outer.Root, root) || outer.committed)
                throw new InvalidOperationException("Cannot start a different atomic edit during an atomic edit.");
            action();
            return;
        }
        if (root is not IModelLinkAccess { VmfSupportsAtomicEdit: true } || root is IReadOnlyModelView)
            throw new NotSupportedException("Regenerate the model or use a supported atomic root.");
        var scope = current = new AtomicEdits(root);
        try
        {
            try { action(); }
            finally
            {
                for (int i = scope.restore.Count - 1; i >= 0; i--) scope.restore[i]();
            }
            scope.committed = true;
            Exception? failure = Dispatch(scope.commit, null);
            scope.delivering = true;
            ModelObserverFailures.Rethrow(Dispatch(scope.observers, failure));
        }
        finally { current = null; }
    }

    private static Exception? Dispatch(List<Action> actions, Exception? failure)
    {
        foreach (var callback in actions)
        {
            try { callback(); }
            catch (Exception error) { failure = ModelObserverFailures.Add(failure, error); }
        }
        return failure;
    }
}
