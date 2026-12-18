using System.Text.Json;
using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Probe.Diagram;
using Probe.Plant;
using Probe.Workflow;

public static class SyncScenarios
{
    public static void Main(string[] args)
    {
        if (args[0] == "--rejections")
        {
            VerifyRejections();
            return;
        }
        using var scenarios = JsonDocument.Parse(File.ReadAllBytes(args[0]));
        foreach (var scenario in scenarios.RootElement.EnumerateArray())
        {
            using var fixture = new Fixture(scenario.TryGetProperty("forwardOnly", out var flag) && flag.GetBoolean());
            var name = scenario.GetProperty("name").GetString();
            int index = 0;
            foreach (var step in scenario.GetProperty("steps").EnumerateArray())
            {
                index++;
                try { fixture.Run(step); }
                catch (Exception ex) { throw new InvalidOperationException($"{name}, step {index} {step}", ex); }
            }
        }
        SyncCost.Verify();
        JournalSessions.Verify();
        string FixtureText(string name) => File.ReadAllText(Path.Combine(Path.GetDirectoryName(args[0])!, name));
        JournalSessions.VerifyClient(FixtureText("client-proposal.json"), FixtureText("client-batch.json"),
            FixtureText("client-preconditions.json"));
        Console.WriteLine($"C# verified {scenarios.RootElement.GetArrayLength()} shared synchronization scenarios.");
    }

    private static void VerifyRejections()
    {
        using var cases = JsonDocument.Parse(Console.OpenStandardInput());
        var panel = new Panel { Id = "panel" };
        panel.Gauges.Add(new Gauge { Id = "gauge-0", LevelMm = 0.75 });
        var receiver = new JournalSession<Panel>(Probe.Plant.ModelSnapshot.Registry,
            Probe.Plant.ModelSnapshot.CreateJournalBinding("Panel"), "base", panel, 0);
        var initial = receiver.Checkpoint();
        foreach (var group in new[] { "malformed", "conflicts" })
        {
            foreach (var entry in cases.RootElement.GetProperty(group).EnumerateArray())
            {
                try
                {
                    receiver.Receive(entry.GetString()!);
                    throw new Exception($"Accepted {group} journal {entry}");
                }
                catch (Exception failure) when (failure is InvalidOperationException or ArgumentException or JsonException)
                {
                    if ((failure is JournalConflictException) != (group == "conflicts"))
                        throw new Exception($"Misclassified {group} journal {entry}", failure);
                }
                if (receiver.Sequence != 0 || receiver.Recover(initial)) throw new Exception("Changed checkpoint");
            }
        }
    }

    private sealed class Fixture : IDisposable
    {
        private readonly Workflow workflow = new();
        private readonly Diagram diagram = new();
        private readonly SyncMapping<Activity, Vertex> mapping;
        private readonly bool forwardOnly;
        private SyncSession? session;

        public Fixture(bool forwardOnly)
        {
            this.forwardOnly = forwardOnly;
            mapping = WorkflowDemo.Mapping(workflow, diagram, forwardOnly);
        }

        public void Dispose() => session?.Dispose();

        private Activity ActivityAt(string key) => workflow.Steps.OfType<Activity>().Single(a => a.Code == key);
        private Vertex VertexAt(string key) => diagram.Vertices.OfType<Vertex>().Single(v => v.Key == key);
        private Arrow ArrowFrom(string key) => diagram.Arrows.OfType<Arrow>().Single(a => a.Source?.Key == key);

        public void Run(JsonElement step)
        {
            if (step.TryGetProperty("edit", out var edits))
                foreach (var edit in edits.EnumerateArray()) Edit(edit);

            var vertex = step.TryGetProperty("sameVertex", out var v) ? VertexAt(v.GetString()!) : null;
            var arrow = step.TryGetProperty("sameArrow", out var a) ? ArrowFrom(a.GetString()!) : null;
            var events = new List<string>();
            var op = step.GetProperty("op").GetString()!;
            SyncResult? result;
            using (workflow.VmfChanges.AddRecursiveListener(change => events.Add(change.PropertyName)))
            using (diagram.VmfChanges.AddRecursiveListener(change => events.Add(change.PropertyName)))
                result = Execute(op, step);

            if (op == "check") Assert(result?.Writes == 0 && events.Count == 0, "Check modified the models");
            if (step.TryGetProperty("issue", out var expected))
            {
                if (result is not { Ok: false, Writes: 0 } || events.Count != 0)
                    throw new InvalidOperationException("Expected a difference without propagation");
                VerifyIssue(result, expected);
            }
            else if (result is { Ok: false })
                throw new InvalidOperationException($"Unexpected issues {string.Join(", ", result.Issues)}");

            if (step.TryGetProperty("events", out var names))
            {
                // Nonempty traces describe declared properties. A no-op must be completely silent.
                if (names.GetArrayLength() > 0) events.RemoveAll(name => name == "__vmf_prop_unnamed_container");
                else if (result != null) Assert(result.Writes == 0, "Expected zero writes");
                Assert(events.Order(StringComparer.Ordinal).SequenceEqual(
                    names.EnumerateArray().Select(n => n.GetString()!).Order(StringComparer.Ordinal)),
                    $"Unexpected observed changes [{string.Join(", ", events)}]");
            }
            if (vertex != null) Assert(ReferenceEquals(vertex, VertexAt(v.GetString()!)), "Vertex was replaced");
            if (arrow != null) Assert(ReferenceEquals(arrow, ArrowFrom(a.GetString()!)), "Arrow was replaced");
            if (step.TryGetProperty("layout", out var layout))
                Assert(VertexAt(layout.GetString()!) is { X: 27, Y: 58 }, "Layout changed");
            if (step.TryGetProperty("state", out var state)) VerifyState(state);
        }

