using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Sync;

/// <summary>Single-writer synchronization at explicit flush boundaries. Dispose to stop tracking both roots.</summary>
public sealed class SyncSession : IDisposable
{
    private Func<SyncResult>? flush;
    private Action? close;
    private bool flushing;

    internal SyncSession(Func<SyncResult> flush, Action close)
    {
        this.flush = flush;
        this.close = close;
    }

    /// <summary>
    /// A reported conflict leaves edits pending for correction and retry. A thrown exception closes
    /// this session. Applied writes can remain, so check and reconcile before opening another session.
    /// </summary>
    public SyncResult Flush()
    {
        ObjectDisposedException.ThrowIf(flush is null, this);
        if (flushing) throw new InvalidOperationException("A flush is already in progress.");
        flushing = true;
        try { return flush(); }
        catch
        {
            Dispose();
            throw;
        }
        finally { flushing = false; }
    }

    public void Dispose()
    {
        flush = null;
        close?.Invoke();
        close = null;
    }
}

public sealed partial class SyncMapping<L, R>
{
    private sealed class Tracker : IDisposable
    {
        private readonly SyncMapping<L, R> mapping;
        private readonly Mode mode;
        private readonly Deletion deletion;
        private readonly IDisposable leftSubscription;
        private readonly IDisposable rightSubscription;
        private readonly Dictionary<string, HashSet<int>> dirty = new(StringComparer.Ordinal);
        private Snapshot agreement;
        private bool rescan;

        internal Tracker(SyncMapping<L, R> mapping, Mode mode, Deletion deletion, Snapshot agreement)
        {
            this.mapping = mapping;
            this.mode = mode;
            this.deletion = deletion;
            this.agreement = agreement;
            leftSubscription = Attach(mapping.left.Root, true);
            try
            {
                rightSubscription = Attach(mapping.right.Root, false);
            }
            catch
            {
                leftSubscription.Dispose();
                throw;
            }
        }

        private IDisposable Attach(IModelLinkAccess root, bool fromLeft)
        {
            var stream = ModelChanges.For(root);
            var subscription = stream.AddRecursiveListener(change => Changed(change, fromLeft));
            // Opening inside an insertion callback misses that notification and can also miss
            // writes to the new child before the recursive stream finishes attaching.
            bool opening = true;
            stream.WhenObservationReady(() => { if (!opening) rescan = true; });
            opening = false;
            return subscription;
        }

        private void Changed(ModelChange change, bool fromLeft)
        {
            if (rescan) return;
            var identities = fromLeft ? agreement.LeftKeys : agreement.RightKeys;
            if (!change.IsContainment && identities.TryGetValue(change.Source, out string? key))
            {
                for (int i = 0; i < mapping.fields.Count; i++)
                {
                    var field = mapping.fields[i];
                    if (!(fromLeft ? field.MatchesLeft(change) : field.MatchesRight(change))) continue;
                    if (!dirty.TryGetValue(key, out var fields)) dirty[key] = fields = new();
                    fields.Add(i);
                    return;
                }
            }
            // Key, membership and arbitrary connection callbacks can affect multiple rules.
            rescan = true;
        }

        internal SyncResult Flush()
        {
            if (!rescan && dirty.Count == 0) return new([], 0, 0);
            bool structural = rescan;
            var update = structural ? mapping.Plan(mode, deletion, agreement) : ChangedFields();
            var result = structural ? update.Apply() : update.Apply(() => VerifyFields(update.State));
            if (!result.Ok) return result;

            if (structural) agreement = update.State;
            else if (!rescan)
                foreach (var (key, row) in update.State.Rows) agreement.Rows[key] = row;
            dirty.Clear();
            rescan = false;
            return result;
        }

        private Update ChangedFields()
        {
            var pending = new Snapshot();
            foreach (var (key, indices) in dirty)
            {
                var previous = agreement.Rows[key];
                var row = new Row(key, mapping.fields.Count, mapping.links.Count)
                    { Left = previous.Left, Right = previous.Right };
                previous.Values.CopyTo(row.Values, 0);
                previous.Targets.CopyTo(row.Targets, 0);
                previous.Connections.CopyTo(row.Connections, 0);
                foreach (int i in indices) row.Values[i] = ReadField(row, i);
                pending.Rows.Add(key, row);
            }
            var update = new Update(mapping, pending, new());
            foreach (var (key, indices) in dirty)
                foreach (int i in indices)
                    mapping.PlanValue(update, pending.Rows[key], agreement.Rows[key], mode, i);
            return update;
        }

        private Pair<object?> ReadField(Row row, int i) =>
            new(mapping.fields[i].ReadLeft(row.Left!), mapping.fields[i].ReadRight(row.Right!));

        private void VerifyFields(Snapshot pending)
        {
            // Keep listening during application. A listener can change an unrelated field or
            // restructure the graph, neither of which may silently become the next agreement.
            if (rescan)
            {
                agreement = mapping.Verify(agreement, pending.Rows);
                return;
            }
            foreach (var (key, indices) in dirty)
            {
                var expected = pending.Rows.GetValueOrDefault(key) ?? agreement.Rows[key];
                foreach (int i in indices)
                    if (ReadField(expected, i) != expected.Values[i]) throw UnexpectedChange();
            }
        }

        public void Dispose()
        {
            leftSubscription.Dispose();
            rightSubscription.Dispose();
        }
    }
}
