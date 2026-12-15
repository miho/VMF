namespace Mihosoft.Vmf.Sync;

public sealed partial class SyncMapping<L, R>
{
    // Keep creation, local values, wiring and removal as distinct phases. No factory or setter
    // runs until every candidate and every connection has been checked for conflicts.
    private sealed class Update(SyncMapping<L, R> mapping, Snapshot state, List<SyncIssue> issues)
    {
        internal Snapshot State { get; private set; } = state;
        internal List<SyncIssue> Issues { get; } = issues;
        internal readonly List<Action> Create = new();
        internal readonly List<Func<bool>> Assign = new();
        internal readonly List<Action> Connect = new();
        internal readonly HashSet<object> Remove = new(ReferenceEqualityComparer.Instance);
        private readonly int examined = state.Rows.Count;

        internal SyncResult Apply(Action? verifyFields = null)
        {
            if (Issues.Count != 0) return new(Issues, 0, examined);
            int writes = 0;
            foreach (var create in Create) { create(); writes++; }
            foreach (var assign in Assign) if (assign()) writes++;
            foreach (var connect in Connect) { connect(); writes++; }
            if (Remove.Count != 0)
            {
                RemoveItems(mapping.left.Items);
                RemoveItems(mapping.right.Items);
            }
            if (writes != 0)
            {
                if (verifyFields is null) State = mapping.Verify(State);
                else verifyFields();
            }
            return new(Issues, writes, examined);

            void RemoveItems<T>(IList<T?> list) where T : class
            {
                for (int i = list.Count - 1; i >= 0; i--)
                {
                    if (list[i] is not { } item || !Remove.Contains(item)) continue;
                    list.RemoveAt(i);
                    writes++;
                }
            }
        }
    }

    private Update Plan(Mode mode, Deletion deletion, Snapshot? previous = null)
    {
        if (!Enum.IsDefined(deletion)) throw new ArgumentOutOfRangeException(nameof(deletion));
        var issues = new List<SyncIssue>();
        var state = Read(issues);
        var plan = new Update(this, state, issues);
        if (issues.Count != 0) return plan;

        foreach (var row in state.Rows.Values.ToArray())
        {
            var old = previous?.Rows.GetValueOrDefault(row.Key);
            if (row.Left is null || row.Right is null)
            {
                if (mode == Mode.Check)
                {
                    issues.Add(Issue("missing-item", "items", row.Key, keys, row.Left, row.Right));
                    continue;
                }
                bool remove = mode == Mode.Merge ? old is not null : (mode == Mode.Forward) == (row.Left is null);
                if (remove)
                {
                    if (mode == Mode.Merge && row.SurvivorChanged(old!))
                        issues.Add(Issue("conflict", "items", row.Key, keys, old!.Left, old.Right, row.Left, row.Right));
                    else if (deletion == Deletion.Reject)
                        issues.Add(Issue("deletion-rejected", "items", row.Key, keys, row.Left, row.Right));
                    else
                    {
                        for (int i = 0; i < links.Count; i++)
                        {
                            var rule = links[i];
                            if (row.Targets[i].Left is not null) plan.Connect.Add(() => rule.WriteLeft(row.Left!, null));
                            if (row.Targets[i].Right is not null) plan.Connect.Add(() => rule.WriteRight(row.Right!, null));
                        }
                        plan.Remove.Add((object?)row.Left ?? row.Right!);
                        state.Rows.Remove(row.Key);
                    }
                    continue;
                }
                if (row.Left is null) plan.Create.Add(() => row.Left = Create(left, row.Key));
                else plan.Create.Add(() => row.Right = Create(right, row.Key));
            }
            for (int i = 0; i < fields.Count; i++) PlanValue(plan, row, old, mode, i);
            for (int i = 0; i < links.Count; i++) PlanLink(plan, row, old, mode, deletion, i);
        }
        // A newly drawn incoming link can conflict with deletion of its target in the other graph.
        if (issues.Count == 0)
            foreach (var row in state.Rows.Values)
                for (int i = 0; i < links.Count; i++)
                    if (row.Targets[i].Left is { } target && !state.Rows.ContainsKey(target))
                        issues.Add(LinkIssue("conflict", row, i));
        return plan;
    }

