namespace Mihosoft.Vmf.Runtime;

/// <summary>Outcome of a checked move through the live undo history.</summary>
public enum UndoResult { Applied, Empty, Stale }

/// <summary>Opt-in undo/redo for one mutable root. Manual recordings keep their own lifecycle.</summary>
public sealed class UndoHistory : IDisposable
{
    private ModelChanges? stream;
    private readonly LinkedList<ModelTransaction> done = new();
    private readonly Stack<ModelTransaction> undone = new();
    private readonly List<ModelChange> pending = [];
    private bool moving;
    private readonly int limit;
    private long generation;

    private UndoHistory(ModelChanges stream, int maxSteps)
    {
        this.stream = stream;
        limit = maxSteps;
        stream.Attach(this);
    }

    /// <summary>Open one stack per mutable root. Dispose it before opening a new one.</summary>
    public static UndoHistory Open(object root, int maxSteps = int.MaxValue)
    {
        AtomicEdits.RequireIdle();
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(maxSteps);
        return new(ModelChanges.Mutable(root), maxSteps);
    }

    public bool CanUndo => !moving && pending.Count == 0 && done.Last?.Value.CanUndo == true;
    public bool CanRedo => !moving && pending.Count == 0 && undone.TryPeek(out var step) && step.CanRedo;

    public void Dispose()
    {
        Clear();
        stream?.Detach(this);
        stream = null;
    }

    public void Clear()
    {
        AtomicEdits.RequireIdle();
        if (moving) throw new InvalidOperationException("Cannot clear history during replay.");
        Discard();
    }

    private void Discard()
    {
        generation++;
        pending.Clear();
        done.Clear();
        undone.Clear();
        touched?.Remove(this);
    }

    // One synchronous mutation can span several deliveries, including a transfer between two parents.
    [ThreadStatic] private static int depth;
    [ThreadStatic] private static HashSet<UndoHistory>? touched;

    internal static Operation BeginOperation(bool delivery = false) => new(delivery);

    internal readonly struct Operation : IDisposable
    {
        private readonly bool previous;
        internal Operation(bool delivery)
        {
            depth++;
            previous = ModelChange.InReplay;
            if (delivery) ModelChange.InReplay = false;
        }

        public void Dispose()
        {
            ModelChange.InReplay = previous;
            if (--depth != 0 || touched is not { Count: > 0 }) return;
            foreach (var history in touched) history.Finish();
            touched.Clear();
        }
    }

    internal void Capture(ModelChange change)
    {
        if (moving) return;
        var recorded = ModelChanges.Primary(change, this, generation);
        if (recorded is null) return;
        ModelChanges.InsertOrdered(pending, recorded, 0);
        if (depth == 0) Finish();
        else (touched ??= []).Add(this);
    }

    internal void Finish()
    {
        if (stream is null || pending.Count == 0 || stream.IsEditing || depth != 0) return;
        done.AddLast(new ModelTransaction(pending));
        pending.Clear();
        if (done.Count > limit) done.RemoveFirst();
        undone.Clear();
    }

    public UndoResult Undo() => Move(true);
    public UndoResult Redo() => Move(false);

    private UndoResult Move(bool undo)
    {
        AtomicEdits.RequireIdle();
        if (stream is null) return UndoResult.Empty;
        if (moving || stream.IsEditing || depth != 0)
            throw new InvalidOperationException("Cannot replay during an edit or delivery.");
        var step = undo ? done.Last?.Value : undone.Count == 0 ? null : undone.Peek();
        if (step is null) return UndoResult.Empty;
        if (!(undo ? step.CanUndo : step.CanRedo)) return UndoResult.Stale;
        stream.Edit(() =>
        {
            moving = true;
            try
            {
                using var operation = BeginOperation();
                if (!(undo ? step.Undo() : step.Redo()))
                    throw new InvalidOperationException("An observer invalidated the remaining changes.");
                if (undo)
                {
                    done.RemoveLast();
                    undone.Push(step);
                }
                else done.AddLast(undone.Pop());
            }
            catch (Exception failure)
            {
                Discard();
                throw new InvalidOperationException("Replay interrupted. Some writes may have been applied. History cleared.", failure);
            }
            finally { moving = false; }
        });
        return UndoResult.Applied;
    }
}

public sealed partial class ModelChanges
{
    private UndoHistory? undoHistory;
    private List<ChangeRecorder>? recorders;
    private bool Tracking => undoHistory is not null || recorders is not null;

    internal static ModelChanges Mutable(object root)
    {
        ArgumentNullException.ThrowIfNull(root);
        if (root is not IModelLinkAccess || root is IReadOnlyModelView)
            throw new ArgumentException("Expected a mutable model root.", nameof(root));
        return For(root);
    }

    internal void Attach(UndoHistory history)
    {
        if (undoHistory is not null) throw new InvalidOperationException("An undo history is already open for this root.");
        undoHistory = history;
        recursive.Refresh();
    }

    internal void Detach(UndoHistory history)
    {
        if (undoHistory != history) return;
        undoHistory = null;
        recursive.Refresh();
    }

    internal void Attach(ChangeRecorder recorder)
    {
        (recorders ??= []).Add(recorder);
        recursive.Refresh();
    }

    internal void Detach(ChangeRecorder recorder)
    {
        if (recorders is null || !recorders.Remove(recorder)) return;
        if (recorders.Count == 0) recorders = null;
        recursive.Refresh();
    }

    private void CaptureSessions(ModelChange change)
    {
        if (change.IsInverse) return;
        undoHistory?.Capture(change);
        if (recorders is not null) foreach (var recorder in recorders) recorder.Append(change);
    }

    // The opposite end may already have recorded the indexed removal in this generation.
    internal static ModelChange? Primary(ModelChange change, object session, long generation)
    {
        if (change is ModelCollectionChange { ReciprocalRemoval: { } removal } edit)
            removal.Record(session, generation, edit);
        var recorded = change is ReciprocalReferenceChange reference ? reference.ForHistory(session, generation) : change;
        recorded?.CopyDeliveryStamp(change);
        return recorded;
    }

    internal static void InsertOrdered(List<ModelChange> entries, ModelChange change, int start)
    {
        int at = entries.Count;
        long stamp = change.EnsureDeliveryStamp();
        while (at > start && entries[at - 1].EnsureDeliveryStamp() > stamp) at--;
        if (AtomicEdits.PublishingGroup is { } group)
        {
            if (at > start && ReferenceEquals(entries[at - 1].Group, group))
            {
                entries[at - 1].Parts!.Add(change);
                return;
            }
            change = change.BeginGroup(group);
        }
        entries.Insert(at, change);
    }
}
