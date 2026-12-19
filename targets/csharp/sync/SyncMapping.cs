using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Sync;

public enum Direction { LeftToRight, RightToLeft }
public enum Propagation { LeftToRight, RightToLeft, Both }
public enum Deletion { Reject, Propagate }

/// <summary>One represented edge and its source model object or explicit connection object.</summary>
public sealed record Link<T>(T? Source, T? Target, object? Connection) where T : class;

/// <summary>A mismatch or conflict. Objects retain their actual model identities.</summary>
public sealed record SyncIssue(string Code, string Rule, string? Key,
    IReadOnlyList<object> Objects, IReadOnlyList<string> Properties);

public sealed class SyncResult
{
    internal SyncResult(List<SyncIssue> issues, int writes, int examined)
    {
        Issues = issues.AsReadOnly();
        Writes = writes;
        Examined = examined;
    }

    public bool Ok => Issues.Count == 0;
    public IReadOnlyList<SyncIssue> Issues { get; }
    public int Writes { get; }
    public int Examined { get; }
}

/// <summary>
/// A correspondence between two local containment lists. Keys are stable, ordinal strings.
/// List order and fields outside the supplied rules are independent on each side.
/// </summary>
public sealed partial class SyncMapping<L, R> where L : class where R : class
{
    private sealed record Side<T>(IModelLinkAccess Root, IList<T?> Items, ModelPropertyDescriptor<T, string?> Key,
        Func<string, T> Factory) where T : class;

    private sealed record FieldRule(string Name, string[] Properties,
        Func<L, object?> ReadLeft, Func<R, object?> ReadRight,
        Action<L, object?> WriteLeft, Action<R, object?> WriteRight,
        Func<object?, object?> Forward, Func<object?, object?>? Reverse,
        Func<ModelChange, bool> MatchesLeft, Func<ModelChange, bool> MatchesRight);

    private sealed record LinkRule(string Name, Func<IEnumerable<Link<L>>> ReadLeft, Action<L, L?> WriteLeft,
        Func<IEnumerable<Link<R>>> ReadRight, Action<R, R?> WriteRight);

    private readonly Side<L> left;
    private readonly Side<R> right;
    private readonly List<FieldRule> fields = new();
    private readonly List<LinkRule> links = new();
    private readonly string[] keys;

    public SyncMapping(IModelLinkAccess leftRoot, IList<L?> leftItems, ModelPropertyDescriptor<L, string?> leftKey,
        Func<string, L> createLeft, IModelLinkAccess rightRoot, IList<R?> rightItems,
        ModelPropertyDescriptor<R, string?> rightKey, Func<string, R> createRight)
    {
        ArgumentNullException.ThrowIfNull(leftRoot);
        ArgumentNullException.ThrowIfNull(leftItems);
        ArgumentNullException.ThrowIfNull(leftKey);
        ArgumentNullException.ThrowIfNull(createLeft);
        ArgumentNullException.ThrowIfNull(rightRoot);
        ArgumentNullException.ThrowIfNull(rightItems);
        ArgumentNullException.ThrowIfNull(rightKey);
        ArgumentNullException.ThrowIfNull(createRight);
        if (ReferenceEquals(leftRoot, rightRoot) || ReferenceEquals(leftItems, rightItems))
            throw new ArgumentException("Synchronization requires independent roots and item lists.");
        left = new(leftRoot, leftItems, leftKey, createLeft);
        right = new(rightRoot, rightItems, rightKey, createRight);
        keys = [leftKey.Name, rightKey.Name];
    }

    private SyncMapping(SyncMapping<L, R> source)
    {
        left = source.left;
        right = source.right;
        keys = source.keys;
        fields.AddRange(source.fields);
        links.AddRange(source.links);
    }

    public SyncMapping<L, R> Field<T>(string name, WritableModelProperty<L, T> source,
        WritableModelProperty<R, T> target) => Field(name, source, target, value => value, value => value);

    public SyncMapping<L, R> Field<A, B>(string name, WritableModelProperty<L, A> source,
        WritableModelProperty<R, B> target, Func<A, B> forward, Func<B, A> reverse)
    {
        ArgumentNullException.ThrowIfNull(reverse);
        return AddField(name, source, target, forward, reverse);
    }

