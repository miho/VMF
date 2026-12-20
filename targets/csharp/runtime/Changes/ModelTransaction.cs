namespace Mihosoft.Vmf.Runtime;

/// <summary>A fixed group of edits already applied to the live model.</summary>
public sealed class ModelTransaction
{
    internal ModelTransaction(IEnumerable<ModelChange> changes)
    {
        Changes = Array.AsReadOnly(changes.ToArray());
    }

    public IReadOnlyList<ModelChange> Changes { get; }

    /// <summary>Checks the undo sequence against the live model and projected ownership.</summary>
    public bool CanUndo => CanReplay(undo: true);

    /// <summary>Checks the redo sequence against the live model and projected ownership.</summary>
    public bool CanRedo => CanReplay(undo: false);

    /// <summary>Undoes edits in reverse order. Returns false if the step is stale or a listener interrupts it.</summary>
    /// <remarks>Unrecorded edits and observers can cause a partial undo.</remarks>
    public bool Undo() => Replay(undo: true);

    /// <summary>Reapplies edits in recording order. Returns false if the step is stale or a listener interrupts it.</summary>
    public bool Redo() => Replay(undo: false);

    private bool Replay(bool undo)
    {
        if (!CanReplay(undo)) return false;
        foreach (var change in ReplayOrder(undo))
        {
            if (undo ? !change.Undo() : !change.Redo()) return false;
        }
        return true;
    }

    private bool CanReplay(bool undo)
    {
        var plan = new ReplayPlan();
        foreach (var change in ReplayOrder(undo))
            if (!plan.Accept(change, undo, Changes)) return false;
        return true;
    }

    private IEnumerable<ModelChange> ReplayOrder(bool undo)
    {
        if (undo)
        {
            for (int index = Changes.Count - 1; index >= 0; index--) yield return Changes[index];
        }
        else
        {
            foreach (var change in Changes) yield return change;
        }
    }
}
