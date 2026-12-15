using Mihosoft.Vmf.Sync;
using Probe.Diagram;
using Probe.Workflow;

// Two independent editors share a title and one successor per activity.
public static class WorkflowDemo
{
    public static SyncMapping<Activity, Vertex> Mapping(Workflow workflow, Diagram diagram) =>
        Mapping(workflow, diagram, false);

    public static SyncMapping<Activity, Vertex> Mapping(Workflow workflow, Diagram diagram, bool forwardOnly)
    {
        var rules = new SyncMapping<Activity, Vertex>(
            workflow, workflow.Steps, Activity.Properties.Code, code => new Activity { Code = code },
            diagram, diagram.Vertices, Vertex.Properties.Key, key => new Vertex { Key = key });
        if (forwardOnly)
        {
            // Uppercasing loses information. Do not infer the original spelling from a caption.
            rules.Forward("title", Activity.Properties.Title, Vertex.Properties.Caption, title => title?.ToUpperInvariant());
        }
        else
        {
            rules.Field("title", Activity.Properties.Title, Vertex.Properties.Caption);
        }

        return rules.Links("next",
            () => workflow.Steps.OfType<Activity>().Where(a => a.Next != null)
                .Select(a => new Link<Activity>(a, a.Next, a)),
            (source, target) => source.Next = target,
            () => diagram.Arrows.OfType<Arrow>()
                .Select(arrow => new Link<Vertex>(arrow.Source, arrow.Target, arrow)),
            (source, target) => Connect(diagram, source, target));
    }

    // The mapping validates outgoing connections before applying any changes.
    private static void Connect(Diagram diagram, Vertex source, Vertex? target)
    {
        for (int i = 0; i < diagram.Arrows.Count; i++)
        {
            var arrow = diagram.Arrows[i];
            if (arrow == null || !ReferenceEquals(arrow.Source, source)) continue;
            if (target == null) diagram.Arrows.RemoveAt(i);
            else arrow.Target = target;
            return;
        }
        if (target != null) diagram.Arrows.Add(new Arrow { Source = source, Target = target });
    }

    public static void Main(string[] args)
    {
        var pack = new Activity { Code = "A", Title = "Pack" };
        var ship = new Activity { Code = "B", Title = "Ship" };
        var hold = new Activity { Code = "C", Title = "Hold" };
        pack.Next = ship;
        var workflow = new Workflow { Steps = { pack, ship, hold } };

        var export = new Diagram();
        Require(Mapping(workflow, export).Transform(Direction.LeftToRight));
        Console.WriteLine($"Exported {export.Vertices.Count} vertices and {export.Arrows.Count} arrow.");

        // A separate diagram already has a selected vertex at a user-chosen position.
        var selected = new Vertex { Key = "A", Caption = "Old label", X = 125, Y = 64 };
        var diagram = new Diagram { Vertices = { selected } };
        var rules = Mapping(workflow, diagram);
        var report = rules.Check();
        if (report.Ok || report.Writes != 0 || selected.Caption != "Old label")
            throw new InvalidOperationException("Expected a read-only comparison with differences");
        Console.WriteLine($"Found {report.Issues.Count} differences without changing the drawing.");
        Require(rules.Reconcile(Direction.LeftToRight, Deletion.Reject));
        if (selected.Caption != "Pack") throw new InvalidOperationException("Expected the existing vertex to be updated");

        var shipCard = diagram.Vertices.OfType<Vertex>().Single(v => v.Key == "B");
        var holdCard = diagram.Vertices.OfType<Vertex>().Single(v => v.Key == "C");
        var arrow = diagram.Arrows.OfType<Arrow>().Single();
        using (var session = rules.Open(Propagation.Both, Deletion.Reject))
        {
            pack.Title = "Prepare";
            shipCard.Caption = "Dispatch";
            Require(session.Flush());
            Console.WriteLine($"Both editors now show {selected.Caption} followed by {ship.Title}.");

            pack.Next = hold;
            Require(session.Flush());
            if (!ReferenceEquals(arrow.Target, holdCard)) throw new InvalidOperationException("Expected the same arrow to point to Hold");
            arrow.Target = shipCard;
            Require(session.Flush());
            if (!ReferenceEquals(pack.Next, ship)) throw new InvalidOperationException("Expected the workflow to follow the reconnection");

            // A second arrow would give A two successors. The pending rename must wait too.
            hold.Title = "Await review";
            var branch = new Arrow { Source = selected, Target = holdCard };
            diagram.Arrows.Add(branch);
            var blocked = session.Flush();
            var issue = blocked.Issues.First(i => i.Code == "ambiguous-link");
            if (blocked.Writes != 0 || holdCard.Caption != "Hold")
                throw new InvalidOperationException("A conflict must block the whole plan");
            Console.WriteLine($"Activity {issue.Key} has two outgoing arrows. Removing the extra arrow and retrying.");
            diagram.Arrows.RemoveAt(diagram.Arrows.Count - 1);
            Require(session.Flush());
            Require(rules.Check());
        }
        if (selected.X != 125 || selected.Y != 64 || holdCard.Caption != "Await review")
            throw new InvalidOperationException("Expected the pending rename and the original layout");
        Console.WriteLine($"Applied '{holdCard.Caption}' and kept the selected vertex at ({selected.X}, {selected.Y}).");
    }

    private static void Require(SyncResult result)
    {
        if (!result.Ok) throw new InvalidOperationException($"Unexpected differences {string.Join(", ", result.Issues)}");
    }
}
