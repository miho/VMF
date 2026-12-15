using System.Collections.Specialized;
using System.Windows.Data;
using Eu.Mihosoft.Vmf.Example.Workshops;
using static System.Collections.Specialized.NotifyCollectionChangedAction;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        var left = new Workshop();
        var right = new Workshop();
        var first = new Station { Name = "first" };
        var second = new Station { Name = "second" };
        left.Stations.Add(first);

        var mutable = CollectionViewSource.GetDefaultView(left.Stations);
        var projected = CollectionViewSource.GetDefaultView(left.AsReadOnly().Stations);
        var writes = new List<NotifyCollectionChangedAction>();
        var reads = new List<NotifyCollectionChangedAction>();
        mutable.CollectionChanged += (_, e) => writes.Add(e.Action);
        projected.CollectionChanged += (_, e) => reads.Add(e.Action);

        left.Stations.Add(second);
        second.Workshop = right;
        left.VmfChanges.Start();
        left.Stations.Remove(first);
        left.VmfChanges.Stop();
        var removal = left.VmfChanges.History.Single();
        if (!removal.Undo() || !ReferenceEquals(mutable.Cast<object>().Single(), first)
            || !ReferenceEquals(projected.Cast<object>().Single(), first.AsReadOnly())
            || !removal.Redo() || !mutable.IsEmpty || !projected.IsEmpty)
            throw new InvalidOperationException("The view did not follow undo/redo.");
        if (!writes.SequenceEqual([Add, Remove, Remove, Add, Remove]) || !reads.SequenceEqual(writes))
            throw new InvalidOperationException($"Unexpected WPF events: {string.Join(", ", writes)} / {string.Join(", ", reads)}");

        left.Stations.AddRange([first, second]);
        left.Stations.Move(1, 0);
        var replacement = new Station { Name = "replacement" };
        left.Stations[1] = replacement;
        if (!writes.TakeLast(3).SequenceEqual([Reset, Move, Replace]) || !reads.SequenceEqual(writes)
            || !mutable.Cast<object>().SequenceEqual([second, replacement])
            || !projected.Cast<object>().SequenceEqual([second.AsReadOnly(), replacement.AsReadOnly()]))
            throw new InvalidOperationException($"Unexpected WPF range/move/replace: {string.Join(", ", writes)} / {string.Join(", ", reads)}");
        Console.WriteLine($"Both WPF views: {string.Join(", ", writes)}");
    }
}
