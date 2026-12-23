namespace Mihosoft.Vmf.Runtime;

/// <summary>Explicit native recording for custom tools. Published transactions survive disposal.</summary>
public sealed class ChangeRecorder : IDisposable
{
    private ModelChanges? stream;
    private readonly List<ModelChange> changes = [];
    private readonly List<ModelTransaction> transactions = [];
    private int start;
    private long generation;

    private ChangeRecorder(ModelChanges stream)
    {
        AtomicEdits.RequireIdle();
        this.stream = stream;
        Changes = changes.AsReadOnly();
        Transactions = transactions.AsReadOnly();
        stream.Attach(this);
    }

    public static ChangeRecorder Open(object root) => new(ModelChanges.Mutable(root));

    /// <summary>Save one transaction, including an empty one for a no-op. A failing action leaves its writes applied.</summary>
    public static ModelTransaction Capture(object root, Action action)
    {
        ArgumentNullException.ThrowIfNull(action);
        using var recorder = Open(root);
        action();
        return recorder.PublishTransaction();
    }

    public IReadOnlyList<ModelChange> Changes { get; }
    public IReadOnlyList<ModelTransaction> Transactions { get; }

    internal void Append(ModelChange change)
    {
        if (ModelChanges.Primary(change, this, generation) is { } primary)
            ModelChanges.InsertOrdered(changes, primary, start);
    }

    /// <summary>Return the pending range. Only nonempty transactions enter the list.</summary>
    public ModelTransaction PublishTransaction()
    {
        AtomicEdits.RequireIdle();
        ObjectDisposedException.ThrowIf(stream is null, this);
        var transaction = new ModelTransaction(changes.Skip(start));
        if (start < changes.Count) transactions.Add(transaction);
        start = changes.Count;
        return transaction;
    }

    public void Clear()
    {
        AtomicEdits.RequireIdle();
        generation++;
        changes.Clear();
        transactions.Clear();
        start = 0;
    }

    public void Dispose()
    {
        AtomicEdits.RequireIdle();
        stream?.Detach(this);
        stream = null;
        Clear();
    }
}
