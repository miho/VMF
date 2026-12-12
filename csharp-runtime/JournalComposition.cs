using System.Collections;

namespace Mihosoft.Vmf.Runtime;

internal sealed partial class JournalWorkspace
{
    internal JournalFrame ComposeFrame(JournalFrame frame, JournalWorkspace local, IReadOnlySet<string> allowed)
    {
        var edits = new List<JournalOperation>();
        foreach (var operation in frame.Operations)
        {
            // Validate against this segment's own IDs first. An opt-in never permits a duplicate within it.
            local.Apply(operation);
            if (operation.Created.Count == 0 || !operation.Created.Any(item => objects.ContainsKey(item.Id)))
            {
                Emit(operation);
                continue;
            }

            var fresh = new List<JournalCreation>();
            var retained = new List<string>();
            foreach (var creation in operation.Created)
            {
                string id = creation.Id;
                if (!objects.TryGetValue(id, out var previous))
                {
                    fresh.Add(creation);
                    continue;
                }
                if (!allowed.Contains(id)) throw new InvalidOperationException($"Ambiguous creation ID '{id}'.");
                var current = local.objects[id];
                var type = registry.TypeForClass(previous.GetType(), id);
                if (previous.GetType() != current.GetType() || binding.TypeName(previous, type, registry) != creation.Type
                    || binding.Id(previous) != id || binding.Id(current) != id)
                    throw new InvalidOperationException($"Incompatible retained object '{id}'.");
                retained.Add(id);
            }

            // Scalar keys must be ready on insertion. Links may refer to other objects created by this edit.
            foreach (string id in retained) Reconcile(id, local, links: false, Emit);
            Emit(JournalCreationPlacement.WithCreations(operation, fresh));
            foreach (string id in retained) Reconcile(id, local, links: true, Emit);
        }
        return new JournalFrame(frame.Sequence, edits);

        void Emit(JournalOperation edit)
        {
            Apply(edit);
            edits.Add(edit);
        }
    }

    private void Reconcile(string id, JournalWorkspace local, bool links, Action<JournalOperation> emit)
    {
        var previous = objects[id];
        var current = local.objects[id];
        foreach (var property in registry.TypeForClass(previous.GetType(), id).Properties)
        {
            if (HasModelValues(property) != links) continue;
            object? before = property.Get(previous);
            object? after = property.Get(current);
            if (SameProperty(property, before, after, binding)) continue;
            string key = binding.CheckedPropertyKey(previous, property.ModelName);
            if (property.IsMap)
            {
                // Reinsert in the recorded order, including unchanged keys that moved.
                bool typed = property.KeyType != typeof(string);
                var removed = Entries(before);
                var added = Entries(after);
                if (removed.Length != 0) emit(new JournalMapEdit(id, key, typed, removed, []));
                if (added.Length != 0) emit(new JournalMapEdit(id, key, typed, [], added));
            }
            else if (property.IsCollection)
            {
                var oldValues = ((IEnumerable)before!).Cast<object?>().Select(item => Encode(item, links)).ToArray();
                var newValues = ((IEnumerable)after!).Cast<object?>().Select(item => local.Encode(item, links)).ToArray();
                if (property.IsUnorderedSet)
                {
                    static (string, string?) Member(JournalValue value) => (value.Kind, value.Text);
                    emit(new JournalMembershipEdit(id, key, links,
                        oldValues.ExceptBy(newValues.Select(Member), Member),
                        newValues.ExceptBy(oldValues.Select(Member), Member)));
                }
                else
                {
                    if (oldValues.Length != 0) emit(new JournalListEdit(JournalListEditKind.Remove, id, key,
                        Enumerable.Range(0, oldValues.Length), oldValues, []));
                    if (newValues.Length != 0) emit(new JournalListEdit(JournalListEditKind.Add, id, key,
                        Enumerable.Range(0, newValues.Length), [], newValues));
                }
            }
            else
            {
                emit(new JournalSet(id, key, Encode(before, links), local.Encode(after, links)));
            }
        }

        static JournalMapEntry[] Entries(object? value) => ((ISnapshotScalarMap)value!).Entries.Select(entry =>
            new JournalMapEntry(JournalValue.FromScalar(entry.Key), JournalValue.FromScalar(entry.Value))).ToArray();
    }
}
