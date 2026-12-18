using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Sync;

/// <summary>Single-writer V1 exchange with one outstanding proposal and one cached reply.</summary>
/// <remarks>Serialize access on the caller's side. All callbacks must complete synchronously.</remarks>
public sealed class JournalSession<T> where T : class
{
    // Keep sequence numbers exact in every target, including JavaScript.
    private const long MaxSequence = 9_007_199_254_740_991L;
    private readonly SnapshotRegistry registry;
    private readonly JournalBinding binding;
    private readonly string history;
    private readonly string root;
    private T model;
    private Proposal? pending;
    private (string Request, string Reply)? last;
    private bool busy;

    private sealed record Proposal(string Document, T State, long Sequence);

    /// <summary>Start with a local committed model and its journal position.</summary>
    public JournalSession(SnapshotRegistry registry, JournalBinding binding, string checkpoint, T state, long sequence = 0)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(checkpoint);
        this.registry = registry;
        this.binding = binding;
        history = checkpoint;
        Sequence = Position(sequence);
        model = JournalReplayer.CopyCheckpoint(state, binding, registry);
        root = binding.Id(model);
    }

    /// <summary>Bootstrap with a locally chosen binding, history and root ID.</summary>
    public static JournalSession<T> FromCheckpoint(SnapshotRegistry registry, JournalBinding binding,
        string checkpoint, string root, JournalCheckpoint<T> value)
    {
        Validate(binding, checkpoint, root, value);
        return new JournalSession<T>(registry, binding, checkpoint, value.State, value.Sequence);
    }

    private static void Validate(JournalBinding binding, string history, string root, JournalCheckpoint<T> value)
    {
        ArgumentNullException.ThrowIfNull(value);
        if (value.Model != binding.Model || value.Version != binding.Version ||
            value.Checkpoint != history || value.Root != root)
            throw new JournalConflictException("Checkpoint belongs to another journal or root.");
        Position(value.Sequence);
        if (value.State is null || binding.Id(value.State) != root)
            throw new ArgumentException("Invalid checkpoint root.", nameof(value));
    }

    private static long Position(long sequence) => sequence is >= 0 and <= MaxSequence
        ? sequence : throw new ArgumentOutOfRangeException(nameof(sequence));

    public long Sequence { get; private set; }

    /// <summary>Resend the exact document after an ambiguous failure.</summary>
    public string? Pending => pending?.Document;

    public T Snapshot() => JournalReplayer.CopyCheckpoint(model, binding, registry);

    /// <summary>Export only committed state, even while a proposal is outstanding.</summary>
    public JournalCheckpoint<T> Checkpoint() => Detached(model, Sequence);

    private JournalCheckpoint<T> Detached(T state, long at) =>
        new(binding.Model, binding.Version, root, history, at, JournalReplayer.CopyCheckpoint(state, binding, registry));

    /// <summary>Atomically catch up. An identical checkpoint preserves the retry window and returns false.</summary>
    public bool Recover(JournalCheckpoint<T> value)
    {
        Begin();
        try
        {
            Validate(binding, history, root, value);
            if (value.Sequence < Sequence || value.State.GetType() != model.GetType())
                throw new JournalConflictException("Incompatible or older checkpoint.");
            if (value.Sequence == Sequence)
            {
                if (!JournalReplayer.SameState(model, value.State, binding, registry))
                    throw new JournalConflictException("Divergent state at the same sequence.");
                return false;
            }
            var next = JournalReplayer.CopyCheckpoint(value.State, binding, registry);
            Publish(next, value.Sequence);
            return true;
        }
        finally { busy = false; }
    }

    /// <summary>Stage a nonempty edit. Only a verified reply advances the committed position.</summary>
    public string Prepare(Action<T> edit)
    {
        Begin();
        try
        {
            var proposal = Record(model, Sequence, edit);
            if (proposal.Sequence == Sequence) throw new ArgumentException("Empty proposal.", nameof(edit));
            pending = proposal;
            return proposal.Document;
        }
        finally { busy = false; }
    }

    /// <summary>Replay a proposal, optionally record a response and persist before publishing either edit.</summary>
    /// <param name="request">The exact V1 JSON document to accept or retry.</param>
    /// <param name="respond">Synchronous edit on a private copy.</param>
    /// <param name="persist">Save the detached result and reply. Return true on success, false or throw to abort.</param>
    public string Receive(string request, Action<T>? respond = null,
        Func<JournalCheckpoint<T>, string, bool>? persist = null)
    {
        Begin();
        try
        {
            if (last is { } cached && request == cached.Request) return cached.Reply;
            var input = Replay(model, Sequence, request);
            if (input.Sequence == Sequence) throw new ArgumentException("Empty proposal.", nameof(request));
            var next = Record(input.State, input.Sequence, respond ?? NoEdit);
            if (persist is not null && !persist(Detached(next.State, next.Sequence), next.Document))
                throw new InvalidOperationException("Checkpoint persistence failed.");
            Publish(next.State, next.Sequence, (request, next.Document));
            return next.Document;
        }
        finally { busy = false; }

        static void NoEdit(T _) { }
    }

    /// <summary>A failed confirmation leaves the original proposal available for retry.</summary>
    public void Confirm(string reply)
    {
        Begin(confirming: true);
        try
        {
            var next = Replay(pending!.State, pending.Sequence, reply);
            Publish(next.State, next.Sequence);
            pending = null;
        }
        finally { busy = false; }
    }

    /// <summary>Discard a proposal after a definite refusal.</summary>
    public void Reject()
    {
        if (busy || pending is null) throw new InvalidOperationException("No rejectable proposal.");
        pending = null;
    }

    private void Begin(bool confirming = false)
    {
        if (busy || pending is not null && !confirming) throw new InvalidOperationException("Journal exchange in progress.");
        if (confirming && pending is null) throw new InvalidOperationException("No outstanding proposal.");
        busy = true;
    }

    private void Publish(T next, long at, (string Request, string Reply)? retry = null)
    {
        model = next;
        Sequence = at;
        last = retry;
    }

    private Proposal Record(T state, long at, Action<T> edit)
    {
        var working = JournalReplayer.CopyCheckpoint(state, binding, registry);
        var journal = JournalRecorder<T>.RecordFrame(working, registry, binding, history, at, edit);
        // Keep the replay of the actual document, isolated from the editor and its listeners.
        var result = Replay(state, at, JournalJson.Write(journal));
        if (result.Sequence != at + journal.Transactions.Count ||
            !JournalReplayer.SameState(working, result.State, binding, registry))
            throw new InvalidOperationException("Encoded journal differs from recorded edit.");
        return result;
    }

    private Proposal Replay(T state, long at, string document)
    {
        var journal = JournalJson.Read(document);
        if (journal.BaseSequence != at || journal.Root != root || journal.Checkpoint != history ||
            journal.Model != binding.Model || journal.ModelVersion != binding.Version)
            throw new JournalConflictException("Journal does not match the current checkpoint.");
        long end = Position(at + journal.Transactions.Count);
        return new Proposal(document, JournalReplayer.Replay(state, binding, history, journal, registry), end);
    }
}
