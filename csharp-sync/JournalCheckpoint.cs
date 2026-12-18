namespace Mihosoft.Vmf.Sync;

/// <summary>A committed graph and its position in one journal history. Session exports are detached.</summary>
public sealed record JournalCheckpoint<T>(string Model, int Version, string Root, string Checkpoint, long Sequence, T State)
    where T : class;

/// <summary>A committed checkpoint and the exact outstanding document, if any.</summary>
public sealed record JournalClientState<T>(JournalCheckpoint<T> Checkpoint, string? Pending) where T : class;

/// <summary>Atomically replace the active record and archive any unresolved request. Return true after commit.</summary>
public delegate bool ClientStore<T>(JournalClientState<T> next, JournalClientState<T>? unresolved) where T : class;

/// <summary>A checkpoint, journal position or expected old value conflicts with the session's history.</summary>
public sealed class JournalConflictException : InvalidOperationException
{
    public JournalConflictException(string message) : base(message) { }
    internal JournalConflictException(Exception cause) : base(cause.Message, cause) { }
}
