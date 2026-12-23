using System.Collections;

namespace Mihosoft.Vmf.Runtime;

/// <summary>
/// Cache verified scalar values and the exact targets of every edge, on both
/// graphs. Read through the registry independently of the notification stream.
/// A changed ID or edge invalidates the proof of reachability and uniqueness.
/// </summary>
internal sealed class ScalarVerification
{
    private readonly List<Field> fields = [];

    internal static ScalarVerification? FromVerified(Dictionary<string, object> live,
        Dictionary<string, object> shadow, SnapshotRegistry registry)
    {
        var result = new ScalarVerification();
        foreach (var (id, source) in live)
        {
            var copy = shadow[id];
            var type = registry.TypeForClass(source.GetType(), id);
            if (type.IsImmutable || type.IdProperty is not { ValueType: var keyType } || keyType != typeof(string))
                return null;
            foreach (var property in type.Properties)
            {
                if (property.Kind == SnapshotPropertyKind.Scalar)
                {
                    if (JournalValueCodecs.RequiresCodec(property.ValueType)) return null;
                }
                else if (property.Kind is not (SnapshotPropertyKind.Containment or SnapshotPropertyKind.ContainmentList
                    or SnapshotPropertyKind.ContainmentSequence
                    or SnapshotPropertyKind.Reference or SnapshotPropertyKind.ReferenceList)) return null;
                result.fields.Add(new Field(source, copy, property));
            }
        }
        return result;
    }

    internal bool Matches()
    {
        foreach (var field in fields)
            if (!field.Matches()) return false;
        return true;
    }

    private sealed class Field(object source, object copy, SnapshotProperty property)
    {
        private object? left = Snapshot(property, source);
        private object? right = Snapshot(property, copy);

        private static object? Snapshot(SnapshotProperty property, object instance) =>
            property.IsCollection ? ((IEnumerable)property.Get(instance)!).Cast<object?>().ToArray() : property.Get(instance);

        internal bool Matches()
        {
            object? x = property.Get(source), y = property.Get(copy);
            if (property.IsCollection)
                return SameMembers(x, (object?[])left!) && SameMembers(y, (object?[])right!);
            if (ReferenceEquals(x, left) && ReferenceEquals(y, right)) return true;
            if (property.Kind != SnapshotPropertyKind.Scalar || property.IsIdProperty) return false;
            var equality = ScalarEquality<object?>.Instance;
            if (equality.Equals(x, left) && equality.Equals(y, right)) return true;
            if (!equality.Equals(x, y)) return false;
            left = x;
            right = y;
            return true;
        }

        private static bool SameMembers(object? current, object?[] previous)
        {
            if (current is not IEnumerable items) return false;
            int index = 0;
            foreach (var item in items)
                if (index >= previous.Length || !ReferenceEquals(item, previous[index++])) return false;
            return index == previous.Length;
        }
    }
}
