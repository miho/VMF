namespace Mihosoft.Vmf.Runtime;

internal static class ContainmentEdits
{
    // Both direct-property and collection relays finish reconciling recursive observation
    // before returning from deliver. Keep this nesting state off individual models.
    [ThreadStatic]
    private static List<(object Source, List<Action>? Actions)>? deliveries;

    internal static void WhenReady(ModelChanges stream, object owner, Action action)
    {
        // An inner delivery can finish while an outer insertion still lacks child coverage.
        for (int i = 0; i < deliveries?.Count; i++)
        {
            var frame = deliveries[i];
            if (!ReferenceEquals(frame.Source, owner) && !stream.ObservesRecursively(frame.Source)) continue;
            (frame.Actions ??= new()).Add(action);
            deliveries[i] = frame;
            return;
        }
        action();
    }

    internal static void Notify(Action<ModelChange> deliver, ModelChange change, ref Exception? failure)
    {
        bool containment = change.IsContainment && !change.IsInverse;
        if (containment) (deliveries ??= new()).Add((change.Source, null));
        try
        {
            deliver(change);
        }
        catch (Exception error)
        {
            failure = ModelObserverFailures.Add(failure, error);
        }
        finally
        {
            if (containment) Complete(deliveries!, ref failure);
        }
    }

    private static void Complete(List<(object Source, List<Action>? Actions)> stack, ref Exception? failure)
    {
        var actions = stack[^1].Actions;
        stack.RemoveAt(stack.Count - 1);
        if (actions is null) return;
        foreach (var action in actions)
        {
            try { action(); }
            catch (Exception error) { failure = ModelObserverFailures.Add(failure, error); }
        }
    }
}