        private void Edit(JsonElement edit)
        {
            var key = edit[1].GetString()!;
            var value = edit.GetArrayLength() > 2 ? edit[2].GetString() : null;
            switch (edit[0].GetString())
            {
                case "addActivity": workflow.Steps.Add(new Activity { Code = key, Title = value }); break;
                case "addVertex": diagram.Vertices.Add(new Vertex { Key = key, Caption = value }); break;
                case "title": ActivityAt(key).Title = value; break;
                case "caption": VertexAt(key).Caption = value; break;
                case "next": ActivityAt(key).Next = value == null ? null : ActivityAt(value); break;
                case "addArrow": diagram.Arrows.Add(new Arrow { Source = VertexAt(key), Target = VertexAt(value!) }); break;
                case "retarget": ArrowFrom(key).Target = VertexAt(value!); break;
                case "removeArrow": RemoveLast(diagram.Arrows, a => a.Source?.Key == key); break;
                case "removeActivity": RemoveLast(workflow.Steps, a => a.Code == key); break;
                case "removeVertex": RemoveLast(diagram.Vertices, v => v.Key == key); break;
                case "layout":
                    var vertex = VertexAt(key);
                    vertex.X = 27;
                    vertex.Y = 58;
                    break;
                default: throw new InvalidDataException($"Unknown edit {edit}");
            }
        }

        // A repair removes the exact extra object, even when keys or outgoing arrows are duplicated.
        private static void RemoveLast<T>(IList<T?> items, Func<T, bool> matches) where T : class
        {
            for (int i = items.Count - 1; i >= 0; i--)
            {
                if (items[i] is not { } item || !matches(item)) continue;
                items.RemoveAt(i);
                return;
            }
            throw new InvalidDataException("Missing object to remove");
        }

        private SyncResult? Execute(string op, JsonElement step)
        {
            var direction = step.TryGetProperty("direction", out var d) ? d.GetString() : "left-to-right";
            var deletion = step.TryGetProperty("deletion", out var policy) && policy.GetString() == "propagate"
                ? Deletion.Propagate : Deletion.Reject;
            var initial = direction == "right-to-left" ? Direction.RightToLeft : Direction.LeftToRight;
            switch (op)
            {
                case "transform": return mapping.Transform(initial);
                case "check": return mapping.Check();
                case "reconcile": return mapping.Reconcile(initial, deletion);
                case "open":
                    Assert(session == null, "A session is already open");
                    session = mapping.Open(direction switch
                    {
                        "left-to-right" => Propagation.LeftToRight,
                        "right-to-left" => Propagation.RightToLeft,
                        "both" => Propagation.Both,
                        _ => throw new InvalidDataException($"Unknown direction {direction}")
                    }, deletion);
                    return null;
                case "flush": return session!.Flush();
                case "close":
                    session!.Dispose();
                    session = null;
                    return null;
                default: throw new InvalidDataException($"Unknown operation {op}");
            }
        }

        private void VerifyIssue(SyncResult result, JsonElement expected)
        {
            var code = expected[0].GetString();
            var key = expected[1].GetString()!;
            var issue = result.Issues.FirstOrDefault(i => i.Code == code && i.Key == key
                && (expected.GetArrayLength() < 3 || i.Rule == expected[2].GetString()))
                ?? throw new InvalidOperationException($"Expected {expected}, got {string.Join(", ", result.Issues)}");
            if (code == "duplicate-key")
            {
                var duplicates = workflow.Steps.OfType<Activity>().Where(a => a.Code == key).Cast<object>().ToList();
                if (duplicates.Count < 2)
                    duplicates = diagram.Vertices.OfType<Vertex>().Where(v => v.Key == key).Cast<object>().ToList();
                Assert(duplicates.Count == 2 && issue.Objects.Count == 2 && duplicates.All(Includes),
                    "Expected the two duplicate items");
            }
            if (code != "ambiguous-link") return;
            var source = VertexAt(key);
            var arrows = diagram.Arrows.OfType<Arrow>().Where(a => ReferenceEquals(a.Source, source)).ToList();
            bool Includes(object item) => issue.Objects.Any(o => ReferenceEquals(o, item));
            Assert(Includes(ActivityAt(key)) && Includes(source) && arrows.Count == 2 && arrows.All(Includes),
                "The ambiguity must identify the activity, vertex and both outgoing arrows");
        }

        private void VerifyState(JsonElement state)
        {
            Assert(workflow.Steps.Count == state.GetArrayLength() && diagram.Vertices.Count == state.GetArrayLength(),
                "Unexpected activity or vertex count");
            int connections = 0;
            foreach (var row in state.EnumerateArray())
            {
                var key = row[0].GetString()!;
                var title = row[1].GetString();
                var next = row[2].GetString();
                var activity = ActivityAt(key);
                var vertex = VertexAt(key);
                Assert(activity.Title == title && vertex.Caption == (forwardOnly ? title?.ToUpperInvariant() : title),
                    $"Unexpected label at {key}");
                Assert(ReferenceEquals(activity.Next, next == null ? null : ActivityAt(next)), $"Unexpected next at {key}");
                if (next == null) continue;
                var arrow = ArrowFrom(key);
                Assert(ReferenceEquals(arrow.Source, vertex) && ReferenceEquals(arrow.Target, VertexAt(next)),
                    $"Unexpected endpoints at {key}");
                connections++;
            }
            Assert(diagram.Arrows.Count == connections, "Unexpected arrow count");
            Assert(mapping.Check() is { Ok: true, Writes: 0 }, "Expected agreement after synchronization");
        }

        private static void Assert(bool condition, string message)
        {
            if (!condition) throw new InvalidOperationException(message);
        }
    }
}
