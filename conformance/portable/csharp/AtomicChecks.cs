using Eu.Mihosoft.Vmf.Portable.Tree;
using Eu.Mihosoft.Vmf.Portable.Documents;
using Mihosoft.Vmf.Runtime;

namespace Vmf.Portable;

internal static class AtomicChecks
{
    private static void Require(bool ok, [System.Runtime.CompilerServices.CallerLineNumber] int line = 0)
    {
        if (!ok) throw new Exception($"Atomic edit invariant at {line}");
    }

    internal static void Check()
    {
        try
        {
            new Eu.Mihosoft.Vmf.Portable.Collections.Catalog().AtomicEdit(
                () => throw new Exception("Unsupported root entered the body"));
            throw new Exception("Unsupported root accepted");
        }
        catch (NotSupportedException) { }

        var root = new Node();
        var left = new Node();
        var right = new Node();
        var child = new Node { Name = "Draft" };
        var sibling = new Node();
        root.Children.AddRange([left, right]);
        var original = left.Children;
        original.AddRange([sibling, child, new Node()]);
        List<string> events = [];
        List<string> routes = [];
        using var from = left.VmfChanges.AddListener(c => { if (c.PropertyName == "name") routes.Add("left"); });
        using var to = right.VmfChanges.AddListener(c => { if (c.PropertyName == "name") routes.Add("right"); });
        List<bool> batches = [];
        using var raw = original.AddListener(_ => events.Add("list:" + child.Name));
        using var local = child.VmfChanges.AddListener(_ => events.Add("child:" + child.Name));
        using var recursive = root.VmfChanges.AddListener(_ => events.Add("root:" + child.Name));
        using var completed = root.VmfChanges.AfterEdit(b => batches.Add(b.Failure is not null));
        var cancel = new InvalidOperationException("cancel");
        using (var history = UndoHistory.Open(root))
        using (var recorder = ChangeRecorder.Open(root))
        {
            void Move()
            {
                child.Name = "Moving";
                child.Parent = right;
                root.AtomicEdit(() => child.Name = "Moved");
                Require(child.Parent == right && right.Children[0] == child);
                Require(original.Count == 2 && events.Count == 0 && batches.Count == 0);
            }
            try
            {
                root.AtomicEdit(() =>
                {
                    Move();
                    original.RemoveAt(0);
                    right.Children.Clear();
                    throw cancel;
                });
                throw new Exception("Missing failure");
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(events.Count == 0 && batches.Count == 0 && recorder.Changes.Count == 0 && !history.CanUndo);
            Require(original == left.Children && original.Count == 3 && original[1] == child);
            Require(child.Parent == left && sibling.Parent == left && right.Children.Count == 0 && child.Name == "Draft");
            root.AtomicEdit(Move);
            Require(batches.SequenceEqual([false]) && events.Contains("list:Moved"));
            Require(events.Contains("child:Moved") && events.Contains("root:Moved"));
            Require(events.All(e => e.EndsWith(":Moved", StringComparison.Ordinal)));
            Require(routes.SequenceEqual(["left", "right"]));
            Require(history.Undo() == UndoResult.Applied && !history.CanUndo);
            Require(child.Parent == left && original[1] == child && child.Name == "Draft");
            Require(history.Redo() == UndoResult.Applied && child.Parent == right && child.Name == "Moved" && batches.Count == 3);
            try
            {
                root.AtomicEdit(() => { child.Name = "Bad"; root.Parent = child; });
                throw new Exception("cycle accepted");
            }
            catch (ArgumentException) { Require(child.Name == "Moved"); }
        }

        var last = new Box();
        var inner = new Box { Inner = last };
        var box = new Box { Inner = inner };
        using (var history = UndoHistory.Open(box))
        {
            try { box.AtomicEdit(() => { box.Inner = last; throw cancel; }); }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(inner.Outer == box && box.Inner == inner && inner.Inner == last && last.Outer == inner && !history.CanUndo);
            box.AtomicEdit(() => box.Inner = last);
            Require(box.Inner == last && last.Outer == box && inner.Outer == null);
            Require(history.Undo() == UndoResult.Applied && inner.Inner == last && box.Inner == inner);
            box.Edit(() => box.Inner = last);
            Require(history.Undo() == UndoResult.Applied && inner.Inner == last && box.Inner == inner);
        }

        var catalog = new Catalog();
        var tool = new Tool();
        using (var index = Eu.Mihosoft.Vmf.Portable.Documents.ModelSnapshot.Reflection.IndexReferences(catalog))
        {
            try
            {
                catalog.AtomicEdit(() =>
                {
                    catalog.Favorite = tool;
                    catalog.Highlights.Add(tool);
                    Require(index.FindUsages(tool).Count == 2);
                    throw cancel;
                });
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(index.FindUsages(tool).Count == 0 && catalog.Favorite is null && catalog.Highlights.Count == 0);
        }
        var tags = catalog.Tags;
        tags.AddRange(["a", "b", "c"]);
        using (var history = UndoHistory.Open(catalog))
        {
            try
            {
                catalog.AtomicEdit(() => { tags[0] = "q"; tags.Insert(0, "x"); tags.RemoveAt(2); throw cancel; });
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(tags.SequenceEqual(["a", "b", "c"]) && !history.CanUndo);
            catalog.AtomicEdit(() => { tags.Add("d"); tags.RemoveAt(1); });
            Require(history.Undo() == UndoResult.Applied && tags.SequenceEqual(["a", "b", "c"]));
        }
    }
}
