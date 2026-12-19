namespace Mihosoft.Vmf.Runtime;

/// <summary>Navigates the registered checkpoints and journal segments of one model timeline.</summary>
public sealed class JournalHistory<T> where T : class
{
    private readonly JournalBinding binding;
    private readonly SnapshotRegistry registry;
    private readonly object gate = new();
    private readonly SortedList<long, Segment> segments = new();

    public JournalHistory(JournalBinding binding, SnapshotRegistry registry)
    {
        this.binding = binding ?? throw new ArgumentNullException(nameof(binding));
        this.registry = registry ?? throw new ArgumentNullException(nameof(registry));
    }

    /// <summary>
    /// Registers an independent checkpoint at the journal's base sequence.
    /// The caller supplies its verified identifier and segments from the same timeline.
    /// </summary>
    public void AddSegment(string checkpointId, T checkpoint, ChangeJournal journal)
    {
        ArgumentNullException.ThrowIfNull(checkpoint);
        ArgumentNullException.ThrowIfNull(journal);
        lock (gate)
        {
            if (segments.ContainsKey(journal.BaseSequence))
            {
                throw new ArgumentException($"History already has a checkpoint at sequence {journal.BaseSequence}.", nameof(journal));
            }
            if (segments.Count != 0 && segments.Values[0].Journal.Root != journal.Root)
            {
                throw new ArgumentException("History segment has a different model root.", nameof(journal));
            }

            var independent = JournalReplayer.Replay(checkpoint, binding, checkpointId, Prefix(journal, 0), registry);
            segments.Add(journal.BaseSequence, new Segment(independent, journal));
        }
    }

    /// <summary>
    /// Reconstructs a fresh model from the latest checkpoint whose journal covers the sequence.
    /// An empty journal covers its base sequence only. Replay validates the requested prefix.
    /// </summary>
    public T Seek(long sequence)
    {
        lock (gate)
        {
            int first = 0;
            int last = segments.Count;
            while (first < last)
            {
                int midpoint = first + (last - first) / 2;
                if (segments.Keys[midpoint] <= sequence) first = midpoint + 1;
                else last = midpoint;
            }

            for (int index = first - 1; index >= 0; index--)
            {
                var segment = segments.Values[index];
                var journal = segment.Journal;
                long count = sequence - journal.BaseSequence;
                if (count <= journal.Transactions.Count)
                {
                    return JournalReplayer.Replay(segment.Checkpoint, binding, journal.Checkpoint, Prefix(journal, (int)count), registry);
                }
            }
            throw new ArgumentOutOfRangeException(nameof(sequence), sequence, "No history segment covers the sequence.");
        }
    }

    /// <summary>Exports adjacent segments as one journal rooted at the earliest checkpoint.</summary>
    /// <param name="sameObjectIds">IDs guaranteed to denote one logical object throughout this history.</param>
    /// <remarks>Each boundary must agree in sequence and graph state. Only the listed IDs can be
    /// reintroduced after detachment, with the same concrete type. Ordinary replay remains strict.</remarks>
    public ChangeJournal Compose(IEnumerable<string> sameObjectIds)
    {
        ArgumentNullException.ThrowIfNull(sameObjectIds);
        var allowed = sameObjectIds.Select(ChangeJournal.CheckName).ToHashSet(StringComparer.Ordinal);
        lock (gate)
        {
            if (segments.Count == 0) throw new InvalidOperationException("Cannot compose an empty history.");
            var initial = segments.Values[0];
            var first = initial.Journal;
            using var original = new JournalWorkspace(initial.Checkpoint, binding, registry);
            using var combined = original.CopyForReplay(initial.Checkpoint, first.Root, out var root, verifyState: true);
            var frames = new List<JournalFrame>(first.Transactions);
            foreach (var frame in frames)
            {
                combined.Apply(frame);
                combined.VerifyReachable(root);
            }

            foreach (var segment in segments.Values.Skip(1))
            {
                var journal = segment.Journal;
                if (journal.BaseSequence != first.BaseSequence + frames.Count)
                    throw new InvalidOperationException($"Non-adjacent journal at sequence {journal.BaseSequence}.");
                if (!JournalWorkspace.EquivalentGraphs(segment.Checkpoint, root, binding, registry))
                    throw new InvalidOperationException($"Checkpoint differs at sequence {journal.BaseSequence}.");

                using var checkpoint = new JournalWorkspace(segment.Checkpoint, binding, registry);
                using var local = checkpoint.CopyForReplay(segment.Checkpoint, journal.Root, out var localRoot, verifyState: true);
                foreach (var frame in journal.Transactions)
                {
                    frames.Add(combined.ComposeFrame(frame, local, allowed));
                    local.VerifyReachable(localRoot);
                    combined.VerifyReachable(root);
                    if (!JournalWorkspace.EquivalentGraphs(localRoot, root, binding, registry))
                        throw new InvalidOperationException($"Composed replay differs at sequence {frame.Sequence}.");
                }
            }
            return new ChangeJournal(first.Model, first.ModelVersion, first.Root, first.Checkpoint, first.BaseSequence, frames);
        }
    }

    private static ChangeJournal Prefix(ChangeJournal journal, int count) => count == journal.Transactions.Count
        ? journal
        : new ChangeJournal(journal.Model, journal.ModelVersion, journal.Root, journal.Checkpoint,
            journal.BaseSequence, journal.Transactions.Take(count));

    private sealed record Segment(T Checkpoint, ChangeJournal Journal);
}
