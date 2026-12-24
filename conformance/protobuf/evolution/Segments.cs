using Mihosoft.Vmf.Runtime;
using Probe.Board;

static class Segments
{
    internal static void Run(string dir, string mode)
    {
        var root = new Board { Id = "root", Title = "Draft" };
        var binding = ModelSnapshot.CreateJournalBinding("Board");
        var registry = ModelSnapshot.Registry;
        if (mode == "reject")
        {
            foreach (var path in Directory.GetFiles(dir))
            {
                try
                {
                    var doc = path.EndsWith(".pb", StringComparison.Ordinal) ? JournalProtobuf.Read(File.ReadAllBytes(path))
                        : JournalJson.Read(File.ReadAllText(path));
                    JournalReplayer.Replay(root, binding, "start", 0, doc, registry);
                    throw new Exception(path);
                }
                catch (Exception ex) when (ex is ArgumentException or InvalidOperationException or System.Text.Json.JsonException or InvalidDataException)
                {
                    if (root.Cards.Count != 0) throw;
                }
            }
            return;
        }
        if (mode == "read")
        {
            foreach (string extension in new[] { "json", "pb" })
            {
                var current = root;
                for (int i = 0; i < 4; i++)
                {
                    var path = Path.Combine(dir, $"{i}.{extension}");
                    var doc = extension == "pb" ? JournalProtobuf.Read(File.ReadAllBytes(path))
                        : JournalJson.Read(File.ReadAllText(path));
                    current = JournalReplayer.Replay(current, binding, "start", i, doc, registry);
                    var a = current.Cards.Single(c => c.Id == "a");
                    if (current.Cards.Count != (i == 2 ? 1 : 2) || !a.Tags.Contains(i == 0 ? "draft" : "ready")
                        || a.Votes[""] != (i == 0 ? null : 3) || a.Labels[-1] != (i == 0 ? "old" : "new")
                        || (i == 0 ? a.Next?.Previous != a : a.Next != null)) throw new Exception(path);
                }
            }
            return;
        }
        using var rec = JournalRecorder<Board>.Open(root, registry, binding, "start");
        using var history = UndoHistory.Open(root);
        void Save(int index)
        {
            var doc = rec.PublishSegment() ?? throw new Exception("missing segment");
            File.WriteAllText(Path.Combine(dir, $"{index}.json"), JournalJson.Write(doc));
            File.WriteAllBytes(Path.Combine(dir, $"{index}.pb"), JournalProtobuf.Write(doc));
        }
        var first = new Card { Id = "a" };
        var second = new Card { Id = "b" };
        first.Votes.Put("", null);
        first.Votes.Put("tail", 7);
        first.Labels.Put(-1, "old");
        first.Tags.Add("draft");
        try
        {
            root.AtomicEdit(() => { root.Cards.Add(first); root.Title = ""; root.RequireValid(); });
            throw new Exception("Invalid title");
        }
        catch (ModelValidationException ex)
        {
            if (ex.Report.IsValid || root.Cards.Count != 0 || root.Title != "Draft" || history.CanUndo
                || rec.PublishSegment() != null) throw;
        }
        root.AtomicEdit(() =>
        {
            root.Cards.Add(first);
            root.Cards.Add(second);
            first.Next = second;
            root.RequireValid();
        });
        if (rec.PublishFrame() == null) throw new Exception("missing frame");
        Save(0);
        root.AtomicEdit(() =>
        {
            first.Votes.Put("", 3);
            first.Labels.Put(-1, "new");
            first.Tags.Add("ready");
            first.Next = null;
        });
        first.Votes.Remove("");
        if (history.Undo() != UndoResult.Applied) throw new Exception("map undo");
        Save(1);
        root.Cards.Remove(second);
        Save(2);
        if (history.Undo() != UndoResult.Applied) throw new Exception("undo");
        Save(3);
        if (rec.PublishSegment() != null || rec.Finish().Transactions.Count != 0) throw new Exception("duplicate");
    }
}