    public SyncMapping<L, R> Forward<A, B>(string name, WritableModelProperty<L, A> source,
        WritableModelProperty<R, B> target, Func<A, B> forward) => AddField(name, source, target, forward, null);

    private SyncMapping<L, R> AddField<A, B>(string name, WritableModelProperty<L, A> source,
        WritableModelProperty<R, B> target, Func<A, B> forward, Func<B, A>? reverse)
    {
        RequireName(name);
        ArgumentNullException.ThrowIfNull(source);
        ArgumentNullException.ThrowIfNull(target);
        ArgumentNullException.ThrowIfNull(forward);
        if (source.Metadata.Kind != ModelFieldKind.Scalar || target.Metadata.Kind != ModelFieldKind.Scalar)
            throw new ArgumentException("Field rules require scalar properties.");
        if (source.Name == left.Key.Name || target.Name == right.Key.Name ||
            fields.Any(field => field.Properties[0] == source.Name || field.Properties[1] == target.Name))
            throw new ArgumentException("A mapped field must be independent of the keys and other fields.");
        fields.Add(new(name, [source.Name, target.Name], item => source.Get(item), item => target.Get(item),
            (item, value) => source.Set(item, (A)value!), (item, value) => target.Set(item, (B)value!),
            value => forward((A)value!), reverse is null ? null : value => reverse((B)value!),
            source.Matches, target.Matches));
        return this;
    }

    /// <summary>Maps zero or one outgoing link per source. A null target requests removal.</summary>
    public SyncMapping<L, R> Links(string name, Func<IEnumerable<Link<L>>> readLeft, Action<L, L?> writeLeft,
        Func<IEnumerable<Link<R>>> readRight, Action<R, R?> writeRight)
    {
        RequireName(name);
        ArgumentNullException.ThrowIfNull(readLeft);
        ArgumentNullException.ThrowIfNull(writeLeft);
        ArgumentNullException.ThrowIfNull(readRight);
        ArgumentNullException.ThrowIfNull(writeRight);
        links.Add(new(name, readLeft, writeLeft, readRight, writeRight));
        return this;
    }

    private void RequireName(string name)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        if (name == "items" || fields.Any(rule => rule.Name == name) || links.Any(rule => rule.Name == name))
            throw new ArgumentException($"Duplicate or reserved rule name '{name}'.", nameof(name));
    }

    public SyncResult Check() => Plan(Mode.Check, Deletion.Reject).Apply();

    public SyncResult Transform(Direction direction)
    {
        var mode = Resolve(direction);
        if ((mode == Mode.Forward ? right.Items.Count : left.Items.Count) != 0)
            return new([Issue("nonempty-target", "items", null, keys, mode == Mode.Forward ? right.Root : left.Root)], 0, 0);
        return Plan(mode, Deletion.Reject).Apply();
    }

    public SyncResult Reconcile(Direction direction, Deletion deletion) => Plan(Resolve(direction), deletion).Apply();

    /// <summary>Starts tracking an already reconciled pair. Later changes to this definition are independent.</summary>
    public SyncSession Open(Propagation propagation, Deletion deletion)
    {
        var mode = propagation switch
        {
            Propagation.LeftToRight => Mode.Forward,
            Propagation.RightToLeft => Mode.Reverse,
            Propagation.Both => Mode.Merge,
            _ => throw new ArgumentOutOfRangeException(nameof(propagation))
        };
        var snapshot = new SyncMapping<L, R>(this);
        var plan = snapshot.Plan(Mode.Check, deletion);
        if (plan.Issues.Count != 0) throw new InvalidOperationException("Reconcile the models before opening a session.");
        var tracker = new Tracker(snapshot, mode, deletion, plan.State);
        return new(tracker.Flush, tracker.Dispose);
    }

    private enum Mode { Check, Forward, Reverse, Merge }

    private static Mode Resolve(Direction direction) => direction switch
    {
        Direction.LeftToRight => Mode.Forward,
        Direction.RightToLeft => Mode.Reverse,
        _ => throw new ArgumentOutOfRangeException(nameof(direction))
    };

    private static SyncIssue Issue(string code, string rule, string? key, string[] properties, params object?[] objects) =>
        new(code, rule, key, Array.AsReadOnly(objects.OfType<object>().Distinct(ReferenceEqualityComparer.Instance).ToArray()),
            Array.AsReadOnly(properties));
}
