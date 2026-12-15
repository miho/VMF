using System.Runtime.CompilerServices;
using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Probe.Diagram;
using Probe.Workflow;
using DiagramJson = Probe.Diagram.ModelSnapshot;
using WorkflowJson = Probe.Workflow.ModelSnapshot;

internal static class SyncCost
{
    internal static void Verify()
    {
        Reload();
        ReverseConversion();
        OpenDuringInsertion();
        RecoverAfterFailure();
        var baseline = Rename(1);
        foreach (int size in new[] { 64, 4096 })
            Check(Rename(size) == baseline, "Conversion work grew with unrelated items");
        ReleaseGraphs();
    }

    private static void Reload()
    {
        var a = new Activity { Code = "A", Title = "Plan" };
        var b = new Activity { Code = "B", Title = "Build", Next = a };
        a.Next = b;
        var source = new Workflow { Steps = { a, b } };
        var drawing = new Diagram();
        Check(WorkflowDemo.Mapping(source, drawing).Transform(Direction.LeftToRight).Ok, "Export cycle");
        var original = drawing.Vertices.OfType<Vertex>().Single(v => v.Key == "A");
        original.X = 27;
        original.Y = 58;

        var workflow = WorkflowJson.Read<Workflow>(WorkflowJson.Write(source));
        var diagram = DiagramJson.Read<Diagram>(DiagramJson.Write(drawing));
        var activity = workflow.Steps.OfType<Activity>().Single(s => s.Code == "A");
        var selected = diagram.Vertices.OfType<Vertex>().Single(v => v.Key == "A");
        var arrow = diagram.Arrows.OfType<Arrow>().Single(e => ReferenceEquals(e.Source, selected));
        Check(!ReferenceEquals(activity, a) && !ReferenceEquals(selected, original)
            && ReferenceEquals(activity.Next?.Next, activity), "Fresh identities and restored cycle");
        activity.Title = "Design";
        var rules = WorkflowDemo.Mapping(workflow, diagram);
        var events = new List<string>();
        using var left = workflow.VmfChanges.AddRecursiveListener(change => events.Add(change.PropertyName));
        using var right = diagram.VmfChanges.AddRecursiveListener(change => events.Add(change.PropertyName));
        Check(rules.Reconcile(Direction.LeftToRight, Deletion.Reject) is { Ok: true, Writes: 1 }
            && events.SequenceEqual(["caption"]), "Only the stale caption should change");
        Check(selected is { Key: "A", Caption: "Design", X: 27, Y: 58 }
            && diagram.Vertices.Any(v => ReferenceEquals(v, selected))
            && diagram.Arrows.Any(e => ReferenceEquals(e, arrow))
            && ReferenceEquals(arrow.Source, selected) && arrow.Target?.Key == "B" && rules.Check().Ok,
            "Reconciliation must keep the reloaded selection, layout and connection");
    }

    private static SyncMapping<Activity, Vertex> ByKey(Workflow workflow, Diagram diagram) => new(
        workflow, workflow.Steps, Activity.Properties.Code, key => new Activity { Code = key },
        diagram, diagram.Vertices, Vertex.Properties.Key, key => new Vertex { Key = key });

    private static (int Forward, int Reverse) Rename(int size)
    {
        var workflow = new Workflow();
        var diagram = new Diagram();
        workflow.Steps.AddRange(Enumerable.Range(0, size).Select(i => new Activity { Code = $"K{i}", Title = "Old" }));
        diagram.Vertices.AddRange(Enumerable.Range(0, size).Select(i => new Vertex { Key = $"K{i}", Caption = "Old" }));
        int forward = 0, reverse = 0, scans = 0;
        var rules = ByKey(workflow, diagram)
            .Field("title", Activity.Properties.Title, Vertex.Properties.Caption,
                title => { forward++; return title; }, caption => { reverse++; return caption; })
            .Links("next", () => { scans++; return []; }, (_, _) => throw new InvalidOperationException(),
                () => { scans++; return []; }, (_, _) => throw new InvalidOperationException());
        using var session = rules.Open(Propagation.Both, Deletion.Reject);
        var events = new List<ModelChange>();
        using var observer = diagram.VmfChanges.AddRecursiveListener(events.Add);
        forward = reverse = scans = 0;
        workflow.Steps[size / 2]!.Title = "New";
        Check(events.Count == 0, "Renames must wait for flush");
        Check(session.Flush() is { Ok: true, Writes: 1, Examined: 1 }, "One rename should affect one key");
        var vertex = diagram.Vertices[size / 2]!;
        Check(events.Single() is { PropertyName: "caption" } change && ReferenceEquals(change.Source, vertex)
            && vertex.Caption == "New", "One observable caption write on the matching vertex");
        Check(scans == 0 && forward == 1 && reverse == 0, "Unexpected work during scalar propagation");
        var calls = (forward, reverse);
        forward = reverse = scans = 0;
        Check(rules.Check().Ok && forward >= size && scans >= 2, "Full comparison must visit all pairs and links");
        Check(session.Flush() is { Ok: true, Writes: 0 } && events.Count == 1, "A write echoed on the next flush");
        session.Dispose();
        workflow.Steps[size / 2]!.Title = "Independent";
        Check(events.Count == 1 && vertex.Caption == "New", "A disposed session propagated an edit");
        AssertClosed(session);
        Console.WriteLine($"C# {size} pairs, rename used {calls.forward} forward and {calls.reverse} reverse conversions, full check used {forward} forward.");
        return calls;
    }

