namespace Mihosoft.Vmf.Runtime;

/// <summary>Recursive live changes observed during one explicit edit.</summary>
/// <remarks>Membership and order are fixed. Sources and model-valued payloads retain live identity.</remarks>
public sealed class ModelEditBatch
{
    internal ModelEditBatch(List<ModelChange> changes, Exception? failure)
    {
        Changes = changes.AsReadOnly();
        Failure = failure;
    }

    /// <summary>Changes in order of first modeled delivery.</summary>
    public IReadOnlyList<ModelChange> Changes { get; }

    /// <summary>The exception escaping the edit body, if any, before completion callbacks ran.</summary>
    public Exception? Failure { get; }
}

/// <summary>Explicit synchronous edits on generated mutable models.</summary>
public static class ModelEdits
{
    /// <summary>Runs a synchronous edit on one root. See <see cref="ModelChanges.AfterEdit"/>.</summary>
    public static void Edit(this IModelLinkAccess root, Action action)
    {
        ArgumentNullException.ThrowIfNull(root);
        ModelChanges.For(root).Edit(action);
    }

    /// <summary>Run a synchronous atomic edit. See <see cref="ModelChanges.AtomicEdit"/>.</summary>
    public static void AtomicEdit(this IModelLinkAccess root, Action action)
    {
        ArgumentNullException.ThrowIfNull(root);
        ModelChanges.For(root).AtomicEdit(action);
    }
}

public sealed partial class ModelChanges
{
    private ModelListeners<ModelEditBatch>? completions;
    private IDisposable? editObservation;
    private List<ModelChange>? currentEdit;
    private bool editing;

    /// <summary>True inside an explicit edit on this root, including immediate callbacks.
    /// Already false when completion subscribers run.</summary>
    public bool IsEditing => editing;

    /// <summary>
    /// Group synchronous writes on a generated root. A body failure silently restores
    /// fields, lists, managed maps, sets, containment and reciprocal references.
    /// All reciprocal endpoints must belong to this root. Nested calls
    /// on the same root join the outer atomic body. Listeners run after commit.
    /// </summary>
    public void AtomicEdit(Action action)
    {
        RequireSynchronous(action);
        EditScope(() => AtomicEdits.Run(local.Owner, action));
    }

    /// <summary>
    /// Observes nonempty outer <see cref="Edit"/> scopes on this root. Subscriptions must be present
    /// at entry and completion. Unscoped writes do not produce batches.
    /// </summary>
    public IDisposable AfterEdit(Action<ModelEditBatch> listener)
    {
        AtomicEdits.RequireIdle();
        ArgumentNullException.ThrowIfNull(listener);
        completions ??= new();
        editObservation ??= AddRecursiveListener(CaptureEdit);
        return new EditSubscription(this, completions.Add(listener, order: NextObservationOrder()));
    }

    private void CaptureEdit(ModelChange change) => currentEdit?.Add(change);

    private sealed class EditSubscription(ModelChanges stream, IDisposable subscription) : IDisposable
    {
        public void Dispose()
        {
            AtomicEdits.RequireIdle();
            subscription.Dispose();
            if (stream.completions is not { Snapshot.Length: 0 }) return;
            stream.editObservation?.Dispose();
            stream.editObservation = null;
            stream.completions = null;
        }
    }

    /// <summary>
    /// Runs a synchronous edit on one writer. Nested edits on this root share the outer scope.
    /// Does not manage recording, validate the graph or undo applied writes. A failed edit delivers
    /// its partial changes and rethrows. Later failures are available via <see cref="GetSuppressedObserverExceptions"/>.
    /// </summary>
    public void Edit(Action action)
    {
        RequireSynchronous(action);
        EditScope(action);
    }

    private static void RequireSynchronous<T>(T action) where T : Delegate
    {
        ArgumentNullException.ThrowIfNull(action);
        foreach (var callback in Delegate.EnumerateInvocationList(action))
            if (callback.Method.IsDefined(typeof(System.Runtime.CompilerServices.AsyncStateMachineAttribute), false))
                throw new ArgumentException("Model edits must be synchronous.", nameof(action));
    }

    private void EditScope(Action action)
    {
        if (editing)
        {
            action();
            return;
        }

        editing = true;
        if (completions is null)
        {
            // Even a subscription added by the action must wait for the next outer scope.
            try { action(); }
            finally { editing = false; undoHistory?.Finish(); }
            return;
        }

        long atEntry = NextObservationOrder();
        Exception? failure = null;
        var changes = currentEdit = new();
        try
        {
            action();
        }
        catch (Exception error)
        {
            failure = error;
        }
        finally
        {
            currentEdit = null;
            editing = false;
            undoHistory?.Finish();
        }

        if (changes.Count != 0 && completions is not null)
        {
            // A nearer listener may have delivered its own edit here before the triggering event (E8/E9).
            changes.Sort(static (a, b) => a.EnsureDeliveryStamp().CompareTo(b.EnsureDeliveryStamp()));
            var batch = new ModelEditBatch(changes, failure);
            foreach (var completion in completions.Snapshot)
            {
                if (completion.Order > atEntry) break;
                try { completion.Callback(batch); }
                catch (Exception error) { failure = ModelObserverFailures.Add(failure, error); }
            }
        }
        ModelObserverFailures.Rethrow(failure);
    }
}
