namespace Mihosoft.Vmf.Runtime;

public sealed partial class ModelChanges
{
    private Dictionary<string, MaintenanceRule>? rules;

    /// <summary>Maintain local model state after each scalar, single contained child or ordinary positional list write,
    /// before delivery. Rules are instance-local and synchronous. Use AtomicEdit for rollback.</summary>
    public IDisposable Maintain(string property, Action<ModelChange> rule)
    {
        AtomicEdits.RequireIdle();
        ArgumentNullException.ThrowIfNull(property);
        RequireSynchronous(rule);
        if (local.Owner is not IModelLinkAccess owner || !owner.VmfMaintenanceSource(property))
            throw new ArgumentException("Expected a writable scalar, single contained child or ordinary positional list.", nameof(property));
        rules ??= new(StringComparer.Ordinal);
        var item = new MaintenanceRule(rules, property, rule);
        if (!rules.TryAdd(property, item)) throw new InvalidOperationException("Duplicate maintenance rule.");
        return item;
    }

    internal MaintenanceRule? Rule(string property) =>
        rules is null || ModelChange.InReplay || AtomicEdits.Active && !AtomicEdits.Recording
            ? null : rules.GetValueOrDefault(property);

    internal sealed class MaintenanceRule(Dictionary<string, MaintenanceRule> entries,
        string property, Action<ModelChange> rule) : IDisposable
    {
        private bool running;
        public void Dispose()
        {
            AtomicEdits.RequireIdle();
            if (entries.GetValueOrDefault(property) == this) entries.Remove(property);
        }

        internal void Invoke(ModelChange change)
        {
            if (running) throw new InvalidOperationException($"Cyclic maintenance of {property}.");
            running = true;
            try { rule(change); }
            finally { running = false; }
        }
    }
}