    private static void ReverseConversion()
    {
        var activity = new Activity { Code = "A", Title = "Plan" };
        var workflow = new Workflow { Steps = { activity } };
        var diagram = new Diagram();
        var rules = ByKey(workflow, diagram).Field("title", Activity.Properties.Title, Vertex.Properties.Caption,
            title => title == null ? null : $"[{title}]", caption => caption?[1..^1]);
        Check(rules.Transform(Direction.LeftToRight).Ok, "Transform with conversion");
        var vertex = diagram.Vertices.Single()!;
        Check(vertex.Caption == "[Plan]", "Forward conversion");
        using var session = rules.Open(Propagation.Both, Deletion.Reject);
        ModelChange? rename = null;
        using (vertex.VmfChanges.AddLocalListener(change => rename = change)) vertex.Caption = "[Review]";
        Check(session.Flush().Ok && activity.Title == "Review", "Explicit reverse conversion");
        Check(rename?.Undo() == true && session.Flush().Ok && activity.Title == "Plan" && rules.Check().Ok,
            "An undo in the diagram propagates through the reverse rule");
        vertex.Caption = "no brackets";
        var invalid = session.Flush();
        Check(!invalid.Ok && invalid.Writes == 0 && invalid.Issues.Single().Code == "invalid-reverse"
            && activity.Title == "Plan", "A reverse conversion must reproduce its input");
        vertex.Caption = "[Retry]";
        Check(session.Flush().Ok && activity.Title == "Retry", "Corrected conversion");
    }

    private static void OpenDuringInsertion()
    {
        var workflow = new Workflow();
        var activity = new Activity { Code = "A", Title = "Plan" };
        var vertex = new Vertex { Key = "A", Caption = "Plan" };
        var diagram = new Diagram { Vertices = { vertex } };
        var mapping = WorkflowDemo.Mapping(workflow, diagram);
        SyncSession? opened = null;
        using var first = workflow.VmfChanges.AddRecursiveListener(change =>
        {
            if (change.PropertyName == "steps") opened = mapping.Open(Propagation.Both, Deletion.Reject);
        });
        using var second = workflow.VmfChanges.AddRecursiveListener(change =>
        {
            if (change.PropertyName == "steps") activity.Title = "Initialized";
        });
        workflow.Steps.Add(activity);
        using var session = opened!;
        Check(session.Flush().Ok && vertex.Caption == "Initialized", "Late initialization was lost");
    }

    private static void RecoverAfterFailure()
    {
        var activity = new Activity { Code = "A", Title = "Plan" };
        var workflow = new Workflow { Steps = { activity } };
        var diagram = new Diagram();
        var rules = WorkflowDemo.Mapping(workflow, diagram);
        Check(rules.Transform(Direction.LeftToRight).Ok, "Initialize before failure");
        using var session = rules.Open(Propagation.Both, Deletion.Reject);
        var failure = new InvalidOperationException("Caption observer failed");
        using (diagram.VmfChanges.AddRecursiveListener(_ => throw failure))
        {
            activity.Title = "Draft";
            try
            {
                session.Flush();
                throw new InvalidOperationException("Lost listener failure");
            }
            catch (InvalidOperationException ex) when (ReferenceEquals(ex, failure)) { }
        }
        AssertClosed(session);
        Check(diagram.Vertices.Single()!.Caption == "Draft" && rules.Check().Ok, "The applied edit was lost");
        // The caption setter already ran. Compare the actual graphs before resuming.
        activity.Title = "Final";
        Check(!rules.Check().Ok && rules.Reconcile(Direction.LeftToRight, Deletion.Reject).Ok,
            "Recover by comparing and reconciling the current models");
        using var resumed = rules.Open(Propagation.Both, Deletion.Reject);
        diagram.Vertices.Single()!.Caption = "Ready";
        Check(resumed.Flush().Ok && activity.Title == "Ready", "Recovered session");
    }

    private static void AssertClosed(SyncSession session)
    {
        try { session.Flush(); }
        catch (ObjectDisposedException) { return; }
        throw new InvalidOperationException("A closed session was still active");
    }

    private static void ReleaseGraphs()
    {
        var left = new Workflow();
        var right = new Diagram();
        var closed = ClosedPair();
        var leftAlive = ClosedPair(left);
        var rightAlive = ClosedPair(diagram: right);
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        GC.WaitForPendingFinalizers();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        Check(!closed.Left.IsAlive && !closed.Right.IsAlive && !closed.Activity.IsAlive && !closed.Vertex.IsAlive,
            "A closed session retained a graph");
        Check(!leftAlive.Right.IsAlive && !leftAlive.Vertex.IsAlive && !rightAlive.Left.IsAlive && !rightAlive.Activity.IsAlive,
            "A root retained the opposite graph through a subscription");
        GC.KeepAlive((left, right, closed, leftAlive, rightAlive));
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static (SyncSession Session, WeakReference Left, WeakReference Right, WeakReference Activity, WeakReference Vertex)
        ClosedPair(Workflow? workflow = null, Diagram? diagram = null)
    {
        workflow ??= new Workflow();
        diagram ??= new Diagram();
        var activity = new Activity { Code = "A", Title = "Plan" };
        workflow.Steps.Add(activity);
        var rules = WorkflowDemo.Mapping(workflow, diagram);
        Check(rules.Transform(Direction.LeftToRight).Ok, "Initialize before disposal");
        using var session = rules.Open(Propagation.Both, Deletion.Reject);
        activity.Title = "Pending";
        return (session, new(workflow), new(diagram), new(activity), new(diagram.Vertices.Single()));
    }

    private static void Check(bool condition, string message)
    {
        if (!condition) throw new InvalidOperationException(message);
    }
}