    private static T Create<T>(Side<T> side, string key) where T : class
    {
        var item = side.Factory(key);
        if (item is null || side.Key.Get(item) != key || item is Mihosoft.Vmf.Runtime.IModelLinkAccess { VmfContainmentLink.Owner: not null })
            throw new InvalidOperationException($"Expected a new unattached item with key '{key}'.");
        side.Items.Add(item);
        return item;
    }

    // Called only for a disagreement. An already matching pair is a valid joint edit.
    private static Mode ResolveMismatch(Mode mode, Row row, bool leftChanged, bool rightChanged)
    {
        if (row.Left is null) return Mode.Reverse;
        if (row.Right is null) return Mode.Forward;
        if (mode != Mode.Merge) return mode;
        if (leftChanged == rightChanged) return Mode.Merge; // conflict
        return leftChanged ? Mode.Forward : Mode.Reverse;
    }

    private void PlanValue(Update plan, Row row, Row? old, Mode mode, int index)
    {
        var rule = fields[index];
        var current = row.Values[index];
        var projected = row.Left is null ? null : rule.Forward(current.Left);
        if (row.Left is not null && row.Right is not null && Equals(projected, current.Right)) return;
        var direction = ResolveMismatch(mode, row,
            old is null || !Equals(old.Values[index].Left, current.Left),
            old is null || !Equals(old.Values[index].Right, current.Right));
        switch (direction)
        {
            case Mode.Check: Report("field-difference"); break;
            case Mode.Merge: Report("conflict"); break;
            case Mode.Forward:
                row.Values[index] = current with { Right = projected };
                plan.Assign.Add(() =>
                {
                    if (Equals(rule.ReadRight(row.Right!), projected)) return false;
                    rule.WriteRight(row.Right!, projected);
                    return true;
                });
                break;
            case Mode.Reverse:
                if (rule.Reverse is null) { Report("one-way"); break; }
                var reverse = rule.Reverse(current.Right);
                if (!Equals(rule.Forward(reverse), current.Right)) { Report("invalid-reverse"); break; }
                row.Values[index] = current with { Left = reverse };
                plan.Assign.Add(() =>
                {
                    if (Equals(rule.ReadLeft(row.Left!), reverse)) return false;
                    rule.WriteLeft(row.Left!, reverse);
                    return true;
                });
                break;
        }

        void Report(string code) =>
            plan.Issues.Add(Issue(code, rule.Name, row.Key, rule.Properties, row.Left, row.Right));
    }

    private void PlanLink(Update plan, Row row, Row? old, Mode mode, Deletion deletion, int index)
    {
        var endpoints = row.Targets[index];
        if (endpoints.Left == endpoints.Right) return;
        var direction = ResolveMismatch(mode, row,
            old is null || old.Targets[index].Left != endpoints.Left,
            old is null || old.Targets[index].Right != endpoints.Right);
        if (direction is Mode.Check or Mode.Merge)
        {
            plan.Issues.Add(LinkIssue(direction == Mode.Check ? "link-difference" : "conflict", row, index));
            return;
        }
        var target = direction == Mode.Forward ? endpoints.Left : endpoints.Right;
        if (target is null && deletion == Deletion.Reject)
        {
            plan.Issues.Add(LinkIssue("deletion-rejected", row, index));
            return;
        }
        row.Targets[index] = new(target, target);
        var rule = links[index];
        plan.Connect.Add(() =>
        {
            var destination = target is null ? null : plan.State.Rows[target];
            if (direction == Mode.Forward) rule.WriteRight(row.Right!, destination?.Right);
            else rule.WriteLeft(row.Left!, destination?.Left);
        });
    }

    private SyncIssue LinkIssue(string code, Row row, int i) =>
        Issue(code, links[i].Name, row.Key, [links[i].Name], row.Left, row.Right,
            row.Connections[i].Left, row.Connections[i].Right);
}
