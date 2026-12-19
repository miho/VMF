namespace Mihosoft.Vmf.Sync;

public sealed partial class SyncMapping<L, R>
{
    private readonly record struct Pair<T>(T Left, T Right);

    // Agreement is tracked by key. Reference identity is used only within a particular graph.
    private sealed class Row(string key, int fieldCount, int linkCount)
    {
        internal string Key { get; } = key;
        internal L? Left;
        internal R? Right;
        internal readonly Pair<object?>[] Values = new Pair<object?>[fieldCount];
        internal readonly Pair<string?>[] Targets = new Pair<string?>[linkCount];
        internal readonly Pair<object?>[] Connections = new Pair<object?>[linkCount];

        internal bool SameAs(Row other) => ReferenceEquals(Left, other.Left) && ReferenceEquals(Right, other.Right)
            && Values.AsSpan().SequenceEqual(other.Values) && Targets.AsSpan().SequenceEqual(other.Targets);

        internal bool SurvivorChanged(Row previous) => Left is null
            ? !Values.Select(v => v.Right).SequenceEqual(previous.Values.Select(v => v.Right))
              || !Targets.Select(t => t.Right).SequenceEqual(previous.Targets.Select(t => t.Right))
            : !Values.Select(v => v.Left).SequenceEqual(previous.Values.Select(v => v.Left))
              || !Targets.Select(t => t.Left).SequenceEqual(previous.Targets.Select(t => t.Left));
    }

    private sealed class Snapshot
    {
        internal readonly Dictionary<string, Row> Rows = new(StringComparer.Ordinal);
        internal readonly Dictionary<object, string> LeftKeys = new(ReferenceEqualityComparer.Instance);
        internal readonly Dictionary<object, string> RightKeys = new(ReferenceEqualityComparer.Instance);
    }

    private Snapshot Read(List<SyncIssue> issues)
    {
        var state = new Snapshot();
        ReadItems(left, state.LeftKeys, row => row.Left, (row, item) => row.Left = item);
        ReadItems(right, state.RightKeys, row => row.Right, (row, item) => row.Right = item);
        if (issues.Count != 0) return state;

        foreach (var row in state.Rows.Values)
        {
            for (int i = 0; i < fields.Count; i++)
            {
                var rule = fields[i];
                row.Values[i] = new(row.Left is null ? null : rule.ReadLeft(row.Left),
                    row.Right is null ? null : rule.ReadRight(row.Right));
            }
        }
        for (int i = 0; i < links.Count; i++)
        {
            var rule = links[i];
            ReadLinks(i, rule.ReadLeft(), left, state.LeftKeys, true);
            ReadLinks(i, rule.ReadRight(), right, state.RightKeys, false);
        }
        return state;

        void ReadItems<T>(Side<T> side, Dictionary<object, string> identities,
            Func<Row, T?> existing, Action<Row, T> assign) where T : class
        {
            foreach (var item in side.Items)
            {
                if (item is null || side.Key.Get(item) is not { } key || string.IsNullOrWhiteSpace(key))
                {
                    issues.Add(Issue("invalid-key", "items", null, keys, item ?? (object)side.Root));
                    continue;
                }
                if (!state.Rows.TryGetValue(key, out var row))
                    state.Rows.Add(key, row = new(key, fields.Count, links.Count));
                if (existing(row) is { } duplicate)
                {
                    issues.Add(Issue("duplicate-key", "items", key, keys, duplicate, item));
                    continue;
                }
                identities.Add(item, key);
                assign(row, item);
            }
        }

        void ReadLinks<T>(int index, IEnumerable<Link<T>> edges, Side<T> side,
            Dictionary<object, string> identities, bool fromLeft) where T : class
        {
            string rule = links[index].Name;
            var outgoing = new Dictionary<string, List<Link<T>>>(StringComparer.Ordinal);
            foreach (var edge in edges)
            {
                if (edge.Source is not { } source || !identities.TryGetValue(source, out string? key)
                    || edge.Target is not { } target || !identities.ContainsKey(target))
                {
                    issues.Add(Issue("dangling-link", rule, edge.Source is null ? null : side.Key.Get(edge.Source),
                        [rule], edge.Source, edge.Target, edge.Connection));
                    continue;
                }
                if (!outgoing.TryGetValue(key, out var group)) outgoing[key] = group = new();
                group.Add(edge);
            }
            foreach (var (key, group) in outgoing)
            {
                var row = state.Rows[key];
                if (group.Count > 1)
                {
                    issues.Add(Issue("ambiguous-link", rule, key, [rule],
                        [row.Left, row.Right, .. group.Select(edge => edge.Connection)]));
                    continue;
                }
                string target = identities[group[0].Target!];
                var connection = group[0].Connection;
                row.Targets[index] = fromLeft ? row.Targets[index] with { Left = target }
                    : row.Targets[index] with { Right = target };
                row.Connections[index] = fromLeft ? row.Connections[index] with { Left = connection }
                    : row.Connections[index] with { Right = connection };
            }
        }
    }

    private Snapshot Verify(Snapshot expected, Dictionary<string, Row>? changes = null)
    {
        var issues = new List<SyncIssue>();
        var actual = Read(issues);
        if (issues.Count != 0 || expected.Rows.Count != actual.Rows.Count
            || expected.Rows.Any(pair => !actual.Rows.TryGetValue(pair.Key, out var row)
                || !row.SameAs(changes?.GetValueOrDefault(pair.Key) ?? pair.Value)))
            throw UnexpectedChange();
        return actual;
    }

    private static InvalidOperationException UnexpectedChange() =>
        new("A mapped write did not leave the planned state. Check and reconcile before opening a new session.");
}
